package io.github.prabhash05shankar.droiddoctor.retrace

import java.io.File

/**
 * One member line of an R8/ProGuard mapping file:
 * `    1:4:double applyCoupon(java.lang.String,double):24:27 -> b`
 */
data class MemberMapping(
    val obfuscatedName: String,
    val originalName: String,
    /** Set when R8 inlined a method from another class: `com.example.Other.helper()`. */
    val originalClass: String?,
    val isMethod: Boolean,
    val obfStart: Int?,
    val obfEnd: Int?,
    val origStart: Int?,
    val origEnd: Int?,
) {
    fun containsLine(line: Int): Boolean = obfStart != null && obfEnd != null && line in obfStart..obfEnd

    /** Maps an obfuscated line number to the original one, following the ProGuard format rules. */
    fun mapLine(line: Int?): Int? {
        if (line == null) return origStart
        if (obfStart == null || obfEnd == null) return origStart ?: line
        if (origStart == null) return line
        if (origEnd == null) return origStart
        val sameSpan = origEnd - origStart == obfEnd - obfStart
        return if (sameSpan) origStart + (line - obfStart) else origStart
    }
}

class ClassMapping(val originalName: String, val obfuscatedName: String) {
    var sourceFile: String? = null
    val members = mutableListOf<MemberMapping>()
}

class MappingFile(classes: List<ClassMapping>) {
    val byObfuscatedName: Map<String, ClassMapping> = classes.associateBy { it.obfuscatedName }
    val byOriginalName: Map<String, ClassMapping> = classes.associateBy { it.originalName }

    companion object {
        private val CLASS = Regex("""^(\S.*?)\s+->\s+(\S+):\s*$""")
        private val MEMBER =
            Regex("""^\s+(?:(\d+):(\d+):)?(\S+)\s+([^\s(]+)(\([^)]*\))?(?::(\d+)(?::(\d+))?)?\s+->\s+(\S+)\s*$""")
        private val SOURCE_FILE = Regex(""""id"\s*:\s*"sourceFile".*?"fileName"\s*:\s*"([^"]+)"""")

        fun load(file: File): MappingFile = parse(file.readText())

        fun parse(text: String): MappingFile {
            val classes = mutableListOf<ClassMapping>()
            var current: ClassMapping? = null
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("#")) {
                    SOURCE_FILE.find(trimmed)?.let { current?.sourceFile = it.groupValues[1] }
                    continue
                }
                val classMatch = CLASS.matchEntire(line)
                if (classMatch != null && !line[0].isWhitespace()) {
                    current = ClassMapping(classMatch.groupValues[1].trim(), classMatch.groupValues[2])
                    classes += current
                    continue
                }
                val member = MEMBER.matchEntire(line) ?: continue
                current?.members?.add(parseMember(member))
            }
            return MappingFile(classes)
        }

        private fun parseMember(m: MatchResult): MemberMapping {
            val g = m.groupValues
            val isMethod = g[5].isNotEmpty()
            val name = g[4]
            val qualified = isMethod && name.contains('.')
            return MemberMapping(
                obfuscatedName = g[8],
                originalName = if (qualified) name.substringAfterLast('.') else name,
                originalClass = if (qualified) name.substringBeforeLast('.') else null,
                isMethod = isMethod,
                obfStart = g[1].toIntOrNull(),
                obfEnd = g[2].toIntOrNull(),
                origStart = g[6].toIntOrNull(),
                origEnd = g[7].toIntOrNull(),
            )
        }
    }
}
