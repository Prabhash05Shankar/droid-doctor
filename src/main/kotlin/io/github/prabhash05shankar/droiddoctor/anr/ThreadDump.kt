package io.github.prabhash05shankar.droiddoctor.anr

import io.github.prabhash05shankar.droiddoctor.crash.Frame
import io.github.prabhash05shankar.droiddoctor.crash.StackTraceParser

/** One line of a thread's stack in an ANR dump. */
sealed interface StackLine {
    data class Call(val frame: Frame) : StackLine

    /** `native: #00 pc 000a33b8  /apex/.../libc.so (recvfrom+8)` */
    data class Native(val text: String) : StackLine

    /** `- locked <0x0e2f1a10> (a java.lang.Object)` and similar. */
    data class Note(val text: String) : StackLine
}

data class LockRef(val address: String, val type: String)

data class JavaThread(
    val name: String,
    val daemon: Boolean,
    val tid: Int?,
    /** ART thread state: Runnable, Native, Blocked, Waiting, TimedWaiting, Sleeping, ... */
    val state: String,
    val sysTid: Int?,
    val lines: List<StackLine>,
    val waitingToLock: LockRef?,
    val lockHolderTid: Int?,
    val heldLocks: List<LockRef>,
) {
    val frames: List<Frame> get() = lines.filterIsInstance<StackLine.Call>().map { it.frame }
    val label: String get() = "\"$name\"" + (tid?.let { " (tid $it, $state)" } ?: " ($state)")
}

/** The threads of one process, between `----- pid N at T -----` and `----- end N -----`. */
data class ProcessDump(val pid: Int, val time: String?, val cmdLine: String?, val threads: List<JavaThread>) {
    val mainThread: JavaThread? get() = threads.firstOrNull { it.tid == 1 } ?: threads.firstOrNull { it.name == "main" }

    fun thread(tid: Int): JavaThread? = threads.firstOrNull { it.tid == tid }
}

/** One ANR: a `/data/anr` file, a dropbox entry or a file from a bug report. */
data class AnrTrace(
    val source: String,
    val subject: String?,
    val process: String?,
    val time: String?,
    val dumps: List<ProcessDump>,
) {
    /** The app's dump: [appPackage]'s process if given, otherwise the first that isn't system_server. */
    fun appDump(appPackage: String?): ProcessDump? {
        val wanted = appPackage ?: process
        if (wanted != null) dumps.firstOrNull { matchesPackage(it.cmdLine, wanted) }?.let { return it }
        return dumps.firstOrNull { it.cmdLine != "system_server" } ?: dumps.firstOrNull()
    }

    fun belongsTo(appPackage: String): Boolean =
        matchesPackage(process, appPackage) || dumps.any { matchesPackage(it.cmdLine, appPackage) }

    companion object {
        fun matchesPackage(processName: String?, appPackage: String): Boolean =
            processName != null && (processName == appPackage || processName.startsWith("$appPackage:"))
    }
}

/** Reads ART thread dumps: `/data/anr` files, `dumpsys dropbox --print data_app_anr`, bug report traces. */
object AnrParser {
    private val DROPBOX_SEPARATOR = Regex("""^={20,}\s*$""")
    private val DROPBOX_HEADER = Regex("""^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}) (\S+) \((.*)\)\s*$""")
    private val PID_START = Regex("""^----- pid (\d+) at (.+?) -----\s*$""")
    private val PID_END = Regex("""^----- end (\d+) -----\s*$""")
    private val CMD_LINE = Regex("""^Cmd line: (.*)$""")
    private val THREAD = Regex("""^"(.*)"(\s+daemon)?(?:\s+prio=\d+)?(?:\s+tid=(\d+))?\s*(.*)$""")
    private val SYS_TID = Regex("""\bsysTid=(\d+)""")
    private val WAITING_TO_LOCK = Regex("""^- waiting to lock <(0x[0-9a-fA-F]+)> \(a ([^)]+)\)(?: held by thread (\d+))?""")
    private val LOCKED = Regex("""^- locked <(0x[0-9a-fA-F]+)> \(a ([^)]+)\)""")
    private val NATIVE = Regex("""^native: (#\d+ .*)$""")
    private val FIELD = Regex("""^(Subject|Process|Timestamp|Time): (.*)$""")

    fun parse(text: String, source: String): List<AnrTrace> {
        val lines = text.lines().map { it.trimEnd('\r') }
        if (lines.none { DROPBOX_SEPARATOR.matches(it) }) {
            return listOfNotNull(parseEntry(lines, source, null))
        }
        return splitDropbox(lines).mapNotNull { entry ->
            parseEntry(entry.lines, "$source (${entry.tag} ${entry.time})", entry.time)
        }
    }

    private class DropboxEntry(val time: String, val tag: String, val lines: List<String>)

    private fun splitDropbox(lines: List<String>): List<DropboxEntry> {
        val entries = mutableListOf<DropboxEntry>()
        var index = 0
        while (index < lines.size) {
            if (!DROPBOX_SEPARATOR.matches(lines[index])) {
                index++
                continue
            }
            val header = lines.getOrNull(index + 1)?.let { DROPBOX_HEADER.matchEntire(it) }
            var end = index + 1
            while (end < lines.size && !DROPBOX_SEPARATOR.matches(lines[end])) end++
            if (header != null) {
                val (time, tag, details) = header.destructured
                if ("anr" in tag && "contents lost" !in details) {
                    entries += DropboxEntry(time, tag, lines.subList(index + 2, end))
                }
            }
            index = end
        }
        return entries
    }

    private fun parseEntry(lines: List<String>, source: String, fallbackTime: String?): AnrTrace? {
        val firstDump = lines.indexOfFirst { PID_START.matches(it) }.let { if (it < 0) lines.size else it }
        val fields = lines.subList(0, firstDump).mapNotNull { FIELD.matchEntire(it) }
            .groupBy({ it.groupValues[1] }, { it.groupValues[2].trim() })
        val dumps = parseDumps(lines.subList(firstDump, lines.size))
        val subject = fields["Subject"]?.firstOrNull()
        if (subject == null && dumps.isEmpty()) return null
        return AnrTrace(
            source = source,
            subject = subject,
            process = fields["Process"]?.firstOrNull() ?: dumps.firstOrNull { it.cmdLine != "system_server" }?.cmdLine,
            time = fields["Timestamp"]?.firstOrNull() ?: fields["Time"]?.firstOrNull() ?: fallbackTime ?: dumps.firstOrNull()?.time,
            dumps = dumps,
        )
    }

    private class ThreadBuilder(val name: String, val daemon: Boolean, val tid: Int?, val state: String) {
        var sysTid: Int? = null
        val lines = mutableListOf<StackLine>()
        var waitingToLock: LockRef? = null
        var lockHolderTid: Int? = null
        val heldLocks = mutableListOf<LockRef>()

        fun build() = JavaThread(name, daemon, tid, state, sysTid, lines.toList(), waitingToLock, lockHolderTid, heldLocks.toList())
    }

    private fun parseDumps(lines: List<String>): List<ProcessDump> {
        val dumps = mutableListOf<ProcessDump>()
        var pid: Int? = null
        var time: String? = null
        var cmdLine: String? = null
        val threads = mutableListOf<JavaThread>()
        var thread: ThreadBuilder? = null

        fun finishThread() {
            thread?.let { threads += it.build() }
            thread = null
        }

        fun finishProcess() {
            finishThread()
            pid?.let { dumps += ProcessDump(it, time, cmdLine, threads.toList()) }
            pid = null
            cmdLine = null
            threads.clear()
        }

        for (line in lines) {
            val start = PID_START.matchEntire(line)
            if (start != null) {
                finishProcess()
                pid = start.groupValues[1].toInt()
                time = start.groupValues[2]
                continue
            }
            if (PID_END.matches(line)) {
                finishProcess()
                continue
            }
            if (pid == null) continue

            CMD_LINE.matchEntire(line)?.let { cmdLine = it.groupValues[1].trim() }
            if (line.startsWith("\"")) {
                val header = THREAD.matchEntire(line)
                if (header != null) {
                    finishThread()
                    val (name, daemon, tid, state) = header.destructured
                    thread = ThreadBuilder(name, daemon.isNotEmpty(), tid.toIntOrNull(), state.trim().ifEmpty { "unknown" })
                    continue
                }
            }
            val current = thread ?: continue
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> finishThread()
                trimmed.startsWith("|") -> SYS_TID.find(trimmed)?.let { current.sysTid = it.groupValues[1].toInt() }
                trimmed.startsWith("native:") ->
                    NATIVE.matchEntire(trimmed)?.let { current.lines += StackLine.Native(it.groupValues[1]) }
                trimmed.startsWith("- ") -> {
                    WAITING_TO_LOCK.find(trimmed)?.let {
                        current.waitingToLock = LockRef(it.groupValues[1], it.groupValues[2])
                        current.lockHolderTid = it.groupValues[3].toIntOrNull()
                    }
                    LOCKED.find(trimmed)?.let { current.heldLocks += LockRef(it.groupValues[1], it.groupValues[2]) }
                    current.lines += StackLine.Note(trimmed)
                }
                else -> StackTraceParser.parseFrame(line)?.let { current.lines += StackLine.Call(it) }
            }
        }
        finishProcess()
        return dumps
    }
}
