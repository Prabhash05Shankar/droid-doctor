package io.github.prabhash05shankar.droiddoctor.util

import java.io.File
import java.util.concurrent.TimeUnit

data class ProcResult(val exitCode: Int, val output: String, val timedOut: Boolean)

object Proc {
    /** Runs a command with stdout and stderr merged, killing it (and its children) after [timeoutSeconds]. */
    fun run(command: List<String>, workDir: File? = null, timeoutSeconds: Long = 60): ProcResult {
        val process = ProcessBuilder(command)
            .apply { if (workDir != null) directory(workDir) }
            .redirectErrorStream(true)
            .start()
        process.outputStream.close()

        val output = StringBuffer()
        val reader = Thread {
            process.inputStream.bufferedReader().forEachLine { output.append(it).append('\n') }
        }.apply {
            isDaemon = true
            start()
        }

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }
        reader.join(2_000)
        return ProcResult(if (finished) process.exitValue() else -1, output.toString(), timedOut = !finished)
    }
}
