package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.mcp.runMcpServer
import kotlin.system.exitProcess

private val USAGE = """
    droid-doctor: crash triage and build diagnosis for Android, for you and your AI agent.

    Usage:
      droid-doctor [serve]                       Run as an MCP server on stdio (what AI clients start)
      droid-doctor triage [FILE|-] [options]     Find, retrace and group crashes in a logcat or stack trace
      droid-doctor anr [FILE|-] [options]        Explain ANRs from a /data/anr trace, dropbox dump or bugreport.zip
      droid-doctor retrace [FILE|-] --mapping M  De-obfuscate text with an R8 mapping.txt
      droid-doctor build-log [FILE|-] [--project DIR]
                                                 Explain a Gradle build log
      droid-doctor --version

    Options:
      --mapping FILE    R8/ProGuard mapping.txt
      --project DIR     Android project root, to show source lines
      --package NAME    The app's package, to tell app frames from library frames

    FILE defaults to stdin.
""".trimIndent()

fun main(args: Array<String>) {
    try {
        when (args.firstOrNull()) {
            null, "serve", "mcp" -> runMcpServer()
            "triage" -> Cli(args.drop(1)).run { println(Doctor().triage(readInput(input), opt("mapping"), opt("project"), opt("package"))) }
            "retrace" -> Cli(args.drop(1)).run {
                val mapping = opt("mapping") ?: fail("retrace needs --mapping FILE")
                println(Doctor().retrace(readInput(input), mapping))
            }
            "build-log" -> Cli(args.drop(1)).run { println(Doctor().analyzeBuildLog(readInput(input), opt("project"))) }
            "anr" -> Cli(args.drop(1)).run {
                val doctor = Doctor()
                val traces = doctor.readAnrTraces(input, null).let { all ->
                    opt("package")?.let { pkg -> all.filter { it.belongsTo(pkg) } } ?: all
                }
                println(doctor.analyzeAnrs(traces, opt("mapping"), opt("project"), opt("package")))
            }
            "--version", "-v", "version" -> println("droid-doctor ${BuildInfo.version}")
            "--help", "-h", "help" -> println(USAGE)
            else -> fail("unknown command '${args[0]}'\n\n$USAGE")
        }
    } catch (e: IllegalArgumentException) {
        fail(e.message ?: e.toString())
    }
}

private fun fail(message: String): Nothing {
    System.err.println("droid-doctor: $message")
    exitProcess(2)
}

private class Cli(args: List<String>) {
    private val options = mutableMapOf<String, String>()
    val input: String?

    init {
        val positional = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            if (arg.startsWith("--")) {
                val value = args.getOrNull(i + 1) ?: fail("$arg needs a value")
                options[arg.removePrefix("--")] = value
                i += 2
            } else {
                positional += arg
                i++
            }
        }
        input = positional.firstOrNull()
    }

    fun opt(name: String): String? = options[name]
}
