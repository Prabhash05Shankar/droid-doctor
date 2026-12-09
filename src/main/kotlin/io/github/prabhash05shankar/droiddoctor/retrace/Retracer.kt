package io.github.prabhash05shankar.droiddoctor.retrace

import io.github.prabhash05shankar.droiddoctor.crash.Frame
import io.github.prabhash05shankar.droiddoctor.crash.StackTrace
import io.github.prabhash05shankar.droiddoctor.crash.StackTraceParser
import io.github.prabhash05shankar.droiddoctor.logcat.LogcatParser

/**
 * De-obfuscates stack traces from R8/ProGuard release builds with a `mapping.txt`.
 *
 * Handles renamed classes and methods, line-number remapping, and inlined methods
 * (one obfuscated frame that expands into several original frames).
 */
class Retracer(private val mapping: MappingFile) {

    fun retraceClass(name: String): String = mapping.byObfuscatedName[name]?.originalName ?: name

    fun retraceFrame(frame: Frame): List<Frame> {
        val classMapping = mapping.byObfuscatedName[frame.className] ?: return listOf(frame)
        val originalClass = classMapping.originalName
        val methods = classMapping.members.filter { it.isMethod && it.obfuscatedName == frame.method }
        if (methods.isEmpty()) {
            return listOf(frame.copy(className = originalClass, file = sourceFileFor(originalClass, frame.file)))
        }

        val line = frame.line
        // Several entries for one line are an inline chain, innermost frame first.
        val inRange = if (line != null) methods.filter { it.containsLine(line) } else emptyList()
        if (inRange.isNotEmpty()) {
            return inRange.map { member ->
                val owner = member.originalClass ?: originalClass
                Frame(owner, member.originalName, sourceFileFor(owner, frame.file), member.mapLine(line))
            }
        }

        val candidates = methods.filter { it.obfStart == null }.ifEmpty { methods }
            .distinctBy { (it.originalClass ?: originalClass) to it.originalName }
        val only = candidates.singleOrNull()
        if (only != null) {
            val owner = only.originalClass ?: originalClass
            return listOf(Frame(owner, only.originalName, sourceFileFor(owner, frame.file), only.mapLine(line)))
        }
        // Overloads we cannot tell apart without a line number: show every candidate.
        val names = candidates.joinToString("|") { it.originalName }
        return listOf(Frame(originalClass, names, sourceFileFor(originalClass, frame.file), null))
    }

    fun retrace(trace: StackTrace): StackTrace = StackTrace(
        trace.blocks.map { block ->
            block.copy(type = retraceClass(block.type), frames = block.frames.flatMap(::retraceFrame))
        },
    )

    /** Retraces any text (logcat, a pasted trace) line by line and keeps everything else as it was. */
    fun retraceText(text: String): String = text.lines().joinToString("\n", transform = ::retraceLine)

    private fun retraceLine(line: String): String {
        val logLine = LogcatParser.parseLine(line)
        val prefix = if (logLine != null) line.substring(0, logLine.messageStart) else ""
        val body = line.substring(prefix.length)

        val frame = StackTraceParser.parseFrame(body)
        if (frame != null) {
            val indent = body.takeWhile { it.isWhitespace() }
            return retraceFrame(frame).joinToString("\n") { "$prefix$indent${it.render()}" }
        }
        val header = HEADER.find(body) ?: return line
        val type = header.groupValues[2]
        val original = retraceClass(type)
        if (original == type) return line
        return prefix + body.replaceRange(header.groups[2]!!.range, original)
    }

    private fun sourceFileFor(className: String, fallback: String?): String? =
        mapping.byOriginalName[className]?.sourceFile
            ?: mapping.byOriginalName[className.substringBefore('$')]?.sourceFile
            ?: fallback?.takeUnless { isPlaceholder(it) }

    private fun isPlaceholder(file: String) =
        file == "SourceFile" || file == "Unknown Source" || file.startsWith("r8-map-id-")

    private companion object {
        val HEADER = Regex("""^(\s*(?:(?:Caused by|Suppressed):\s*)?)([A-Za-z_$][\w$]*(?:\.[\w$]+)+)(?=:|\s*$)""")
    }
}
