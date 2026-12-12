package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `@Suppress` with the name of a Streamlord inspection, read from the text alone: VS Code and `checkProject` silence what IntelliJ does. */
class SuppressTest {
    private val analyzer = Analyzer()

    private val dsl = "import io.github.markusaugust.streamlord.html.*\nimport kotlinx.html.*\n"

    /** Each file's lines with a message, counted from the first line after the DSL's imports, which come first but in a file that annotates itself. */
    private fun found(vararg files: Pair<String, String>) =
        analyzer
            .analyzeProject(MemoryTree(files.associate { (path, text) -> path to if (text.startsWith("@file:")) text else dsl + text }))
            .map { "${it.path.substringAfterLast('/')}:${it.line - 2}" }
            .distinct()

    private val suppress = "@Suppress(\"KotlinInterpolationInspection\")"

    @Test
    fun `an annotation silences the messages of what it stands on, by the name IntelliJ knows them by`() {
        val page =
            "fun FlowContent.a(q: String) = div { dataText(\"\$q\") }\n$suppress\n" +
                "fun FlowContent.b(q: String) = div { dataText(\"\$q\") }\n" +
                "$suppress\nclass C(val q: String) { fun FlowContent.c() = div { dataText(\"\$q\") } }\n" +
                "fun FlowContent.d(q: String) {\n    $suppress\n    val one = div { dataText(\"\$q\") }\n" +
                "    val two = span { dataText(\"\$q\") }\n}\n" +
                "$suppress\nfun FlowContent.e() = b { dataText(\"1 +\") }\n" +
                "@Suppress(\"unused\", \"DatastarExpressionInspection\")\nfun FlowContent.f() = b { dataText(\"1 +\") }\n"
        val whole = "@file:Suppress(\"KotlinInterpolationInspection\")\n\n${dsl}fun FlowContent.g(q: String) = div { dataText(\"\$q\") }\n"
        assertEquals(listOf("Page.kt:1", "Page.kt:9", "Page.kt:12"), found("src/Page.kt" to page, "src/Whole.kt" to whole))
    }

    @Test
    fun `an annotation silences a function's expression body, a getter, a parameter's default and a statement on the lines after it`() {
        val page =
            "$suppress\nfun FlowContent.suppressed(q: String) = div { dataText(\"\$q\") }\n" +
                "$suppress\nval FlowContent.held: Unit\n    get() = div { dataText(\"\$held\") }\n" +
                "fun FlowContent.p($suppress q: Unit = div { dataText(\"\$p\") }, r: Unit = b { dataText(\"\$r\") }) = Unit\n" +
                "fun FlowContent.s(q: String) {\n    $suppress\n    div(\n        \"x\",\n    ) { dataText(\"\$q\") }\n" +
                "    span { dataText(\"\$q\") }\n}\n"
        assertEquals(listOf("Page.kt:6", "Page.kt:12"), found("src/Page.kt" to page))
    }

    @Test
    fun `an annotation before an expression on its line silences nothing after that expression`() {
        val page = "fun FlowContent.s(q: String) {\n    $suppress div { dataText(\"\$q\") } == span { dataText(\"\$q\") }\n}\n"
        val found = analyzer.analyzeProject(MemoryTree(mapOf("src/Page.kt" to dsl + page))).map { it.line - 2 to it.column }
        val after = 2 to page.lines()[1].lastIndexOf("\$q") + 1
        assertTrue(after in found, "$after in $found")
    }

    @Test
    fun `a file annotation silences the file only before the package, the imports and the declarations, where Kotlin takes it`() {
        fun file(head: String) = head + "fun FlowContent.a(q: String) = div { dataText(\"\$q\") }\n"
        val tree =
            mapOf(
                "src/File.kt" to file("@file:Suppress(\"KotlinInterpolationInspection\")\n\npackage app\n\n$dsl"),
                "src/Late.kt" to file("package app\n$dsl@file:Suppress(\"KotlinInterpolationInspection\")\n"),
                "src/After.kt" to file("@file:JvmName(\"After\")\n@file:Suppress(\"KotlinInterpolationInspection\")\n$dsl"),
            )
        assertEquals(
            listOf("Late.kt:5"),
            analyzer
                .analyzeProject(MemoryTree(tree))
                .map {
                    "${it.path.substringAfterLast('/')}:${it.line}"
                }.distinct(),
        )
    }

    @Test
    fun `a host that reads Kotlin's tree answers first, and the text only where it cannot say`() {
        val page =
            "$suppress\nfun FlowContent.a(q: String) = div { dataText(\"\$q\") }\n" +
                "fun FlowContent.b(q: String) = b { dataText(\"\$q\") }\n"

        fun told(answer: (Int, String) -> Boolean?) =
            analyzer
                .analyzeProject(MemoryTree(mapOf("src/Page.kt" to dsl + page))) { _, source -> source.copy(suppressed = answer) }
                .map { it.line - 2 }
                .distinct()
        assertEquals(listOf(3), told { _, _ -> null })
        assertEquals(listOf(2, 3), told { _, _ -> false })
        assertEquals(emptyList(), told { _, inspection -> inspection == "KotlinInterpolationInspection" })
    }
}
