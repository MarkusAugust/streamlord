package io.github.markusaugust.streamlord.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.LightProjectDescriptor
import io.github.markusaugust.streamlord.intellij.analysis.StreamlordAnalysis
import org.jetbrains.kotlin.psi.KtFile

/** What the plugin answers of values whose types are Java's, a star and a type parameter, in a project with a JDK. */
class JavaValueTypesTest : StreamlordTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = StreamlordJdkProject

    fun `test Java's collections, a Java value, a star and a type parameter are written as the analysis reads them`() {
        myFixture.addFileToProject(
            "types/Java.java",
            "package types;\n" +
                "public interface Java { String name(); java.util.List<java.math.BigInteger> rows(); }",
        )
        val file =
            myFixture.configureByText(
                "Page.kt",
                "import java.math.BigDecimal\nimport io.github.markusaugust.streamlord.html.dataOnClick\nimport kotlinx.html.*\n" +
                    "fun <T> FlowContent.f(list: java.util.ArrayList<BigDecimal>, set: HashSet<BigDecimal>, " +
                    "deque: ArrayDeque<BigDecimal>, " +
                    "any: List<*>, t: T, ts: List<T>, j: types.Java) = p {\n" +
                    "    dataOnClick(\"go('\$list \$set \$deque \$any \$t \$ts \${j.name()} \${j.rows()} \${System.getProperty(\"a\")}')\")\n}",
            ) as KtFile
        val answers =
            ApplicationManager
                .getApplication()
                .executeOnPooledThread<Map<String, String?>> {
                    ReadAction
                        .nonBlocking<Map<String, String?>> {
                            StreamlordAnalysis
                                .getInstance(project)
                                .valueAnswers(file)
                                .entries
                                .associate { (range, answer) -> file.text.substring(range.first, range.second) to answer.type }
                        }.executeSynchronously()
                }.get()
        val html = "java.math.BigDecimal"
        val trusted = "java.math.BigInteger"
        val wanted =
            mapOf(
                "\$list" to "java.util.ArrayList<$html>",
                "\$set" to "java.util.HashSet<$html>",
                "\$deque" to "kotlin.collections.ArrayDeque<$html>",
                "\$any" to "kotlin.collections.List<*>",
                "\$t" to null,
                "\$ts" to "kotlin.collections.List<*>",
                "\${j.name()}" to "kotlin.String?",
                "\${j.rows()}" to "kotlin.collections.MutableList<$trusted>?",
                "\${System.getProperty(\"a\")}" to "kotlin.String?",
            )
        assertEquals(wanted.entries.joinToString("\n"), answers.entries.joinToString("\n"))
    }

    fun `test a method of Java's that has a helper's name is no helper`() {
        myFixture.enableInspections(
            io.github.markusaugust.streamlord.intellij.inspections
                .KotlinInterpolationInspection(),
        )
        myFixture.configureByText(
            "Titles.kt",
            "import io.github.markusaugust.streamlord.html.signal\nimport io.github.markusaugust.streamlord.html.get\n" +
                "import io.github.markusaugust.streamlord.html.dataText\nimport kotlinx.html.*\n" +
                "class Titles : java.util.HashMap<String, String>() {\n" +
                "    fun FlowContent.page() = b { dataText(\"\${signal(\"a\")} + '\${get(\"title\")}'\") }\n}",
        )
        assertEquals(
            listOf("\${get(\"title\")}"),
            myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text },
        )
    }
}
