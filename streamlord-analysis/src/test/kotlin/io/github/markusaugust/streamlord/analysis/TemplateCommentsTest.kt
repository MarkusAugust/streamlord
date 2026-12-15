package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A comment of the file's template language is removed by the engine before the browser sees the page, so the
 * markup in it is checked for nothing. Where the language is not known, the opener may be other code, `${arg#*=}`
 * in a shell sample or `{{--count}}` in Vue, and the markup after it is read as before.
 */
class TemplateCommentsTest {
    private val analyzer = Analyzer()

    private fun source(
        src: String,
        file: String,
    ) = Source(src, SourceLanguage.HTML, engine = ProjectFiles.engineOf(file))

    private fun codes(
        src: String,
        file: String,
    ) = analyzer.analyzeHtml(source(src, file)).map { it.code.id }

    private val tag = """<div data-shw="${'$'}a"></div>"""

    @Test
    fun `a comment of the file's template language holds no markup, on one line or over several`() {
        for ((src, file) in listOf(
            "@* $tag *@" to "page.cshtml",
            "@*\n  $tag\n*@" to "page.razor",
            "{{-- $tag --}}" to "page.blade.php",
            "{{--\n  $tag\n--}}" to "page.blade.php",
            "{{/* $tag */}}" to "page.gohtml",
            "{{/*\n  $tag\n*/}}" to "page.tmpl",
            "<%# $tag %>" to "page.erb",
            "<%#\n  $tag\n%>" to "page.ejs",
            "#* $tag *#" to "page.vm",
            // Go's comment that trims the space beside it, and Blade's that closes at once only after its own opener.
            "{{- /* $tag */ -}}" to "page.gohtml",
            "{{- /* $tag */}}" to "page.gohtml",
            "{{--}} $tag --}}" to "page.blade.php",
        )) {
            assertEquals(emptyList(), codes("$src<p></p>", file), "$file: $src")
        }
        // What follows the comment is read.
        assertEquals(listOf("unknown-attribute"), codes("@* x *@$tag", "page.cshtml"))
    }

    @Test
    fun `the markup is read as before where the language is not known, the comment never closes, or it is another language's`() {
        val read = listOf("unknown-attribute")
        assertEquals(read, codes("@* $tag *@", "page.html"))
        assertEquals(read, codes("{{-- $tag --}}", "page.php"))
        assertEquals(read, codes("@* $tag", "page.cshtml"))
        assertEquals(read, codes("{{--\n$tag", "page.blade.php"))
        assertEquals(read, codes("#* $tag *#", "page.cshtml"))
        assertEquals(read, codes("{{-- $tag --}}", "page.gohtml"))
        // A Go comment that trims only after it ends there, and Razor's `@@*` writes `@*`: the tag after each is read.
        assertEquals(read, codes("{{/* a */ -}}\n$tag\n{{/* b */}}", "page.gohtml"))
        assertEquals(read, codes("<p>@@* $tag @* x *@</p>", "page.cshtml"))
    }

    // An element a comment holds is no page's: a `data-ignore` written there leaves what follows declared.
    @Test
    fun `a data-ignore in such a comment ignores nothing`() {
        val src = "@* <div data-ignore> *@\n<div data-signals:count=\"1\"></div>\n<span data-text=\"${'$'}count\"></span>"
        assertEquals(true, "count" in collectSignalDefinitions(source(src, "page.cshtml")))
        assertEquals(listOf("count"), signalDeclarations(source(src, "page.cshtml")).map { it.name })
        assertEquals(listOf("count"), analyzer.signalReferences(source(src, "page.cshtml")).map { it.name })
    }

    @Test
    fun `a page's reads and its run-time writes leave out what such a comment holds`() {
        val src = """@* <div data-signals="{{ x }}" data-text="${'$'}cuont"></div> *@"""
        assertEquals(false, collectSignalFacts(source(src, "page.cshtml")).writesAtRunTime)
        assertEquals(emptyList(), analyzer.signalReferences(source(src, "page.cshtml")).map { it.name })
        assertEquals(true, collectSignalFacts(source(src, "page.html")).writesAtRunTime)
        assertEquals(listOf("cuont"), analyzer.signalReferences(source(src, "page.html")).map { it.name })
    }

    // Completion, hover and parameter help read the file as its checks do (#517).
    @Test
    fun `completion, hover and parameter help give nothing in such a comment`() {
        val workspace = Workspace(listOf("count"), emptyList(), emptyList(), "workspace")
        val text = "@* <div data-text=\"${'$'}co\" data-on:load=\"@get('/x')\"></div> <div data-sh></div> *@"
        val inValue = text.indexOf("${'$'}co") + 3
        val inCall = text.indexOf("@get(") + 5
        val inName = text.indexOf("data-sh") + 7
        val inAttribute = text.indexOf("data-on") + 2
        for ((file, answers) in listOf("page.cshtml" to false, "page.html" to true)) {
            val src = source(text, file)
            assertEquals(answers, analyzer.complete(src, inValue, workspace).items.isNotEmpty(), "$file: completion in a value")
            assertEquals(answers, analyzer.complete(src, inName, workspace).items.isNotEmpty(), "$file: completion of a name")
            assertEquals(answers, analyzer.offers(src, inName, names = true), "$file: offers")
            assertEquals(answers, analyzer.hover(src, inAttribute) != null, "$file: hover")
            assertEquals(answers, analyzer.signatureHelp(src, inCall) != null, "$file: parameter help")
        }
        // A template's own tag is no comment: a Datastar attribute handed to a FreeMarker macro keeps its help.
        val macro = "<@ui.button onclick=\"@get('/x')\"/>"
        assertEquals(true, analyzer.hover(source(macro, "page.ftl"), macro.indexOf("get") + 1) != null)
    }

    // Both editors keep a project's files in the index, which names each one's engine by its path.
    @Test
    fun `the project's index reads each file with the engine its name names`() {
        val index = ProjectIndex()
        val src = """@* <div data-signals="{{ x }}"></div> *@"""
        index.put("views/page.cshtml", src, SourceLanguage.HTML)
        index.put("views/page.html", src, SourceLanguage.HTML)
        assertEquals(false, index.signalsFor("views/page.cshtml").own()?.writesAtRunTime)
        assertEquals(true, index.signalsFor("views/page.html").own()?.writesAtRunTime)
        // An open file's facts are read again when it changes.
        index.put("views/open.cshtml", src, SourceLanguage.HTML, facts = false)
        index.readFacts("views/open.cshtml", src)
        assertEquals(false, index.signalsFor("views/open.cshtml").own()?.writesAtRunTime)
        // The engine the editor names, a Razor file saved as .html, goes before the name (#517).
        index.put("views/razor.html", src, SourceLanguage.HTML, engine = TemplateEngine.RAZOR)
        assertEquals(false, index.signalsFor("views/razor.html").own()?.writesAtRunTime)
    }

    @Test
    fun `the file's name names the engine whose comments it has`() {
        assertEquals(TemplateEngine.BLADE, ProjectFiles.engineOf("views/a.blade.php"))
        assertEquals(null, ProjectFiles.engineOf("views/a.php"))
        assertEquals(TemplateEngine.GO, ProjectFiles.engineOf("a.gohtml"))
        assertEquals(TemplateEngine.GO, ProjectFiles.engineOf("a.gotmpl"))
        assertEquals(TemplateEngine.ERB, ProjectFiles.engineOf("a.html.erb"))
        assertEquals(TemplateEngine.ERB, ProjectFiles.engineOf("a.ejs"))
    }
}
