package io.github.prabhash05shankar.droiddoctor.report

import io.github.prabhash05shankar.droiddoctor.adb.Device
import io.github.prabhash05shankar.droiddoctor.crash.CrashGroup
import io.github.prabhash05shankar.droiddoctor.crash.TriageReport
import io.github.prabhash05shankar.droiddoctor.gradle.BuildReport
import io.github.prabhash05shankar.droiddoctor.source.Snippet

/** Reports as Markdown: readable in a terminal and compact for an AI agent's context. */
object Markdown {
    private const val FENCE = "```"

    fun triage(report: TriageReport, maxFramesPerBlock: Int = 25): String = buildString {
        appendLine("# droid-doctor triage")
        appendLine()
        if (report.isEmpty) {
            appendLine("No crashes, ANRs or native crashes found in the input.")
            return@buildString
        }
        appendLine("- **${report.javaCrashCount}** Java/Kotlin crash(es) in **${report.groups.size}** group(s)")
        if (report.anrs.isNotEmpty()) appendLine("- **${report.anrs.size}** ANR(s)")
        if (report.nativeCrashes.isNotEmpty()) appendLine("- **${report.nativeCrashes.size}** native crash(es)")
        appendLine("- Retraced with mapping.txt: ${if (report.retraced) "yes" else "no"}")

        report.groups.forEachIndexed { index, group -> appendGroup(index + 1, report.groups.size, group, maxFramesPerBlock) }

        if (report.anrs.isNotEmpty()) {
            appendLine()
            appendLine("## ANRs")
            report.anrs.forEach { anr ->
                appendLine("- `${anr.process ?: "unknown process"}` at ${anr.timestamp ?: "?"}: ${anr.summary ?: "no reason logged"}")
            }
            appendLine()
            appendLine("ANR stack traces live in `/data/anr/` on the device; get them with `adb bugreport`.")
        }

        if (report.nativeCrashes.isNotEmpty()) {
            appendLine()
            appendLine("## Native crashes")
            report.nativeCrashes.forEach { crash ->
                appendLine()
                appendLine("**`${crash.process ?: "unknown process"}`** (thread ${crash.thread ?: "?"}) at ${crash.timestamp ?: "?"}")
                crash.summary?.let { fenced(it) }
            }
        }
    }.trimEnd()

    private fun StringBuilder.appendGroup(number: Int, total: Int, group: CrashGroup, maxFrames: Int) {
        val crash = group.representative
        val trace = crash.trace!!
        val occurrences = group.crashes.size
        appendLine()
        appendLine("## Group $number of $total: `${trace.rootCause.type}` ($occurrences occurrence${if (occurrences == 1) "" else "s"})")
        appendLine()
        appendLine("- **Signature:** `${group.signature}`")
        appendLine("- **Root cause:** `${trace.rootCause.header.lines().first()}`")
        group.culprit?.let { appendLine("- **Culprit frame:** `${it.className}.${it.method}(${it.location})`") }
        val details = listOfNotNull(
            crash.process?.let { "process `$it`" },
            crash.thread?.let { "thread `$it`" },
            group.crashes.mapNotNull { it.timestamp }.let { times ->
                when {
                    times.isEmpty() -> null
                    times.size == 1 -> "at ${times.first()}"
                    else -> "first ${times.first()}, last ${times.last()}"
                }
            },
        )
        if (details.isNotEmpty()) appendLine("- **Seen:** ${details.joinToString(", ")}")

        group.snippet?.let { appendSnippet(it) }

        appendLine()
        appendLine("**Stack trace**")
        fenced(trace.render(maxFrames))
    }

    private fun StringBuilder.appendSnippet(snippet: Snippet) {
        appendLine()
        appendLine("**Source** `${snippet.relativePath}:${snippet.line}`")
        appendLine("$FENCE${snippet.language}")
        val width = (snippet.firstLine + snippet.lines.size).toString().length
        snippet.lines.forEachIndexed { i, text ->
            val number = snippet.firstLine + i
            val marker = if (number == snippet.line) ">" else " "
            appendLine("$marker ${number.toString().padStart(width)} | $text")
        }
        appendLine(FENCE)
    }

    fun build(report: BuildReport, snippets: Map<Int, Snippet> = emptyMap(), maxIssues: Int = 30): String = buildString {
        val status = when (report.success) {
            true -> "SUCCEEDED"
            false -> "FAILED"
            null -> "result unknown"
        }
        appendLine("# Gradle build: $status")
        report.failedTask?.let { appendLine("Failed task: `$it`") }

        val errors = report.errors
        if (errors.isNotEmpty()) {
            appendLine()
            appendLine("## Errors (${errors.size})")
            errors.take(maxIssues).forEachIndexed { i, issue ->
                appendLine()
                appendLine("${i + 1}. `${issue.location ?: "no location"}`: ${issue.message}")
                snippets[report.issues.indexOf(issue)]?.let { appendSnippet(it) }
            }
            if (errors.size > maxIssues) appendLine("\n...and ${errors.size - maxIssues} more errors.")
        }

        report.whatWentWrong?.let {
            appendLine()
            appendLine("## What went wrong")
            fenced(it)
        }

        val warnings = report.warnings
        if (warnings.isNotEmpty()) {
            appendLine()
            appendLine("## Warnings (${warnings.size})")
            warnings.take(10).forEach { appendLine("- `${it.location ?: "no location"}`: ${it.message}") }
            if (warnings.size > 10) appendLine("- ...and ${warnings.size - 10} more.")
        }

        if (errors.isEmpty() && report.whatWentWrong == null && report.success == false) {
            appendLine()
            appendLine("The build failed but no compiler errors were recognised. Check the end of the full log.")
        }
    }.trimEnd()

    fun devices(devices: List<Device>): String = buildString {
        if (devices.isEmpty()) {
            appendLine("No devices connected. Start an emulator or plug in a phone with USB debugging on.")
            return@buildString
        }
        appendLine("| Serial | State | Model | Product |")
        appendLine("|---|---|---|---|")
        devices.forEach { appendLine("| `${it.serial}` | ${it.state} | ${it.model ?: "-"} | ${it.product ?: "-"} |") }
    }.trimEnd()

    fun codeBlock(text: String, language: String = ""): String = "$FENCE$language\n${text.trimEnd()}\n$FENCE"

    private fun StringBuilder.fenced(text: String) {
        appendLine(codeBlock(text))
    }
}
