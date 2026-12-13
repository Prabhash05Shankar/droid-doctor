package io.github.prabhash05shankar.droiddoctor.mcp

import io.github.prabhash05shankar.droiddoctor.Doctor
import io.github.prabhash05shankar.droiddoctor.adb.Adb
import io.modelcontextprotocol.kotlin.sdk.server.ClientConnection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Calls every MCP tool through the server, the way a client would. */
class DroidDoctorToolsTest {

    // No adb here, so device tools must fail with a readable error instead of throwing.
    private val server = Server(
        serverInfo = Implementation(name = "droid-doctor", version = "test"),
        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    ).also { DroidDoctorTools(Doctor(), Adb(adbPath = "no-such-adb-binary")).registerAll(it) }

    // The handlers never use the client connection.
    private val connection = Proxy.newProxyInstance(
        ClientConnection::class.java.classLoader,
        arrayOf(ClientConnection::class.java),
    ) { _, method, _ -> error("unexpected call to ClientConnection.${method.name}") } as ClientConnection

    private fun call(name: String, args: JsonObjectBuilder.() -> Unit = {}): CallToolResult {
        val tool = assertNotNull(server.tools[name], "tool $name is not registered")
        val request = CallToolRequest(CallToolRequestParams(name = name, arguments = buildJsonObject(args)))
        return runBlocking { tool.handler(connection, request) }
    }

    private val CallToolResult.text: String
        get() = content.filterIsInstance<TextContent>().joinToString("\n") { it.text }

    @Test
    fun `registers all nine tools with all four hints set`() {
        val expected = setOf(
            "list_devices", "get_crashes", "triage_stacktrace", "retrace_stacktrace", "get_anrs",
            "analyze_anr", "read_logcat", "run_gradle_build", "analyze_build_log",
        )
        assertEquals(expected, server.tools.keys)
        for ((name, registered) in server.tools) {
            val hints = assertNotNull(registered.tool.annotations, "$name has no annotations")
            assertNotNull(hints.readOnlyHint, "$name: readOnlyHint")
            assertNotNull(hints.destructiveHint, "$name: destructiveHint")
            assertNotNull(hints.idempotentHint, "$name: idempotentHint")
            assertNotNull(hints.openWorldHint, "$name: openWorldHint")
        }
        assertEquals(false, server.tools.getValue("run_gradle_build").tool.annotations?.readOnlyHint)
    }

    @Test
    fun `triage_stacktrace triages a saved logcat`() {
        val result = call("triage_stacktrace") {
            put("path", "samples/crash-logcat.txt")
            put("mapping_path", "samples/mapping.txt")
            put("project_root", "samples/demo-app")
        }
        assertFalse(result.isError == true, result.text)
        assertTrue(result.text.isNotBlank())
    }

    @Test
    fun `triage_stacktrace asks for input when given none`() {
        val result = call("triage_stacktrace")
        assertTrue(result.isError == true)
        assertTrue("stacktrace" in result.text, result.text)
    }

    @Test
    fun `retrace_stacktrace restores obfuscated names`() {
        val input = File("samples/crash-logcat.txt").readText()
        val result = call("retrace_stacktrace") {
            put("stacktrace", input)
            put("mapping_path", "samples/mapping.txt")
        }
        assertFalse(result.isError == true, result.text)
        assertNotEquals(input.trim(), result.text.trim())
    }

    @Test
    fun `analyze_anr explains a trace file`() {
        val result = call("analyze_anr") {
            put("path", "samples/anr-trace.txt")
            put("mapping_path", "samples/mapping.txt")
            put("project_root", "samples/demo-app")
        }
        assertFalse(result.isError == true, result.text)
        assertTrue(result.text.isNotBlank())
    }

    @Test
    fun `analyze_anr asks for input when given none`() {
        val result = call("analyze_anr")
        assertTrue(result.isError == true)
        assertTrue("trace" in result.text, result.text)
    }

    @Test
    fun `analyze_build_log finds a compiler error`() {
        val log = """
            > Task :app:compileDebugKotlin FAILED
            e: file:///project/app/src/main/java/com/example/MainActivity.kt:12:5 Unresolved reference: missingThing

            FAILURE: Build failed with an exception.
        """.trimIndent()
        val result = call("analyze_build_log") { put("log", log) }
        assertFalse(result.isError == true, result.text)
        assertTrue("missingThing" in result.text, result.text)
    }

    @Test
    fun `run_gradle_build reports a missing project`() {
        val result = call("run_gradle_build") { put("project_root", "no/such/project") }
        assertTrue(result.isError == true, result.text)
    }

    @Test
    fun `device tools report a missing adb as a tool error`() {
        for (name in listOf("list_devices", "get_crashes", "get_anrs", "read_logcat")) {
            val result = call(name)
            assertTrue(result.isError == true, "$name: ${result.text}")
            assertTrue(result.text.isNotBlank(), name)
        }
    }

    @Test
    fun `device tools reject an unsafe package name`() {
        for (name in listOf("get_crashes", "get_anrs")) {
            val result = call(name) { put("package", "com.example; rm -rf /") }
            assertTrue(result.isError == true, "$name: ${result.text}")
        }
    }
}
