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

    fun `test a value Java marks as HTML is markup, and one it does not is text`() {
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject(
            "org/intellij/lang/annotations/Language.java",
            "package org.intellij.lang.annotations;\npublic @interface Language { String value(); String prefix() default \"\"; }\n",
        )
        myFixture.addFileToProject(
            "j/Shop.java",
            "package j;\nimport org.intellij.lang.annotations.Language;\npublic class Shop {\n" +
                "  @Language(\"HTML\") public String banner() { return \"\"; }\n" +
                "  @Language(\"HTML\") public String getBody() { return \"\"; }\n" +
                "  @Language(\"HTML\") public String field = \"\";\n" +
                "  @Language(\"JavaScript\") public String script() { return \"\"; }\n" +
                "  public String text() { return \"\"; }\n  public String plain = \"\";\n" +
                "  @Language(\"HTML\") public Maker maker;\n  @Language(\"HTML\") public Maker getGiver() { return maker; }\n}\n",
        )
        myFixture.addFileToProject("j/Maker.kt", "package j\nclass Maker { operator fun invoke(): String = readln() }\n")
        myFixture.addFileToProject(
            "j/Row.java",
            "package j;\nimport org.intellij.lang.annotations.Language;\n" +
                "public record Row(@Language(\"HTML\") String cell, String title) {}\n",
        )
        myFixture.configureByText(
            "P.kt",
            "package p\nimport j.*\n\nfun page(s: Shop, r: Row): String = \"\"\"<div>" +
                "r.cell() r.cell r.title() s.banner() s.body s.field s.script() s.text() s.plain s.maker() s.giver()"
                    .split(" ")
                    .joinToString(" ") { "\${$it}" } + "</div>\"\"\"\n",
        )
        val shown = myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text }
        assertEquals(listOf("\${r.title()}", "\${s.script()}", "\${s.text()}", "\${s.plain}", "\${s.maker()}", "\${s.giver()}"), shown)
    }
}
