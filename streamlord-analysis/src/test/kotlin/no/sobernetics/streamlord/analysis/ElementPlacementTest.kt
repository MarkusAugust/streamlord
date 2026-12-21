package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `data-ignore` hides what the browser puts inside its element, and the browser does not always put an element
 * where its tags stand (#411). Each answer here is the one parse5 gives, for a page where the markup holds
 * `</html>`, `</head>` or `</body>` and inside `<body><template>` where it does not, as Datastar reads a patch.
 * treeBuilder.test.ts in the VS Code tests holds the analysis to parse5 over generated markup.
 */
class ElementPlacementTest {
    private fun declared(src: String) = collectSignalDefinitions(Source(src, SourceLanguage.HTML)).sorted()

    private val a = """data-signals:a="1""""

    @Test
    fun `what a table cannot hold stands before the table`() {
        assertEquals(listOf("a"), declared("""<table data-ignore><div $a></div></table>"""))
        assertEquals(listOf("a"), declared("""<table><tbody data-ignore><tr><div $a></div></tr></tbody></table>"""))
        assertEquals(listOf("a"), declared("""<table data-ignore><input $a></table>"""))
        // A cell or a caption holds what is written in it.
        assertEquals(emptyList(), declared("""<table><tr><td data-ignore><div $a></div></td></tr></table>"""))
        assertEquals(emptyList(), declared("""<table><caption data-ignore><div $a></div></caption></table>"""))
    }

    @Test
    fun `a hidden input stays in the table, by the first type the tag gives and that exactly`() {
        assertEquals(emptyList(), declared("""<table data-ignore><input type="HIDDEN" $a></table>"""))
        assertEquals(emptyList(), declared("""<table data-ignore><input type="hidden" type="text" $a></table>"""))
        assertEquals(listOf("a"), declared("""<table data-ignore><input type=" hidden" $a></table>"""))
        assertEquals(listOf("a"), declared("""<table data-ignore><input type="text" type="hidden" $a></table>"""))
    }

    @Test
    fun `a form in a table holds nothing`() {
        assertEquals(listOf("a"), declared("""<table><form data-ignore><tr><td><div $a></div></td></tr></form></table>"""))
    }

    @Test
    fun `a form in a table in a template is kept, so it declares`() {
        // A patch is read in a template, where the form pointer counts for nothing.
        assertEquals(listOf("a"), declared("""<colgroup><form $a></form>"""))
        assertEquals(listOf("a"), declared("""<table><form $a></form></table>"""))
    }

    @Test
    fun `a row outside a table is dropped, and so is its data-ignore`() {
        assertEquals(listOf("a"), declared("""<p>x</p><tr data-ignore><div $a></div></tr>"""))
    }

    @Test
    fun `a table part the browser drops declares nothing`() {
        assertEquals(emptyList(), declared("""<p>x</p><tr $a><td data-signals:b="1"><th data-signals:c="1">"""))
        assertEquals(emptyList(), declared("""<div><caption $a></caption><colgroup data-signals:b="1"><col data-signals:c="1"></div>"""))
        assertEquals(emptyList(), declared("""<div><tbody $a></tbody><thead data-signals:b="1"><tfoot data-signals:c="1"></div>"""))
        assertEquals(emptyList(), declared("""<!DOCTYPE html><body><div><td $a></td></div></body>"""))
        // A patch that opens with a table part keeps it, as a template does.
        assertEquals(listOf("a", "b"), declared("""<tr $a><td data-signals:b="1"></td></tr>"""))
        assertEquals(listOf("a"), declared("""<td $a>x</td>"""))
        // In a table each stands where it belongs.
        assertEquals(listOf("a", "b", "c"), declared("""<table><caption $a></caption><tr data-signals:b="1"><td data-signals:c="1">"""))
    }

    @Test
    fun `a template engine's own tag stands nowhere in the browser's tree, so a row it wraps is a row the file opens with`() {
        // A Thymeleaf or JSP fragment of rows, which the server puts into a table; the browser never sees the wrapper.
        assertEquals(
            listOf("a", "b"),
            declared("""<th:block th:fragment="rows"><tr $a><td data-signals:b="1">x</td></tr></th:block>"""),
        )
        assertEquals(listOf("a"), declared("""<c:forEach items="${'$'}{rows}" var="r"><tr $a><td>x</td></tr></c:forEach>"""))
        assertEquals(
            listOf("a", "b"),
            declared(
                """<table><tbody><th:block th:each="r : ${'$'}{rows}"><tr $a><td data-signals:b="1">x</td></tr></th:block></tbody></table>""",
            ),
        )
        // Nor does its data-ignore hide anything, since the engine takes the tag out with its attributes; another
        // element's still hides what the engine's tag holds.
        assertEquals(listOf("a"), declared("""<th:block data-ignore><tr $a><td>x</td></tr></th:block>"""))
        assertEquals(emptyList(), declared("""<div data-ignore><th:block><span $a></span></th:block></div>"""))
    }

    @Test
    fun `any other tag the browser drops declares nothing, and one whose attributes go to the page's own element does`() {
        // A second form on a page, a frame outside a frameset, a second head.
        assertEquals(listOf("a"), declared("""<!DOCTYPE html><form $a><form data-signals:b="1"></form></body>"""))
        assertEquals(emptyList(), declared("""<div><frame $a></div>"""))
        assertEquals(emptyList(), declared("""<!DOCTYPE html><head></head><head $a></body>"""))
        // The elements a frameset takes out with the body.
        assertEquals(emptyList(), declared("""<p $a><frameset></frameset></html>"""))
        // In a patch the page's own elements are Datastar's, and a template on the stack drops their tags.
        assertEquals(emptyList(), declared("""<div><html $a><body data-signals:b="1"></div>"""))
        // On a page, a second <html> or <body> gives its attributes to the page's own.
        assertEquals(listOf("a", "b"), declared("""<!DOCTYPE html><body><html $a><body data-signals:b="1"></body>"""))
    }

    @Test
    fun `what follows the end of Datastar's template in a patch declares nothing, since Datastar patches in none of it`() {
        assertEquals(listOf("a"), declared("""<div $a></div></template><div data-signals:b="1"></div>"""))
        assertEquals(emptyList(), declared("""<div><p></template><span $a></span>"""))
        assertEquals(emptyList(), declared("""<table><tr><td></template><div $a></div>"""))
        assertEquals(emptyList(), declared("""<svg><g></template><g $a></g></svg>"""))
        // One that ends a template the patch opened ends that one alone.
        assertEquals(listOf("a"), declared("""<template><div $a></div></template></template><div data-signals:b="1"></div>"""))
        // In raw text it is text.
        assertEquals(listOf("a"), declared("""<textarea></template></textarea><div $a></div>"""))
        assertEquals(listOf("a"), declared("""<script>"</template>"</script><div $a></div>"""))
        // A select after it is never imported.
        assertEquals(emptyList(), declared("""</template><select><option $a>x</option></select>"""))
        // A page has no template of Datastar's to end.
        assertEquals(listOf("a"), declared("""<!DOCTYPE html><body></template><div $a></div></body>"""))
    }

    @Test
    fun `what follows the end of Datastar's template in a patch applies nothing, so nothing of it is checked`() {
        fun codes(src: String) = Analyzer().analyzeHtml(src).map { it.code.id }
        val wrong = """<span data-text="${'$'}draft +"></span>"""
        assertEquals(listOf("expression-syntax"), codes("<div></div>$wrong"))
        // The end tag is warned of, and what follows it is not judged.
        assertEquals(listOf("stray-template-end"), codes("<div></div></template>$wrong"))
        assertEquals(listOf("expression-syntax", "stray-template-end"), codes("<template></template>$wrong</template>"))
        assertEquals(listOf("expression-syntax"), codes("<!DOCTYPE html><body></template>$wrong</body>"))
    }

    @Test
    fun `a select holds a title or a style as the body does`() {
        // Since customizable select the browser keeps them, as the reading does, and what follows their end tag is markup.
        assertEquals(listOf("a", "b"), declared("""<select><title>t</title><option $a>x</option></select><div data-signals:b="1">"""))
        assertEquals(listOf("a"), declared("""<select><style>p{}</style><option $a>x</option></select>"""))
    }

    @Test
    fun `an element a page's head cannot hold closes the head`() {
        assertEquals(listOf("a"), declared("""<head data-ignore><div $a></div>"""))
        assertEquals(emptyList(), declared("""<head data-ignore><title $a></title></head>"""))
    }

    @Test
    fun `a form's end tag closes the form alone, and none in a template`() {
        assertEquals(emptyList(), declared("""<!DOCTYPE html><form><span data-ignore></form><div $a></div></span></body>"""))
        assertEquals(emptyList(), declared("""<form data-ignore><template></form></template><div $a></div>"""))
    }

    @Test
    fun `a form closes the paragraph it stands in`() {
        assertEquals(listOf("a"), declared("""<p data-ignore>x<form>y</form><div $a></div>"""))
    }

    @Test
    fun `a formatting element the browser opens again declares where its copy stands`() {
        assertEquals(listOf("a"), declared("""<p data-ignore><b $a></p>x"""))
        assertEquals(listOf("a", "b"), declared("""<div data-ignore><a $a></div><div data-signals:b="1">x</div>"""))
        // What stands in the copy stands outside the element with data-ignore.
        assertEquals(listOf("a"), declared("""<mi data-ignore><b></mi><mtext><div $a></div>"""))
        // A copy carries the data-ignore of its tag.
        assertEquals(emptyList(), declared("""<b data-ignore><div><i $a></i></b>"""))
        assertEquals(emptyList(), declared("""<p><b data-ignore></p><span $a></span>"""))
    }

    @Test
    fun `the page's html and body hold everything`() {
        assertEquals(emptyList(), declared("""<html data-ignore><div $a></div></html>"""))
        assertEquals(emptyList(), declared("""<body data-ignore><div $a></div></body>"""))
    }

    @Test
    fun `markup without the end of the page's own elements is a patch, whose html and body are none`() {
        assertEquals(listOf("a"), declared("""<html data-ignore><div $a></div>"""))
        assertEquals(listOf("a"), declared("""<body data-ignore><div $a></div><svg><desc></body></desc></svg>"""))
    }
}
