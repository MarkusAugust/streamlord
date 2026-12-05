package io.github.markusaugust.streamlord.intellij

import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LightProjectDescriptor
import io.github.markusaugust.streamlord.intellij.analysis.StreamlordAnalysis
import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection
import io.github.markusaugust.streamlord.intellij.navigation.SignalSites
import org.jetbrains.kotlin.psi.KtFile

/** A literal is HTML where the Kotlin plugin injects HTML into it by a mark, which may be written in another file (#347). */
class MarkedLiteralTest : StreamlordTestCase() {
    // The Kotlin plugin asks of a parameter of Java's whether it is a java.lang.String.
    override fun getProjectDescriptor(): LightProjectDescriptor = StreamlordJdkProject

    private val language = "import org.intellij.lang.annotations.Language\n"

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "org/intellij/lang/annotations/Language.java",
            "package org.intellij.lang.annotations;\npublic @interface Language { String value(); }\n",
        )
    }

    /** The first letter of each literal that is warned about in the open file. */
    private fun warned(): List<String> {
        val text = myFixture.file.text
        return myFixture
            .doHighlighting()
            .filter { it.inspectionToolId == "KotlinInterpolationInspection" }
            .map { text.substring(0, it.startOffset).substringAfterLast('"').take(1) }
    }

    fun `test a mark the Kotlin plugin reads makes the literal HTML`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject(
            "j/Out.java",
            "package j;\nimport org.intellij.lang.annotations.Language;\npublic class Out {\n" +
                "  public static void write(@Language(\"HTML\") String s) {}\n  public static void log(String s) {}\n" +
                "  public static void run(@Language(\"JavaScript\") String s) {}\n}\n",
        )
        myFixture.addFileToProject(
            "o/Marked.kt",
            "package o\n" + language + "class Page(@Language(\"HTML\") val body: String, val title: String)\n" +
                "fun show(@Language(\"HTML\") s: String) {}\n@Language(\"HTML\")\nvar page: String = \"\"\n",
        )
        myFixture.configureByText(
            "P.kt",
            """
            package p
            import j.Out
            import o.*
            fun f(q: String) {
                page = "a <b>${'$'}q</b>"
                Page("b <b>${'$'}q</b>", "c <b>${'$'}q</b>")
                Page(title = "d <b>${'$'}q</b>", body = "e <b>${'$'}q</b>")
                show("f <b>${'$'}q</b>")
                Out.write("g <b>${'$'}q</b>")
                Out.log("h <b>${'$'}q</b>")
                Out.run("i <b>${'$'}q</b>")
            }
            """.trimIndent(),
        )
        assertEquals(listOf("a", "b", "e", "f", "g"), warned())
    }

    // The Kotlin plugin injects into what a local is first given where the local is later handed to a mark, though it is given
    // another value on the way (#436).
    fun `test the first value of a local var given another value is not taken as HTML by where the var goes`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.configureByText(
            "P.kt",
            """
            package p
            $language
            fun own(@Language("HTML") s: String) = s.length
            fun esc(s: String) = s.replace("<", "&lt;")
            fun f(q: String) {
                var a = "a <b>${'$'}q</b>"
                a = esc(a)
                own(a)
                var b = "b <b>${'$'}q</b>"
                own(b)
                val c = "c <b>${'$'}q</b>"
                own(c)
            }
            """.trimIndent(),
        )
        assertEquals(listOf("b", "c"), warned())
    }

    fun `test a mark written or removed in another file is seen without an edit here`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        val plain = "package o\n" + language + "fun show(s: String) {}\n"
        val marked = plain.replace("(s:", "(@Language(\"HTML\") s:")
        val other = myFixture.addFileToProject("o/Show.kt", plain)
        myFixture.configureByText("P.kt", "import o.*\nfun f(q: String) = show(\"a <b>${'$'}q</b>\")\n")
        assertEquals(emptyList<String>(), warned())
        myFixture.saveText(other.virtualFile, marked)
        assertEquals(listOf("a"), warned())
        myFixture.saveText(other.virtualFile, plain)
        assertEquals(emptyList<String>(), warned())
    }

    fun `test colours follow a mark written or removed in another file`() {
        val plain = "package o\n" + language + "fun show(s: String) {}\n"
        val other = myFixture.addFileToProject("o/Show.kt", plain)
        myFixture.configureByText("P.kt", "import o.*\nfun f() = show(\"a <b data-text='\\${'$'}count'></b>\")\n")

        fun coloured() = myFixture.doHighlighting().any { it.forcedTextAttributesKey?.externalName?.startsWith("STREAMLORD_") == true }
        assertFalse(coloured())
        myFixture.saveText(other.virtualFile, plain.replace("(s:", "(@Language(\"HTML\") s:"))
        assertTrue(coloured())
        myFixture.saveText(other.virtualFile, plain)
        assertFalse(coloured())
    }

    // There the Kotlin plugin answers what it last knew, which must not be what the highlighting is then answered with.
    fun `test a mark removed in another file is seen though the UI thread asked first`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        val plain = "package o\n" + language + "fun show(s: String) {}\n"
        val other = myFixture.addFileToProject("o/Show.kt", plain.replace("(s:", "(@Language(\"HTML\") s:"))
        val file = myFixture.configureByText("P.kt", "import o.*\nfun f(q: String) = show(\"a <b>${'$'}q</b>\")\n")
        assertEquals(listOf("a"), warned())
        myFixture.saveText(other.virtualFile, plain)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        SignalSites.of(file)
        assertEquals(emptyList<String>(), warned())
    }

    fun `test the answers are the same function after an edit elsewhere that changes none`() {
        val other = myFixture.addFileToProject("o/Show.kt", "package o\n" + language + "fun show(@Language(\"HTML\") s: String) {}\n")
        val file = myFixture.configureByText("P.kt", "import o.*\nfun f(q: String) = show(\"a <b>${'$'}q</b>\")\n") as KtFile
        val analysis = StreamlordAnalysis.getInstance(project)
        val at = file.text.indexOf('"')
        val before = inBackground { analysis.sourceIn(file).markedHtml.also { assertEquals(true, it(at)) } }
        myFixture.saveText(other.virtualFile, other.text + "fun more() {}\n")
        assertSame(before, inBackground { analysis.sourceIn(file).markedHtml })
    }

    fun `test the text decides where the Kotlin plugin injects nothing`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.configureByText(
            "P.kt",
            language +
                """
                // language=HTML
                fun a(q: String, mark: String = "!") = "a <b>${'$'}q</b>"
                // language=HTML
                @Suppress("MaxLineLength")
                fun b(q: String) = "b <b>${'$'}q</b>"
                fun own(@Language("HTML") s: String) {}
                fun c(q: String) {
                    // language=JSON
                    own("c <b>${'$'}q</b>")
                }
                """.trimIndent(),
        )
        assertEquals(listOf("a", "b"), warned())
    }

    fun `test nothing is told on the UI thread`() {
        val file = myFixture.configureByText("P.kt", "// language=HTML\nval a = \"a\"\n") as KtFile
        val at = file.text.indexOf('"')
        val analysis = StreamlordAnalysis.getInstance(project)
        assertEquals(true, inBackground { analysis.sourceIn(file).markedHtml(at) })
        assertNull(analysis.sourceIn(file).markedHtml(at))
    }

    fun `test a signal is renamed in a literal only a mark elsewhere makes HTML`() {
        myFixture.addFileToProject("o/Marked.kt", "package o\n" + language + "@Language(\"HTML\")\nvar page: String = \"\"\n")
        val reads = myFixture.addFileToProject("R.kt", "import o.page\nfun f() { page = \"now <b data-text='\\${'$'}count'></b>\" }\n")
        myFixture.configureByText("page.html", "<div data-signals:co<caret>unt=\"0\"></div>")
        myFixture.renameElementAtCaretUsingHandler("total")
        assertTrue(reads.text, "data-text='\\${'$'}total'" in reads.text)
    }
}
