package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.crash.StackTraceParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StackTraceParserTest {

    @Test
    fun `parses a cause chain with multi-line message and common frames`() {
        val text = """
            java.lang.RuntimeException: Unable to start activity ComponentInfo{com.example/com.example.MainActivity}
            second line of the message
                at android.app.ActivityThread.performLaunchActivity(ActivityThread.java:3782)
                at android.os.Looper.loop(Looper.java:294)
            Caused by: kotlin.UninitializedPropertyAccessException: lateinit property adapter has not been initialized
                at com.example.MainActivity.onCreate(MainActivity.kt:42)
                at android.app.Activity.performCreate(Activity.java:8595)
                ... 2 more
        """.trimIndent()

        val traces = StackTraceParser.parseAll(text)

        assertEquals(1, traces.size)
        val trace = traces.single()
        assertEquals(2, trace.blocks.size)
        assertEquals("java.lang.RuntimeException", trace.top.type)
        assertEquals(
            "Unable to start activity ComponentInfo{com.example/com.example.MainActivity}\nsecond line of the message",
            trace.top.message,
        )
        val root = trace.rootCause
        assertEquals("Caused by", root.label)
        assertEquals("kotlin.UninitializedPropertyAccessException", root.type)
        assertEquals(2, root.framesInCommon)
        assertEquals("MainActivity.kt", root.frames.first().file)
        assertEquals(42, root.frames.first().line)
    }

    @Test
    fun `parses module prefixes, native methods and crashlytics style frames`() {
        assertEquals(
            "java.lang.Thread",
            StackTraceParser.parseFrame("\tat java.base/java.lang.Thread.run(Thread.java:833)")?.className,
        )
        val native = StackTraceParser.parseFrame("at java.lang.reflect.Method.invoke(Native Method)")!!
        assertEquals("Native Method", native.file)
        assertNull(native.line)

        // Seen in a real release build: R8 with source file names stripped.
        val stripped = StackTraceParser.parseFrame("  at X.099.A00(:24)")!!
        assertNull(stripped.file)
        assertEquals(24, stripped.line)
        assertEquals("at X.099.A00(Unknown Source:24)", stripped.render())

        val crashlytics = StackTraceParser.parseFrame("com.example.CartRepository.load (CartRepository.kt:88)")!!
        assertEquals("com.example.CartRepository", crashlytics.className)
        assertEquals("load", crashlytics.method)
        assertEquals(88, crashlytics.line)
    }

    @Test
    fun `splits several traces in one text`() {
        val text = """
            java.lang.IllegalStateException: first
                at com.example.A.a(A.kt:1)
            java.lang.IllegalArgumentException: second
                at com.example.B.b(B.kt:2)
        """.trimIndent()

        assertEquals(
            listOf("java.lang.IllegalStateException", "java.lang.IllegalArgumentException"),
            StackTraceParser.parseAll(text).map { it.top.type },
        )
    }

    @Test
    fun `ignores dotted text that has no frames`() {
        assertEquals(0, StackTraceParser.parseAll("Open com.example.shop and tap Apply.").size)
    }
}
