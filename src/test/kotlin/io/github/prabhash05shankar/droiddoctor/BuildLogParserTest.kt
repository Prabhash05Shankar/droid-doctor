package io.github.prabhash05shankar.droiddoctor

import io.github.prabhash05shankar.droiddoctor.gradle.BuildIssue
import io.github.prabhash05shankar.droiddoctor.gradle.BuildLogParser
import kotlin.test.Test
import kotlin.test.assertEquals

class BuildLogParserTest {

    @Test
    fun `reads kotlin, java and aapt errors and gradle's summary`() {
        val log = """
            > Task :app:compileDebugKotlin FAILED
            e: file:///C:/work/shop/app/src/main/java/com/example/Cart.kt:12:5 Unresolved reference 'totl'.
            w: file:///home/me/shop/app/src/main/java/com/example/Old.kt:3:1 'fun legacy(): Unit' is deprecated.
            e: /home/me/shop/app/src/main/java/com/example/Legacy.kt: (7, 9): Type mismatch: inferred type is String but Int was expected
            /home/me/shop/app/src/main/java/com/example/Util.java:20: error: cannot find symbol
            ERROR: /home/me/shop/app/src/main/res/layout/main.xml:14: AAPT: error: attribute android:textSizee not found.

            FAILURE: Build failed with an exception.

            * What went wrong:
            Execution failed for task ':app:compileDebugKotlin'.
            > A failure occurred while executing org.jetbrains.kotlin.compilerRunner.GradleCompilerRunnerWithWorkers${'$'}GradleKotlinCompilerWorkAction
               > Compilation error. See log for more details

            * Try:
            > Run with --stacktrace option to get the stack trace.

            BUILD FAILED in 14s
        """.trimIndent()

        val report = BuildLogParser.parse(log)

        assertEquals(false, report.success)
        assertEquals(":app:compileDebugKotlin", report.failedTask)
        assertEquals(4, report.errors.size)
        assertEquals(1, report.warnings.size)

        val kotlinError = report.errors[0]
        assertEquals("C:/work/shop/app/src/main/java/com/example/Cart.kt", kotlinError.file)
        assertEquals(12, kotlinError.line)
        assertEquals(5, kotlinError.column)
        assertEquals("Unresolved reference 'totl'.", kotlinError.message)

        assertEquals(7, report.errors[1].line)
        assertEquals("cannot find symbol", report.errors[2].message)
        assertEquals(BuildIssue.Severity.ERROR, report.errors[3].severity)
        assertEquals(14, report.errors[3].line)

        assertEquals(true, report.whatWentWrong?.startsWith("Execution failed for task ':app:compileDebugKotlin'."))
    }

    @Test
    fun `knows a successful build`() {
        assertEquals(true, BuildLogParser.parse("> Task :app:assembleDebug\n\nBUILD SUCCESSFUL in 3s").success)
    }
}
