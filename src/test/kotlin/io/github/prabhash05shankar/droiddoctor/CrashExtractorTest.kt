package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.crash.CrashExtractor
import io.github.prabhash05shankar.droiddoctor.crash.CrashKind
import io.github.prabhash05shankar.droiddoctor.logcat.LogcatParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CrashExtractorTest {

    private val sample = File("samples/crash-logcat.txt").readText()

    @Test
    fun `parses threadtime logcat lines`() {
        val line = LogcatParser.parseLine("12-10 14:03:22.115  8123  8123 E AndroidRuntime: \tat a.b.c.b(SourceFile:7)")!!
        assertEquals(8123, line.pid)
        assertEquals('E', line.level)
        assertEquals("AndroidRuntime", line.tag)
        assertEquals("\tat a.b.c.b(SourceFile:7)", line.message)
    }

    @Test
    fun `finds java crashes and ANRs in logcat`() {
        val crashes = CrashExtractor.extract(sample)

        val java = crashes.filter { it.kind == CrashKind.JAVA }
        assertEquals(3, java.size)
        assertTrue(java.all { it.process == "com.example.shop" && it.thread == "main" })
        assertEquals(listOf(8123, 8456, 8790), java.map { it.pid })
        assertEquals("java.lang.IllegalArgumentException", java[1].trace?.top?.type)
        assertEquals(9, java[0].trace?.top?.frames?.size)

        val anr = crashes.single { it.kind == CrashKind.ANR }
        assertEquals("com.example.shop", anr.process)
        assertEquals(9001, anr.pid)
        assertNotNull(anr.summary)
        assertTrue(anr.summary.startsWith("Input dispatching timed out"))
    }

    @Test
    fun `keeps crash lines together when other processes log in between`() {
        val log = """
            12-10 10:00:00.000  500  500 E AndroidRuntime: FATAL EXCEPTION: main
            12-10 10:00:00.000  500  500 E AndroidRuntime: Process: com.example, PID: 500
            12-10 10:00:00.001  777  777 I OtherApp: unrelated
            12-10 10:00:00.002  500  500 E AndroidRuntime: java.lang.IllegalStateException: boom
            12-10 10:00:00.003  777  777 I OtherApp: unrelated
            12-10 10:00:00.004  500  500 E AndroidRuntime: 	at com.example.Foo.bar(Foo.kt:3)
        """.trimIndent()

        val crash = CrashExtractor.extract(log).single()
        assertEquals("boom", crash.trace?.top?.message)
        assertEquals(1, crash.trace?.top?.frames?.size)
    }

    @Test
    fun `reads native crashes from tombstone lines`() {
        val log = """
            12-10 10:00:00.000  900  900 F DEBUG   : *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
            12-10 10:00:00.000  900  900 F DEBUG   : pid: 4321, tid: 4321, name: RenderThread  >>> com.example.game <<<
            12-10 10:00:00.000  900  900 F DEBUG   : signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0
            12-10 10:00:00.000  900  900 F DEBUG   :       #00 pc 000000000004c1d0  /data/app/lib/arm64/libgame.so (Renderer::draw()+48)
        """.trimIndent()

        val crash = CrashExtractor.extract(log).single()
        assertEquals(CrashKind.NATIVE, crash.kind)
        assertEquals("com.example.game", crash.process)
        assertEquals(4321, crash.pid)
        assertTrue(crash.summary!!.contains("SIGSEGV"))
        assertTrue(crash.summary.contains("Renderer::draw()"))
    }
}
