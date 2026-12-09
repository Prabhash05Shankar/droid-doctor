package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.crash.Triage
import io.github.prabhash05shankar.droiddoctor.gradle.BuildLogParser
import io.github.prabhash05shankar.droiddoctor.report.Markdown
import io.github.prabhash05shankar.droiddoctor.retrace.MappingFile
import io.github.prabhash05shankar.droiddoctor.retrace.Retracer
import io.github.prabhash05shankar.droiddoctor.source.Snippet
import io.github.prabhash05shankar.droiddoctor.source.SourceLocator
import java.io.File

object BuildInfo {
    val version: String = BuildInfo::class.java.`package`?.implementationVersion ?: "dev"
}

/** The operations shared by the CLI and the MCP server. Caches parsed mapping files and source indexes. */
class Doctor {
    private val mappings = mutableMapOf<String, Pair<Long, MappingFile>>()
    private val locators = mutableMapOf<String, SourceLocator>()

    @Synchronized
    fun retracer(mappingPath: String?): Retracer? {
        if (mappingPath == null) return null
        val file = File(mappingPath).absoluteFile
        require(file.isFile) { "mapping file not found: $mappingPath" }
        val cached = mappings[file.path]
        val mapping = if (cached != null && cached.first == file.lastModified()) {
            cached.second
        } else {
            MappingFile.load(file).also { mappings[file.path] = file.lastModified() to it }
        }
        return Retracer(mapping)
    }

    @Synchronized
    fun sources(projectRoot: String?): SourceLocator? {
        if (projectRoot == null) return null
        val dir = File(projectRoot).absoluteFile
        require(dir.isDirectory) { "project folder not found: $projectRoot" }
        return locators.getOrPut(dir.path) { SourceLocator(dir) }
    }

    fun triage(text: String, mappingPath: String?, projectRoot: String?, appPackage: String?): String =
        Markdown.triage(Triage(retracer(mappingPath), sources(projectRoot), appPackage).run(text))

    fun retrace(text: String, mappingPath: String): String = retracer(mappingPath)!!.retraceText(text)

    fun analyzeBuildLog(log: String, projectRoot: String?): String {
        val report = BuildLogParser.parse(log)
        val root = projectRoot?.let { File(it).absoluteFile }
        val locator = root?.let { sources(it.path) } ?: SourceLocator(File("."))
        val snippets = mutableMapOf<Int, Snippet>()
        report.issues.forEachIndexed { index, issue ->
            if (issue.file == null || issue.line == null) return@forEachIndexed
            val file = File(issue.file).let { if (it.isAbsolute || root == null) it else File(root, issue.file) }
            locator.snippet(file, issue.line, context = 2)?.let { snippets[index] = it }
        }
        return Markdown.build(report, snippets)
    }
}

fun readInput(path: String?): String =
    if (path == null || path == "-") {
        System.`in`.bufferedReader().readText()
    } else {
        val file = File(path)
        require(file.isFile) { "file not found: $path" }
        file.readText()
    }
