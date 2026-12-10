package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.anr.AnrAnalyzer
import io.github.prabhash05shankar.droiddoctor.anr.AnrCause
import io.github.prabhash05shankar.droiddoctor.anr.AnrParser
import io.github.prabhash05shankar.droiddoctor.anr.BugreportReader
import io.github.prabhash05shankar.droiddoctor.report.Markdown
import io.github.prabhash05shankar.droiddoctor.retrace.MappingFile
import io.github.prabhash05shankar.droiddoctor.retrace.Retracer
import io.github.prabhash05shankar.droiddoctor.source.SourceLocator
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnrTest {

    private val sample = File("samples/anr-trace.txt").readText()
    private val analyzer = AnrAnalyzer(
        retracer = Retracer(MappingFile.load(File("samples/mapping.txt"))),
        sources = SourceLocator(File("samples/demo-app")),
    )

    @Test
    fun `parses a modern data-anr file`() {
        val trace = AnrParser.parse(sample, "anr-trace.txt").single()
        assertTrue(trace.subject!!.startsWith("Input dispatching timed out"))
        assertEquals("com.example.shop", trace.process)

        val dump = trace.dumps.single()
        assertEquals(9001, dump.pid)
        assertEquals(4, dump.threads.size)
        val main = dump.mainThread!!
        assertEquals("Blocked", main.state)
        assertEquals(9001, main.sysTid)
        assertEquals(23, main.lockHolderTid)
        assertEquals("0x0e2f1a10", main.waitingToLock?.address)

        val signalCatcher = dump.threads.single { it.name == "Signal Catcher" }
        assertTrue(signalCatcher.daemon)
        assertEquals(7, signalCatcher.tid)
        assertTrue(signalCatcher.frames.isEmpty())
    }

    @Test
    fun `follows the lock to the thread holding it during a network call`() {
        val finding = analyzer.analyze(AnrParser.parse(sample, "anr-trace.txt").single())

        assertEquals(AnrCause.LOCK_CONTENTION, finding.cause)
        assertEquals("coupon-sync", finding.related.single().name)
        assertEquals("com.example.shop.checkout.CouponRepository", finding.culprit?.className)
        assertEquals("sync", finding.culprit?.method)
        assertEquals(26, finding.culprit?.line)
        assertTrue("making a network call" in finding.explanation, finding.explanation)
        assertTrue(finding.snippet!!.lines.any { "api.fetchAll()" in it })
    }

    @Test
    fun `still diagnoses obfuscated traces without a mapping`() {
        val finding = AnrAnalyzer().analyze(AnrParser.parse(sample, "anr-trace.txt").single())
        assertEquals(AnrCause.LOCK_CONTENTION, finding.cause)
        assertEquals("a.b.d", finding.culprit?.className)
    }

    @Test
    fun `detects a deadlock`() {
        val finding = analyze(
            dump(
                thread("main", 1, "Blocked", "at com.example.A.first(A.kt:10)", "- waiting to lock <0x1> (a java.lang.Object) held by thread 9", "- locked <0x2> (a java.lang.Object)"),
                thread("worker", 9, "Blocked", "at com.example.B.second(B.kt:20)", "- waiting to lock <0x2> (a java.lang.Object) held by thread 1", "- locked <0x1> (a java.lang.Object)"),
            ),
        )
        assertEquals(AnrCause.DEADLOCK, finding.cause)
        assertEquals(listOf("worker"), finding.related.map { it.name })
        assertEquals("first", finding.culprit?.method)
    }

    @Test
    fun `sees database work behind a wait`() {
        val finding = analyze(
            dump(
                thread(
                    "main", 1, "Waiting",
                    "at java.lang.Object.wait(Native method)",
                    "at android.database.sqlite.SQLiteConnectionPool.waitForConnection(SQLiteConnectionPool.java:1012)",
                    "at androidx.room.RoomDatabase.query(RoomDatabase.kt:450)",
                    "at com.example.data.OrderDao_Impl.getAll(OrderDao_Impl.java:88)",
                    "at com.example.ui.OrdersActivity.onCreate(OrdersActivity.kt:31)",
                ),
            ),
        )
        assertEquals(AnrCause.DATABASE, finding.cause)
        assertEquals("OrderDao_Impl", finding.culprit?.className?.substringAfterLast('.'))
    }

    @Test
    fun `recognises SharedPreferences commit, sleep and runBlocking`() {
        fun causeOf(vararg frames: String) = analyze(dump(thread("main", 1, "Waiting", *frames))).cause

        assertEquals(
            AnrCause.SHARED_PREFERENCES,
            causeOf("at android.app.SharedPreferencesImpl\$EditorImpl.commit(SharedPreferencesImpl.java:604)", "at com.example.Settings.save(Settings.kt:12)"),
        )
        assertEquals(AnrCause.SLEEP, causeOf("at java.lang.Thread.sleep(Native method)", "at com.example.Splash.onCreate(Splash.kt:9)"))
        assertEquals(
            AnrCause.WAIT,
            causeOf(
                "at java.util.concurrent.locks.LockSupport.parkNanos(LockSupport.java:269)",
                "at kotlinx.coroutines.BlockingCoroutine.joinBlocking(Builders.kt:121)",
                "at kotlinx.coroutines.BuildersKt__BuildersKt.runBlocking(Builders.kt:84)",
                "at com.example.Login.onClick(Login.kt:40)",
            ),
        )
    }

    @Test
    fun `calls out an idle main thread`() {
        val finding = analyze(
            dump(
                thread(
                    "main", 1, "Native",
                    "at android.os.MessageQueue.nativePollOnce(Native method)",
                    "at android.os.MessageQueue.next(MessageQueue.java:335)",
                    "at android.os.Looper.loop(Looper.java:317)",
                    "at android.app.ActivityThread.main(ActivityThread.java:8705)",
                ),
            ),
        )
        assertEquals(AnrCause.IDLE, finding.cause)
        assertNull(finding.culprit)
    }

    @Test
    fun `reads ANR entries from dumpsys dropbox output`() {
        val dropbox = """
            Drop box contents: 3 entries
            Searching for: data_app_anr

            ========================================
            2026-12-09 10:00:00 data_app_anr (contents lost)
            ========================================
            2026-12-10 14:12:03 data_app_anr (text, 4096 bytes)
            Process: com.example.shop
            PID: 9001
            Subject: Broadcast of Intent { act=android.intent.action.BOOT_COMPLETED }

        """.trimIndent() + "\n" + dump(thread("main", 1, "Sleeping", "at java.lang.Thread.sleep(Native method)", "at com.example.BootReceiver.onReceive(BootReceiver.kt:5)"))

        val traces = AnrParser.parse(dropbox, "dropbox")
        val trace = traces.single()
        assertEquals("com.example.shop", trace.process)
        assertEquals("2026-12-10 14:12:03", trace.time)
        assertTrue(trace.subject!!.startsWith("Broadcast of Intent"))
        assertEquals(AnrCause.SLEEP, AnrAnalyzer().analyze(trace).cause)
    }

    @Test
    fun `reads ANR files out of a bug report zip`() {
        val zip = createTempFile(suffix = ".zip").toFile()
        try {
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("bugreport-sdk.txt"))
                out.write("not an anr".toByteArray())
                out.putNextEntry(ZipEntry("FS/data/anr/anr_2026-12-10-14-12-02-441"))
                out.write(sample.toByteArray())
            }
            val trace = BugreportReader.read(zip).single()
            assertEquals("bugreport /data/anr/anr_2026-12-10-14-12-02-441", trace.source)
            assertEquals(9001, trace.dumps.single().pid)
        } finally {
            zip.delete()
        }
    }

    @Test
    fun `renders the report`() {
        val markdown = Markdown.anrs(listOf(analyzer.analyze(AnrParser.parse(sample, "anr-trace.txt").single())))
        assertTrue("- **Cause:** Main thread waiting for a lock" in markdown, markdown)
        assertTrue("> 26 |             val fresh = api.fetchAll()" in markdown, markdown)
        assertTrue("**Related thread \"coupon-sync\" (tid 23, Native)**" in markdown, markdown)
    }

    private fun analyze(dumpText: String) = AnrAnalyzer().analyze(AnrParser.parse(dumpText, "test").single())

    private fun dump(vararg threads: String) =
        "----- pid 100 at 2026-12-10 10:00:00.000 -----\nCmd line: com.example\n\n" + threads.joinToString("\n") + "\n----- end 100 -----\n"

    private fun thread(name: String, tid: Int, state: String, vararg lines: String) =
        "\"$name\" prio=5 tid=$tid $state\n  | sysTid=${1000 + tid}\n" + lines.joinToString("") { "  $it\n" }
}
