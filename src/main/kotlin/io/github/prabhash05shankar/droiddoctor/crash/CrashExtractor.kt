package io.github.prabhash05shankar.droiddoctor.crash

import io.github.prabhash05shankar.droiddoctor.logcat.LogLine
import io.github.prabhash05shankar.droiddoctor.logcat.LogcatParser

enum class CrashKind { JAVA, ANR, NATIVE }

data class Crash(
    val kind: CrashKind,
    val process: String? = null,
    val pid: Int? = null,
    val thread: String? = null,
    val timestamp: String? = null,
    /** Set for [CrashKind.JAVA]. */
    val trace: StackTrace? = null,
    /** ANR reason, or signal + backtrace for native crashes. */
    val summary: String? = null,
)

/** Pulls crashes, ANRs and native crashes out of logcat output or a pasted stack trace. */
object CrashExtractor {
    private val PROCESS = Regex("""Process: (\S+), PID: (\d+)""")
    private val ANR_PID = Regex("""^PID: (\d+)""")
    private val ANR_REASON = Regex("""^Reason: (.*)$""")
    private val NATIVE_HEADER = Regex("""pid: (\d+), tid: \d+, name: (.*?)\s+>>> (.*?) <<<""")
    private val NATIVE_SIGNAL = Regex("""^signal \d+ \(\w+\)""")
    private val NATIVE_FRAME = Regex("""^\s*#\d+ pc """)

    /** How far apart lines of one crash may be when other processes log in between. */
    private const val WINDOW = 50

    fun extract(text: String): List<Crash> =
        if (LogcatParser.looksLikeLogcat(text)) {
            fromLogcat(LogcatParser.parse(text))
        } else {
            StackTraceParser.parseAll(text).map { Crash(CrashKind.JAVA, trace = it) }
        }

    fun fromLogcat(lines: List<LogLine>): List<Crash> {
        val crashes = mutableListOf<Crash>()
        lines.forEachIndexed { i, line ->
            when {
                line.tag == "AndroidRuntime" && line.message.startsWith("FATAL EXCEPTION") ->
                    crashes += javaCrash(lines, i)
                line.tag == "ActivityManager" && line.message.startsWith("ANR in ") ->
                    crashes += anr(lines, i)
                line.tag == "DEBUG" && line.message.contains("*** *** ***") ->
                    crashes += nativeCrash(lines, i)
            }
        }
        // `-b main -b crash` can show the same crash twice.
        return crashes.distinctBy { listOf(it.kind, it.timestamp, it.pid, it.trace?.top?.header, it.summary) }
    }

    /** Lines after [start] from the same process and tag, skipping other processes' lines in between. */
    private fun followUps(lines: List<LogLine>, start: Int, stopAt: (LogLine) -> Boolean = { false }): List<LogLine> {
        val first = lines[start]
        val result = mutableListOf<LogLine>()
        var lastMatch = start
        var j = start + 1
        while (j < lines.size && j - lastMatch <= WINDOW) {
            val candidate = lines[j]
            if (candidate.pid == first.pid && candidate.tag == first.tag) {
                if (stopAt(candidate)) break
                result += candidate
                lastMatch = j
            }
            j++
        }
        return result
    }

    private fun javaCrash(lines: List<LogLine>, start: Int): Crash {
        val header = lines[start]
        var process: String? = null
        var pid = header.pid
        val body = StringBuilder()
        for (line in followUps(lines, start) { it.message.startsWith("FATAL EXCEPTION") }) {
            val processMatch = PROCESS.find(line.message)
            if (process == null && processMatch != null) {
                process = processMatch.groupValues[1]
                pid = processMatch.groupValues[2].toInt()
            } else {
                body.appendLine(line.message)
            }
        }
        return Crash(
            kind = CrashKind.JAVA,
            process = process,
            pid = pid,
            thread = header.message.substringAfter(":", "").trim().ifEmpty { null },
            timestamp = header.timestamp,
            trace = StackTraceParser.parseAll(body.toString()).firstOrNull(),
        )
    }

    private fun anr(lines: List<LogLine>, start: Int): Crash {
        val header = lines[start]
        var pid: Int? = null
        var reason: String? = null
        for (line in followUps(lines, start) { it.message.startsWith("ANR in ") }.take(30)) {
            ANR_PID.find(line.message)?.let { pid = it.groupValues[1].toInt() }
            ANR_REASON.find(line.message)?.let { reason = it.groupValues[1] }
        }
        return Crash(
            kind = CrashKind.ANR,
            process = header.message.removePrefix("ANR in ").substringBefore(' ').trim(),
            pid = pid,
            timestamp = header.timestamp,
            summary = reason,
        )
    }

    private fun nativeCrash(lines: List<LogLine>, start: Int): Crash {
        var pid: Int? = null
        var thread: String? = null
        var process: String? = null
        val summary = mutableListOf<String>()
        var backtraceLines = 0
        for (line in followUps(lines, start) { it.message.contains("*** *** ***") }.take(300)) {
            val message = line.message
            val header = NATIVE_HEADER.find(message)
            when {
                header != null -> {
                    pid = header.groupValues[1].toInt()
                    thread = header.groupValues[2]
                    process = header.groupValues[3]
                }
                NATIVE_SIGNAL.containsMatchIn(message) || message.startsWith("Abort message:") -> summary += message
                NATIVE_FRAME.containsMatchIn(message) && backtraceLines < 12 -> {
                    summary += message.trim()
                    backtraceLines++
                }
            }
        }
        return Crash(
            kind = CrashKind.NATIVE,
            process = process,
            pid = pid,
            thread = thread,
            timestamp = lines[start].timestamp,
            summary = summary.joinToString("\n").ifEmpty { null },
        )
    }
}
