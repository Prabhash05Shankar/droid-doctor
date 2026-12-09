package io.github.prabhash05shankar.droiddoctor.gradle

import io.github.prabhash05shankar.droiddoctor.util.Proc
import io.github.prabhash05shankar.droiddoctor.util.ProcResult
import java.io.File

data class BuildIssue(
    val severity: Severity,
    val file: String?,
    val line: Int?,
    val column: Int?,
    val message: String,
) {
    enum class Severity { ERROR, WARNING }

    val location: String?
        get() = file?.let { f -> listOfNotNull(f, line, column).joinToString(":") }
}

data class BuildReport(
    /** null when the log doesn't say. */
    val success: Boolean?,
    val issues: List<BuildIssue>,
    val failedTask: String?,
    val whatWentWrong: String?,
) {
    val errors get() = issues.filter { it.severity == BuildIssue.Severity.ERROR }
    val warnings get() = issues.filter { it.severity == BuildIssue.Severity.WARNING }
}

/** Reads Gradle / Kotlin / javac / AAPT output and keeps only what explains a failure. */
object BuildLogParser {
    // Kotlin 2.x: `e: file:///C:/app/src/main/java/Foo.kt:12:5 Unresolved reference 'bar'.`
    private val KOTLIN = Regex("""^([ew]): (?:file://)?(.+?):(\d+):(\d+):? (.*)$""")
    // Kotlin 1.x: `e: /app/src/main/java/Foo.kt: (12, 5): Unresolved reference: bar`
    private val KOTLIN_OLD = Regex("""^([ew]): (.+?): \((\d+), (\d+)\): (.*)$""")
    private val JAVAC = Regex("""^(.+\.java):(\d+): (error|warning): (.*)$""")
    private val AAPT = Regex("""^(?:ERROR:\s*)?(.+?\.xml):(\d+): AAPT: error: (.*)$""")
    private val FAILED_TASK = Regex("""Execution failed for task '([^']+)'""")

    fun parse(log: String): BuildReport {
        val issues = mutableListOf<BuildIssue>()
        val lines = log.lines().map { it.trimEnd('\r') }
        for (line in lines) {
            issues += parseIssue(line) ?: continue
        }
        return BuildReport(
            success = when {
                lines.any { it.startsWith("BUILD FAILED") } -> false
                lines.any { it.startsWith("BUILD SUCCESSFUL") } -> true
                else -> null
            },
            issues = issues.distinct(),
            failedTask = FAILED_TASK.find(log)?.groupValues?.get(1),
            whatWentWrong = whatWentWrong(lines),
        )
    }

    private fun parseIssue(line: String): BuildIssue? {
        KOTLIN.matchEntire(line)?.let { m ->
            return BuildIssue(severity(m.groupValues[1]), cleanPath(m.groupValues[2]), m.groupValues[3].toInt(), m.groupValues[4].toInt(), m.groupValues[5])
        }
        KOTLIN_OLD.matchEntire(line)?.let { m ->
            return BuildIssue(severity(m.groupValues[1]), cleanPath(m.groupValues[2]), m.groupValues[3].toInt(), m.groupValues[4].toInt(), m.groupValues[5])
        }
        JAVAC.matchEntire(line)?.let { m ->
            val severity = if (m.groupValues[3] == "error") BuildIssue.Severity.ERROR else BuildIssue.Severity.WARNING
            return BuildIssue(severity, m.groupValues[1], m.groupValues[2].toInt(), null, m.groupValues[4])
        }
        AAPT.matchEntire(line)?.let { m ->
            return BuildIssue(BuildIssue.Severity.ERROR, m.groupValues[1], m.groupValues[2].toInt(), null, m.groupValues[3])
        }
        return null
    }

    private fun severity(letter: String) = if (letter == "e") BuildIssue.Severity.ERROR else BuildIssue.Severity.WARNING

    /** `file:///C:/x` arrives as `/C:/x` once the scheme is removed. */
    private fun cleanPath(path: String): String =
        if (Regex("""^/[A-Za-z]:/""").containsMatchIn(path)) path.substring(1) else path

    private fun whatWentWrong(lines: List<String>): String? {
        val start = lines.indexOfFirst { it.trim() == "* What went wrong:" }
        if (start < 0) return null
        return lines.drop(start + 1)
            .takeWhile { !it.startsWith("* Try:") && !it.startsWith("* Get more help") && !it.startsWith("BUILD FAILED") }
            .joinToString("\n")
            .trim()
            .ifEmpty { null }
    }
}

object GradleRunner {
    private val TASK = Regex("""^[A-Za-z0-9_][A-Za-z0-9_:.\-]*$""")

    fun run(projectRoot: File, tasks: List<String>, timeoutSeconds: Long): ProcResult {
        // Task names only: no flags, so a caller can't pass `--init-script` or similar.
        tasks.forEach { require(TASK.matches(it)) { "Not a Gradle task name: '$it'" } }
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val wrapper = File(projectRoot, if (isWindows) "gradlew.bat" else "gradlew")
        require(wrapper.isFile) { "No Gradle wrapper at ${wrapper.path}. Is this an Android project root?" }
        val command = if (isWindows) listOf("cmd", "/c", wrapper.absolutePath) else listOf(wrapper.absolutePath)
        return Proc.run(command + tasks + "--console=plain", projectRoot, timeoutSeconds)
    }
}
