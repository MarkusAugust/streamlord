package no.sobernetics.streamlord.core.domain

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.catalog.CatalogTemplateSyntax
import no.sobernetics.streamlord.core.client.CODE_TEXT
import no.sobernetics.streamlord.core.client.RAW_TEXT
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.commentClose
import no.sobernetics.streamlord.core.client.isHtmlSpace
import no.sobernetics.streamlord.core.client.rawTextEnd
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.client.regionMatchesAsciiIgnoreCase

/**
 * What a walk over HTML reports. Offsets are into the string that was walked, so a caller can
 * ask where something sits as well as what it says.
 */
@InternalStreamlordApi
public interface MarkupVisitor {
    /**
     * One attribute of one tag.
     *
     * @param tag The tag's name as written.
     * @param nameStart First character of the name.
     * @param valueStart First character of the value, or -1 for an attribute written without one.
     * @param valueEnd One past the last character of the value.
     * @param quoted Whether the value stood in quotes. An unquoted value ends at the first space,
     *   so anything written into one can add attributes of its own.
     */
    public fun attribute(
        tag: String,
        name: String,
        nameStart: Int,
        valueStart: Int,
        valueEnd: Int,
        quoted: Boolean,
    )

    /** One tag, from its `<` to one past its `>`. */
    public fun tag(
        start: Int,
        end: Int,
    ): Unit = Unit

    /**
     * A start tag, after its attributes, by [walkMarkup]: its name lowercased, whether it ends in
     * `/>`, and whether its body is text to its end tag, as a `<textarea>`'s is in HTML. [end] is the
     * length of the markup where the tag does not close.
     */
    public fun startTag(
        name: String,
        start: Int,
        end: Int,
        selfClosing: Boolean,
        rawText: Boolean,
    ): Unit = Unit

    /** An end tag, by [walkMarkup], its name lowercased. */
    public fun endTag(
        name: String,
        start: Int,
        end: Int,
    ): Unit = Unit

    /** The body of a `<script>` or `<style>`, which is code to the browser rather than text. */
    public fun code(
        start: Int,
        end: Int,
    ): Unit = Unit

    /**
     * A span outside the data state that is not a tag: a comment, a bogus comment, a CDATA section,
     * or the body of a raw-text element, code included, to where it ends or to the end of the markup.
     */
    public fun opaque(
        start: Int,
        end: Int,
    ): Unit = Unit

    /** An [opaque] span that begins at its own `<`: a comment, a CDATA section or a bogus comment. */
    public fun declaration(
        start: Int,
        end: Int,
    ): Unit = opaque(start, end)

    /**
     * An element the browser's tree holds, by the tag it was made for, and the element of a tag it stands in, or -1
     * for none, past those the tree builder makes up, as the `<tbody>` of a `<tr>` in a `<table>`. [copy] says which
     * of a tag's elements it is: 0 for the tag's own, 1 and on for the copies the tree builder makes of a formatting
     * element left open, `<b>` opened again after a `</p>`, and those a `<selectedcontent>` holds of what the selected
     * `<option>` holds; [parentCopy] says the same of the parent. It follows the
     * HTML standard's tree construction, where the walk's own stack of open elements does not: a `<div>` in a table
     * stands before the table, a `<form>` in one holds nothing. A tag the tree builder drops is reported where it
     * would have stood, and to [dropped]. The markup is read as Datastar reads a patch: as a page where it holds
     * `</html>`, `</head>` or `</body>` outside an svg, and otherwise inside `<body><template>`. Reported, once the
     * markup is walked, only when [walkMarkup] is asked for it.
     */
    public fun parent(
        start: Int,
        copy: Int,
        parent: Int,
        parentCopy: Int,
    ): Unit = Unit

    /**
     * A start tag of which the browser's tree holds no element, and whose attributes no element takes: a `<td>` or a
     * `<caption>` outside a table, a second `<form>` on a page, a `<frame>` outside a frameset, what a `<frameset>`
     * takes out with the body, and what a `<selectedcontent>` held where a copy of the selected option takes its
     * place. In a patch, every tag after a `</template>` that ends the template Datastar parses the patch in, since
     * Datastar patches in nothing that follows it. A page's second `<html>` or `<body>` is none: its attributes go to
     * the page's own. Reported with [parent], only when [walkMarkup] is asked for it.
     */
    public fun dropped(start: Int): Unit = Unit

    /**
     * In a patch, the end tag that ends the template Datastar parses the patch in, by where it starts: the first
     * `</template>` that ends no `<template>` the patch opened, outside raw text. A second ends nothing, as the body has
     * no template open, and a page has none of Datastar's to end. Reported with [parent], only when [walkMarkup] is
     * asked for it.
     */
    public fun patchEnded(start: Int): Unit = Unit

    /**
     * Template code between a tag's attributes, which [walkMarkup] passes over with templates and which
     * may write attributes of its own, `<div <%= attrs %>>`. A template comment there is not reported.
     */
    public fun templateCode(
        start: Int,
        end: Int,
    ): Unit = Unit
}

/**
 * Walks [html] as the browser parses a patch, with scripting off, and reports it to [visitor]: the
 * one reading of markup the editors' checks and their caret share. With [templates], the comments
 * and tags of a template language are skipped as the template engine removes them before the browser
 * sees the page, and so are the template constructs inside a tag: `{# #}`, `{{! }}`, `<#-- -->`,
 * `<%-- --%>`, `<#if>`, `<@macro/>`, `<div {{#if x}}hidden{{/if}}>`. With [comments], the openers of the
 * template comments the file's own engine removes, `@*` in Razor or `{{--` in Blade (Go's takes the forms
 * that trim the space beside it too), each that closes is passed over in text as `{# #}` is, over lines too: where the engine is not known, such an opener may be
 * other code, `${arg#*=}` or `{{--count}}`, and the markup after it is read. With [parents], where the browser's tree
 * puts each start tag's element is reported to [MarkupVisitor.parent] at the end.
 */
@InternalStreamlordApi
public fun walkMarkup(
    html: String,
    visitor: MarkupVisitor,
    templates: Boolean = false,
    comments: Set<String> = emptySet(),
    parents: Boolean = false,
) {
    scanMarkupTracked(html, visitor, NS_HTML, templates, comments, parents)
}

/** [walkMarkup] of a patch the client parses inside an element of the [context] namespace, as it does an svg or mathml one. */
internal fun walkMarkup(
    html: String,
    visitor: MarkupVisitor,
    context: Int,
) {
    scanMarkupTracked(html, visitor, context)
}

/** The characters that end a tag name, and so an end tag's name as well. */
private fun Char?.endsName(): Boolean = this == null || this.endsName()

private fun Char.endsName(): Boolean = isHtmlSpace() || this == '/' || this == '>'

private fun Char?.isAsciiLetter(): Boolean = this != null && (this in 'a'..'z' || this in 'A'..'Z')

/**
 * Walks the tags of [html] and reports them to [visitor].
 *
 * Not a parser: it never builds a tree and never copies the markup. It knows the three things
 * that decide what a span of output can do to the browser, which is where a tag begins and ends,
 * where each attribute value sits and whether it is quoted, and which element bodies are code.
 * It reads them as the HTML tokenizer does, comments and bogus comments included.
 *
 * With [foreign], it reads the markup as the inside of an `<svg>` or `<math>`, where `title`,
 * `textarea` and the like hold elements rather than text. With [cdata] as well, a `<![CDATA[`
 * there is a section of text that only `]]>` ends, where HTML, and an integration point such as
 * an svg's `title`, reads a bogus comment the first `>` ends. Markup can switch between them, so a
 * caller that has to be right walks it each way and takes the strictest answer. With [tracked], it
 * follows the element stack instead (see scanMarkupTracked), starting inside an element of the
 * [context] namespace, and with [templates] as well, it skips the syntax of a template language as
 * [walkMarkup] does. A `noscript` is markup, as the client reads a patch.
 *
 * @return Whether the markup ends in the data state, with no tag, attribute value, comment, CDATA
 *   section or raw-text body left open, and so whether markup written after it is read as written.
 *   A [tracked] walk asks more; see scanMarkupTracked.
 */
internal fun scanMarkup(
    html: String,
    visitor: MarkupVisitor,
    foreign: Boolean = false,
    cdata: Boolean = false,
    tracked: Boolean = false,
    context: Int = NS_HTML,
    templates: Boolean = false,
    comments: Set<String> = emptySet(),
): Boolean {
    if (tracked) return scanMarkupTracked(html, visitor, context, templates, comments)
    val rawText = if (foreign) CODE_TEXT else RAW_TEXT
    var i = 0
    val n = html.length
    while (i < n) {
        val lt = html.indexOf('<', i)
        if (lt < 0) break
        if (html.startsWith("<!--", lt)) {
            val close = commentClose(html, lt)
            visitor.declaration(lt, if (close < 0) n else close)
            if (close < 0) return false
            i = close
            continue
        }
        if (cdata && html.startsWith("<![CDATA[", lt)) {
            val close = html.indexOf("]]>", lt + 9)
            visitor.declaration(lt, if (close < 0) n else close + 3)
            if (close < 0) return false
            i = close + 3
            continue
        }
        // A < at the very end is text, until whatever is written next makes it a tag.
        val first = html.getOrNull(lt + 1) ?: return false
        // <!x>, <?x> and </ followed by anything but a letter are bogus comments, which end at
        // the first >; a quote inside one opens nothing.
        if (first == '!' || first == '?' || (first == '/' && !html.getOrNull(lt + 2).isAsciiLetter() && html.getOrNull(lt + 2) != '>')) {
            val close = html.indexOf('>', lt + 2)
            visitor.declaration(lt, if (close < 0) n else close + 1)
            if (close < 0) return false
            i = close + 1
            continue
        }
        // An end tag: the tokenizer reads its attributes as a start tag's, so a quoted value can
        // hold a >, and only then throws them away. The whole of it is the shape of the markup.
        if (first == '/' && html.getOrNull(lt + 2).isAsciiLetter()) {
            val end = scanTag(html, lt + 2, Discard)
            visitor.tag(lt, if (end < 0) n else end)
            if (end < 0) return false
            i = end
            continue
        }
        if (!first.isAsciiLetter()) {
            i = lt + 1
            continue
        }

        val end = scanTag(html, lt + 1, visitor)
        visitor.tag(lt, if (end < 0) n else end)
        if (end < 0) return false
        i = end

        val tag =
            rawText.firstOrNull {
                html.regionMatchesAsciiIgnoreCase(lt + 1, it) && html.getOrNull(lt + 1 + it.length).endsName()
            } ?: continue
        val close = if (tag == "plaintext") -1 else rawTextEnd(html, tag, i)
        if (tag in CODE_TEXT) visitor.code(i, if (close < 0) n else close)
        visitor.opaque(i, if (close < 0) n else close)
        if (close < 0) return false
        i = close
    }
    return true
}

internal const val NS_HTML = 0
internal const val NS_SVG = 1
internal const val NS_MATH = 2

/** SVG elements whose content the browser parses as HTML (an HTML integration point). */
private val SVG_HTML_INTEGRATION = setOf("foreignobject", "desc", "title")

/** MathML elements whose content is HTML text (a MathML text integration point). */
private val MATH_TEXT_INTEGRATION = setOf("mi", "mo", "mn", "ms", "mtext")

/** The two MathML elements that stay MathML inside a text integration point. */
private val MATH_IN_TEXT = setOf("mglyph", "malignmark")

/** The attributes that make a `<font>` in foreign content return to HTML, as the tags of [EXITS_FOREIGN] do. */
private val FONT_EXITS = setOf("color", "face", "size")

/** HTML elements the browser never leaves open: it pops each as it inserts it. */
internal val VOID =
    setOf(
        "area",
        "base",
        "basefont",
        "bgsound",
        "br",
        "col",
        "embed",
        "frame",
        "hr",
        "image",
        "img",
        "input",
        "keygen",
        "link",
        "meta",
        "param",
        "source",
        "track",
        "wbr",
    )

/** HTML tags that, met inside an `<svg>` or `<math>`, close the foreign content and return to HTML. */
internal val EXITS_FOREIGN =
    setOf(
        "b",
        "big",
        "blockquote",
        "body",
        "br",
        "center",
        "code",
        "dd",
        "div",
        "dl",
        "dt",
        "em",
        "embed",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "head",
        "hr",
        "i",
        "img",
        "li",
        "listing",
        "menu",
        "meta",
        "nobr",
        "ol",
        "p",
        "pre",
        "ruby",
        "s",
        "small",
        "span",
        "strong",
        "strike",
        "sub",
        "sup",
        "table",
        "tt",
        "u",
        "ul",
        "var",
    )

/**
 * Walks [html] the way the browser's tree builder does, following its stack of open elements so
 * that the rule at each point, a CDATA section or a bogus comment, an element's body as text or as
 * markup, is the one in force where the markup actually sits. Where the fixed readings each hold
 * one rule throughout, this one switches as the browser does: a `<![CDATA[` is a section only
 * inside an `<svg>` or `<math>` that is not at an integration point (with [parents], wherever the
 * tree builder's current node is an svg or math element, as the standard says), and once an
 * `</svg>` or an exiting tag returns to HTML the same bytes are a bogus comment again.
 *
 * [context] is the namespace of the element the markup is parsed inside, as a patch in the svg
 * namespace is parsed inside an `<svg>`: no end tag closes it, and an exiting tag only steps out
 * into HTML until the element it opened is closed again.
 *
 * Its own stack is not the tree builder's: it keeps only each open element's namespace and whether its
 * content is HTML, enough to know the context. Where the browser's tree puts each element is the
 * [TreeBuilder]'s, run beside the walk when [parents] asks for it; where it runs, the walk takes from it whether a
 * start tag's body is text and whether a `<![CDATA[` is a section, as the browser's tokenizer does. An end tag closes the nearest open
 * element of its name, unless a special element stands nearer for one the tree builder has no rule of
 * its own for. A formatting element's closes everything opened inside it, where the adoption agency
 * would keep some of it open, so a later end tag for one of those finds nothing open and counts as
 * closing the markup around it.
 *
 * Of the tree builder's implied end tags it knows those by which a `<p>` closes the `<p>` before it,
 * a `<div>` closes an open `<p>` and an `<li>` the `<li>` before it, but not the table modes'. Inside
 * an svg or a math that matters, since once the HTML element opened from the context is closed, the
 * tags after it are svg or math again. Every HTML element stays open to its end tag.
 *
 * @return Whether the markup ends in the data state, leaves open no element that changes how the
 *   markup after it is read (one of another namespace than [context], an integration point, a
 *   `template` or a `select`), and has no end tag for an element it did not open, which would close
 *   one of the markup around it.
 */
private fun scanMarkupTracked(
    html: String,
    visitor: MarkupVisitor,
    context: Int,
    templates: Boolean = false,
    comments: Set<String> = emptySet(),
    parents: Boolean = false,
): Boolean {
    val tree =
        if (parents && context == NS_HTML) {
            TreeBuilder(visitor::parent, TreeBuilder.readsAsPage(html), visitor::dropped, visitor::patchEnded)
        } else {
            null
        }

    // Whether a tag is a template engine's own, `<th:block>` or `<c:forEach>`: a name with a colon, which no HTML or
    // custom element has, and which the engine takes out before the browser sees the page.
    fun engineTag(name: String): Boolean = templates && ':' in name
    val stackNs = ArrayList<Int>()
    val ends = if (templates) TemplateEnds(html, comments) else null
    val stackName = ArrayList<String>()
    val stackHtmlContent = ArrayList<Boolean>() // Whether this element's children are HTML (an integration point).
    // For each open element, the one the tree builder's search from there finds, or -1: the `p` in
    // button scope, and the `li`, or the `dd` or `dt`, of the list item loop. Kept as elements open,
    // so a search costs nothing however deep the stack is.
    val stackP = ArrayList<Int>()
    val stackLi = ArrayList<Int>()
    val stackDefinition = ArrayList<Int>()
    // The nearest special element, which stops an end tag's search; and the lowest element of the
    // run of foreign ones an end tag in foreign content searches before the HTML rule takes over.
    val stackSpecial = ArrayList<Int>()
    val stackForeignRun = ArrayList<Int>()
    // Where the open elements of each name stand, of any namespace and of HTML, nearest last.
    val open = HashMap<String, ArrayList<Int>>()
    val openHtml = HashMap<String, ArrayList<Int>>()

    fun opened(name: String): Int = open[name]?.size ?: 0
    var stray = false
    // An svg or math `script` or `style` holds elements, but the text in it is still a program,
    // so all of it, from the first one opened to the last one closed, is reported as code.
    var foreignCode = 0
    var foreignCodeStart = -1

    fun push(
        ns: Int,
        name: String,
        htmlContent: Boolean,
        at: Int,
    ) {
        val k = stackName.size
        val inHtml = ns == NS_HTML
        val bounds = if (inHtml) name in BUTTON_SCOPE else htmlContent || name == "annotation-xml"
        val special = if (inHtml) name in SPECIAL else bounds
        val stopsItems = special && !(inHtml && name in LIST_LOOP_PASSES)

        // The new element where it is the one sought, none where it stops the search, else what the search below finds.
        fun found(
            below: ArrayList<Int>,
            sought: Boolean,
            stops: Boolean,
        ): Int =
            when {
                sought -> k
                stops -> -1
                else -> below.lastOrNull() ?: -1
            }
        stackP += found(stackP, inHtml && name == "p", bounds)
        stackLi += found(stackLi, inHtml && name in LIST_ITEM, stopsItems)
        stackDefinition += found(stackDefinition, inHtml && name in DEFINITION_ITEMS, stopsItems)
        stackSpecial += found(stackSpecial, special, false)
        stackForeignRun += found(stackForeignRun, k > 0 && stackNs[k - 1] == NS_HTML, false)
        stackNs += ns
        stackName += name
        stackHtmlContent += htmlContent
        open.getOrPut(name) { ArrayList() } += k
        if (inHtml) openHtml.getOrPut(name) { ArrayList() } += k
        if (ns != NS_HTML && name in CODE_TEXT && foreignCode++ == 0) foreignCodeStart = at
    }

    fun pop(at: Int) {
        val name = stackName.removeAt(stackName.size - 1)
        val ns = stackNs.removeAt(stackNs.size - 1)
        stackHtmlContent.removeAt(stackHtmlContent.size - 1)
        stackP.removeAt(stackP.size - 1)
        stackLi.removeAt(stackLi.size - 1)
        stackDefinition.removeAt(stackDefinition.size - 1)
        stackSpecial.removeAt(stackSpecial.size - 1)
        stackForeignRun.removeAt(stackForeignRun.size - 1)
        open.getValue(name).let { it.removeAt(it.size - 1) }
        if (ns == NS_HTML) openHtml.getValue(name).let { it.removeAt(it.size - 1) }
        if (ns != NS_HTML && name in CODE_TEXT && --foreignCode == 0) visitor.code(foreignCodeStart, at)
    }

    // A comment in a foreign script is no part of its program.
    fun skipCode(
        from: Int,
        to: Int,
    ) {
        if (foreignCode == 0) return
        visitor.code(foreignCodeStart, from)
        foreignCodeStart = to
    }

    // The namespace new content is inserted into, and whether a `<![CDATA[` here is a section.
    fun insertionNs(): Int =
        if (stackNs.isEmpty()) {
            context
        } else if (stackHtmlContent.last()) {
            NS_HTML
        } else {
            stackNs.last()
        }

    fun popTo(
        k: Int,
        at: Int,
    ) {
        while (stackName.size > k) pop(at)
    }

    // An HTML tag such as `<p>` or `</br>` in foreign content closes the foreign elements first; with
    // none of the markup's own open, the browser closes the context's.
    fun exitForeign(at: Int) {
        while (stackNs.isNotEmpty() && stackNs.last() != NS_HTML && !stackHtmlContent.last()) pop(at)
    }

    // The end tags the tree builder implies before it inserts the HTML element [name]: a `p` in
    // button scope for the elements that close one, an `li`, `dd` or `dt` for the next of its kind,
    // a heading for a heading, an `option` for an `option` or an `optgroup`.
    fun closeImplied(
        name: String,
        at: Int,
    ) {
        val items =
            when (name) {
                "li" -> stackLi
                "dd", "dt" -> stackDefinition
                else -> null
            }
        items?.lastOrNull()?.takeIf { it >= 0 }?.let { popTo(it, at) }
        if (items != null || name in CLOSES_P) stackP.lastOrNull()?.takeIf { it >= 0 }?.let { popTo(it, at) }
        val top = stackName.lastOrNull()
        val topHtml = stackNs.lastOrNull() == NS_HTML
        if (name in HEADINGS && topHtml && top in HEADINGS) pop(at)
        if ((name == "option" || name == "optgroup") && topHtml && top == "option") pop(at)
    }

    // The tree builder's rule in body for an end tag it has no rule of its own for: the nearest open
    // HTML element of the name, unless a special one stands nearer, which leaves it closing nothing.
    // The end tags it has a rule for, `</ul>`, `</p>`, `</b>`, close the nearest open element of the name.
    fun htmlEndTagTarget(name: String): Int {
        val nearest = openHtml[name]?.lastOrNull() ?: -1
        if (name in OWN_END_TAG_RULE) return if (nearest >= 0) nearest else NOT_OPEN
        val special = stackSpecial.lastOrNull() ?: -1
        return when {
            nearest >= 0 && nearest >= special -> nearest
            special >= 0 -> BLOCKED
            else -> NOT_OPEN
        }
    }

    // Where an end tag closes to, or BLOCKED or NOT_OPEN. In foreign content, the nearest open element
    // of the name, until an HTML element is open, whose rule takes over from there.
    fun endTagTarget(name: String): Int {
        if (stackName.isEmpty() || stackNs.last() == NS_HTML) return htmlEndTagTarget(name)
        if (opened(name) == 0) return NOT_OPEN
        val nearest = open.getValue(name).last()
        val run = stackForeignRun.last()
        return when {
            nearest >= run -> nearest
            run > 0 -> htmlEndTagTarget(name)
            else -> NOT_OPEN
        }
    }

    val n = html.length

    fun walk(): Boolean {
        var i = 0
        // Where the last template comment, and the last template construct, in text that closes on
        // its line ends. A comment's or a raw-text element's opener in one, `@* <textarea> *@` or
        // `{{ "<!--" }}`, may never reach the page: where it does not close in there too, it opens nothing.
        var commentSpan = -1
        var constructSpan = -1
        // The end of the span an opener at this `<` stands in, or -1 where it opens as ever.
        var within = -1
        // Where a line feed is dropped, right after a `<pre>` or a `<listing>` the tree builder inserts.
        var newlineAt = -1
        while (i < n) {
            val lt = if (templates) nextTagOrBrace(html, i) else html.indexOf('<', i)
            if (tree != null) {
                val to = if (lt < 0) n else lt
                // The input stream reads a CR, and a CR LF, as a line feed.
                val from =
                    when {
                        i != newlineAt -> i
                        html.startsWith("\r\n", i) -> i + 2
                        html.startsWith("\r", i) || html.startsWith("\n", i) -> i + 1
                        else -> i
                    }
                if (to > from) text(tree, html, from, to)
            }
            if (lt < 0) break
            within = -1
            if (ends != null) {
                val end = ends.commentEnd(lt)
                if (end >= 0) {
                    visitor.declaration(lt, end)
                    i = end
                    continue
                }
                commentSpan = maxOf(commentSpan, ends.lineCommentEnd(lt))
                if (html[lt] == '{' || html.startsWith("<%", lt)) constructSpan = maxOf(constructSpan, ends.lineConstructEnd(lt))
                if (html[lt] != '<') {
                    i = lt + 1
                    continue
                }
                // In a construct, only an opener a string starts, `"<!--"`, is the construct's own text.
                within =
                    when {
                        lt < commentSpan -> commentSpan
                        lt < constructSpan && html.getOrNull(lt - 1).let { it == '"' || it == '\'' || it == '`' } -> constructSpan
                        else -> -1
                    }
                if (within >= 0 && html.startsWith("<!--", lt) && !ends.closesBefore("-->", lt + 4, within)) {
                    i = lt + 1
                    continue
                }
            }
            val foreignNow = insertionNs() != NS_HTML
            if (html.startsWith("<!--", lt)) {
                val close = commentClose(html, lt)
                visitor.declaration(lt, if (close < 0) n else close)
                skipCode(lt, if (close < 0) n else close)
                if (close < 0) return false
                i = close
                continue
            }
            val templateTag = if (templates) templateTagAt(html, lt) else null
            if (templateTag != null) {
                val (opener, closer) = templateTag
                val close = html.indexOf(closer, lt + opener.length)
                visitor.declaration(lt, if (close < 0) n else close + closer.length)
                if (close < 0) return false
                i = close + closer.length
                continue
            }
            if ((tree?.inForeignNode() ?: foreignNow) && html.startsWith("<![CDATA[", lt)) {
                val close = html.indexOf("]]>", lt + 9)
                visitor.declaration(lt, if (close < 0) n else close + 3)
                // Its text is text to the tree builder, which reads it in body at an integration point.
                if (tree != null) {
                    val to = if (close < 0) n else close
                    if (to > lt + 9) text(tree, html, lt + 9, to)
                    if (close < 0) tree.cdataOpenAtEnd()
                }
                if (close < 0) return false
                i = close + 3
                continue
            }
            // A `<` at the end is text, and so is a `</` (see TreeBuilder.endTagOpenAtEnd).
            val first =
                html.getOrNull(lt + 1) ?: run {
                    tree?.text(visible = true, spaces = false)
                    return false
                }
            if (first == '/' && lt + 2 == n) tree?.endTagOpenAtEnd()
            if (first == '!' || first == '?' ||
                (first == '/' && !html.getOrNull(lt + 2).isAsciiLetter() && html.getOrNull(lt + 2) != '>')
            ) {
                val close = html.indexOf('>', lt + 2)
                if (tree != null && first == '!' && html.regionMatchesAsciiIgnoreCase(lt + 2, "doctype")) {
                    tree.doctype(html.substring(lt, if (close < 0) n else close + 1))
                }
                visitor.declaration(lt, if (close < 0) n else close + 1)
                skipCode(lt, if (close < 0) n else close + 1)
                if (close < 0) return false
                i = close + 1
                continue
            }
            if (first == '/' && html.getOrNull(lt + 2).isAsciiLetter()) {
                val end = scanTag(html, lt + 2, Discard, ends)
                visitor.tag(lt, if (end < 0) n else end)
                val name = tagName(html, lt + 2)
                visitor.endTag(name, lt, if (end < 0) n else end)
                if (end < 0) return false.also { if (!engineTag(name)) tree?.endTagAtEnd(name, lt, html, lt + 2) }
                if (!engineTag(name)) tree?.endTag(name, lt)
                // A `</p>` or `</br>` in foreign content closes the foreign elements, as an exiting tag does.
                if (foreignNow && (name == "p" || name == "br")) exitForeign(lt)
                val at = if (name == "br") -1 else endTagTarget(name)
                if (at >= 0) {
                    popTo(at, lt)
                } else if (at == NOT_OPEN) {
                    stray = true
                }
                i = end
                continue
            }
            if (!first.isAsciiLetter()) {
                // A `<` that opens no tag is text, and a `</>` is nothing.
                if (html.startsWith("</>", lt)) {
                    i = lt + 3
                    continue
                }
                tree?.text(visible = true, spaces = false)
                i = lt + 1
                continue
            }

            val name = tagName(html, lt + 1)
            val snoop = EncodingSnoop(html, visitor, name, tree != null)
            val end = scanTag(html, lt + 1, snoop, ends)
            visitor.tag(lt, if (end < 0) n else end)
            if (end < 0) {
                visitor.startTag(name, lt, n, selfClosing = false, rawText = false)
                // No text follows a tag the markup ends in: a patch's own end follows it, as attributes or as its name.
                if (engineTag(name)) tree?.engineTag(lt) else tree?.startTagAtEnd(name, lt, snoop.attributes, html, lt + 1)
                return false
            }
            // A `/` that ends an unquoted value is part of the value, not a self-closing mark.
            val selfClosing = end >= 2 && html[end - 2] == '/' && snoop.unquotedEnd != end - 1
            i = end

            // In foreign content, an HTML tag such as <p> or <img> closes the foreign elements first.
            val exits = foreignNow && (name in EXITS_FOREIGN || snoop.fontExits)
            if (exits) exitForeign(lt)
            val mathInText =
                !exits && name in MATH_IN_TEXT && stackNs.isNotEmpty() && stackNs.last() == NS_MATH &&
                    stackName.last() in MATH_TEXT_INTEGRATION
            // Right inside an annotation-xml, an svg is an svg, which the tree builder inserts by its HTML rules.
            val svgInAnnotation =
                !exits && name == "svg" && stackNs.isNotEmpty() && stackNs.last() == NS_MATH && stackName.last() == "annotation-xml"
            val html5 = exits || svgInAnnotation || (insertionNs() == NS_HTML && !mathInText)
            // A raw-text opener in a template's comment or construct that does not close in there opens nothing.
            val markup = within >= 0 && name in RAW_TEXT && ends?.closesBefore("</$name", i, within, ignoreCase = true) == false
            // Where the tree builder runs, it decides whether the body is text, as the browser's decides it for its tokenizer.
            val engine = engineTag(name)
            if (engine) tree?.engineTag(lt)
            val text = if (engine) tree?.let { false } else tree?.startTag(name, lt, selfClosing, snoop.attributes, markup)
            if (tree?.dropsNewline == true) newlineAt = end
            val raw = name.takeIf { text ?: (html5 && name in RAW_TEXT && !markup) }
            visitor.startTag(name, lt, end, selfClosing, raw != null)

            if (html5) {
                if (name in IGNORED_IN_BODY) continue
                if (name in TABLE_PARTS && context != NS_HTML && opened("table") == 0 && opened("template") == 0) continue
                if (name != "svg" && name != "math") closeImplied(name, lt)
            }
            // HTML raw-text and code elements swallow their body to their own close tag.
            if (raw != null) {
                val close = if (raw == "plaintext") -1 else rawTextEnd(html, raw, i)
                val to = if (close < 0) n else close
                if (raw in CODE_TEXT && foreignCode == 0) visitor.code(i, to)
                visitor.opaque(i, to)
                if (tree != null && to > i) text(tree, html, i, to, raw = true)
                if (close < 0) return false
                // Open until the end tag the body ends at, which closes it.
                push(NS_HTML, raw, false, i)
                i = close
                continue
            }
            if (html5) {
                // HTML ignores a self-closing mark on its own elements; only an svg or a math takes one.
                if (name in VOID || (selfClosing && (name == "svg" || name == "math"))) continue
                val ns =
                    if (name == "svg") {
                        NS_SVG
                    } else if (name == "math") {
                        NS_MATH
                    } else {
                        NS_HTML
                    }
                push(ns, name, false, i)
            } else {
                if (selfClosing) continue
                // In foreign content every tag takes the namespace it stands in, an `<svg>` in a math
                // included; only HTML content starts a new one.
                val ns = if (stackNs.isEmpty()) context else stackNs.last()
                val integration =
                    (ns == NS_SVG && name in SVG_HTML_INTEGRATION) ||
                        (ns == NS_MATH && name in MATH_TEXT_INTEGRATION) ||
                        (ns == NS_MATH && name == "annotation-xml" && snoop.value?.asciiLowercase() in HTML_ANNOTATION_ENCODINGS)
                push(ns, name, integration, i)
            }
        }
        return true
    }

    val ended = walk()
    tree?.finish()
    if (foreignCode > 0) visitor.code(foreignCodeStart, n)
    return ended && !stray && foreignCode == 0 &&
        stackName.indices.all { stackNs[it] == context && !stackHtmlContent[it] && stackName[it] !in CHANGES_MODE }
}

/**
 * Tells [tree] of the text from [from] to [to]: whether it holds more than spaces and NULs, any space, and any NUL. In
 * the [raw] body of a raw-text element the tokenizer reads a NUL as U+FFFD, which is no NUL to the tree builder.
 */
private fun text(
    tree: TreeBuilder,
    html: String,
    from: Int,
    to: Int,
    raw: Boolean = false,
) {
    var visible = false
    var spaces = false
    var nul = false
    for (k in from until to) {
        val c = html[k]
        if (c.isHtmlSpace()) {
            spaces = true
        } else if (c == '\u0000' && !raw) {
            nul = true
        } else {
            visible = true
        }
    }
    tree.text(visible, spaces, nul)
}

/**
 * The end tags the tree builder in body has a rule of its own for, which closes the nearest open
 * element of the name rather than stopping at a special element, and those of the table and select
 * modes, which the walk reads as in body.
 */
private val OWN_END_TAG_RULE =
    setOf(
        "address",
        "article",
        "aside",
        "blockquote",
        "button",
        "center",
        "details",
        "dialog",
        "dir",
        "div",
        "dl",
        "fieldset",
        "figcaption",
        "figure",
        "footer",
        "header",
        "hgroup",
        "listing",
        "main",
        "menu",
        "nav",
        "ol",
        "pre",
        "search",
        "section",
        "summary",
        "ul",
        "form",
        "p",
        "li",
        "dd",
        "dt",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "a",
        "b",
        "big",
        "code",
        "em",
        "font",
        "i",
        "nobr",
        "s",
        "small",
        "strike",
        "strong",
        "tt",
        "u",
        "applet",
        "marquee",
        "object",
        "template",
        "body",
        "html",
        "table",
        "caption",
        "colgroup",
        "tbody",
        "tfoot",
        "thead",
        "tr",
        "td",
        "th",
        "select",
        "option",
        "optgroup",
    )

/** An end tag a special element stops before it reaches an open element of its name. */
private const val BLOCKED = -1

/** An end tag for no element open in the markup, which may close one around it. */
private const val NOT_OPEN = -2

/** HTML start tags the tree builder drops in body: a patch is parsed inside one already. */
private val IGNORED_IN_BODY = setOf("html", "head", "body", "frameset")

/** The parts of a table, which the tree builder drops in body outside a `table` or a `template`. */
private val TABLE_PARTS = setOf("caption", "col", "colgroup", "tbody", "td", "tfoot", "th", "thead", "tr")

private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

/**
 * HTML start tags that close a `p` open in button scope. A `table` does too in a document without
 * quirks, but a patch's own document has none, so it is left out: the reading keeps the `p` open.
 */
internal val CLOSES_P =
    setOf(
        "address",
        "article",
        "aside",
        "blockquote",
        "center",
        "details",
        "dialog",
        "dir",
        "div",
        "dl",
        "fieldset",
        "figcaption",
        "figure",
        "footer",
        "header",
        "hgroup",
        "main",
        "menu",
        "nav",
        "ol",
        "p",
        "search",
        "section",
        "summary",
        "ul",
        "pre",
        "listing",
        "form",
        "plaintext",
        "xmp",
        "hr",
    ) + HEADINGS

private val LIST_ITEM = setOf("li")
private val DEFINITION_ITEMS = setOf("dd", "dt")

/** The special elements the list item loop walks past. */
private val LIST_LOOP_PASSES = setOf("address", "div", "p")

/** The HTML elements that bound a search for an element in button scope. */
private val BUTTON_SCOPE = setOf("applet", "caption", "html", "table", "td", "th", "marquee", "object", "template", "button")

/** The HTML elements of the tree builder's special category. */
internal val SPECIAL =
    setOf(
        "address",
        "applet",
        "area",
        "article",
        "aside",
        "base",
        "basefont",
        "bgsound",
        "blockquote",
        "body",
        "br",
        "button",
        "caption",
        "center",
        "col",
        "colgroup",
        "dd",
        "details",
        "dir",
        "div",
        "dl",
        "dt",
        "embed",
        "fieldset",
        "figcaption",
        "figure",
        "footer",
        "form",
        "frame",
        "frameset",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "head",
        "header",
        "hgroup",
        "hr",
        "html",
        "iframe",
        "img",
        "input",
        "keygen",
        "li",
        "link",
        "listing",
        "main",
        "marquee",
        "menu",
        "meta",
        "nav",
        "noembed",
        "noframes",
        "noscript",
        "object",
        "ol",
        "p",
        "param",
        "plaintext",
        "pre",
        "script",
        "search",
        "section",
        "select",
        "source",
        "style",
        "summary",
        "table",
        "tbody",
        "td",
        "template",
        "textarea",
        "tfoot",
        "th",
        "thead",
        "title",
        "tr",
        "track",
        "ul",
        "wbr",
        "xmp",
    )

/**
 * HTML elements that, left open, change what the tree builder does with the tags after them: a
 * `template` takes its own insertion mode, and a `select` drops most tags.
 */
private val CHANGES_MODE = setOf("template", "select")

internal val HTML_ANNOTATION_ENCODINGS = setOf("text/html", "application/xhtml+xml")

/** The tag name beginning at [from] (after `<` or `</`), lowercased. */
private fun tagName(
    html: String,
    from: Int,
): String {
    var i = from
    while (i < html.length && !html[i].endsName()) i++
    return html.substring(from, i).asciiLowercase()
}

/**
 * Records attributes to [delegate] and keeps what the tree builder asks of them: for an
 * `annotation-xml`, its `encoding` value (the first one, since the tokenizer drops a repeated
 * attribute), for a `font`, whether it has one of [FONT_EXITS], and where the last unquoted value ended.
 */
private class EncodingSnoop(
    private val markup: String,
    private val delegate: MarkupVisitor,
    private val tagName: String,
    collect: Boolean = false,
) : MarkupVisitor {
    // Each attribute's name and value, the first of each name only, as the tokenizer drops a repeated one.
    val attributes: MutableList<Pair<String, String>> = if (collect) ArrayList() else mutableListOf()
    private val collect = collect
    private val seen = HashSet<String>()
    var value: String? = null
    var fontExits = false
    var unquotedEnd = -1

    override fun attribute(
        tag: String,
        name: String,
        nameStart: Int,
        valueStart: Int,
        valueEnd: Int,
        quoted: Boolean,
    ) {
        if (tagName == "annotation-xml" && value == null && name.equals("encoding", ignoreCase = true) && valueStart >= 0) {
            value = markup.substring(valueStart, valueEnd)
        }
        if (tagName == "font" && name.asciiLowercase() in FONT_EXITS) fontExits = true
        if (!quoted && valueStart >= 0) unquotedEnd = valueEnd
        if (collect) {
            val lower = name.asciiLowercase()
            if (seen.add(lower)) {
                attributes +=
                    lower to (if (valueStart >= 0) markup.substring(valueStart, valueEnd) else "")
            }
        }
        delegate.attribute(tag, name, nameStart, valueStart, valueEnd, quoted)
    }

    override fun tag(
        start: Int,
        end: Int,
    ) = delegate.tag(start, end)

    override fun code(
        start: Int,
        end: Int,
    ) = delegate.code(start, end)

    override fun opaque(
        start: Int,
        end: Int,
    ) = delegate.opaque(start, end)

    override fun templateCode(
        start: Int,
        end: Int,
    ) = delegate.templateCode(start, end)
}

/** A visitor that wants nothing: for the attributes of an end tag, and for a walk asked only whether markup closes. */
internal object Discard : MarkupVisitor {
    override fun attribute(
        tag: String,
        name: String,
        nameStart: Int,
        valueStart: Int,
        valueEnd: Int,
        quoted: Boolean,
    ) = Unit
}

/**
 * Walks the attributes of one tag, starting after `<` or `</`; returns the offset past `>`, or -1
 * when the markup ends first. With [templates], a template construct between the attributes is
 * skipped, and one that starts in a name ends it: `data-x{{/if}}`.
 */
private fun scanTag(
    html: String,
    from: Int,
    visitor: MarkupVisitor,
    templates: TemplateEnds? = null,
): Int {
    var i = from
    val n = html.length
    while (i < n && !html[i].isHtmlSpace() && html[i] != '>' && html[i] != '/') i++
    val tag = html.substring(from, i)
    while (i < n) {
        val c = html[i]
        val construct = templates?.end(i) ?: i
        when {
            construct > i -> {
                if (!isTemplateComment(html, i)) visitor.templateCode(i, construct)
                i = construct
            }

            templates != null && (c == '{' || c == '<') -> {
                i++
            }

            c == '>' -> {
                return i + 1
            }

            c.isHtmlSpace() || c == '/' -> {
                i++
            }

            else -> {
                // The first character always starts the name, even an `=`, which the tokenizer
                // takes as part of the name here; only after it does an `=` end the name and open a value.
                val nameStart = i++
                while (i < n && !html[i].isHtmlSpace() && html[i] != '>' && html[i] != '=' && html[i] != '/' &&
                    !(templates != null && (html[i] == '{' || html[i] == '<'))
                ) {
                    i++
                }
                val name = html.substring(nameStart, i)
                var k = i
                while (k < n && html[k].isHtmlSpace()) k++
                if (k < n && html[k] == '=') {
                    k++
                    while (k < n && html[k].isHtmlSpace()) k++
                    val q = html.getOrNull(k)
                    if (q == '"' || q == '\'') {
                        val close = html.indexOf(q, k + 1)
                        val end = if (close < 0) n else close
                        visitor.attribute(tag, name, nameStart, k + 1, end, quoted = true)
                        i = if (close < 0) n else close + 1
                    } else {
                        val start = k
                        // A template's code in the value is part of it: `href=<%= url %>`.
                        while (k < n && !html[k].isHtmlSpace() && html[k] != '>') k = templates?.valueEnd(k)?.takeIf { it > k } ?: (k + 1)
                        visitor.attribute(tag, name, nameStart, start, k, quoted = false)
                        i = k
                    }
                } else {
                    visitor.attribute(tag, name, nameStart, -1, -1, quoted = false)
                }
            }
        }
    }
    return -1
}

/** Where the next `<` or `{`, or the `@*` or `#*` of a Razor or Velocity comment, at or after [from] is, or -1. */
private fun nextTagOrBrace(
    html: String,
    from: Int,
): Int {
    for (i in from until html.length) {
        val c = html[i]
        if (c == '<' || c == '{' || ((c == '@' || c == '#') && html.getOrNull(i + 1) == '*')) return i
    }
    return -1
}

/**
 * The opening and the closing of a template tag at [at]: a FreeMarker comment, which only `-->`
 * ends, a JSP comment, and FreeMarker's directives and macro calls (`<#if>`, `</#if>`, `<@row/>`).
 */
private fun templateTagAt(
    html: String,
    at: Int,
): Pair<String, String>? =
    when {
        html.startsWith("<#--", at) -> "<#--" to "-->"
        html.startsWith("<%--", at) -> "<%--" to "--%>"
        html.startsWith("<#", at) || html.startsWith("<@", at) -> "<#" to ">"
        html.startsWith("</#", at) || html.startsWith("</@", at) -> "</#" to ">"
        else -> null
    }

private val TEMPLATE_CALL = regex("""^[@#][A-Za-z]+\s*\(""")

/**
 * The constructs of catalog/template-syntax.json that end at a closer, the longest opener first, so
 * that `{{{` is tried before `{{`.
 */
private val TEMPLATE_PAIRS = CatalogTemplateSyntax.pairs.sortedByDescending { it.first.length }

/**
 * The openers the walk passed over between attributes before it read the catalog, each of which ends at
 * its closer wherever that stands, as it did. Any other construct ends there only where no tag starts
 * before its closer: code that it does not close, `<?= $a` while it is typed or a `{` in a string, then
 * hides no tag after it.
 */
private val CLOSE_ANYWHERE = setOf("{{", "{%", "<%", "<#", "</#", "<@")

/**
 * Template comments, which write nothing, the longest opener first: Handlebars `{{!-- --}}` and `{{! }}`,
 * Go `{{/* */}}`, Blade `{{-- --}}`, ERB `<%# %>`, Pebble and Twig `{# #}`, Smarty `{* *}`, Razor `@* *@`
 * and Velocity `#* *#`.
 */
private val TEMPLATE_COMMENTS =
    listOf(
        "{{!--" to "--}}",
        "{{/*" to "*/}}",
        "{{--" to "--}}",
        "{{!" to "}}",
        "<%#" to "%>",
        "{#" to "#}",
        "{*" to "*}",
        "@*" to "*@",
        "#*" to "*#",
    )

/** Whether a template comment starts at [at]: one of [TEMPLATE_COMMENTS], FreeMarker's `<#-- -->` or JSP's `<%-- --%>`. */
private fun isTemplateComment(
    html: String,
    at: Int,
): Boolean = html.startsWith("<#--", at) || html.startsWith("<%--", at) || TEMPLATE_COMMENTS.any { html.startsWith(it.first, at) }

/**
 * The comments a tag's walk reads itself: not those the catalog's `{{` and `<%` end, nor `{#`, which
 * [TemplateEnds.end] ends at its closer wherever that stands. Each ends only where no tag starts before its closer.
 */
private val TAG_COMMENTS = TEMPLATE_COMMENTS.filter { (open) -> !open.startsWith("{{") && !open.startsWith("<%") && open != "{#" }

/**
 * Where a template construct that starts at [at] between a tag's attributes ends, or [at] when none
 * starts there: one of catalog/template-syntax.json, `<?= ?>`, `{{ }}`, `${ }` or a FreeMarker
 * directive among them, a `{# #}` comment, or a JTE or Velocity directive with its parenthesised
 * condition. Its `>` does not end the tag.
 */
@InternalStreamlordApi
public fun templateConstructEnd(
    html: String,
    at: Int,
): Int = TemplateEnds(html).end(at)

/**
 * [templateConstructEnd], and where a template comment in text ends, over one [html], which keeps what
 * it found: a walk asks at every character of every tag and every brace of text, and each ask for a
 * construct that never closes would otherwise search to the end.
 */
internal class TemplateEnds(
    private val html: String,
    comments: Set<String> = emptySet(),
) {
    /** The comments the file's engine removes, as that engine reads them, which end in text wherever they close. */
    private val own: EngineComments? by lazy(LazyThreadSafetyMode.NONE) { comments.firstOrNull()?.let { EngineComments(html, it) } }

    /** Where the `)` that closes each `(` stands, counting brackets from it, or -1 where none does. */
    private val closingBracket: IntArray by lazy(LazyThreadSafetyMode.NONE) { closing('(', ')') }

    /** Where the `}` that closes each `{` stands, as [closingBracket]. */
    private val closingBrace: IntArray by lazy(LazyThreadSafetyMode.NONE) { closing('{', '}') }

    /** Where the first tag at or after each offset starts, a `<` before a letter, `/`, `!` or `?`, or the end. */
    private val tagStarts: IntArray by lazy(LazyThreadSafetyMode.NONE) {
        val next = IntArray(html.length + 1) { html.length }
        for (i in html.length - 1 downTo 0) {
            val c = html.getOrNull(i + 1) ?: ' '
            next[i] = if (html[i] == '<' && (c in 'a'..'z' || c in 'A'..'Z' || c in "/!?")) i else next[i + 1]
        }
        next
    }

    private fun closing(
        opening: Char,
        closer: Char,
    ): IntArray {
        val closing = IntArray(html.length) { -1 }
        val open = ArrayList<Int>()
        for (i in html.indices) {
            if (html[i] == opening) {
                open += i
            } else if (html[i] == closer && open.isNotEmpty()) {
                closing[open.removeAt(open.size - 1)] = i
            }
        }
        return closing
    }

    /** For each closer, the last search: where it started and what it found. */
    private val searched = HashMap<String, Pair<Int, Int>>()

    /** `html.indexOf(close, from)`, answered from the last search for [close] where that one covers [from]. */
    private fun indexOf(
        close: String,
        from: Int,
    ): Int {
        searched[close]?.let { (start, found) -> if (from >= start && (found < 0 || from <= found)) return found }
        return html.indexOf(close, from).also { searched[close] = from to it }
    }

    /**
     * Where a Pebble or Twig comment, a Mustache or Handlebars one, or one the file's engine removes, that
     * starts at [at] in text ends, or -1 where none does: one is skipped only when it closes, because `{#`
     * also opens a block in other template languages.
     */
    fun commentEnd(at: Int): Int {
        val close =
            when {
                html.startsWith("{#", at) -> "#}"
                html.startsWith("{{!--", at) -> "--}}"
                html.startsWith("{{!", at) -> "}}"
                else -> return ownCommentEnd(at)
            }
        val end = indexOf(close, at + 2)
        return if (end < 0) -1 else end + close.length
    }

    /** Where a comment the file's engine removes that starts at [at] ends, or -1. */
    private fun ownCommentEnd(at: Int): Int = own?.endAt(at) ?: -1

    /** Where the line that holds [at] ends. */
    private fun lineEnd(at: Int): Int = indexOf("\n", at).let { if (it < 0) html.length else it }

    /** Where a comment of [TEMPLATE_COMMENTS] that starts at [at] in text ends, where it closes on its line; or -1. */
    fun lineCommentEnd(at: Int): Int {
        val (open, close) = TEMPLATE_COMMENTS.firstOrNull { html.startsWith(it.first, at) } ?: return -1
        val found = indexOf(close, at + open.length)
        return if (found in 0 until lineEnd(at)) found + close.length else -1
    }

    /**
     * Where a construct of the catalog that the walk meets at [at] in text ends, where it closes on its
     * line; or -1. A brace construct starts at its sigil, `${`, before the `{` the walk meets.
     */
    fun lineConstructEnd(at: Int): Int {
        val line = lineEnd(at)
        for ((open, close) in TEMPLATE_PAIRS) {
            if (!html.startsWith(open, at)) continue
            val found = indexOf(close, at + open.length)
            if (found in 0 until line) return found + close.length
        }
        if (html[at] == '{') {
            for (open in CatalogTemplateSyntax.braces) {
                val start = at - open.length + 1
                if (start < 0 || !html.startsWith(open, start)) continue
                val close = closingBrace[at]
                if (close in 0 until line) return close + 1
            }
        }
        return -1
    }

    /** Whether [close] stands in [html] from [from] and before [end]. */
    fun closesBefore(
        close: String,
        from: Int,
        end: Int,
        ignoreCase: Boolean = false,
    ): Boolean {
        for (k in from..end - close.length) if (html.regionMatches(k, close, 0, close.length, ignoreCase)) return true
        return false
    }

    /** Where a template construct that starts at [at] between attributes ends, or [at] when none starts there. */
    fun end(at: Int): Int {
        // `{#` is a Pebble or Twig comment, which the catalog leaves out: other languages open a block with it.
        if (html.startsWith("{#", at)) return indexOf("#}", at + 2).let { if (it < 0) at else it + 2 }
        // A FreeMarker comment ends at `-->`, not at the first `>` as its `<#` directives do.
        if (html.startsWith("<#--", at)) indexOf("-->", at + 4).let { if (it >= 0) return it + 3 }
        for ((open, close) in TAG_COMMENTS) {
            if (!html.startsWith(open, at)) continue
            val found = indexOf(close, at + 2)
            if (found >= 0 && found < tagStarts[at + open.length]) return found + close.length
        }
        val catalog = catalogEnd(at, anywhere = true)
        if (catalog > at) return catalog
        val call = TEMPLATE_CALL.find(html.substring(at, minOf(html.length, at + 32))) ?: return at
        return closingBracket[at + call.value.length - 1].let { if (it < 0) at else it + 1 }
    }

    /**
     * Where a construct of the catalog that starts at [at] in a value without quotes ends, or [at]: only
     * where no tag starts before its closer, since the walk read none there before. A Datastar action,
     * `@get(`, is the value's own.
     */
    fun valueEnd(at: Int): Int = catalogEnd(at, anywhere = false)

    /** Where a construct of the catalog at [at] ends, or [at]; with [anywhere], one of [CLOSE_ANYWHERE] ends past a tag. */
    private fun catalogEnd(
        at: Int,
        anywhere: Boolean,
    ): Int {
        for ((open, close) in TEMPLATE_PAIRS) {
            if (!html.startsWith(open, at)) continue
            val found = indexOf(close, at + open.length)
            if (found >= 0 && ((anywhere && open in CLOSE_ANYWHERE) || found < tagStarts[at + open.length])) return found + close.length
        }
        for (open in CatalogTemplateSyntax.braces) {
            if (!html.startsWith(open, at)) continue
            val close = closingBrace[at + open.length - 1]
            if (close >= 0 && close < tagStarts[at + open.length]) return close + 1
        }
        return at
    }
}
