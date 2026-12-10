package io.github.prabhash05shankar.droiddoctor.anr

import io.github.prabhash05shankar.droiddoctor.crash.Frame
import io.github.prabhash05shankar.droiddoctor.crash.Triage
import io.github.prabhash05shankar.droiddoctor.retrace.Retracer
import io.github.prabhash05shankar.droiddoctor.source.Snippet
import io.github.prabhash05shankar.droiddoctor.source.SourceLocator

enum class AnrCause(val title: String, val doing: String, val fix: String) {
    DEADLOCK(
        "Deadlock",
        "deadlocked",
        "Threads wait for each other's locks. Always take locks in the same order, or never hold one lock while taking another.",
    ),
    LOCK_CONTENTION(
        "Main thread waiting for a lock",
        "waiting for a lock",
        "Don't hold a lock the main thread needs while doing slow work (network, disk, database), or stop sharing that lock with the main thread.",
    ),
    DATABASE(
        "Database work on the main thread",
        "running a database query",
        "Move the query off the main thread: Room suspend DAOs or Flow, or withContext(Dispatchers.IO).",
    ),
    SHARED_PREFERENCES(
        "SharedPreferences on the main thread",
        "reading or writing SharedPreferences",
        "Use apply() instead of commit(), load preferences off the main thread early, or move to DataStore.",
    ),
    NETWORK(
        "Network call on the main thread",
        "making a network call",
        "Make the call from a coroutine on Dispatchers.IO, or use Retrofit suspend functions / OkHttp enqueue().",
    ),
    DISK_IO("File I/O on the main thread", "doing file I/O", "Move the file access to Dispatchers.IO."),
    BINDER(
        "Slow IPC call on the main thread",
        "waiting for another process (binder call)",
        "A call to a system service or another app did not return in time. Make it off the main thread, or cache its result.",
    ),
    SLEEP("Thread.sleep on the main thread", "sleeping", "Never sleep on the main thread. Use delay() in a coroutine or Handler.postDelayed()."),
    WAIT(
        "Main thread blocked waiting",
        "waiting",
        "runBlocking, Future.get(), CountDownLatch.await(), Thread.join() or Object.wait() blocks the main thread. Suspend or use a callback instead.",
    ),
    BUSY(
        "Main thread busy in app code",
        "running app code",
        "The main thread was running app code: heavy computation, a big loop or an expensive layout. Move it to Dispatchers.Default or make it cheaper.",
    ),
    IDLE(
        "Main thread was idle when the dump was taken",
        "idle",
        "The slow work had already finished when the stack was captured, or the ANR came from a broadcast receiver or service " +
            "timeout, or from system load. Check the reason line and the other threads; enable StrictMode to catch main-thread work.",
    ),
    UNKNOWN("Unclear cause", "in an unknown state", "Start from the topmost app frame of the main thread."),
}

data class AnrFinding(
    val trace: AnrTrace,
    val dump: ProcessDump?,
    val main: JavaThread?,
    val cause: AnrCause,
    val explanation: String,
    val culprit: Frame?,
    val snippet: Snippet?,
    /** Other threads that matter: the lock holder, the other side of a deadlock. */
    val related: List<JavaThread>,
)

/** Works out why an ANR happened from its thread dump. */
class AnrAnalyzer(
    private val retracer: Retracer? = null,
    private val sources: SourceLocator? = null,
    private val appPackage: String? = null,
) {
    fun analyze(trace: AnrTrace): AnrFinding {
        val dump = trace.appDump(appPackage)?.let(::retrace)
        val main = dump?.mainThread
        if (dump == null || main == null) {
            return AnrFinding(
                trace, dump, null, AnrCause.UNKNOWN,
                "This entry has no thread dump for the app's main thread, only the reason line.",
                null, null, emptyList(),
            )
        }
        val pkg = appPackage ?: dump.cmdLine?.substringBefore(':') ?: trace.process?.substringBefore(':')

        if (main.waitingToLock != null) return lockFinding(trace, dump, main, pkg)

        val (cause, libraryFrame) = classify(main, pkg)
        val culprit = firstAppFrame(main, pkg)
        val explanation = when (cause) {
            AnrCause.IDLE -> "The main thread was idle in the message loop when the stack was captured."
            AnrCause.BUSY -> "The main thread was ${main.state} in app code" + (culprit?.let { " at `${short(it)}`" } ?: "") + "."
            AnrCause.UNKNOWN -> "The main thread was ${main.state}; no known slow call was found on its stack."
            else -> "The main thread was ${cause.doing}" +
                (libraryFrame?.let { " (`${short(it)}`)" } ?: "") +
                (culprit?.let { ", called from `${short(it)}`" } ?: "") + "."
        }
        return AnrFinding(trace, dump, main, cause, explanation, culprit, culprit?.let { sources?.snippet(it) }, emptyList())
    }

    private fun lockFinding(trace: AnrTrace, dump: ProcessDump, main: JavaThread, pkg: String?): AnrFinding {
        val chain = mutableListOf(main)
        var deadlock = false
        var current = main
        while (true) {
            val holder = current.lockHolderTid?.let(dump::thread) ?: break
            if (holder in chain) {
                deadlock = true
                break
            }
            chain += holder
            current = holder
        }
        val lock = main.waitingToLock!!
        val holder = chain.getOrNull(1)

        if (deadlock) {
            val cycle = chain.joinToString(" → ") { it.label } + " → ${main.label}"
            val culprit = firstAppFrame(main, pkg)
            return AnrFinding(
                trace, dump, main, AnrCause.DEADLOCK,
                "Each thread waits for a lock the next one holds: $cycle.",
                culprit, culprit?.let { sources?.snippet(it) }, chain.drop(1),
            )
        }

        val lockText = "lock <${lock.address}> (${lock.type})"
        if (holder == null) {
            val culprit = firstAppFrame(main, pkg)
            return AnrFinding(
                trace, dump, main, AnrCause.LOCK_CONTENTION,
                "The main thread is waiting for $lockText; the dump doesn't say which thread holds it.",
                culprit, culprit?.let { sources?.snippet(it) }, emptyList(),
            )
        }

        val (holderCause, holderLibraryFrame) = classify(holder, pkg)
        val holderAppFrame = firstAppFrame(holder, pkg)
        // The frame that took the lock is usually where the fix goes: it holds the lock during slow work.
        val lockingFrame = frameHolding(holder, lock.address)?.takeIf { isApp(it, pkg) }
        val culprit = lockingFrame ?: holderAppFrame ?: firstAppFrame(main, pkg)
        val activity = when (holderCause) {
            AnrCause.BUSY, AnrCause.UNKNOWN, AnrCause.IDLE -> "while ${holder.state.lowercase()}"
            else -> "while ${holderCause.doing}" + (holderLibraryFrame?.let { " (`${short(it)}`)" } ?: "")
        }
        val explanation = buildString {
            append("The main thread")
            firstAppFrame(main, pkg)?.let { append(" (in `${short(it)}`)") }
            append(" is waiting for $lockText held by ${holder.label}. ")
            append("That thread holds it $activity")
            holderAppFrame?.let { append(", in `${short(it)}`") }
            if (lockingFrame != null && lockingFrame != holderAppFrame) append("; the lock was taken in `${short(lockingFrame)}`")
            append(".")
        }
        return AnrFinding(trace, dump, main, AnrCause.LOCK_CONTENTION, explanation, culprit, culprit?.let { sources?.snippet(it) }, listOf(holder))
    }

    /** What a thread is doing, judged by the library calls above its first app frame. */
    fun classify(thread: JavaThread, pkg: String?): Pair<AnrCause, Frame?> {
        val frames = thread.frames
        val top = frames.firstOrNull()
        if (top != null && top.className == "android.os.MessageQueue" && top.method.startsWith("nativePollOnce") &&
            frames.none { isApp(it, pkg) }
        ) {
            return AnrCause.IDLE to null
        }
        val appIndex = frames.indexOfFirst { isApp(it, pkg) }
        val libraryFrames = if (appIndex >= 0) frames.subList(0, appIndex) else frames
        for ((cause, matches) in RULES) {
            libraryFrames.firstOrNull(matches)?.let { return cause to it }
        }
        return when {
            appIndex >= 0 && thread.state in setOf("Runnable", "Native", "Suspended") -> AnrCause.BUSY to null
            appIndex >= 0 && thread.state in setOf("Waiting", "TimedWaiting") -> AnrCause.WAIT to null
            else -> AnrCause.UNKNOWN to null
        }
    }

    private fun retrace(dump: ProcessDump): ProcessDump {
        val r = retracer ?: return dump
        return dump.copy(
            threads = dump.threads.map { thread ->
                thread.copy(
                    lines = thread.lines.flatMap { line ->
                        if (line is StackLine.Call) r.retraceFrame(line.frame).map { StackLine.Call(it) } else listOf(line)
                    },
                )
            },
        )
    }

    private fun frameHolding(thread: JavaThread, address: String): Frame? {
        var last: Frame? = null
        for (line in thread.lines) {
            when (line) {
                is StackLine.Call -> last = line.frame
                is StackLine.Note -> if (line.text.startsWith("- locked <$address>")) return last
                is StackLine.Native -> Unit
            }
        }
        return null
    }

    private fun firstAppFrame(thread: JavaThread, pkg: String?): Frame? = thread.frames.firstOrNull { isApp(it, pkg) }

    private fun isApp(frame: Frame, pkg: String?): Boolean =
        !Triage.isFramework(frame.className) &&
            !frame.className.startsWith("com.android.internal.") &&
            (pkg == null || frame.className.startsWith(pkg.substringBeforeLast('.')) || !looksLikeLibrary(frame.className))

    private fun looksLikeLibrary(className: String) = LIBRARY_PREFIXES.any { className.startsWith(it) }

    private fun short(frame: Frame): String {
        val simpleClass = frame.className.substringAfterLast('.')
        return "$simpleClass.${frame.method}(${frame.location})"
    }

    private companion object {
        val LIBRARY_PREFIXES = listOf("com.google.", "io.ktor.", "org.", "net.", "dagger.", "com.facebook.", "io.grpc.")

        fun Frame.isIn(vararg prefixes: String) = prefixes.any { className.startsWith(it) }

        /** In priority order: a database call that ends in Object.wait() is still a database problem. */
        val RULES: List<Pair<AnrCause, (Frame) -> Boolean>> = listOf(
            AnrCause.DATABASE to { f -> f.isIn("android.database.sqlite.", "androidx.room.", "androidx.sqlite.", "net.zetetic.", "net.sqlcipher.") },
            AnrCause.SHARED_PREFERENCES to { f -> f.isIn("android.app.SharedPreferencesImpl") },
            AnrCause.NETWORK to { f ->
                f.isIn("java.net.", "javax.net.", "okhttp3.", "com.android.okhttp.", "sun.net.", "com.android.org.conscrypt.", "android.net.")
            },
            AnrCause.DISK_IO to { f ->
                f.isIn("java.io.File", "java.io.RandomAccessFile", "libcore.io.", "java.nio.file.", "java.nio.channels.FileChannel", "android.os.ParcelFileDescriptor")
            },
            AnrCause.BINDER to { f -> f.className == "android.os.BinderProxy" || f.className.endsWith("\$Stub\$Proxy") },
            AnrCause.SLEEP to { f -> (f.className == "java.lang.Thread" && f.method == "sleep") || (f.className == "android.os.SystemClock" && f.method == "sleep") },
            AnrCause.WAIT to { f ->
                (f.className == "java.lang.Object" && f.method == "wait") ||
                    (f.className == "java.lang.Thread" && f.method == "join") ||
                    f.isIn("java.util.concurrent.locks.LockSupport", "java.util.concurrent.CountDownLatch", "java.util.concurrent.FutureTask", "java.util.concurrent.CompletableFuture", "kotlinx.coroutines.BlockingCoroutine") ||
                    (f.className == "kotlinx.coroutines.BuildersKt" && f.method.startsWith("runBlocking"))
            },
        )
    }
}
