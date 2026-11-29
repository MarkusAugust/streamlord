package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a literal handed to `Trusted`, or written in the block of `interpolate`, is to the markup, and what is said of its values. */
class TrustedLiteralTest {
    private val analyzer = Analyzer()
    private val imports = "import io.github.markusaugust.streamlord.core.domain.*\n"

    private fun issues(src: String) =
        analyzer.analyzeKotlin(Source(src, SourceLanguage.KOTLIN, modules = Modules.known(core = true, htmlDsl = true)))

    /** Whether the literal that starts with [text] is read as HTML: coloured, injected and judged as markup. */
    private fun html(
        src: String,
        text: String,
    ): Boolean = isHtmlString(src, lexKotlin(src).strings.single { src.startsWith(text, it.start) })

    @Test
    fun `a value in the literal Trusted vouches for is advised into interpolate, and no fix wraps it in Trusted again`() {
        for (call in listOf("Trusted(\"Hi <i>\$name</i>\")", "interpolate(\"<li>%s</li>\", Trusted(\"Hi <i>\$name</i>\"))")) {
            val src = imports + "fun page(name: String) = $call\n"
            val found = issues(src).filter { src.substring(it.start, it.end) == "\$name" }
            assertEquals(1, found.size, call)
            assertEquals(
                "Kotlin writes \$name into the markup Trusted(...) vouches for, as it is: Trusted escapes none of its text, \$name " +
                    "included. If \$name can hold text from outside, build this markup with interpolate { } and mark \$name with +, " +
                    "which escapes it.",
                found.single().message,
                call,
            )
            // The rewrite gives Trusted interpolate's text, a String, in which the value is escaped; no fix wraps it in Trusted.
            val fixes = found.single().fixes
            assertEquals(listOf("Mark the values with + in interpolate { }, which escapes the values"), fixes.map { it.title }, call)
            assertTrue(fixes.single().text.contains("\${+name}") && fixes.single().text.endsWith(".text"), fixes.single().text)
        }
    }

    @Test
    fun `Trusted written with its package or under an alias is core's`() {
        val qualified = "fun page(q: String) = io.github.markusaugust.streamlord.core.domain.Trusted(\"q <b>\$q</b>\")\n"
        val aliased = "import io.github.markusaugust.streamlord.core.domain.Trusted as T\nfun page(q: String) = T(\"q <b>\$q</b>\")\n"
        val spaced = qualified.replace("domain.Trusted", "domain .Trusted")
        val wrapped = qualified.replace("domain.Trusted", "domain\n    .Trusted")
        for (src in listOf(qualified, aliased, spaced, wrapped)) {
            assertTrue(html(src, "\"q <b>"), src)
            assertEquals(
                listOf("\$q"),
                issues(src)
                    .filter {
                        it.code == IssueCode.UNESCAPED_INTERPOLATION
                    }.map { src.substring(it.start, it.end) },
                src,
            )
            assertTrue(
                issues(src).single { it.code == IssueCode.UNESCAPED_INTERPOLATION }.message.contains("Trusted(...) vouches for"),
                src,
            )
        }
        // A value that is a Trusted written with its package is markup the author vouched for, as one under its name is.
        val value =
            imports + "fun page(t: String) = interpolate { \"<p>\${+io.github.markusaugust.streamlord.core.domain.Trusted(t)}</p>\" }\n"
        assertEquals(
            issues(value.replace("io.github.markusaugust.streamlord.core.domain.Trusted", "Trusted")).map {
                it.code
            },
            issues(value).map { it.code },
        )
    }

    @Test
    fun `a val of interpolate's block whose value goes only to a log is no markup`() {
        // What the block gives is its markup: a string no use of which writes into it is not read as HTML, nor judged.
        val log =
            imports +
                "fun page(x: String) = interpolate {\n    val err = \"warn: <b>\$x</b>\"\n    log.warn(err)\n    \"<p>\${+x}</p>\"\n}\n"
        assertTrue(!html(log, "\"warn: "), log)
        assertEquals(emptyList(), issues(log).filter { log.substring(it.start, it.end) == "\$x" })
        val comparison =
            imports + "fun page(x: String) = interpolate {\n    val c = \"\\\$a<b\"\n    log.warn(c)\n    \"<p>\${+x}</p>\"\n}\n"
        assertTrue(!html(comparison, "\"\\\$a<b"), comparison)
        // An annotation on the val, whatever brackets its arguments hold, leaves it a val as any other.
        for (annotation in listOf("@Suppress(\"x\")", "@Suppress(names = arrayOf(\"x\"))")) {
            val annotated =
                imports +
                    "fun page(x: String) = interpolate {\n    $annotation val part = \"Hi <b>\$x</b>\"\n    log.warn(part)\n" +
                    "    \"<p>\${+x}</p>\"\n}\n"
            assertTrue(!html(annotated, "\"Hi "), annotated)
            assertEquals(emptyList(), issues(annotated).filter { annotated.substring(it.start, it.end) == "\$x" }, annotated)
        }
    }

    @Test
    fun `a value in a val of interpolate's block is told that a mark is right only where the string goes into the markup`() {
        // A string that goes to a log and to the markup: the value is warned of, the advice says where a mark belongs, and
        // the fix is not preferred.
        val log =
            imports +
                "fun page(x: String) = interpolate {\n    val err = \"warn: <b>\$x</b>\"\n    log.warn(err)\n    \"<p>\$err</p>\"\n}\n"
        val told = issues(log).single { log.substring(it.start, it.end) == "\$x" }
        assertEquals(IssueCode.INTERPOLATE_TEMPLATE, told.code)
        assertTrue(told.message.contains("where it goes elsewhere, a log, it is no markup, and a + would be written there"), told.message)
        assertEquals(listOf(false), told.fixes.map { it.preferred })
        // A string the block writes itself, its result, is told to mark the value, and the fix is preferred as ever.
        val result = imports + "fun page(x: String) = interpolate { \"<p>\$x</p>\" }\n"
        val own = issues(result).single { result.substring(it.start, it.end) == "\$x" }
        assertTrue(!own.message.contains("a log"), own.message)
        assertEquals(listOf(true), own.fixes.map { it.preferred })
    }

    @Test
    fun `a val of the block whose value may reach the markup keeps its values judged`() {
        fun warnsOnX(body: String): Boolean {
            val src = imports + "fun wrap(s: String) = s\nfun page(x: String, xs: List<String>, c: Boolean): Html {\n$body\n}\n"
            return issues(src).any { src.substring(it.start, it.end) == "\$x" }
        }
        val shapes =
            listOf(
                // The block a val is set to.
                "    val html = interpolate { \"Hi <b>\$x</b>\" }\n    return html",
                // A val of the block that is its result, or is written into it.
                "    return interpolate {\n        val html = \"Hi <b>\$x</b>\"\n        html\n    }",
                "    return interpolate {\n        val part = \"Hi <b>\$x</b>\"\n        \"<p>\$part</p>\"\n    }",
                "    return interpolate {\n        val part = \"Hi <b>\$x</b>\"\n        \"<p>\" + part\n    }",
                "    return interpolate {\n        val part = \"Hi <b>\$x</b>\"\n        \"<p>\${part}</p>\"\n    }",
                "    return interpolate {\n        val part = if (c) \"Hi <b>\$x</b>\" else \"none\"\n        \"<p>\$part</p>\"\n    }",
                "    return interpolate {\n        val part = wrap(\"Hi <b>\$x</b>\")\n        \"<p>\$part</p>\"\n    }",
                // A val in a lambda or a local function of the block.
                "    return interpolate {\n        fun row(x: String): String {\n" +
                    "            val r = \"Hi <li>\$x</li>\"\n            return r\n        }\n        \"<ul>\${row(x)}</ul>\"\n    }",
                // A val passed to a call that is no statement of its own, but a value.
                "    return interpolate {\n        val part = \"Hi <b>\$x</b>\"\n        \"<p>\${wrap(part)}</p>\"\n    }",
                // A val written into what the block gives by a call that changes it, or through another val.
                "    return interpolate {\n        val sb = StringBuilder()\n        val part = \"Hi <b>\$x</b>\"\n" +
                    "        sb.append(part)\n        \"<p>\$sb</p>\"\n    }",
                "    return interpolate {\n        val part = \"Hi <b>\$x</b>\"\n        val all = xs + part\n        all.joinToString()\n    }",
                // A val that is another name for one in the markup, or hands it to what writes into it.
                "    return interpolate {\n        val sb = StringBuilder()\n        val out = sb\n        val part = \"Hi <b>\$x</b>\"\n" +
                    "        out.append(part)\n        \"<p>\$sb</p>\"\n    }",
                "    return interpolate {\n        val sw = java.io.StringWriter()\n        val w = java.io.PrintWriter(sw)\n" +
                    "        val part = \"Hi <b>\$x</b>\"\n        w.print(part)\n        \"<p>\$sw</p>\"\n    }",
                "    fun put2(sb: StringBuilder, s: String): Int {\n        sb.append(s)\n        return 1\n    }\n" +
                    "    return interpolate {\n        val sb = StringBuilder()\n        val part = \"Hi <b>\$x</b>\"\n" +
                    "        val n = put2(sb, part)\n        \"<p>\$sb</p>\"\n    }",
            )
        for (body in shapes) assertTrue(warnsOnX(body), body)
    }

    @Test
    fun `a val of the block is no markup only where the block gives text and marks alone`() {
        // Where the block gives anything else, a use may write the val into it by ways the text does not show: an alias or a
        // writer declared outside the block, or a call in a template.
        fun warnsOnX(
            before: String,
            vararg block: String,
        ): Boolean {
            val lines = block.joinToString("") { "        $it\n" }
            val src =
                imports + "object Buf { val sb = StringBuilder() }\nfun addBuf(s: String) { Buf.sb.append(s) }\n" +
                    "fun put2(sb: StringBuilder, s: String): Int {\n    sb.append(s)\n    return 1\n}\n" +
                    "fun page(x: String): Html {\n$before    return interpolate {\n$lines    }\n}\n"
            return issues(src).any { src.substring(it.start, it.end) == "\$x" }
        }
        val part = "val part = \"Hi <b>\$x</b>\""
        val sb = "    val sb = StringBuilder()\n"
        assertTrue(warnsOnX(sb + "    val out = sb\n", part, "out.append(part)", "\"<p>\$sb</p>\""))
        assertTrue(warnsOnX(sb + "    fun add(s: String) {\n        sb.append(s)\n    }\n", part, "add(part)", "\"<p>\$sb</p>\""))
        assertTrue(warnsOnX("", part, "addBuf(part)", "\"<p>\${Buf.sb}</p>\""))
        assertTrue(warnsOnX("", "val sb = StringBuilder()", part, "val n = \"\${put2(sb, part)}\"", "\"<p>\$sb</p>\""))
        assertTrue(warnsOnX("", "val sb = StringBuilder()", part, "val n = \"\${part.let(sb::append)}\"", "\"<p>\$sb</p>\""))
        assertTrue(warnsOnX("", "val sb = StringBuilder()", part, "val n = \"\"\"\${put2(sb, part)}\"\"\"", "\"<p>\$sb</p>\""))
        // A name the block marks and writes elsewhere too may hold the val: `val h = Trusted(part)` marked as `${+h}`.
        assertTrue(warnsOnX("", part, "val h = Trusted(part)", "\"<p>\${+h}</p>\""))
        assertTrue(warnsOnX("", part, "\"<p>\${+part}</p>\""))
        // Text and marks alone: the val goes elsewhere, a log, however it is handed there.
        assertTrue(!warnsOnX("", part, "println(\"e: \$part\")", "\"<p>\${+x}</p>\""))
    }

    @Test
    fun `a val of the block is markup where a name the block marks is no parameter or its result goes on from the line before`() {
        // A name that is no parameter can be set out of sight, to a Trusted built from the val: a setter, a label, a lazy.
        fun warnsOnX(
            before: String,
            vararg block: String,
        ): Boolean {
            val lines = block.joinToString("") { "            $it\n" }
            val src =
                imports + "var hv: Trusted = Trusted(\"\")\nfun setHv(s: String) {\n    hv = Trusted(s)\n}\n" +
                    "infix fun String.then(o: String) = this + o\n\nclass Pg {\n    var h: Trusted = Trusted(\"\")\n\n" +
                    "    fun setH(s: String) {\n        h = Trusted(s)\n    }\n\n    fun page(x: String): Html {\n$before" +
                    "        return interpolate {\n$lines        }\n    }\n}\n"
            return issues(src).any { src.substring(it.start, it.end) == "\$x" }
        }
        val part = "val part = \"Hi <b>\$x</b>\""
        assertTrue(warnsOnX("", part, "setHv(part)", "\"<p>\${+hv}</p>\""))
        assertTrue(warnsOnX("", part, "this@Pg.h = Trusted(part)", "\"<p>\${+h}</p>\""))
        assertTrue(warnsOnX("", part, "setH(part)", "\"<p>\${+h}</p>\""))
        val lazy = "        val sb = StringBuilder()\n        val lz by lazy { Trusted(sb.toString()) }\n"
        assertTrue(warnsOnX(lazy, part, "sb.append(part)", "\"<p>\${+lz}</p>\""))
        // An infix call over a line break gives the val and the literal as one.
        assertTrue(warnsOnX("", part, "part then", "    \"<p>\${+x}</p>\""))
        assertTrue(warnsOnX("", part, "part `then`", "    \"<p>\${+x}</p>\""))
        // A val of the block that shadows the parameter is no parameter.
        assertTrue(warnsOnX("", part, "val x = Trusted(part)", "\"<p>\${+x}</p>\""))
        // A parameter marked alone, the val going to a log: no markup. `String.then` declares no String.
        assertTrue(!warnsOnX("", part, "println(part)", "\"<p>\${+x}</p>\""))
    }

    @Test
    fun `an extension's receiver declares no type of its name, and a declaration, an alias or an import of the name does`() {
        val uses = "fun f(h: Html) = \"<p>\$h</p>\"\nfun g(s: String) = \"<p>\${Trusted(s)}</p>\"\n"
        val unescaped = { before: String ->
            issues(imports + before + uses).filter { it.code == IssueCode.UNESCAPED_INTERPOLATION }.size
        }
        val receivers =
            listOf(
                "fun Html.wrap(): Html = this",
                "fun Trusted?.len() = 1",
                "fun <T> Html.x(t: T) = 1",
                "fun `Trusted` . y() = 1",
            )
        for (receiver in receivers) {
            assertEquals(0, unescaped(receiver + "\n"), receiver)
        }
        val taken =
            listOf(
                "class Html",
                "typealias Trusted = String",
                "fun Trusted(s: String) = s",
                "import a.b.Html",
                "import a.b.T as Trusted",
                // Core's types take no type arguments: a generic receiver is another type of the name.
                "fun <T> Html<T>.x() = 1",
                "fun <T> Trusted<T>.y() = 1",
            )
        for (name in taken) {
            assertTrue(unescaped(name + "\n") > 0, name)
        }
    }

    @Test
    fun `a val of the block is markup where the block marks a parameter a later call may hand a Trusted built from it`() {
        val part = "val part = \"Hi <b>\$x</b>\""

        fun warnsOnX(src: String) = (imports + src).let { s -> issues(s).any { s.substring(it.start, it.end) == "\$x" } }
        val shapes =
            listOf(
                "fun page(x: String): Html {\n    var saved = Trusted(\"\")\n    fun f(t: Trusted): Html = interpolate {\n" +
                    "        $part\n        saved = Trusted(part)\n        \"<p>\${+t}</p>\"\n    }\n    f(saved)\n    return f(saved)\n}\n",
                "fun page(x: String, t: Trusted = Trusted(\"\")): Html = interpolate {\n    $part\n" +
                    "    if (t.html.isEmpty()) return page(x, Trusted(part))\n    \"<p>\${+t}</p>\"\n}\n",
                "class Pg {\n    var saved = Trusted(\"\")\n\n    fun f(x: String, t: Trusted): Html = interpolate {\n        $part\n" +
                    "        saved = Trusted(part)\n        \"<p>\${+t}</p>\"\n    }\n}\n",
                "fun page(x: String, h: Trusted): Html {\n    var saved = Trusted(\"\")\n    fun g(h: Trusted): Html = interpolate {\n" +
                    "        $part\n        saved = Trusted(part)\n        \"<p>\${+h}</p>\"\n    }\n    g(h)\n    return g(saved)\n}\n",
            )
        for (src in shapes) assertTrue(warnsOnX(src), src)
        // A plain type's name the file gives to another holds what that one does.
        for ((alias, type) in listOf("String" to "String?", "Int" to "Int")) {
            val recursion =
                "typealias $alias = Trusted\nfun page(x: kotlin.String, t: $type = Trusted(\"\")): Html = interpolate {\n    $part\n" +
                    "    if (t.html.isEmpty()) return page(x, Trusted(part))\n    \"<p>\${+t}</p>\"\n}\n"
            assertTrue(warnsOnX(recursion), recursion)
        }
        // A parameter typed a number or a String can be handed no Trusted.
        val plain = "fun page(x: String, n: Int?) = interpolate {\n    $part\n    println(part)\n    \"<p>\${+x}\${+n}</p>\"\n}\n"
        assertTrue(!warnsOnX(plain))
    }

    @Test
    fun `the code a fix writes for Trusted is silent, and a mark in Trusted's text is the block's, Trusted marked or not`() {
        fun valuesTold(body: String): List<String> {
            val src = imports + "fun page(name: String, url: String) = $body\n"
            return issues(src).map { src.substring(it.start, it.end) + " " + it.code.id }
        }
        // What the rewrite writes: Trusted takes interpolate's text, whose mark is that interpolate's own.
        assertEquals(emptyList(), valuesTold("Trusted(interpolate { \"Hi <i>\${+name}</i>\" }.text)"))
        assertEquals(emptyList(), valuesTold("Trusted(interpolate { \"<a href=\\\"\${+url}\\\">x</a>\" }.text)"))
        assertEquals(emptyList(), valuesTold("interpolate { \"<li>\${+Trusted(interpolate { \"Hi <i>\${+name}</i>\" }.text)}</li>\" }"))
        // Trusted in the block's markup gives the block its text, marks and all, written unmarked or marked.
        assertEquals(emptyList(), valuesTold("interpolate { \"<li>\${Trusted(\"Hi <i>\${+name}</i>\")}</li>\" }"))
        assertEquals(emptyList(), valuesTold("interpolate { \"<li>\${+Trusted(\"Hi <i>\${+name}</i>\")}</li>\" }"))
    }

    @Test
    fun `the rewrite inside Trusted is offered but not preferred, since it escapes what the author may have built`() {
        val src = imports + "fun page(prefix: String, x: String) = Trusted(prefix + \"<b>\$x</b>\")\n"
        val fixes = issues(src).single { src.substring(it.start, it.end) == "\$x" }.fixes
        assertEquals(listOf(false), fixes.map { it.preferred })
    }
}
