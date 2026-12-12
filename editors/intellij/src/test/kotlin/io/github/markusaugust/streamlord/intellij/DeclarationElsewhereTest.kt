package io.github.markusaugust.streamlord.intellij

import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection

/** A value that names a declaration of another file: the plugin sends the declaration, and the analysis reads it. */
class DeclarationElsewhereTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(KotlinInterpolationInspection())
        myFixture.addFileToProject(
            "stubs/Language.kt",
            "package org.intellij.lang.annotations\nannotation class Language(val value: String)",
        )
        myFixture.addFileToProject(
            "parts/Parts.kt",
            "package parts\nimport org.intellij.lang.annotations.Language\n" +
                "fun badge(): String = \"<b>new</b>\"\n" +
                "fun either(open: Boolean): String {\n    if (open) return \"<b>a</b>\"\n    return \"<i>b</i>\"\n}\n" +
                "@Language(\"HTML\") fun loaded(): String = load()\n" +
                "fun load(): String = \"\"\n" +
                "fun plain(who: String) = who\n" +
                "fun outer() = badge()\n" +
                "object Marks {\n    val stamp = \"<i>seen</i>\"\n    fun seal() = \"<u>ok</u>\"\n    val word = \"seen\"\n}\n" +
                "class Card(@Language(\"HTML\") val body: String)\n" +
                "fun String.wrapped() = \"<p>\" + this + \"</p>\"\n" +
                "fun String.shouted() = uppercase()\n",
        )
    }

    private fun shown(values: String): List<String> {
        myFixture.configureByText(
            "Page.kt",
            "import parts.*\nimport io.github.markusaugust.streamlord.html.dataOnClick\nimport kotlinx.html.*\nfun FlowContent.page(q: String, c: Boolean, card: Card) = button { dataOnClick(\"\"\"go('$values')\"\"\") }",
        )
        return myFixture
            .doHighlighting()
            .filter { it.inspectionToolId == "KotlinInterpolationInspection" }
            .sortedBy { it.startOffset }
            .map { it.text }
    }

    fun `test a String a declaration of another file gives is warned of, markup or not`() {
        assertEquals(
            listOf("\${badge()}", "\${outer()}", "\${q.wrapped()}", "\${q.shouted()}", "\${Marks.stamp}"),
            shown("\${badge()} \${outer()} \${q.wrapped()} \${q.shouted()} \${Marks.stamp}"),
        )
    }

    fun `test what another file's declaration does not show to be markup is a String`() {
        // A word of the author's own is as safe as a const val.
        assertEquals(listOf("\${plain(q)}", "\${load()}"), shown("\${plain(q)} \${load()} \${Marks.word}"))
    }

    fun `test a helper's argument, an enum and a collection declared in another file are what resolving says`() {
        myFixture.addFileToProject(
            "parts/Keys.kt",
            "package parts\n" +
                "object Keys {\n    const val id = \"id\"\n    val loaded = System.getenv(\"K\")\n}\nenum class Tab { HOME }\n" +
                "class Repo {\n    fun names(): List<String> = emptyList()\n}\n",
        )
        myFixture.configureByText(
            "Page.kt",
            "import parts.*\nimport io.github.markusaugust.streamlord.html.signal\n" +
                "import io.github.markusaugust.streamlord.html.dataText\n" +
                "import io.github.markusaugust.streamlord.html.dataOnClick\nimport kotlinx.html.*\n" +
                "fun FlowContent.page(repo: Repo) = b {\n" +
                "    dataText(\"\${signal(Keys.id)} + \${signal(Tab.HOME.name)} + \${signal(Keys.loaded)}\")\n" +
                "    dataOnClick(\"\"\"go('\${Tab.HOME}', '\${repo.names().joinToString(\"\")}')\"\"\")\n}",
        )
        assertEquals(
            listOf("\${signal(Keys.loaded)}", "\${repo.names().joinToString(\"\")}"),
            myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text },
        )
    }

    private fun highlighted(text: String): List<String> {
        myFixture.configureByText("Page.kt", text)
        return myFixture.doHighlighting().filter { it.inspectionToolId == "KotlinInterpolationInspection" }.map { it.text }
    }
}
