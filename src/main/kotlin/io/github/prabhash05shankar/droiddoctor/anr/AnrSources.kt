package io.github.prabhash05shankar.droiddoctor.anr

import io.github.prabhash05shankar.droiddoctor.adb.Adb
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

/** ANR trace files inside an `adb bugreport` zip (`FS/data/anr/...`). */
object BugreportReader {
    fun isBugreport(file: File): Boolean = file.extension.equals("zip", ignoreCase = true)

    fun read(zip: File): List<AnrTrace> = ZipFile(zip).use { archive ->
        archive.entries().asSequence()
            .filter { !it.isDirectory && it.name.startsWith("FS/data/anr/") }
            .sortedByDescending { it.name }
            .flatMap { entry ->
                val text = archive.getInputStream(entry).bufferedReader().readText()
                AnrParser.parse(text, "bugreport ${entry.name.removePrefix("FS")}")
            }
            .toList()
            .sortedByDescending { it.time.orEmpty() }
    }
}

data class AnrCollection(val traces: List<AnrTrace>, val notes: List<String>)

/** Finds ANR traces on a device, cheapest source first. */
class AnrCollector(private val adb: Adb) {

    fun collect(serial: String?, appPackage: String?, useBugreport: Boolean, max: Int): AnrCollection {
        val notes = mutableListOf<String>()
        fun keep(traces: List<AnrTrace>) = traces.filter { appPackage == null || it.belongsTo(appPackage) }.take(max)

        if (useBugreport) {
            val traces = keep(fromBugreport(serial))
            if (traces.isEmpty()) notes += "The bug report has no ANR traces${appPackage?.let { " for $it" } ?: ""}."
            return AnrCollection(traces, notes)
        }

        // 1. /data/anr: readable on emulators, debug builds and rooted devices.
        val names = adb.anrFileNames(serial)
        val files = names.take(max * 4).mapNotNull { name ->
            adb.readDeviceFile(serial, "/data/anr", name)?.let { name to it }
        }
        var traces = keep(files.flatMap { (name, text) -> AnrParser.parse(text, "/data/anr/$name") }.sortedByDescending { it.time.orEmpty() })
        if (names.isNotEmpty() && files.isEmpty()) {
            notes += "/data/anr has ${names.size} trace file(s), but this device doesn't let adb read them (normal on retail phones)."
        }

        // 2. dropbox: system_server keeps recent ANRs here on most devices.
        if (traces.isEmpty()) {
            traces = keep(AnrParser.parse(adb.dropbox(serial, "data_app_anr"), "dropbox").asReversed())
        }

        if (traces.isEmpty()) {
            notes += "No readable ANR traces${appPackage?.let { " for $it" } ?: ""} in /data/anr or the dropbox. " +
                "Call again with use_bugreport=true: it captures a bug report (several minutes; over 5 on some phones), reads the ANR traces in it, and deletes it."
        }
        return AnrCollection(traces, notes)
    }

    /** Bug reports hold a lot of personal data, so the zip only lives in a temp folder until it's read. */
    private fun fromBugreport(serial: String?): List<AnrTrace> {
        val dir = Files.createTempDirectory("droid-doctor-bugreport").toFile()
        try {
            val zip = File(dir, "bugreport.zip")
            adb.bugreport(serial, zip)
            return BugreportReader.read(zip)
        } finally {
            dir.deleteRecursively()
        }
    }
}
