package io.github.prabhash05shankar.droiddoctor.adb

import io.github.prabhash05shankar.droiddoctor.util.Proc
import io.github.prabhash05shankar.droiddoctor.util.ProcResult
import java.io.File
import java.io.IOException

data class Device(val serial: String, val state: String, val model: String?, val product: String?)

class AdbException(message: String) : RuntimeException(message)

class Adb(private val adbPath: String = locate()) {

    fun devices(): List<Device> =
        run(null, "devices", "-l").output.lines()
            .drop(1)
            .filter { it.isNotBlank() && !it.startsWith("*") }
            .map { line ->
                val parts = line.trim().split(Regex("\\s+"))
                val props = parts.drop(2).mapNotNull { p -> p.split(':', limit = 2).takeIf { it.size == 2 } }
                    .associate { it[0] to it[1] }
                Device(parts[0], parts.getOrElse(1) { "unknown" }, props["model"], props["product"])
            }

    /** The app's process id, or null if it isn't running. */
    fun pidOf(packageName: String, serial: String?): Int? {
        // `adb shell` joins its arguments into a device shell command line, so only plain package names pass.
        validatePackage(packageName)
        val result = Proc.run(command(serial, "shell", "pidof", packageName), timeoutSeconds = 15)
        return result.output.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
    }

    fun logcat(serial: String?, buffers: List<String>, maxLines: Int, pid: Int? = null, minLevel: Char? = null): String {
        val args = buildList {
            addAll(listOf("logcat", "-d", "-v", "threadtime"))
            buffers.forEach { addAll(listOf("-b", it)) }
            addAll(listOf("-t", maxLines.toString()))
            if (pid != null) add("--pid=$pid")
            if (minLevel != null) add("*:$minLevel")
        }
        return run(serial, *args.toTypedArray()).output
    }

    /** ANR trace files in /data/anr, newest first. Listing often works even where reading doesn't. */
    fun anrFileNames(serial: String?): List<String> =
        launch(serial, 30, "shell", "ls", "/data/anr").output.lines()
            .map { it.trim() }
            .filter { ANR_FILE.matches(it) }
            .sortedDescending()

    /** A file's contents, or null if the shell user may not read it (normal on retail phones). */
    fun readDeviceFile(serial: String?, directory: String, name: String): String? {
        require(ANR_FILE.matches(name)) { "Not a trace file name: '$name'" }
        val result = launch(serial, 60, "shell", "cat", "$directory/$name")
        return result.output.takeIf { result.exitCode == 0 && !result.timedOut }
    }

    /** `dumpsys dropbox --print <tag>`: system_server's store of recent crashes and ANRs. */
    fun dropbox(serial: String?, tag: String): String {
        require(Regex("""^\w+$""").matches(tag)) { "Not a dropbox tag: '$tag'" }
        return launch(serial, 60, "shell", "dumpsys", "dropbox", "--print", tag).output
    }

    /** Writes a bug report zip to [destination]. Takes one to three minutes. */
    fun bugreport(serial: String?, destination: File, timeoutSeconds: Long = 600) {
        val result = launch(serial, timeoutSeconds, "bugreport", destination.absolutePath)
        if (result.timedOut) throw AdbException("adb bugreport timed out after $timeoutSeconds s")
        if (result.exitCode != 0 || !destination.isFile) {
            throw AdbException("adb bugreport failed: ${result.output.trim().lines().lastOrNull().orEmpty()}")
        }
    }

    private fun run(serial: String?, vararg args: String): ProcResult {
        val result = launch(serial, 30, *args)
        if (result.exitCode != 0) throw AdbException("adb ${args.joinToString(" ")} failed: ${result.output.trim()}")
        return result
    }

    private fun launch(serial: String?, timeoutSeconds: Long, vararg args: String): ProcResult = try {
        Proc.run(command(serial, *args), timeoutSeconds = timeoutSeconds)
    } catch (e: IOException) {
        throw AdbException("Could not run adb at '$adbPath' (${e.message}). Install platform-tools, or set ADB or ANDROID_HOME.")
    }

    private fun command(serial: String?, vararg args: String): List<String> = buildList {
        add(adbPath)
        if (serial != null) {
            require(SERIAL.matches(serial)) { "Not a device serial: '$serial'" }
            addAll(listOf("-s", serial))
        }
        addAll(args)
    }

    companion object {
        private val PACKAGE = Regex("""^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)*(:[A-Za-z0-9_]+)?$""")
        private val SERIAL = Regex("""^[\w.:\-]+$""")
        private val ANR_FILE = Regex("""^(anr_|traces)[\w.\-]*$""")

        fun validatePackage(name: String) {
            require(PACKAGE.matches(name)) { "Not a package name: '$name'" }
        }

        /** `$ADB`, then the SDK's platform-tools, then `adb` on PATH. */
        fun locate(): String {
            System.getenv("ADB")?.takeIf { it.isNotBlank() }?.let { return it }
            val exe = if (System.getProperty("os.name").lowercase().contains("win")) "adb.exe" else "adb"
            val sdkDirs = listOfNotNull(
                System.getenv("ANDROID_HOME"),
                System.getenv("ANDROID_SDK_ROOT"),
                System.getenv("LOCALAPPDATA")?.let { "$it/Android/Sdk" },
                System.getProperty("user.home")?.let { "$it/Library/Android/sdk" },
                System.getProperty("user.home")?.let { "$it/Android/Sdk" },
            )
            return sdkDirs.map { File(it, "platform-tools/$exe") }.firstOrNull { it.isFile }?.path ?: "adb"
        }
    }
}
