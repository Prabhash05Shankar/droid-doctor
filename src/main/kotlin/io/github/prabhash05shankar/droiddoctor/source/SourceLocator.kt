package io.github.prabhash05shankar.droiddoctor.source

import io.github.prabhash05shankar.droiddoctor.crash.Frame
import java.io.File

data class Snippet(
    val relativePath: String,
    val line: Int,
    val firstLine: Int,
    val lines: List<String>,
    val language: String,
)

/** Finds the `.kt` / `.java` file behind a stack frame inside an Android project. */
class SourceLocator(root: File) {
    private val root: File = root.absoluteFile

    private val filesByName: Map<String, List<File>> by lazy {
        this.root.walkTopDown()
            .onEnter { it.name !in SKIPPED_DIRS }
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .groupBy { it.name }
    }

    fun locate(frame: Frame): File? {
        val outerClass = frame.className.substringBefore('$')
        val packagePath = outerClass.substringBeforeLast('.', "").replace('.', '/')
        val simpleName = outerClass.substringAfterLast('.')
        val candidates = listOfNotNull(
            frame.file?.takeIf { it.endsWith(".kt") || it.endsWith(".java") },
            "$simpleName.kt",
            "$simpleName.java",
            simpleName.removeSuffix("Kt").takeIf { it != simpleName }?.let { "$it.kt" },
        ).distinct()

        for (name in candidates) {
            val files = filesByName[name] ?: continue
            val inPackage = files.firstOrNull { it.invariantSeparatorsPath.endsWith("$packagePath/$name") }
            // Kotlin files don't have to live in a folder that matches their package.
            return inPackage ?: files.singleOrNull() ?: continue
        }
        return null
    }

    fun snippet(frame: Frame, context: Int = 3): Snippet? {
        val line = frame.line ?: return null
        val file = locate(frame) ?: return null
        return snippet(file, line, context)
    }

    fun snippet(file: File, line: Int, context: Int = 3): Snippet? {
        if (!file.isFile) return null
        val all = file.readLines()
        if (line < 1 || line > all.size) return null
        val first = maxOf(1, line - context)
        val last = minOf(all.size, line + context)
        return Snippet(
            relativePath = relativePath(file),
            line = line,
            firstLine = first,
            lines = all.subList(first - 1, last),
            language = if (file.extension == "java") "java" else "kotlin",
        )
    }

    private fun relativePath(file: File): String {
        val absolute = file.absoluteFile
        return if (absolute.startsWith(root)) absolute.relativeTo(root).invariantSeparatorsPath else absolute.path
    }

    private companion object {
        val SKIPPED_DIRS = setOf("build", ".gradle", ".git", ".idea", "node_modules", ".kotlin")
    }
}
