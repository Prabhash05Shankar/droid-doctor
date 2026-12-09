package io.github.prabhash05shankar.droiddoctor.logcat

/** One line of `adb logcat -v threadtime` output. */
data class LogLine(
    val timestamp: String,
    val pid: Int,
    val tid: Int,
    val level: Char,
    val tag: String,
    val message: String,
    /** Where [message] starts in the original line, so tools can rewrite the message and keep the prefix. */
    val messageStart: Int,
)

object LogcatParser {
    private val THREADTIME =
        Regex("""^((?:\d{4}-)?\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3,6})\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*:\s?(.*)$""")

    fun parseLine(line: String): LogLine? {
        val match = THREADTIME.matchEntire(line.trimEnd('\r')) ?: return null
        val g = match.groups
        return LogLine(
            timestamp = g[1]!!.value,
            pid = g[2]!!.value.toInt(),
            tid = g[3]!!.value.toInt(),
            level = g[4]!!.value[0],
            tag = g[5]!!.value,
            message = g[6]!!.value,
            messageStart = g[6]!!.range.first,
        )
    }

    fun parse(text: String): List<LogLine> = text.lineSequence().mapNotNull(::parseLine).toList()

    fun looksLikeLogcat(text: String): Boolean =
        text.lineSequence().filter { it.isNotBlank() }.take(50).any { parseLine(it) != null }
}
