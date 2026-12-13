package io.github.prabhash05shankar.droiddoctor.mcp

import io.github.prabhash05shankar.droiddoctor.BuildInfo
import io.github.prabhash05shankar.droiddoctor.Doctor
import io.github.prabhash05shankar.droiddoctor.adb.Adb
import io.github.prabhash05shankar.droiddoctor.anr.AnrCollector
import io.github.prabhash05shankar.droiddoctor.crash.CrashExtractor
import io.github.prabhash05shankar.droiddoctor.crash.Triage
import io.github.prabhash05shankar.droiddoctor.gradle.GradleRunner
import io.github.prabhash05shankar.droiddoctor.report.Markdown
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** Runs droid-doctor as an MCP server on stdin/stdout. */
fun runMcpServer() {
    // stdout carries the protocol. Keep the real stream for the transport and send every
    // other write to stderr, so a library that prints something can't corrupt the stream.
    val protocolOut = System.out
    System.setOut(System.err)
    System.setProperty("kotlin-logging.logStartupMessage", "false")

    val server = Server(
        serverInfo = Implementation(name = "droid-doctor", version = BuildInfo.version),
        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    )
    DroidDoctorTools(Doctor(), Adb()).registerAll(server)

    val transport = StdioServerTransport(
        input = System.`in`.asSource().buffered(),
        output = protocolOut.asSink().buffered(),
    )
    System.err.println("droid-doctor ${BuildInfo.version}: MCP server running on stdio")
    runBlocking {
        val session = server.createSession(transport)
        val done = Job()
        session.onClose { done.complete() }
        done.join()
    }
}

class DroidDoctorTools(private val doctor: Doctor, private val adb: Adb) {

    fun registerAll(server: Server) {
        server.addTool(
            name = "list_devices",
            description = "List Android devices and emulators connected over adb.",
            inputSchema = schema {},
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { _ -> respond { Markdown.devices(adb.devices()) } }

        server.addTool(
            name = "get_crashes",
            description = "Read recent crashes, ANRs and native crashes from a connected device's logcat, " +
                "retrace them with an R8 mapping.txt if given, group duplicates, and point to the culprit line " +
                "in the project's source. Works after the app has died. Start here when the user says the app crashed.",
            inputSchema = schema {
                prop("package", "string", "Application id to keep, e.g. com.example.app. Omit for crashes from every app.")
                prop("serial", "string", "Device serial from list_devices. Needed when more than one device is connected.")
                prop("mapping_path", "string", "Path to the R8/ProGuard mapping.txt, for obfuscated release builds.")
                prop("project_root", "string", "Android project root, to show the source lines of the culprit frame.")
                prop("lines", "integer", "How many recent logcat lines to search (default 5000).")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                val pkg = args.str("package")?.also(Adb::validatePackage)
                val log = adb.logcat(args.str("serial"), listOf("crash", "main", "system"), args.int("lines") ?: 5000)
                val crashes = CrashExtractor.extract(log).filter { crash ->
                    pkg == null || crash.process == null || crash.process == pkg || crash.process.startsWith("$pkg:")
                }
                val triage = Triage(doctor.retracer(args.str("mapping_path")), doctor.sources(args.str("project_root")), pkg)
                Markdown.triage(triage.analyze(crashes))
            }
        }

        server.addTool(
            name = "triage_stacktrace",
            description = "Triage crash text the user already has: a pasted stack trace, a Crashlytics or Play Console " +
                "export, or a saved logcat file. Retraces with mapping.txt, groups duplicates and shows the culprit source.",
            inputSchema = schema {
                prop("stacktrace", "string", "The crash text. Give this or path.")
                prop("path", "string", "Path to a file with the crash text. Give this or stacktrace.")
                prop("mapping_path", "string", "Path to the R8/ProGuard mapping.txt, for obfuscated release builds.")
                prop("project_root", "string", "Android project root, to show the source lines of the culprit frame.")
                prop("package", "string", "The app's package, to tell app frames from library frames.")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                doctor.triage(text(args, "stacktrace"), args.str("mapping_path"), args.str("project_root"), args.str("package"))
            }
        }

        server.addTool(
            name = "retrace_stacktrace",
            description = "De-obfuscate a stack trace or logcat from an R8/ProGuard release build with its mapping.txt. " +
                "Returns the same text with class names, method names and line numbers restored, inlined frames expanded.",
            inputSchema = schema(required = listOf("mapping_path")) {
                prop("stacktrace", "string", "The obfuscated text. Give this or path.")
                prop("path", "string", "Path to a file with the obfuscated text. Give this or stacktrace.")
                prop("mapping_path", "string", "Path to mapping.txt, usually app/build/outputs/mapping/release/mapping.txt.")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                Markdown.codeBlock(doctor.retrace(text(args, "stacktrace"), args.str("mapping_path")!!))
            }
        }

        server.addTool(
            name = "get_anrs",
            description = "Get recent ANRs (App Not Responding) from a device with their thread dumps, and explain each one: " +
                "deadlock, lock held by another thread, database / network / file / SharedPreferences / binder work on the " +
                "main thread, sleep, blocking wait, busy app code, or an idle main thread. Points to the line to fix. " +
                "Tries /data/anr and the dropbox first; on retail phones those are often unreadable, so call again with " +
                "use_bugreport=true when told to (it takes several minutes, over 5 on some phones; the bug report is deleted after reading).",
            inputSchema = schema {
                prop("package", "string", "Only ANRs from this application id.")
                prop("serial", "string", "Device serial from list_devices.")
                prop("mapping_path", "string", "R8/ProGuard mapping.txt, for obfuscated release builds.")
                prop("project_root", "string", "Android project root, to show the source lines to fix.")
                prop("use_bugreport", "boolean", "Read ANR traces from a fresh bug report. Slow (several minutes) but works on every device.")
                prop("max", "integer", "Most recent ANRs to analyze (default 3).")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                val pkg = args.str("package")?.also(Adb::validatePackage)
                val useBugreport = args?.get("use_bugreport")?.jsonPrimitive?.booleanOrNull ?: false
                val collection = AnrCollector(adb).collect(args.str("serial"), pkg, useBugreport, (args.int("max") ?: 3).coerceIn(1, 20))
                doctor.analyzeAnrs(collection.traces, args.str("mapping_path"), args.str("project_root"), pkg, collection.notes)
            }
        }

        server.addTool(
            name = "analyze_anr",
            description = "Explain ANR traces the user already has: a /data/anr trace file, `dumpsys dropbox --print data_app_anr` " +
                "output, or a bug report zip. Finds the cause and the line to fix.",
            inputSchema = schema {
                prop("trace", "string", "The trace text. Give this or path.")
                prop("path", "string", "Path to a trace file or a bugreport .zip. Give this or trace.")
                prop("mapping_path", "string", "R8/ProGuard mapping.txt, for obfuscated release builds.")
                prop("project_root", "string", "Android project root, to show the source lines to fix.")
                prop("package", "string", "The app's application id, when the trace has several processes.")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                val traceText = args.str("trace")
                val path = args.str("path")
                require(traceText != null || path != null) { "Give 'trace' (the text itself) or 'path' (a trace file or bugreport zip)." }
                val pkg = args.str("package")
                val traces = doctor.readAnrTraces(path, traceText).let { all -> pkg?.let { p -> all.filter { it.belongsTo(p) } } ?: all }
                doctor.analyzeAnrs(traces, args.str("mapping_path"), args.str("project_root"), pkg)
            }
        }

        server.addTool(
            name = "read_logcat",
            description = "Read recent logcat lines from a device, optionally only one app's process, a minimum level, " +
                "or lines containing some text. The app must be running when package is given.",
            inputSchema = schema {
                prop("package", "string", "Only show this running app's process.")
                prop("serial", "string", "Device serial from list_devices.")
                prop("lines", "integer", "How many recent lines to read (default 300, max 5000).")
                prop("min_level", "string", "Lowest level to show: V, D, I, W, E or F.")
                prop("contains", "string", "Only lines containing this text (case-insensitive).")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                val serial = args.str("serial")
                val pid = args.str("package")?.let { pkg ->
                    adb.pidOf(pkg, serial) ?: throw IllegalStateException(
                        "$pkg is not running. Use get_crashes to read crashes from a process that already died.",
                    )
                }
                val level = args.str("min_level")?.uppercase()?.single()?.also {
                    require(it in "VDIWEF") { "min_level must be one of V, D, I, W, E, F" }
                }
                val lines = (args.int("lines") ?: 300).coerceIn(1, 5000)
                val needle = args.str("contains")
                val log = adb.logcat(serial, listOf("main", "system", "crash"), lines, pid, level)
                    .lines()
                    .filter { needle == null || it.contains(needle, ignoreCase = true) }
                    .joinToString("\n")
                if (log.isBlank()) "No matching logcat lines." else Markdown.codeBlock(log)
            }
        }

        server.addTool(
            name = "run_gradle_build",
            description = "Run Gradle tasks in an Android project with its wrapper and report compiler errors " +
                "(Kotlin, Java, AAPT) with file, line and source context. Use it to check a fix compiles.",
            inputSchema = schema(required = listOf("project_root")) {
                prop("project_root", "string", "Folder that contains gradlew.")
                prop("tasks", "string", "Space-separated task names (default: assembleDebug).")
                prop("timeout_seconds", "integer", "Give up after this many seconds (default 900).")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = false,
                destructiveHint = false,
                idempotentHint = false,
                openWorldHint = true,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                val root = args.str("project_root")!!
                val tasks = (args.str("tasks") ?: "assembleDebug").split(Regex("\\s+")).filter { it.isNotBlank() }
                val result = GradleRunner.run(File(root), tasks, (args.int("timeout_seconds") ?: 900).toLong())
                val report = doctor.analyzeBuildLog(result.output, root)
                if (result.timedOut) "Build timed out and was stopped.\n\n$report" else report
            }
        }

        server.addTool(
            name = "analyze_build_log",
            description = "Explain a Gradle build log the user already has: pulls out compiler errors with locations, " +
                "the failed task and Gradle's 'What went wrong' section.",
            inputSchema = schema {
                prop("log", "string", "The build output. Give this or path.")
                prop("path", "string", "Path to a saved build log. Give this or log.")
                prop("project_root", "string", "Project root, to show source lines for each error.")
            },
            toolAnnotations = ToolAnnotations(
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true,
                openWorldHint = false,
            ),
        ) { request ->
            respond {
                val args = request.arguments
                doctor.analyzeBuildLog(text(args, "log"), args.str("project_root"))
            }
        }
    }

    private suspend fun respond(block: () -> String): CallToolResult = try {
        val text = withContext(Dispatchers.IO) { block() }
        CallToolResult(content = listOf(TextContent(truncate(text))))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CallToolResult(content = listOf(TextContent(e.message ?: e.toString())), isError = true)
    }

    private fun text(args: JsonObject?, key: String): String {
        args.str(key)?.let { return it }
        args.str("path")?.let { path ->
            val file = File(path)
            require(file.isFile) { "file not found: $path" }
            return file.readText()
        }
        throw IllegalArgumentException("Give '$key' (the text itself) or 'path' (a file to read it from).")
    }

    private fun truncate(text: String, max: Int = 60_000): String =
        if (text.length <= max) text else text.take(max) + "\n\n[truncated ${text.length - max} characters]"

    private companion object {
        fun JsonObject?.str(key: String): String? = this?.get(key)?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        fun JsonObject?.int(key: String): Int? = this?.get(key)?.jsonPrimitive?.intOrNull

        fun schema(required: List<String> = emptyList(), properties: JsonObjectBuilder.() -> Unit) =
            ToolSchema(properties = buildJsonObject(properties), required = required)

        fun JsonObjectBuilder.prop(name: String, type: String, description: String) {
            putJsonObject(name) {
                put("type", type)
                put("description", description)
            }
        }
    }
}
