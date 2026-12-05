package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A value in the script a call sends: the browser runs it, as it runs one in a `<script>` (#447). */
class ExecuteScriptTest {
    private val analyzer = Analyzer()

    private val ours =
        "import io.github.markusaugust.streamlord.core.domain.*\n" +
            "import io.github.markusaugust.streamlord.core.json.JsonWriter\n"
    private val official = "import dev.datastar.kotlin.sdk.blocking.ServerSentEventGenerator\n"

    private fun page(
        script: String,
        imports: String = ours,
    ) = "${imports}class Hero(val name: String, val level: Int)\n" +
        "suspend fun DatastarStream.f(q: String, n: Int, hero: Hero, names: List<String>, raw: Any) { executeScript($script) }\n"

    private fun found(src: String) = analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS))

    @Test
    fun `text from outside in the script is told of, where it stands`() {
        val told =
            listOf(
                "\"say('\$q')\"" to "\$q",
                "\"say(\${hero.name})\"" to "\${hero.name}",
                "\"say('\${q.trim()}')\"" to "\${q.trim()}",
                "\"\"\"say('\${names[0]}')\"\"\"" to "\${names[0]}",
                "\"say('\" + q + \"')\"" to "q",
            )
        for (imports in listOf(ours, official)) {
            for ((script, value) in told) {
                val src = page(script, imports)
                val issue = found(src).single()
                assertEquals(
                    listOf(IssueCode.UNSAFE_INTERPOLATION, Severity.WARNING, value),
                    listOf(issue.code, issue.severity, src.substring(issue.start, issue.end)),
                )
            }
        }
        assertContains(found(page("\"say('\$q')\"")).single().message, "JsonWriter.writeString")
        assertTrue("JsonWriter" !in found(page("\"say('\$q')\"", official)).single().message)
    }

    @Test
    fun `what cannot be code, and what a call writes, is let be`() {
        val quiet =
            listOf(
                "\"say(\$n)\"",
                "\"say(\${hero.level + 1})\"",
                "\"say(\${JsonWriter.writeString(q)})\"",
                "\"say(\${Json.encodeToString(hero)})\"",
                "\"say('x')\"",
                "\"say('\${if (n > 1) \"many\" else \"one\"}')\"",
                "script(q)",
            )
        for (script in quiet) {
            for (imports in listOf(ours, official)) assertEquals(emptyList(), found(page(script, imports)).map { it.message }, script)
        }
    }

    @Test
    fun `a build fails on it without the strict check`() {
        val files = MemoryTree(mapOf("kotlin/Page.kt" to page("\"say('\$q')\"")))
        assertEquals(1, analyzer.analyzeProject(files).failures(strict = false).size)
    }

    /** The file as a host with types has it: everything is a String but `n` and what ends in `.id`. */
    private fun typed(src: String): List<Issue> {
        val answer = { start: Int, end: Int ->
            val value = src.substring(start, end).trim('$', '{', '}')
            val declared = src.indexOf("val $value =").takeIf { it >= 0 }?.let { it + 4 }
            ValueAnswer(if (value == "n" || value.endsWith(".id")) "kotlin.Int" else "kotlin.String", declaredAt = declared)
        }
        val modules = Modules.known(core = true, htmlDsl = true)
        return analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = modules, valueAnswer = answer))
    }

    private fun after(
        set: String,
        script: String,
    ) =
        "${ours}class Hero(val id: Int, val name: String)\nsuspend fun DatastarStream.f(q: String, n: Int, hero: Hero, late: Boolean) {\n    $set\n    executeScript($script)\n}\n"

    @Test
    fun `a val is what it is made of, with types and without`() {
        val own =
            listOf(
                "val v = \"hero-\${hero.id}\"",
                "val v = \"'\" + n + \"'\"",
                "val v = if (late) \"a\" else \"b-\$n\"",
                "val v = \"say(\${JsonWriter.writeString(q)})\"",
                "val v = JsonWriter.writeString(q)",
                "val pages = listOf(\"a\", \"b\"); val v = pages[0]",
                "val pages = mapOf(\"a\" to \"b\"); val v = pages[\"a\"]",
                "val pages = mapOf(1 to \"how to b\"); val v = pages[n]",
                "val pages = listOf(\"how to\", \"b\"); val v = pages[0]",
            )
        val outside =
            listOf(
                "val v = \"a < b \$q\"",
                "val v = if (n < 3) \"x-\$q\" else \"y\"",
                "val v = \"x \$q\".trim()",
            ) + listOf("val v = \"hero-\$q\"", "val v = \"hero-\" + hero.name", "val v = q.trim()", "val v = if (late) q else \"b\"")
        for (read in listOf<(String) -> List<Issue>>(::found, ::typed)) {
            for (set in own) assertEquals(emptyList(), read(after(set, "\"run(\$v)\"")).map { it.message }, set)
            for (set in outside) {
                assertEquals(
                    listOf(IssueCode.UNSAFE_INTERPOLATION),
                    read(after(set, "\"run('\$v')\"")).map { it.code },
                    set,
                )
            }
        }
    }

    @Test
    fun `JSON inside the script's own quotes is told of, since a quote in it ends them`() {
        for (script in listOf("\"say('\${JsonWriter.writeString(q)}')\"", "\"say('Hi \${JsonWriter.writeString(q)}')\"")) {
            val issue = found(page(script)).single()
            assertEquals(IssueCode.UNSAFE_INTERPOLATION, issue.code)
            assertContains(issue.message, "quotes")
        }
        val beside =
            listOf(
                "\"say('Hi ' + \${JsonWriter.writeString(q)})\"",
                "\"// don't\\nsay(\${JsonWriter.writeString(q)})\"",
                "\"\"\"\n// it's the toast\nsay(\${JsonWriter.writeString(q)})\n\"\"\"",
                "\"x.replace(/'/g, \${JsonWriter.writeString(q)})\"",
                "\"a = `hi \\\${f(\${JsonWriter.writeString(q)})}`\"",
            )
        for (script in beside) assertEquals(emptyList(), found(page(script)).map { it.message }, script)
    }

    @Test
    fun `a value is told of once, also where the script holds HTML`() {
        for (imports in listOf(ours, official)) {
            for (script in listOf("\"<b>\$q</b>\"", "\"<b>\" + q + \"</b>\"", "\"<script>say('\$q')</script>\"")) {
                assertEquals(1, found(page(script, imports)).count { it.code != IssueCode.SCRIPT_CLOSE }, script)
            }
        }
    }

    @Test
    fun `an executeScript of somebody else's is none`() {
        val others =
            listOf(
                "fun f(driver: RemoteWebDriver, css: String) = driver.executeScript(\"return document.querySelector('\$css')\")\n",
                "fun executeScript(sql: String) = sql\nfun f(table: String) = executeScript(\"DROP TABLE \$table\")\n",
                "${ours}fun f(db: Database, table: String) = db.executeScript(\"DROP TABLE \$table\")\n",
            )
        for (src in others) assertEquals(emptyList(), found(src).map { it.message }, src)
        val sdk = "kotlin/Sse.kt" to "import dev.datastar.kotlin.sdk.blocking.ServerSentEventGenerator\n"
        for (files in listOf(mapOf("kotlin/A.kt" to others[0]), mapOf("kotlin/A.kt" to others[0], sdk))) {
            assertEquals(emptyList(), analyzer.analyzeProject(MemoryTree(files)).map { it.issue.message })
        }
        val cast = "${ours}fun f(driver: WebDriver, css: String) { (driver as JavascriptExecutor).executeScript(\"find('\$css')\") }\n"
        assertEquals(emptyList(), found(cast).map { it.message })
        val beside = "${official}class Driver\nfun f(driver: Driver, css: String) = driver.executeScript(\"find('\$css')\")\n"
        assertEquals(emptyList(), found(beside).map { it.message })
        // A host that cannot resolve the call says nothing of whose it is.
        val open =
            "import org.openqa.selenium.JavascriptExecutor\n" +
                "fun f(js: JavascriptExecutor, css: String) = js.executeScript(\"find('\$css')\")\n"
        val modules = Modules.known(core = true, htmlDsl = true)
        val source = Source(open, SourceLanguage.KOTLIN, modules = modules, foreign = { _, _ -> null })
        assertEquals(emptyList(), analyzer.analyzeKotlin(source).map { it.message })
    }

    /** A `val` is a String by its type, so Trusted of it is told of but where every part of it is shown to be the author's own. */
    @Test
    fun `Trusted of a val is let be only where the val is shown to be the author's own`() {
        fun told(set: String) =
            typed(
                "${ours}fun f(q: String, n: Int): Any {\n    $set\n    return interpolate { \"<p>\${+Trusted(v)}</p>\" }\n}\n",
            ).count { it.code == IssueCode.TRUSTED_OUTSIDE_TEXT }
        val outside =
            listOf(
                "val v = if (n < 3) \"x-\$q\" else \"y\"",
                "val v = \"a-\${if (q.length < 3) q else \"z\"}\"",
                "val v = \"a < b \$q\"",
                "val v = \"Hi \$q <b>there</b>\"",
                "val v = \"Hi \" + q + \"<br>\"",
                "val v = \"Hi \$q\".trim() + \"<br>\"",
                "val v = \"<b>%s</b>\".format(q) + \"<br>\"",
                "val v = \"a: \".uppercase() + q + \"<br>\"",
                "val w = \"b-\$q\"; val v = \"a-\$w\"",
                "val m = mutableMapOf(\"a\" to \"b\"); m[\"a\"] = q; val v = m[\"a\"]",
                "val m = arrayOf(\"a\"); m[0] = q; val v = m[0]",
                "val m = listOf(\"a\", q); val v = m[0]",
                "val m = listOf(\"<b>\", \"a\"); val v = m[0]",
            )
        for (set in outside) assertEquals(1, told(set), set)
        val own =
            listOf(
                "val v = \"hero-\$n\"",
                "val v = if (n < 3) \"a\" else \"b-\$n\"",
                "val w = \"b-\$n\"; val v = \"a-\$w\"",
                "val m = listOf(\"how to\", \"b\"); val v = m[0]",
                "val m = mapOf(q to \"b\"); val v = m[\"a\"]!!",
            )
        for (set in own) assertEquals(0, told(set), set)
    }

    @Test
    fun `what a call on a literal gives is let be, however many calls there are`() {
        val quiet =
            listOf(
                "\"run(\${\"abc\".contains(q)})\"",
                "\"run(\${\"abc\".indexOf(q)})\"",
                "\"run('\${\"cart.title\".t(q)}')\"",
                "\"run('\${\"x\"${".replace(\"a\", \"b\")".repeat(300)}}')\"",
            )
        for (script in quiet) assertEquals(emptyList(), found(page(script)).map { it.message }, script.take(80))
    }

    @Test
    fun `the key of a map is not its value`() {
        for (read in listOf("for ((k) in m) executeScript(\"run('\$k')\")", "m.forEach { (k) -> executeScript(\"run('\$k')\") }")) {
            val src = "${ours}suspend fun DatastarStream.f(q: String) {\n    val m = mapOf(q to \"a\")\n    $read\n}\n"
            assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION), typed(src).map { it.code }, read)
        }
    }

    @Test
    fun `a value a script is formatted with is judged where it lands, and a trimmed literal held in a val is read`() {
        val told =
            listOf(
                "\"say('%s')\".format(q)" to "q",
                "\"say('%2\\\$s %1\\\$s')\".format(\"a\", hero.name)" to "hero.name",
                "String.format(\"say('%s')\", q)" to "q",
                "\"say(%s, '%s')\".format(n, q)" to "q",
                "\"say(%s); go('%<s')\".format(q)" to "q",
            )
        for ((script, value) in told) {
            for (read in listOf<(String) -> List<Issue>>(::found, ::typed)) {
                val src = page(script)
                val issue = read(src).singleOrNull() ?: error("one issue on $script, not ${read(src).map { it.message }}")
                assertEquals(
                    listOf(IssueCode.UNSAFE_INTERPOLATION, value),
                    listOf(issue.code, src.substring(issue.start, issue.end)),
                    script,
                )
            }
        }
        val quoted = found(page("\"say('%s')\".format(JsonWriter.writeString(q))")).single()
        assertContains(quoted.message, "quotes")
        for (script in listOf(
            "\"say(%s)\".format(JsonWriter.writeString(q))",
            "\"say(%d)\".format(n)",
            "\"say('%s')\".format(\"a\")",
            "\"say(%b)\".format(q)",
            "\"say(%s, %s)\".format(JsonWriter.writeString(q), JsonWriter.writeString(hero.name))",
        )) {
            assertEquals(emptyList(), found(page(script)).map { it.message }, script)
        }
        for (read in listOf<(String) -> List<Issue>>(::found, ::typed)) {
            val held = read(after("val part = \"\"\"say('\$q')\"\"\".trimIndent()", "\"if (x) { \$part }\""))
            assertEquals(listOf(IssueCode.UNSAFE_INTERPOLATION), held.map { it.code })
        }
    }

    @Test
    fun `a formatted value is marked where its argument stands, not where its name first does`() {
        val src = page("\"go(%d, '%s')\".format(q.length, q)")
        val issue = found(src).single()
        assertEquals(src.indexOf(", q)") + 2, issue.start)
    }

    @Test
    fun `a call the host resolves to Streamlord's is judged whatever the receiver's type is called`() {
        val src = "${ours}fun f(s: Wrapped, q: String) = s.executeScript(\"go('\$q')\")\n"
        val modules = Modules.known(core = true, htmlDsl = true)
        for ((answer, told) in listOf(false to 1, null to 0, true to 0)) {
            val source = Source(src, SourceLanguage.KOTLIN, modules = modules, foreign = { _, _ -> answer })
            assertEquals(told, analyzer.analyzeKotlin(source).count { it.code == IssueCode.UNSAFE_INTERPOLATION }, "$answer")
        }
    }
}
