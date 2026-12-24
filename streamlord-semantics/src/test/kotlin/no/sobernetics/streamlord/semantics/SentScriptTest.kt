package no.sobernetics.streamlord.semantics

import no.sobernetics.streamlord.analysis.Analyzer
import no.sobernetics.streamlord.analysis.IssueCode
import no.sobernetics.streamlord.analysis.Modules
import no.sobernetics.streamlord.analysis.Source
import no.sobernetics.streamlord.analysis.SourceLanguage
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** The values of a script that is sent, with the types Kotlin gives them and the calls it resolves: Streamlord's, the official SDK's and others'. */
class SentScriptTest {
    private val dir = createTempDirectory("scripts").toFile()

    init {
        fun write(
            name: String,
            text: String,
        ) = File(dir, name).writeText(text)
        write(
            "Core.kt",
            "package no.sobernetics.streamlord.core.domain\ninterface DatastarStream { fun executeScript(script: String) }\n",
        )
        write(
            "Json.kt",
            "package no.sobernetics.streamlord.core.json\nobject JsonWriter { fun writeString(text: String) = text }\n",
        )
        write(
            "Sdk.kt",
            "package dev.datastar.kotlin.sdk.blocking\ninterface ServerSentEventGenerator { fun executeScript(script: String) }\n",
        )
        write(
            "Shop.kt",
            "package shop\nenum class Tab { HOME; val w = \"home\" }\nclass Hero(val id: Int, val name: String, val tab: Tab)\n" +
                "class Driver { fun executeScript(script: String) = script }\nfun json(text: String) = text\n" +
                "val TOP = \"top\"\nobject Conf { val mode = \"dark\"; var changed = \"a\"; val read get() = \"x\" + changed }\n" +
                "open class Theme { open val name = \"a\"; val fixed = \"b\"; val tabs = listOf(\"a\")\n" +
                "    companion object { val PRE = \"pre\" } }\n" +
                "object Lists { val pages = listOf(\"a\", \"b\"); val m = mapOf(\"a\" to \"b\"); val open = mutableListOf(\"a\") }\n",
        )
    }

    private val ours =
        "import no.sobernetics.streamlord.core.domain.DatastarStream\nimport no.sobernetics.streamlord.core.json.JsonWriter"
    private val official = "import dev.datastar.kotlin.sdk.blocking.ServerSentEventGenerator"
    private val unsafe = IssueCode.UNSAFE_INTERPOLATION.id

    private fun page(
        name: String,
        imports: String,
        stream: String,
        body: String,
    ) = File(dir, "$name.kt").writeText(
        "package p$name\n$imports\nimport shop.*\n" +
            "fun f(s: $stream, q: String, n: Int, hero: Hero, driver: Driver, late: Boolean) {\n$body\n}\n",
    )

    // `Theme().fixed` is a property of an instance, which Jackson fills from a request though it is a val.
    // One session for all: Kotlin's analysis takes no second one in a process.
    @Test
    fun `only text from outside is told of, in Streamlord's scripts and the official SDK's`() {
        page(
            "Own",
            ours,
            "DatastarStream",
            """
            val id = "hero-${'$'}{hero.id}"
            val call = "say(${'$'}{JsonWriter.writeString(q)})"
            val tab = hero.tab.name
            val pages = listOf("a", "b")
            val word = if (late) "a" else "b-${'$'}n"
            s.executeScript("run('${'$'}id', '${'$'}{pages[0]}', '${'$'}word', '${'$'}tab', ${'$'}n, ${'$'}{json(q)})")
            s.executeScript("if (x) { ${'$'}call }")
            pages.forEach { s.executeScript("open('${'$'}it')") }
            s.executeScript("set('${'$'}TOP', '${'$'}{Conf.mode}', '${'$'}{Theme.PRE}')")
            listOf("a", "b").forEach { s.executeScript("go('${'$'}it')") }
            for (p in setOf("a", "b")) s.executeScript("go('${'$'}p')")
            mapOf("a" to "b").forEach { (k, v) -> s.executeScript("go('${'$'}k', '${'$'}v')") }
            for ((k, v) in Lists.m) s.executeScript("go('${'$'}k', '${'$'}v')")
            Lists.pages.forEach { s.executeScript("go('${'$'}it')") }
            Lists.pages.forEachIndexed { i, p -> s.executeScript("go(${'$'}i, '${'$'}p')") }
            s.executeScript("go('${'$'}{Lists.pages[0]}', '${'$'}{Lists.m["a"]}')")
            var w = "a"
            if (late && w == "a") w = "b"
            val z by lazy { "a" }
            s.executeScript("go('${'$'}w', '${'$'}z', '${'$'}{hero.tab.w}')")
            Lists.pages.filter { it != q }.forEach { s.executeScript("go('${'$'}it')") }
            Lists.pages.sorted().reversed().forEach { s.executeScript("go('${'$'}it')") }
            val few = Lists.pages.filter { it == q }
            s.executeScript("go('${'$'}{few[0]}')")
            driver.executeScript("say('${'$'}q')")
            """.trimIndent(),
        )
        page(
            "Outside",
            ours,
            "DatastarStream",
            """
            val label = "hero-${'$'}{hero.name}"
            s.executeScript("run('${'$'}label')")
            s.executeScript("run('${'$'}{hero.name}')")
            s.executeScript("run('${'$'}q')")
            s.executeScript("run('${'$'}{Conf.changed}', '${'$'}{Conf.read}', '${'$'}{Theme().name}', '${'$'}{Theme().fixed}')")
            listOf(q, "b").forEach { s.executeScript("go('${'$'}it')") }
            Lists.open.forEach { s.executeScript("go('${'$'}it')") }
            Theme().tabs.forEach { s.executeScript("go('${'$'}it')") }
            mapOf(q to "b").forEach { (k, v) -> s.executeScript("go('${'$'}k')") }
            listOf("a").map { it + q }.forEach { s.executeScript("go('${'$'}it')") }
            var u = "a"
            if (late) u = q
            var t = "a"
            t += q
            val y by lazy { q }
            s.executeScript("go('${'$'}u', '${'$'}t', '${'$'}y')")
            listOf(q).filter { it != "" }.forEach { s.executeScript("go('${'$'}it')") }
            """.trimIndent(),
        )
        // A stream through an alias, an interface of another file and a type parameter: Kotlin says whose the call is.
        File(dir, "Wrap.kt").writeText(
            "package wrap\nimport no.sobernetics.streamlord.core.domain.DatastarStream\n" +
                "typealias Ds = DatastarStream\ninterface Mine : DatastarStream\n",
        )
        File(dir, "Wrapped.kt").writeText(
            "package pWrapped\n$ours\nimport wrap.*\n" +
                "fun f(a: Ds, b: Mine, q: String) { a.executeScript(\"go('\$q')\"); b.executeScript(\"go('\$q')\") }\n" +
                "fun <T : DatastarStream> g(c: T, q: String) = c.executeScript(\"go('\$q')\")\n",
        )
        // Functions of the code's own that only share a name with Kotlin's, or take it by an alias.
        File(dir, "Mine.kt").writeText(
            "package pMine\n$ours\nimport kotlin.collections.fold as forEach\n" +
                "var said = \"\"\ninfix fun String.to(o: String) = Pair(said, said)\noperator fun List<String>.get(key: String) = key\n" +
                "operator fun Lazy<String>.getValue(t: Any?, p: kotlin.reflect.KProperty<*>): String = said\n" +
                "val lazily by lazy { \"a\" }\n" +
                "fun f(s: DatastarStream, q: String) {\n" +
                "    s.executeScript(\"go('\${listOf(\"a\")[q]}')\")\n" +
                "    said = q; val m = mapOf(\"k\" to \"v\"); for ((k, v) in m) s.executeScript(\"go('\$k')\")\n" +
                "    listOf(\"a\").forEach(q) { acc, _ -> s.executeScript(\"go('\$acc')\"); acc }\n" +
                "    s.executeScript(\"go('\$lazily')\")\n}\n",
        )
        val sent =
            """
            s.executeScript("run('${'$'}q')")
            s.executeScript("x = '</script>'")
            driver.executeScript("say('${'$'}q')")
            """.trimIndent()
        page("Official", official, "ServerSentEventGenerator", sent)
        // What Streamlord refuses and escapes is not said of the SDK's call where the file imports Streamlord too: it is the SDK's.
        page("Both", "$official\n$ours", "ServerSentEventGenerator", sent)
        val told =
            inSession(dir, classPath("kotlin-stdlib")) { _, files ->
                listOf("Own", "Outside", "Official", "Both", "Mine", "Wrapped").associateWith { name ->
                    told(
                        files.single {
                            it.name ==
                                "$name.kt"
                        },
                    )
                }
            }
        assertEquals(emptyList(), told["Own"])
        assertEquals(
            listOf("$unsafe \$label", "$unsafe \${hero.name}", "$unsafe \$q") +
                listOf("Conf.changed", "Conf.read", "Theme().name", "Theme().fixed").map { "$unsafe \${$it}" } +
                listOf("it", "it", "it", "k", "it", "u", "t", "y", "it").map { "$unsafe \$$it" },
            told["Outside"],
        )
        assertEquals(listOf("$unsafe \$q"), told["Official"])
        assertEquals(listOf("$unsafe \$q"), told["Both"])
        val mine = listOf("\${listOf(\"a\")[q]}", "\$k", "\$acc", "\$lazily")
        assertEquals(mine.map { "$unsafe $it" }, told["Mine"])
        assertEquals(List(3) { "$unsafe \$q" }, told["Wrapped"])
    }

    /** The codes of what is said of [file], each with the text it stands on. */
    private fun told(file: KtFile): List<String> {
        val source =
            Source(
                file.text,
                SourceLanguage.KOTLIN,
                modules = Modules.known(core = true, htmlDsl = false),
                foreign = { _, at -> analyze(file) { contextOf<KaSession>().foreign(file, at) } },
                official = { at -> analyze(file) { contextOf<KaSession>().whose(file, at) } == Whose.OFFICIAL },
            )
        val answers = Analyzer().answered(source) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
        return Analyzer()
            .analyzeKotlin(source.copy(valueAnswer = { start, end -> answers[start to end] }))
            .sortedBy { it.start }
            .map { "${it.code.id} ${file.text.substring(it.start, it.end)}" }
    }
}
