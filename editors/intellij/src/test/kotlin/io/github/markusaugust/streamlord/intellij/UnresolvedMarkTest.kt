package io.github.markusaugust.streamlord.intellij

import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection

/** A mark counts while the annotation does not resolve, as before the project's libraries are in place. */
class UnresolvedMarkTest : StreamlordTestCase() {
    fun `test a mark whose annotation does not resolve still says the value is markup`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        val import = "import org.intellij.lang.annotations.Language\n"
        myFixture.addFileToProject("o/Marks.kt", "package o\n$import@Language(\"HTML\") fun there(): String = readln()\n")
        myFixture.configureByText(
            "P.kt",
            import + "import o.there\n@Language(\"HTML\") fun here(): String = readln()\nfun text(): String = readln()\n" +
                "@Language(\"HTML\") val held: String = readln()\n" +
                "@Language(prefix = \"HTML\", value = \"JSON\") fun json(): String = readln()\n" +
                "@Language(prefix = \"<p>\", value = \"HTML\") fun named(): String = readln()\n" +
                "fun f() = \"\"\"<div>\${here()} \${there()} \${held} \${named()} \${text()} \${json()}</div>\"\"\"\n",
        )
        val shown = myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text }
        assertEquals(listOf("\${text()}", "\${json()}"), shown)
    }
}
