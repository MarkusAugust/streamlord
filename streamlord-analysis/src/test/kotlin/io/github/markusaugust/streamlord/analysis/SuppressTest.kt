package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `@Suppress` with the name of a Streamlord inspection, read from the text alone: VS Code and `checkProject` silence what IntelliJ does. */
class SuppressTest {
    private val analyzer = Analyzer()

    private fun found(vararg files: Pair<String, String>) =
        analyzer.analyzeProject(MemoryTree(mapOf(*files))).map { "${it.path.substringAfterLast('/')}:${it.line}" }.distinct()

    private val suppress = "@Suppress(\"KotlinInterpolationInspection\")"

    @Test
    fun `an annotation silences the messages of what it stands on, by the name IntelliJ knows them by`() {
        val page =
            "fun a(q: String) = \"<p>${'$'}q</p>\"\n$suppress\nfun b(q: String) = \"<p>${'$'}q</p>\"\n" +
                "$suppress\nclass C(val q: String) { fun c() = \"<p>${'$'}q</p>\" }\n" +
                "fun d(q: String): String {\n    $suppress\n    val one = \"<p>${'$'}q</p>\"\n" +
                "    val two = \"<b>${'$'}q</b>\"\n    return one + two\n}\n" +
                "$suppress\nfun e() = \"<b data-text='1 +'></b>\"\n" +
                "@Suppress(\"unused\", \"DatastarExpressionInspection\")\nfun f() = \"<b data-text='1 +'></b>\"\n"
        val whole = "@file:Suppress(\"KotlinInterpolationInspection\")\n\nfun g(q: String) = \"<p>${'$'}q</p>\"\n"
        assertEquals(listOf("Page.kt:1", "Page.kt:9", "Page.kt:13"), found("src/Page.kt" to page, "src/Whole.kt" to whole))
    }

    @Test
    fun `an annotation silences a function's expression body, a getter, a parameter's default and a statement on the lines after it`() {
        val page =
            "$suppress\nfun suppressed(css: String) = \"<style>${'$'}css</style>\"\n" +
                "$suppress\nval held: String\n    get() = \"<p>${'$'}{other()}</p>\"\n" +
                "fun p($suppress q: String = \"<p>${'$'}{other()}</p>\", r: String = \"<b>${'$'}{other()}</b>\") = q + r\n" +
                "fun s(q: String) {\n    $suppress\n    send(\n        \"<p>${'$'}q</p>\",\n    )\n    send(\"<b>${'$'}q</b>\")\n}\n"
        assertEquals(listOf("Page.kt:6", "Page.kt:12"), found("src/Page.kt" to page))
    }

    @Test
    fun `an annotation before an expression on its line silences nothing after that expression`() {
        val page = "fun s(q: String) {\n    $suppress send(\"<p>${'$'}q</p>\") + \"<b>${'$'}q</b>\"\n}\n"
        val after = 2 to page.lines()[1].lastIndexOf("${'$'}q") + 1
        val found = analyzer.analyzeProject(MemoryTree(mapOf("src/Page.kt" to page))).map { it.line to it.column }
        assertTrue(after in found, "$after in $found")
    }

    @Test
    fun `a file annotation silences the file only before the package, the imports and the declarations, where Kotlin takes it`() {
        val file = "@file:Suppress(\"KotlinInterpolationInspection\")\n\npackage app\n\nfun a(q: String) = \"<p>${'$'}q</p>\"\n"
        val late = "package app\n@file:Suppress(\"KotlinInterpolationInspection\")\nfun a(q: String) = \"<p>${'$'}q</p>\"\n"
        val after = "@file:JvmName(\"After\")\n@file:Suppress(\"KotlinInterpolationInspection\")\nfun a(q: String) = \"<p>${'$'}q</p>\"\n"
        assertEquals(listOf("Late.kt:3"), found("src/File.kt" to file, "src/Late.kt" to late, "src/After.kt" to after))
    }

    @Test
    fun `a host that reads Kotlin's tree answers first, and the text only where it cannot say`() {
        val page = "$suppress\nfun a(q: String) = \"<p>${'$'}q</p>\"\nfun b(q: String) = \"<b>${'$'}q</b>\"\n"

        fun told(answer: (Int, String) -> Boolean?) =
            analyzer
                .analyzeProject(MemoryTree(mapOf("src/Page.kt" to page))) { _, source -> source.copy(suppressed = answer) }
                .map { it.line }
                .distinct()
        assertEquals(listOf(3), told { _, _ -> null })
        assertEquals(listOf(2, 3), told { _, _ -> false })
        assertEquals(emptyList(), told { _, inspection -> inspection == "KotlinInterpolationInspection" })
    }
}
