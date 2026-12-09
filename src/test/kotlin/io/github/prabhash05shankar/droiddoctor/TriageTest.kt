package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.crash.Triage
import io.github.prabhash05shankar.droiddoctor.report.Markdown
import io.github.prabhash05shankar.droiddoctor.retrace.MappingFile
import io.github.prabhash05shankar.droiddoctor.retrace.Retracer
import io.github.prabhash05shankar.droiddoctor.source.SourceLocator
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TriageTest {

    private val triage = Triage(
        retracer = Retracer(MappingFile.load(File("samples/mapping.txt"))),
        sources = SourceLocator(File("samples/demo-app")),
    )

    @Test
    fun `groups duplicate crashes and finds the culprit source line`() {
        val report = triage.run(File("samples/crash-logcat.txt").readText())

        assertEquals(2, report.groups.size)
        assertEquals(1, report.anrs.size)

        val npe = report.groups.first()
        assertEquals(2, npe.crashes.size)
        assertEquals("java.lang.NullPointerException", npe.representative.trace!!.rootCause.type)
        assertEquals("applyCoupon", npe.culprit?.method)
        assertEquals(27, npe.culprit?.line)
        assertEquals("src/main/java/com/example/shop/checkout/CheckoutViewModel.kt", npe.snippet?.relativePath)
        assertTrue(npe.snippet!!.lines.any { it.contains("repository.find(normalized)!!") })

        val iae = report.groups.last()
        assertEquals("normalize", iae.culprit?.method)
        assertEquals(11, iae.culprit?.line)
    }

    @Test
    fun `renders a markdown report`() {
        val markdown = Markdown.triage(triage.run(File("samples/crash-logcat.txt").readText()))
        assertTrue(markdown.contains("**3** Java/Kotlin crash(es) in **2** group(s)"), markdown)
        assertTrue(markdown.contains("> 27 |         val coupon = repository.find(normalized)!!"), markdown)
        assertTrue(markdown.contains("## ANRs"), markdown)
    }

    @Test
    fun `without a mapping the obfuscated frames still group`() {
        val report = Triage().run(File("samples/crash-logcat.txt").readText())
        assertEquals(2, report.groups.size)
        assertEquals("a.b.c", report.groups.first().culprit?.className)
    }
}
