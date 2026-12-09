package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.crash.Frame
import io.github.prabhash05shankar.droiddoctor.retrace.MappingFile
import io.github.prabhash05shankar.droiddoctor.retrace.Retracer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RetracerTest {

    private val retracer = Retracer(MappingFile.load(File("samples/mapping.txt")))

    @Test
    fun `maps class, method, file and line`() {
        val frames = retracer.retraceFrame(Frame("a.b.c", "b", "SourceFile", 7))
        assertEquals(
            listOf(Frame("com.example.shop.checkout.CheckoutViewModel", "applyCoupon", "CheckoutViewModel.kt", 27)),
            frames,
        )
    }

    @Test
    fun `expands inlined frames innermost first`() {
        val frames = retracer.retraceFrame(Frame("a.b.c", "b", "SourceFile", 3))
        assertEquals(
            listOf(
                Frame("com.example.shop.checkout.CouponRepository", "normalize", "CouponRepository.kt", 11),
                Frame("com.example.shop.checkout.CheckoutViewModel", "applyCoupon", "CheckoutViewModel.kt", 24),
            ),
            frames,
        )
    }

    @Test
    fun `maps lambdas and leaves unknown classes alone`() {
        assertEquals(
            Frame("com.example.shop.checkout.CheckoutFragment", "onViewCreated\$lambda\$0", "CheckoutFragment.kt", 17),
            retracer.retraceFrame(Frame("a.b.e", "f", "SourceFile", 2)).single(),
        )
        val framework = Frame("android.view.View", "performClick", "View.java", 7659)
        assertEquals(listOf(framework), retracer.retraceFrame(framework))
    }

    @Test
    fun `retraces logcat text in place`() {
        val line = "12-10 14:03:22.115  8123  8123 E AndroidRuntime: \tat a.b.c.c(SourceFile:2)"
        assertEquals(
            "12-10 14:03:22.115  8123  8123 E AndroidRuntime: \tat com.example.shop.checkout.CheckoutViewModel.onApplyClicked(CheckoutViewModel.kt:34)",
            retracer.retraceText(line),
        )
    }

    @Test
    fun `retraces obfuscated exception types`() {
        val text = "Caused by: a.b.d: oops\n    at a.b.d.a(SourceFile:2)"
        val result = retracer.retraceText(text)
        assertTrue(result.startsWith("Caused by: com.example.shop.checkout.CouponRepository: oops"), result)
        assertTrue(result.contains("CouponRepository.find(CouponRepository.kt:17)"), result)
    }
}
