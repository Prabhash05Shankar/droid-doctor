package io.github.prabhash05shankar.droiddoctor.crash

import io.github.prabhash05shankar.droiddoctor.retrace.Retracer
import io.github.prabhash05shankar.droiddoctor.source.Snippet
import io.github.prabhash05shankar.droiddoctor.source.SourceLocator
import java.security.MessageDigest

/** Crashes with the same root cause and the same top app frames. */
data class CrashGroup(
    val signature: String,
    val crashes: List<Crash>,
    /** The first frame in the app's own code: where to start looking. */
    val culprit: Frame?,
    val snippet: Snippet?,
) {
    val representative: Crash get() = crashes.first()
}

data class TriageReport(
    val groups: List<CrashGroup>,
    val anrs: List<Crash>,
    val nativeCrashes: List<Crash>,
    val retraced: Boolean,
) {
    val javaCrashCount: Int get() = groups.sumOf { it.crashes.size }
    val isEmpty: Boolean get() = groups.isEmpty() && anrs.isEmpty() && nativeCrashes.isEmpty()
}

class Triage(
    private val retracer: Retracer? = null,
    private val sources: SourceLocator? = null,
    private val appPackage: String? = null,
) {
    fun run(text: String): TriageReport = analyze(CrashExtractor.extract(text))

    fun analyze(crashes: List<Crash>): TriageReport {
        val javaCrashes = crashes
            .filter { it.kind == CrashKind.JAVA && it.trace != null }
            .map { crash -> if (retracer == null) crash else crash.copy(trace = retracer.retrace(crash.trace!!)) }

        val groups = javaCrashes
            .groupBy { signature(it) }
            .map { (signature, members) ->
                val culprit = culprit(members.first())
                CrashGroup(signature, members, culprit, culprit?.let { sources?.snippet(it) })
            }
            .sortedByDescending { it.crashes.size }

        return TriageReport(
            groups = groups,
            anrs = crashes.filter { it.kind == CrashKind.ANR },
            nativeCrashes = crashes.filter { it.kind == CrashKind.NATIVE },
            retraced = retracer != null,
        )
    }

    private fun packageOf(crash: Crash): String? = appPackage ?: crash.process?.substringBefore(':')

    /** Frames from the app's own code: its package if we know it, otherwise anything that isn't a library. */
    private fun appFrames(crash: Crash): List<Frame> {
        val frames = crash.trace?.rootCause?.frames.orEmpty()
        val notFramework = frames.filterNot { isFramework(it.className) }
        val pkg = packageOf(crash)
        val inPackage = if (pkg != null) notFramework.filter { it.className.startsWith(pkg) } else emptyList()
        return inPackage.ifEmpty { notFramework }
    }

    private fun culprit(crash: Crash): Frame? = appFrames(crash).firstOrNull() ?: crash.trace?.rootCause?.frames?.firstOrNull()

    /** Line numbers are left out so the same bug still groups together across app versions. */
    private fun signature(crash: Crash): String {
        val root = crash.trace!!.rootCause
        val key = root.type + "|" + appFrames(crash).take(3).joinToString("|") { "${it.className}.${it.method}" }
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val FRAMEWORK_PREFIXES = listOf(
            "java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "android.", "androidx.", "com.android.",
            "dalvik.", "libcore.", "com.google.android.", "org.jetbrains.", "okhttp3.", "okio.", "retrofit2.",
            "io.reactivex.", "com.squareup.",
        )

        fun isFramework(className: String): Boolean = FRAMEWORK_PREFIXES.any { className.startsWith(it) }
    }
}
