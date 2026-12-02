package io.github.markusaugust.streamlord.intellij

import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection

/**
 * A value that names a declaration of Java's, which the shared cases cannot hold. A getter read as a property is the
 * getter, not a `val` of the file by the same name; an entry of a Java enum is no constant of the author's.
 */
class JavaValuesTest : StreamlordTestCase() {
    fun `test a Java getter read as a property is not the file's own val of that name`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject("j/Base.java", "package j;\npublic class Base {\n  public String getTitle() { return \"\"; }\n}\n")
        myFixture.configureByText(
            "P.kt",
            "package p\nimport j.Base\n\nval title = \"<b>bold</b>\"\n\n" +
                "class Page : Base() {\n    fun render(): String = \"\"\"<div data-text=\"x\">${'$'}title</div>\"\"\"\n}\n",
        )
        val shown = myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text }
        assertEquals(listOf("\$title"), shown)
    }

    fun `test the name of a Java enum's entry is no constant of the author's`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject("j/E.java", "package j;\npublic enum E { A }\n")
        myFixture.configureByText(
            "P.kt",
            "package p\nimport j.E\n\nfun render(): String = \"\"\"<div data-text=\"x\">${'$'}{E.A.name}</div>\"\"\"\n",
        )
        val shown = myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text }
        assertEquals(listOf("\${E.A.name}"), shown)
    }
}
