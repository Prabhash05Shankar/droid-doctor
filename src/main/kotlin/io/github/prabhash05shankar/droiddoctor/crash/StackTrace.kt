package io.github.prabhash05shankar.droiddoctor.crash

/** One `at com.example.Foo.bar(Foo.kt:12)` line. */
data class Frame(
    val className: String,
    val method: String,
    val file: String?,
    val line: Int?,
) {
    val location: String
        get() = when {
            file == null && line == null -> "Unknown Source"
            line == null -> file!!
            else -> "${file ?: "Unknown Source"}:$line"
        }

    fun render(): String = "at $className.$method($location)"
}

/** One exception in a chain: the top-level throwable, or a `Caused by:` / `Suppressed:` block. */
data class ThrowableBlock(
    val type: String,
    val message: String?,
    val frames: List<Frame>,
    val framesInCommon: Int = 0,
    val label: String? = null,
) {
    val header: String get() = if (message == null) type else "$type: $message"
}

data class StackTrace(val blocks: List<ThrowableBlock>) {
    val top: ThrowableBlock get() = blocks.first()

    /** The innermost `Caused by:`: usually where the real bug is. */
    val rootCause: ThrowableBlock get() = blocks.lastOrNull { it.label != "Suppressed" } ?: top

    fun render(maxFramesPerBlock: Int = Int.MAX_VALUE): String = buildString {
        for (block in blocks) {
            if (block.label != null) append(block.label).append(": ")
            appendLine(block.header)
            block.frames.take(maxFramesPerBlock).forEach { appendLine("    ${it.render()}") }
            val hidden = block.frames.size - maxFramesPerBlock
            if (hidden > 0) appendLine("    ... $hidden frames omitted")
            if (block.framesInCommon > 0) appendLine("    ... ${block.framesInCommon} more")
        }
    }.trimEnd()
}

object StackTraceParser {
    // `at java.base/java.lang.Thread.run(Thread.java:833)`, `at a.b.c(SourceFile:7)`, and
    // Crashlytics-style `com.example.Foo.bar (Foo.kt:12)` without the `at`.
    private val FRAME = Regex("""^\s*(?:at\s+)?(?:[^\s/(]*/)*([\w$.<>-]+)\.([\w$<>-]+)\s?\(([^)]*)\)\s*$""")
    private val LABELED = Regex("""^\s*(Caused by|Suppressed):\s*(.*)$""")
    private val EXCEPTION = Regex("""^\s*([A-Za-z_$][\w$]*(?:\.[\w$]+)+)(?::\s?(.*))?$""")
    private val MORE = Regex("""^\s*\.\.\.\s+(\d+)\s+more\s*$""")

    fun parseFrame(line: String): Frame? {
        val match = FRAME.matchEntire(line) ?: return null
        val (className, method, location) = match.destructured
        val (file, lineNumber) = parseLocation(location)
        return Frame(className, method, file, lineNumber)
    }

    private fun parseLocation(raw: String): Pair<String?, Int?> {
        val location = raw.trim()
        if (location.isEmpty()) return null to null
        val colon = location.lastIndexOf(':')
        if (colon >= 0) {
            // R8 builds that strip source files write `(:24)`: no file, line 24.
            val number = location.substring(colon + 1).toIntOrNull()
            if (number != null) return location.substring(0, colon).ifEmpty { null } to number
        }
        return location to null
    }

    /** Splits `java.lang.Foo: message` into type and message. */
    fun parseHeader(text: String): Pair<String, String?> {
        val match = EXCEPTION.matchEntire(text.trim()) ?: return text.trim() to null
        return match.groupValues[1] to match.groupValues[2].ifEmpty { null }
    }

    /** Finds every stack trace in free text: a pasted crash, a Crashlytics export, a log file. */
    fun parseAll(text: String): List<StackTrace> = Parser().apply { text.lines().forEach(::feed) }.finish()

    private class BlockBuilder(val type: String, firstMessage: String?, val label: String?) {
        val messageLines = mutableListOf<String>().apply { if (!firstMessage.isNullOrBlank()) add(firstMessage) }
        val frames = mutableListOf<Frame>()
        var framesInCommon = 0

        fun build() = ThrowableBlock(
            type = type,
            message = messageLines.joinToString("\n").ifEmpty { null },
            frames = frames.toList(),
            framesInCommon = framesInCommon,
            label = label,
        )
    }

    private class Parser {
        private val traces = mutableListOf<StackTrace>()
        private val blocks = mutableListOf<ThrowableBlock>()
        private var current: BlockBuilder? = null

        fun feed(rawLine: String) {
            val line = rawLine.trimEnd()
            val block = current

            val frame = parseFrame(line)
            if (frame != null) {
                block?.frames?.add(frame)
                return
            }
            val more = MORE.matchEntire(line)
            if (more != null) {
                block?.framesInCommon = more.groupValues[1].toInt()
                return
            }
            val labeled = LABELED.matchEntire(line)
            if (labeled != null && (block != null || blocks.isNotEmpty())) {
                closeBlock()
                val (type, message) = parseHeader(labeled.groupValues[2])
                current = BlockBuilder(type, message, labeled.groupValues[1])
                return
            }
            val exception = EXCEPTION.matchEntire(line)
            if (exception != null && (block == null || block.frames.isNotEmpty())) {
                closeTrace()
                current = BlockBuilder(exception.groupValues[1], exception.groupValues[2].ifEmpty { null }, null)
                return
            }
            // A multi-line exception message continues until the first frame.
            if (block != null && block.frames.isEmpty() && line.isNotBlank()) block.messageLines += line.trim()
        }

        fun finish(): List<StackTrace> {
            closeTrace()
            return traces
        }

        private fun closeBlock() {
            current?.let { blocks += it.build() }
            current = null
        }

        private fun closeTrace() {
            closeBlock()
            if (blocks.any { it.frames.isNotEmpty() }) traces += StackTrace(blocks.toList())
            blocks.clear()
        }
    }
}
