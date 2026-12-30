package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The program as a build runs it: a process of its own, by what it prints, what it writes and how it ends. */
class CheckTest {
    private val project = createTempDirectory("check").toFile().canonicalFile

    private class Ran(
        val exit: Int,
        val out: String,
        val err: String,
    )

    private val libraries: String = System.getProperty("checked")

    private fun write(
        path: String,
        text: String,
    ) = project.resolve(path).apply { parentFile.mkdirs() }.writeText(text)

    private fun run(vararg arguments: String): Ran {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val command =
            listOf(java, "-Xmx512m", "-cp", System.getProperty("program"), "no.sobernetics.streamlord.check.Check")
        val out = project.resolve("out.txt")
        val err = project.resolve("err.txt")
        val process =
            ProcessBuilder(command + arguments)
                .directory(project)
                .redirectOutput(out)
                .redirectError(err)
                .start()
        return Ran(process.waitFor(), out.readText(), err.readText())
    }

    private fun check(vararg arguments: String) = run("--source", "src/main/kotlin", "--classpath", libraries, *arguments)

    @AfterTest
    fun clean() {
        project.deleteRecursively()
    }

    private val dsl = "import no.sobernetics.streamlord.html.dataOnClick\nimport kotlinx.html.BUTTON\n"

    private val rows = "package shop\ndata class Row(val count: Int, val label: String)\nfun rows(): List<Row> = emptyList()\n"

    @Test
    fun `a component library's marked helpers pass, and what they are given from outside does not`() {
        write(
            "src/main/kotlin/kit/Widget.kt",
            """
            package kit
            import no.sobernetics.streamlord.html.*
            import kotlinx.html.*
            class Widget(private val id: String, private val url: String) {
                @DatastarExpression
                val busy = signal("loading_" + id)
                @DatastarExpression
                fun load(@DatastarExpression vararg updates: String): String = loadFrom(url, *updates)
                @DatastarExpression
                fun loadFrom(part: String, @DatastarExpression vararg updates: String): String =
                    statements(*updates, set("loading_" + id, true), get(part))
            }
            fun FlowContent.runOnce(@DatastarExpression expression: String) { div { dataInit(expression) } }
            """.trimIndent(),
        )
        val page =
            "package page\nimport kit.*\nimport no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
                "fun FlowContent.page(w: Widget, name: String) {\n    div { dataAttr(\"aria-busy\", w.busy + \" ? 'true' : 'false'\") }\n" +
                "    button { dataOnClick(w.load(set(\"page\", 1))) }\n    runOnce(w.load())\n"
        write("src/main/kotlin/page/Page.kt", "$page}\n")
        val ran = check()
        assertEquals(0, ran.exit, ran.out + ran.err)
        write("src/main/kotlin/page/Page.kt", "$page    runOnce(name)\n    span { dataText(name) }\n    runOnce(w.load(name))\n}\n")
        val outside = check()
        assertEquals(1, outside.exit, outside.out)
        assertEquals(
            listOf("9:13", "10:21", "11:20"),
            Regex("""Page\.kt:(\d+:\d+): warning""").findAll(outside.out).map { it.groupValues[1] }.toList(),
        )
    }

    @Test
    fun `a value is judged by the type it has in another file`() {
        write("src/main/kotlin/shop/Rows.kt", rows)
        write(
            "src/main/kotlin/page/Page.kt",
            "package page\nimport shop.rows\n" +
                "fun kotlinx.html.HTMLTag.f() { attributes[\"data-on:click\"] = \"go(${'$'}{rows().first().count}, '${'$'}{rows().first().label}')\" }\n",
        )
        val ran = check()
        assertEquals(1, ran.exit, ran.err)
        val found = ran.out.trim().lines()
        assertEquals(2, found.size, ran.out)
        assertEquals("1 finding", found[0])
        assertContains(
            found[1],
            Regex("""^src/main/kotlin/page/Page\.kt:3:\d+: warning: .*rows\(\)\.first\(\)\.label.*\[unsafe-interpolation]"""),
        )
    }

    @Test
    fun `an expression handed whole to the DSL fails the check, unless its type shows it is the author's own`() {
        write("src/main/kotlin/shop/Labels.kt", "package shop\nobject Labels { val greeting = \"'Hello'\" }\n")
        write(
            "src/main/kotlin/page/Page.kt",
            "package page\nimport no.sobernetics.streamlord.html.dataText\nimport shop.Labels\n" +
                "fun kotlinx.html.HTMLTag.f(userName: String) {\n    dataText(Labels.greeting)\n    dataText(userName)\n}\n",
        )
        val ran = check()
        assertEquals(1, ran.exit, ran.err)
        val found = ran.out.trim().lines()
        assertEquals(2, found.size, ran.out)
        assertContains(found[1], Regex("""^src/main/kotlin/page/Page\.kt:6:14: warning: .*`userName`.*\[value-as-expression]"""))
    }

    @Test
    fun `a page written from the documentation's examples, with Ktor's routing imported by name, passes the check`() {
        write(
            "src/main/kotlin/page/Page.kt",
            "package page\nimport io.ktor.server.routing.get\nimport io.ktor.server.routing.post\n" +
                "import io.ktor.server.routing.Route\nimport io.ktor.server.response.respondText\n" +
                "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n\n" +
                "fun Route.pages() {\n    get(\"/\") { call.respondText(\"ok\") }\n" +
                "    post(\"/orders/archive\") { call.respondText(\"ok\") }\n}\n\n" +
                "fun FlowContent.page(name: String) {\n" +
                "    button {\n        dataIndicator(\"orders._archiving\")\n        dataOnClick(post(\"/orders/archive\"))\n" +
                "        +\"Archive\"\n    }\n" +
                "    p {\n        hidden = true\n        dataAttr(\"hidden\", \"!\" + signal(\"orders._archiving\"))\n    }\n" +
                "    span { dataShow(signal(\"heads\") + \" > 0\") }\n" +
                "    button { dataOnClick(get(\"/x\")) }\n" +
                "    button {\n        dataOnClick(\n            statements(\n                set(\"title\", \"Ride out\"),\n" +
                "                increment(\"reward\"),\n                toggle(\"open\"),\n            ),\n        )\n    }\n" +
                "    button {\n        attributes[\"data-name\"] = name\n        dataOnClick(\$\$\"\$hero = el.dataset.name\")\n    }\n" +
                "}\n",
        )
        val ran = check()
        assertEquals(0, ran.exit, ran.out + ran.err)
        assertEquals("", ran.out.trim())
    }

    @Test
    fun `a template tag in an attribute Datastar runs fails the check, and the tag in an attribute of its own does not`() {
        write("src/main/kotlin/page/Page.kt", "package page\nfun f() = 1\n")
        write(
            "src/main/resources/templates/card.peb",
            "<span data-text=\"'{{ name }}'\"></span>\n<span data-value=\"{{ name }}\" data-text=\"el.dataset.value\"></span>\n",
        )
        val ran = check("--resources", "src/main/resources")
        assertEquals(1, ran.exit, ran.err)
        val found = ran.out.trim().lines()
        assertEquals(2, found.size, ran.out)
        val tag = Regex("""^src/main/resources/templates/card\.peb:1:19: warning: .*`\{\{ name }}`.*\[value-as-expression]""")
        assertContains(found[1], tag)
    }

    @Test
    fun `a suppress comment before the first tag of a template silences the inspection it names there, as in IntelliJ`() {
        write("src/main/kotlin/page/Page.kt", "package page\nfun f() = 1\n")
        write(
            "src/main/resources/templates/row.peb",
            "<!--suppress KotlinInterpolationInspection -->\n<tr><td data-on:click=\"@delete('/rows/{{ id }}')\"></td></tr>\n",
        )
        val ran = check("--resources", "src/main/resources")
        assertEquals(0, ran.exit, ran.out + ran.err)
    }

    @Test
    fun `a stray template end in a partial is a warning that fails nothing, and a suppress comment silences it`() {
        write("src/main/kotlin/page/Page.kt", "package page\nfun f() = 1\n")
        write("src/main/resources/templates/footer.peb", "<p>Bye</p>\n</div>\n</template>\n")
        val ran = check("--resources", "src/main/resources", "--report", "build/reports/streamlord.txt")
        assertEquals(0, ran.exit, ran.out + ran.err)
        val report = project.resolve("build/reports/streamlord.txt").readLines()
        assertEquals(1, report.size, report.toString())
        val line = Regex("""^src/main/resources/templates/footer\.peb:3:1: warning: This </template> .*\[stray-template-end]$""")
        assertContains(report[0], line)

        write("src/main/resources/templates/footer.peb", "<p>Bye</p>\n</div>\n<!--suppress StreamlordMarkupInspection -->\n</template>\n")
        val silenced = check("--resources", "src/main/resources", "--report", "build/reports/streamlord.txt")
        assertEquals(0, silenced.exit, silenced.out + silenced.err)
        assertEquals(emptyList(), project.resolve("build/reports/streamlord.txt").readLines())
    }

    @Test
    fun `an error fails the check, and the report holds what does not fail it too`() {
        // A signal read with a hyphen, a warning that fails nothing, and an expression that stops short.
        write(
            "src/main/kotlin/Page.kt",
            "fun kotlinx.html.HTMLTag.f() { attributes[\"data-text\"] = \"\\${'$'}my-name\" }\n" +
                "fun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n",
        )
        val ran = check("--report", "build/reports/streamlord.txt")
        assertEquals(1, ran.exit, ran.err)
        assertEquals(
            2,
            ran.out
                .trim()
                .lines()
                .size,
            ran.out,
        )
        val report = project.resolve("build/reports/streamlord.txt").readLines()
        assertEquals(listOf("1", "2"), report.map { it.split(":")[1] })
    }

    @Test
    fun `Kotlin code the walk of the folders passes over ends the check with 2`() {
        write("code/app/resources/A.kt", "package app.resources\nfun a() = 1\n")
        write("code/resources/B.kt", "package resources\nfun b() = 1\n")
        write("code/out/C.kt", "package out\nfun kotlinx.html.HTMLTag.c() { attributes[\"data-text\"] = \"1 +\" }\n")
        val ran = run("--source", "code", "--classpath", libraries)
        assertEquals(2, ran.exit, ran.out + ran.err)
        assertContains(ran.err, "C.kt")
    }

    @Test
    fun `an annotation silences the messages of what it stands on, by the name IntelliJ knows them by`() {
        val suppress = "@Suppress(\"KotlinInterpolationInspection\")"
        val click = "dataOnClick(\"go('${'$'}q')\")"
        write(
            "src/main/kotlin/Page.kt",
            dsl + "fun BUTTON.a(q: String) = $click\n$suppress\nfun BUTTON.b(q: String) = $click\n" +
                "$suppress\nclass C(val q: String) { fun BUTTON.c() = $click }\n" +
                "fun BUTTON.d(q: String) {\n    $suppress\n    $click\n    $click\n}\n" +
                "$suppress\nfun kotlinx.html.HTMLTag.e() { attributes[\"data-text\"] = \"1 +\" }\n" +
                "@Suppress(\"unused\", \"DatastarExpressionInspection\")\nfun kotlinx.html.HTMLTag.f() { attributes[\"data-text\"] = \"1 +\" }\n",
        )
        write("src/main/kotlin/Whole.kt", "@file:Suppress(\"KotlinInterpolationInspection\")\n\n${dsl}fun BUTTON.g(q: String) = $click\n")
        val ran = check("--report", "report.txt")
        val found =
            project
                .resolve("report.txt")
                .readLines()
                .map {
                    it
                        .substringAfterLast('/')
                        .split(":")
                        .take(2)
                        .joinToString(":")
                }
        assertEquals(listOf("Page.kt:3", "Page.kt:11", "Page.kt:14"), found, ran.out + ran.err)
        assertEquals(1, ran.exit)
    }

    @Test
    fun `an annotation the text alone cannot place is placed by Kotlin's tree`() {
        val suppress = "@Suppress(\"KotlinInterpolationInspection\")"
        write(
            "src/main/kotlin/Page.kt",
            dsl + "fun BUTTON.a(q: String, rows: List<Int>) {\n    for (r in rows) $suppress dataOnClick(\"go('${'$'}q')\")\n" +
                "    dataOnClick(\"go('${'$'}q', 2)\")\n}\n" +
                "fun BUTTON.b(q: String) = listOf($suppress dataOnClick(\"go('${'$'}q')\"), dataOnClick(\"go(1, '${'$'}q')\"))\n",
        )
        val ran = check("--report", "report.txt")
        val found = project.resolve("report.txt").readLines().map { it.split(":").take(3).joinToString(":") }
        val bold = { line: Int ->
            "src/main/kotlin/Page.kt:$line:" +
                (project.resolve("src/main/kotlin/Page.kt").readLines()[line - 1].lastIndexOf("${'$'}q") + 1)
        }
        assertEquals(listOf(bold(5), bold(7)), found, ran.out + ran.err)
    }

    @Test
    fun `a file with a byte order mark or the line ends of Windows is answered as any other`() {
        write("src/main/kotlin/shop/Rows.kt", rows)
        val page =
            "package page%s\nimport shop.rows\n" +
                "fun kotlinx.html.HTMLTag.f() { attributes[\"data-on:click\"] = \"go(${'$'}{rows().first().count})\" }\n"
        write("src/main/kotlin/page/Crlf.kt", page.format("1").replace("\n", "\r\n"))
        write("src/main/kotlin/page/Bom.kt", "\uFEFF" + page.format("2"))
        val ran = check("--report", "report.txt")
        assertEquals("", project.resolve("report.txt").readText(), ran.err)
    }

    @Test
    fun `a call that only shares a name with one of Streamlord's is none of it`() {
        write(
            "src/main/kotlin/Mail.kt",
            "class Mail { fun patchElements(text: String) {} }\nclass Row(val name: String)\n" +
                "fun f(m: Mail, r: Row) { m.patchElements(\"Hi ${'$'}{r.name}\") }\n",
        )
        val ran = check()
        assertEquals("", ran.out)
        assertEquals(0, ran.exit, ran.err)
    }

    @Test
    fun `a script sent by a class that overrides Streamlord's executeScript is judged as Streamlord's`() {
        write(
            "src/main/kotlin/Logged.kt",
            "import no.sobernetics.streamlord.core.port.driving.DatastarStream\nabstract class Logged : DatastarStream {\n" +
                "    override suspend fun executeScript(script: String, autoRemove: Boolean, attributes: Map<String, String>, " +
                "eventId: String?, retry: kotlin.time.Duration?) {}\n}\n" +
                "suspend fun f(s: Logged, q: String) = s.executeScript(\"go('${'$'}q')\")\n",
        )
        val found = check().out.trim().lines()
        assertEquals(2, found.size, found.joinToString("\n"))
        assertContains(found[1], Regex("""^src/main/kotlin/Logged\.kt:5:\d+: warning: .*JsonWriter.*\[unsafe-interpolation]"""))
    }

    @Test
    fun `a signal's text in a script sent inside respondDatastar fails the check, as one sent on a stream does`() {
        write(
            "src/main/kotlin/app/Routes.kt",
            "package app\nimport io.ktor.server.application.Application\nimport io.ktor.server.routing.post\n" +
                "import io.ktor.server.routing.routing\nimport no.sobernetics.streamlord.ktor.readSignals\n" +
                "import no.sobernetics.streamlord.ktor.respondDatastar\n" +
                "import no.sobernetics.streamlord.core.port.driving.DatastarStream\n\n" +
                "fun Application.routes() {\n    routing {\n        post(\"/quests\") {\n" +
                "            val title = call.readSignals().string(\"title\").orEmpty().trim()\n" +
                "            call.respondDatastar {\n                executeScript(\"say('Hi ${'$'}title')\")\n            }\n" +
                "        }\n    }\n}\n\n" +
                "suspend fun DatastarStream.greet(name: String) {\n    executeScript(\"say('Hi ${'$'}name')\")\n}\n",
        )
        val ran = check()
        val found = ran.out.trim().lines()
        assertEquals(3, found.size, ran.out + ran.err)
        val routes = """^src/main/kotlin/app/Routes\.kt"""
        assertContains(found[1], Regex("""$routes:14:\d+: warning: Write \${'$'}title with JsonWriter.*\[unsafe-interpolation]"""))
        assertContains(found[2], Regex("""$routes:21:\d+: warning: Write \${'$'}name with JsonWriter.*\[unsafe-interpolation]"""))
        assertEquals(1, ran.exit, ran.err)
    }

    @Test
    fun `a script the official SDK sends is given its advice where the file imports neither library`() {
        write(
            "src/main/kotlin/dev/datastar/kotlin/sdk/ServerSentEventGenerator.kt",
            "package dev.datastar.kotlin.sdk\nclass ServerSentEventGenerator { fun executeScript(script: String) {} }\n",
        )
        write(
            "src/main/kotlin/own/Gen.kt",
            "package own\nimport dev.datastar.kotlin.sdk.ServerSentEventGenerator\nfun gen() = ServerSentEventGenerator()\n",
        )
        write("src/main/kotlin/page/Page.kt", "package page\nimport own.gen\nfun f(q: String) = gen().executeScript(\"go('${'$'}q')\")\n")
        val found = check().out.trim().lines()
        assertEquals(2, found.size, found.joinToString("\n"))
        assertContains(found[1], Regex("""^src/main/kotlin/page/Page\.kt:3:\d+: warning: Put .* in a signal .*\[unsafe-interpolation]"""))
    }

    @Test
    fun `a script held whole in a val is read where Kotlin finds the val`() {
        write("src/main/kotlin/shop/Rows.kt", rows)
        write(
            "src/main/kotlin/Page.kt",
            "import no.sobernetics.streamlord.core.port.driving.DatastarStream\nimport shop.Row\n" +
                "suspend fun f(s: DatastarStream, q: String, r: Row) {\n    val script = \"go('${'$'}{r.label}', ${'$'}{r.count})\"\n" +
                "    s.executeScript(script)\n    val format = \"go('%s')\".format(q)\n    s.executeScript(format)\n" +
                "    val raw =\n        \"\"\"\n        box.value = '${'$'}q'\n        \"\"\".trimIndent()\n    s.executeScript(raw)\n}\n",
        )
        val found = check().out.trim().lines()
        assertEquals(4, found.size, found.joinToString("\n"))
        assertContains(found[1], Regex("""^src/main/kotlin/Page\.kt:4:23: warning: .*r\.label.*\[unsafe-interpolation]"""))
        assertContains(found[2], Regex("""^src/main/kotlin/Page\.kt:6:36: warning: .*\[unsafe-interpolation]"""))
        assertContains(found[3], Regex("""^src/main/kotlin/Page\.kt:10:22: warning: Write \${'$'}q .*\[unsafe-interpolation]"""))
    }

    @Test
    fun `a script the official SDK sends is given its advice in a file that imports Streamlord too`() {
        write(
            "src/main/kotlin/dev/datastar/kotlin/sdk/blocking/ServerSentEventGenerator.kt",
            "package dev.datastar.kotlin.sdk.blocking\nenum class Mode { OUTER, INNER }\nclass ServerSentEventGenerator {\n" +
                "    fun executeScript(script: String) {}\n    fun patchElements(elements: String, mode: Mode = Mode.OUTER) {}\n}\n",
        )
        // Streamlord's patchElements refuses this mode without a selector; the SDK's is not judged by Streamlord's rules.
        write(
            "src/main/kotlin/pages/Mixed.kt",
            "package pages\nimport dev.datastar.kotlin.sdk.blocking.*\n" +
                "import no.sobernetics.streamlord.core.port.driving.DatastarStream\n" +
                "fun official(g: ServerSentEventGenerator, q: String) = g.executeScript(\"go('${'$'}q')\")\n" +
                "fun markup(sse: () -> ServerSentEventGenerator) = sse().patchElements(\"<p>Hi</p>\", mode = Mode.INNER)\n" +
                "suspend fun ours(s: DatastarStream, q: String) = s.executeScript(\"go('${'$'}q')\")\n",
        )
        val found = check().out.trim().lines()
        assertEquals(3, found.size, found.joinToString("\n"))
        val mixed = """^src/main/kotlin/pages/Mixed\.kt"""
        assertContains(found[1], Regex("""$mixed:4:\d+: warning: Put \${'$'}q in a signal .*\[unsafe-interpolation]"""))
        assertContains(found[2], Regex("""$mixed:6:\d+: warning: Write \${'$'}q with JsonWriter.*\[unsafe-interpolation]"""))
    }

    @Test
    fun `generated code is resolved and not judged, and folders that are not there are passed over`() {
        write(
            "build/generated/Gen.kt",
            "package gen\nfun count(): Int = 1\nfun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n",
        )
        write("src/main/kotlin/Page.kt", "fun kotlinx.html.HTMLTag.f() { attributes[\"data-on:click\"] = \"go(${'$'}{gen.count()})\" }\n")
        val ran = check("--resolve", "build/generated", "--source", "src/main/resources", "--report", "report.txt")
        assertEquals(0, ran.exit, ran.out + ran.err)
        assertEquals("", project.resolve("report.txt").readText())
    }

    @Test
    fun `markup in the resources is judged with the Kotlin that reads its signals`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/resources/templates/page.html", "<button data-on:click=\"1 +\">x</button>\n")
        val ran = check("--source", "src/main/resources")
        assertEquals(1, ran.exit, ran.err)
        assertContains(ran.out, "src/main/resources/templates/page.html:1:")
    }

    @Test
    fun `the arguments may stand in a file, one to a line`() {
        write("src/main/kotlin/Page.kt", "fun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n")
        write("args.txt", "--source\nsrc/main/kotlin\n--classpath\n$libraries\n")
        assertEquals(1, run("@args.txt").exit)
    }

    @Test
    fun `a call of the DSL is judged where the module has it, and not where it has nothing of Streamlord`() {
        write(
            "src/main/kotlin/Page.kt",
            "import no.sobernetics.streamlord.html.dataOnClick\nimport kotlinx.html.BUTTON\n" +
                "fun BUTTON.f() { dataOnClick(\"1 +\") }\n",
        )
        assertContains(check().out, "[expression-syntax]")
        write("src/main/kotlin/Page.kt", "fun dataOnClick(s: String) = s\nfun f() = dataOnClick(\"1 +\")\n")
        val without = libraries.split(File.pathSeparator).filter { "streamlord" !in it }.joinToString(File.pathSeparator)
        val ran = run("--source", "src/main/kotlin", "--classpath", without)
        assertEquals(0, ran.exit, ran.out + ran.err)
    }

    @Test
    fun `a package named as build output is checked, and markup below such a folder of the resources is not`() {
        val mistake = "fun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n"
        write("src/main/kotlin/com/acme/adapter/out/Page.kt", "package com.acme.adapter.out\n$mistake")
        write("src/main/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val found =
            check("--source", "src/main/resources")
                .out
                .trim()
                .lines()
                .drop(1)
        assertEquals(
            listOf("src/main/kotlin/com/acme/adapter/out/Page.kt:2:"),
            found.map {
                it.substring(
                    0,
                    it.indexOf(':', it.indexOf(':') + 1) + 1,
                )
            },
        )
    }

    @Test
    fun `a Kotlin file the build leaves out makes no code folder of the resources it lies among`() {
        write("src/main/kotlin/Page.kt", "fun ok() = 1\n")
        write("src/main/resources/samples/Show.kt", "import com.acme.Missing\nfun show(q: String) = q.length\n")
        write("src/main/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val ran = check("--source", "src/main/resources", "--exclude", "src/main/resources/samples/Show.kt")
        assertEquals(0, ran.exit, ran.out + ran.err)
    }

    @Test
    fun `a signal of generated code is known, and Java beside the Kotlin is resolved`() {
        write("build/generated/Gen.kt", "fun kotlinx.html.HTMLTag.start() { attributes[\"data-signals:query\"] = \"0\" }\n")
        write("src/main/java/shop/Shop.java", "package shop;\npublic class Shop { public int getStaff() { return 2; } }\n")
        write(
            "src/main/kotlin/Page.kt",
            "fun kotlinx.html.HTMLTag.f(s: shop.Shop) { attributes[\"data-text\"] = \"\\${'$'}query + ${'$'}{s.staff}\" }\n",
        )
        val ran = check("--resolve", "build/generated", "--resolve", "src/main/java", "--report", "report.txt")
        assertEquals("", project.resolve("report.txt").readText(), ran.err)
    }

    @Test
    fun `a file Kotlin did not read is judged by its text, and the check does not pass`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/kotlin/Shout.KT", "fun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n")
        val ran = check()
        assertEquals(2, ran.exit, ran.err)
        assertContains(ran.out, "Shout.KT:1:")
        assertContains(ran.err, "Shout.KT")
    }

    @Test
    fun `an import that names nothing proves that the check is given too little`() {
        val whole =
            mapOf(
                "Html" to "import no.sobernetics.streamlord.html.dataOnClick",
                "Star" to "import kotlinx.html.*",
                "Own" to "import lib.Row",
            )
        for ((name, import) in whole) {
            write("src/main/kotlin/Page.kt", "$import\nfun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n")
            val left = libraries.split(File.pathSeparator).filter { "html" !in File(it).name }.joinToString(File.pathSeparator)
            val ran = run("--source", "src/main/kotlin", "--classpath", left)
            assertEquals(2, ran.exit, name + ran.out + ran.err)
            assertContains(ran.err, import.removePrefix("import "))
            assertContains(ran.out, "[expression-syntax]")
        }
        // Of every kind an import may have, where what it names is there.
        write(
            "src/main/java/j/Outer.java",
            "package j;\npublic class Outer { public static int count() { return 1; } public static class In {} public enum E { A } }\n",
        )
        write(
            "src/main/kotlin/Page.kt",
            "import j.Outer.In\nimport j.Outer.E.A\nimport j.Outer.count\nimport j.Outer.*\nimport kotlin.collections.map as each\n" +
                "import kotlin.math.PI\nimport java.util.Map.Entry\nimport kotlinx.html.*\nimport own.Names.first\nimport own.Alias\nimport kotlin.Int.Companion.MAX_VALUE\n",
        )
        write("src/main/kotlin/own/Names.kt", "package own\nobject Names { val first = 1 }\ntypealias Alias = String\n")
        val ran = check("--resolve", "src/main/java")
        assertEquals(0, ran.exit, ran.err)
        assertEquals("", ran.err)
    }

    @Test
    fun `a file too deep for Kotlin's analysis or of another encoding stops no other file's findings`() {
        write("src/main/kotlin/Page.kt", "fun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n")
        write("src/main/kotlin/Deep.kt", "fun deep(q: String) = q + " + "q + ".repeat(1800) + "q\n")
        val deep = check()
        assertContains(deep.out, "Page.kt:1:", message = deep.err)
        project.resolve("src/main/kotlin/Wide.kt").writeText("val x = 1\n", Charsets.UTF_16)
        val wide = check()
        assertEquals(2, wide.exit)
        assertContains(wide.err, "Wide.kt")
        assertContains(wide.out, "Page.kt:1:")
    }

    @Test
    fun `a source set or a project may be given whole, its build output apart`() {
        write(
            "src/main/kotlin/com/acme/out/Page.kt",
            "package com.acme.out\nfun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n",
        )
        write("src/main/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        write("build/generated/x.html", "<b data-text='1 +'></b>\n")
        for (root in listOf("src/main", "src", ".")) {
            val ran = run("--source", root, "--classpath", libraries)
            assertEquals(
                listOf("1 finding", "src/main/kotlin/com/acme/out/Page.kt"),
                ran.out
                    .trim()
                    .lines()
                    .map { it.substringBefore(':') },
                root + ran.err,
            )
        }
    }

    @Test
    fun `a folder the build names as code or as resources is read as that, whatever the folders in it are named`() {
        write("src/shop/build/Page.kt", "package shop.build\nfun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n")
        write("src/shop/resources/Other.kt", "package shop.resources\nval x = 1\n")
        write("pages/kotlin/page.html", "<b data-text='2 +'></b>\n")
        write("pages/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val ran = run("--code", "src", "--resources", "pages", "--classpath", libraries)
        assertEquals(
            listOf("2 findings", "src/shop/build/Page.kt", "pages/kotlin/page.html"),
            ran.out
                .trim()
                .lines()
                .map { it.substringBefore(':') },
            ran.err,
        )
        assertEquals(1, ran.exit, ran.err)
    }

    @Test
    fun `a package named as a folder of a project changes nothing of how a source folder is read`() {
        write("src/main/kotlin/resources/R.kt", "package resources\nval x = 1\n")
        write("src/main/kotlin/web/java/J.kt", "package web.java\nval y = 1\n")
        write(
            "src/main/kotlin/adapter/out/Page.kt",
            "package adapter.out\nfun kotlinx.html.HTMLTag.g() { attributes[\"data-text\"] = \"1 +\" }\n",
        )
        val ran = check()
        assertContains(ran.out, "src/main/kotlin/adapter/out/Page.kt:2:", message = ran.err)
    }

    @Test
    fun `a file the build leaves out is neither resolved nor judged`() {
        write("src/main/kotlin/Page.kt", "val x = same()\nfun same() = 1\n")
        write("src/main/kotlin/Later.kt", "import io.later.Api\nfun kotlinx.html.HTMLTag.same() { attributes[\"data-text\"] = \"1 +\" }\n")
        assertEquals(2, check().exit)
        val ran = check("--exclude", "src/main/kotlin/Later.kt")
        assertEquals(0, ran.exit, ran.out + ran.err)
        assertEquals("", ran.err)
    }

    @Test
    fun `an import of what a compiler plugin adds to a class of the code is no missing one`() {
        write("src/main/java/j/Lombok.java", "package j;\npublic class Lombok {}\n")
        write("src/main/kotlin/ser/Row.kt", "package ser\nclass Row\ndata object Only\n")
        write(
            "src/main/kotlin/Page.kt",
            "import ser.Row.Companion.serializer\nimport ser.Only.serializer as only\nimport j.Lombok.builder\n",
        )
        val ran = check("--resolve", "src/main/java")
        assertEquals(0, ran.exit, ran.err)
    }

    @Test
    fun `another prefix than data- is read, and a report that cannot be written hides no finding`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/resources/templates/page.html", "<b sl-text='1 +' data-text='2 +'></b>\n")
        val prefixed = check("--source", "src/main/resources", "--prefix", "sl-").out
        assertContains(prefixed, "page.html:1:")
        assertEquals(1, prefixed.lines().count { "[expression-syntax]" in it })
        project.resolve("file").writeText("")
        val ran = check("--source", "src/main/resources", "--report", "file/report.txt")
        assertEquals(2, ran.exit)
        assertContains(ran.out, "page.html:1:")
    }

    @Test
    fun `a check that cannot run ends with 2 and never passes`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("empty.txt", "--source\nsrc/main/kotlin\n--classpath\n\n--report\nreport.txt\n")
        val source = arrayOf("--source", "src/main/kotlin")
        for (arguments in listOf(
            arrayOf("--source", "src/nowhere", "--classpath", libraries),
            arrayOf(*source, "--classpath", libraries + File.pathSeparator + "nowhere.jar"),
            // The DSL without core, which it cannot be used without.
            arrayOf(
                *source,
                "--classpath",
                libraries.split(File.pathSeparator).filter { "streamlord-core" !in it }.joinToString(File.pathSeparator),
            ),
            // Without Kotlin's own library no type is known, and without one no call is Streamlord's.
            source,
            arrayOf(*source, "--classpath", "nowhere/classes"),
            arrayOf("@empty.txt"),
            arrayOf(*source, "--classpath", libraries, "--report", "--prefix"),
            arrayOf(*source, "--classpath", libraries, "--prefix", "data"),
            arrayOf(*source, "--classpath", libraries, "--source", "src/main"),
            arrayOf("--sauce", "src/main/kotlin"),
            arrayOf("--source"),
            arrayOf(),
        )) {
            val ran = run(*arguments)
            assertEquals(2, ran.exit, arguments.joinToString(" ").take(200) + "\n" + ran.out + ran.err)
            assertEquals("", ran.out)
            assertTrue(ran.err.startsWith("streamlord-check"), ran.err)
        }
    }

    /** A Kotlin page with a space after an action, whose fix is the one right answer, and the dollar trap, whose fix is a choice. */
    private val mixed =
        dsl +
            "fun BUTTON.a() = dataOnClick(\"@get ('/rides')\")\n" +
            "fun BUTTON.b(count: Int) = dataOnClick(\"${'$'}count++\")\n" +
            "fun kotlinx.html.HTMLTag.c() { attributes[\"data-text\"] = \"\\${'$'}my-name\" }\n"

    @Test
    fun `every finding is written as JSON, one object to a line, with its fixes as edits`() {
        write("src/main/kotlin/Page.kt", mixed)
        val ran = check("--report", "report.txt", "--json", "build/streamlord.jsonl")
        assertEquals(1, ran.exit, ran.out + ran.err)
        val lines = project.resolve("build/streamlord.jsonl").readLines()
        val found = lines.map { JsonParser.parseObject(it) }
        assertEquals(listOf("action-space", "kotlin-interpolation", "signal-kebab"), found.map { it.string("code") })
        assertEquals(project.resolve("report.txt").readLines().size, lines.size)
        val space = found[0]
        assertEquals("error", space.string("severity"))
        assertEquals(true, space.boolean("fails"))
        assertEquals("src/main/kotlin/Page.kt", space.string("file"))
        assertEquals("https://streamlord.sobernetics.no/messages/#action-space", space.string("link"))
        assertEquals(false, space.boolean("fixed"))
        val line = mixed.lines()[2]
        val at = line.indexOf(" (") + 1
        assertEquals(listOf(3, 3), listOf(space.int("line"), space.int("endLine")))
        // The finding marks the action and the space, and its fix removes the space.
        assertEquals(line.indexOf("@get") + 1, space.int("column"))
        assertEquals(at + 1, space.int("endColumn"))
        val fix = space.array("fixes")!!.single() as JsonObject
        assertEquals("Remove the space", fix.string("title"))
        assertEquals(true, fix.boolean("certain"))
        val edit = fix.array("edits")!!.single() as JsonObject
        assertEquals(listOf(3, at, 3, at + 1), listOf("line", "column", "endLine", "endColumn").map { edit.int(it) })
        assertEquals("", edit.string("text"))
        val trap = found[1]
        assertTrue(trap.array("fixes")!!.size > 1, trap.toString())
        assertTrue(trap.array("fixes")!!.all { (it as JsonObject).boolean("certain") == false }, trap.toString())
        assertEquals(listOf(true, false), listOf(trap, found[2]).map { it.boolean("fails") })
        assertEquals(
            found.map {
                it.string("message")
            },
            project.resolve("report.txt").readLines().map { it.substringAfter(": ").substringAfter(": ").substringBeforeLast(" [") },
        )
    }

    @Test
    fun `--fix makes the fix that is the one right answer, and prints and leaves a choice`() {
        write("src/main/kotlin/Page.kt", mixed.replace("\n", "\r\n"))
        val ran = check("--fix", "--json", "found.jsonl")
        assertEquals(1, ran.exit, ran.out + ran.err)
        val out = ran.out.trim().lines()
        assertEquals("src/main/kotlin/Page.kt:3:${mixed.lines()[2].indexOf("@get") + 1}: fixed: Remove the space [action-space]", out[0])
        assertEquals("1 finding", out[1])
        assertContains(out[2], "[kotlin-interpolation]")
        assertTrue(out.drop(3).isNotEmpty() && out.drop(3).all { it.startsWith("  fix, yours to choose: ") }, ran.out)
        assertContains(ran.out, "  fix, yours to choose: Use increment(\"count\")")
        val fixed = mixed.replace("@get ('/rides')", "@get('/rides')").replace("\n", "\r\n")
        assertEquals(fixed, project.resolve("src/main/kotlin/Page.kt").readText())
        val json = project.resolve("found.jsonl").readLines().map { JsonParser.parseObject(it) }
        assertEquals(listOf(true, false, false), json.map { it.boolean("fixed") })

        // What is left is the choice, and a second run changes nothing.
        val again = check("--fix")
        assertEquals(1, again.exit)
        assertEquals(fixed, project.resolve("src/main/kotlin/Page.kt").readText())
        assertTrue(again.out.lines().none { ": fixed: " in it }, again.out)
    }

    @Test
    fun `--fix passes where all that failed was fixed, and without it nothing is changed`() {
        val page = dsl + "fun BUTTON.a() = dataOnClick(\"@get ('/rides')\")\n"
        write("src/main/kotlin/Page.kt", page)
        assertEquals(1, check().exit)
        assertEquals(page, project.resolve("src/main/kotlin/Page.kt").readText())
        val ran = check("--fix")
        assertEquals(0, ran.exit, ran.out + ran.err)
        assertEquals(page.replace("@get (", "@get("), project.resolve("src/main/kotlin/Page.kt").readText())
        assertEquals(0, check().exit)
    }

    @Test
    fun `explain prints the entry of a code, with a wrong and a right form, and a code that is none ends with 2`() {
        val ran = run("explain", "action-space")
        assertEquals(0, ran.exit, ran.err)
        val said = ran.out.lines()
        assertEquals(listOf("action-space", "https://streamlord.sobernetics.no/messages/#action-space"), said.take(2))
        assertContains(ran.out, "Severity: Error.")
        assertContains(ran.out, "<!-- wrong -->\n<button data-on:click=\"@get ('/rides')\"></button>\n<!-- right -->")
        assertContains(ran.out, "[Datastar: @get](https://data-star.dev/reference/actions#get)")
        assertContains(run("explain", "kotlin-interpolation").out, "](https://streamlord.sobernetics.no/values/#the-dollar-trap)")
        assertContains(run("explain", "kotlin-interpolation").out, "```kotlin\n// wrong\n")

        for (none in listOf(arrayOf("explain", "no-such-code"), arrayOf("explain"))) {
            val wrong = run(*none)
            assertEquals(2, wrong.exit)
            assertEquals("", wrong.out)
            assertContains(wrong.err, "kotlin-interpolation, unsafe-interpolation")
        }
    }

    @Test
    fun `a folder that cannot be read ends the check with 2`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/kotlin/shut/Page.kt", "val y = 1\n")
        val shut = project.resolve("src/main/kotlin/shut")
        // A root user, as in some containers, reads it all the same.
        if (!shut.setReadable(false) || shut.listFiles() != null) return
        try {
            assertEquals(2, check().exit)
        } finally {
            shut.setReadable(true)
        }
    }
}
