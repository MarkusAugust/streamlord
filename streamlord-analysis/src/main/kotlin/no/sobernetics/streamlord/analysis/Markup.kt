package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.clientRewrite
import no.sobernetics.streamlord.core.client.decodeEntities
import no.sobernetics.streamlord.core.client.isHtmlSpace
import no.sobernetics.streamlord.core.client.radixDouble
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.AttributeKeys
import no.sobernetics.streamlord.core.domain.CspNonce
import no.sobernetics.streamlord.core.domain.ElementsGuard
import no.sobernetics.streamlord.core.domain.MarkupVisitor
import no.sobernetics.streamlord.core.domain.SignalNames
import no.sobernetics.streamlord.core.domain.templateConstructEnd
import no.sobernetics.streamlord.core.domain.walkMarkup
import no.sobernetics.streamlord.core.json.JsonParser
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.floor

/*
 * Markup checks for the HTML Datastar patches: complete elements, ids where the protocol needs
 * them, and well-formed `data-*` attributes, over the tags core's walk reads as the browser does.
 */

/** An attribute name as a browser parses it, without template syntax or a spread in it. */
private val PLAIN_ATTRIBUTE_NAME = regex("""[A-Za-z_:][A-Za-z0-9_:.@-]*""")

/** A modifier name with arguments run into it by underscores, and nothing else. */
private val MODIFIER_WORD = regex("""[a-z][a-z0-9]*(?:_[A-Za-z0-9]+)+""")

private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")

private val JS_DECIMAL = regex("[+-]?[0-9]+(?:e[+-]?[0-9]+)?")

private val JS_RADIX = regex("0([xob])([0-9a-f]+)")

/** The modifiers whose value the client reads from the first tag, empty or not: `tagFirst` and `tagToMs` in tags.ts. */
private val FIRST_TAG_READ = setOf(ModifierType.DURATION, ModifierType.INT, ModifierType.IDENT)

/**
 * JavaScript's `Number` of [tag], a modifier argument, which holds no dot and which the browser
 * has lowercased: none is 0, and `1e1` and `0x32` are numbers too. Null where it gives NaN.
 */
private fun jsNumber(tag: String): Double? {
    val t = tag.trim(::isJsSpace).asciiLowercase()
    if (t.isEmpty()) return 0.0
    if (JS_DECIMAL.matchEntire(t) != null) return t.toDouble()
    val m = JS_RADIX.matchEntire(t) ?: return null
    val radix =
        when (m.groupValues[1]) {
            "x" -> 16
            "o" -> 8
            else -> 2
        }
    return radixDouble(m.groupValues[2], radix)
}

/** What JavaScript's `parseFloat` reads from the start of a tag: digits, and an exponent if one follows. */
private val JS_FLOAT_PREFIX = regex("^[+-]?[0-9]+(?:e[+-]?[0-9]+)?")

/**
 * `tagToMs` in tags.ts for one tag: the milliseconds the client waits, `Number` of what comes
 * before an `ms` or an `s`, and `parseFloat` of any other tag, which reads `5x` as 5. Null where
 * it gives NaN.
 */
private fun clientMs(tag: String): Double? {
    val t = tag.asciiLowercase()
    return when {
        t.endsWith("ms") -> jsNumber(t.dropLast(2))
        t.endsWith("s") -> jsNumber(t.dropLast(1))?.times(1000)
        else -> JS_FLOAT_PREFIX.find(t)?.value?.toDouble()
    }
}

/** [ms] as JavaScript writes a number of no more than fifteen digits: `5`, `1.5`. */
private fun jsFormat(ms: Double): String = if (ms % 1 == 0.0) ms.toLong().toString() else ms.toString()

/** Datastar reads `500ms`, `1s`, and a bare number as milliseconds. */
private val DURATION = regex("""^\d+(ms|s)?$""")
private val WHOLE_NUMBER = regex("""^\d+$""")

/** A duration in a unit the client does not know, and how many seconds one of it is: by its first letter, second, minute or hour. */
private val OTHER_UNIT = regex("""(\d+)(secs?|seconds?|m|mins?|minutes?|h|hrs?|hours?)""")

/** A number and a unit the client does not know, of which it reads the number alone. */
private val UNKNOWN_UNIT = regex("""\d+[a-z]+""")

/** A value that looks like a name, so that its problems as a name are told rather than called an expression. */
private val NAME_LIKE = regex("""[\p{L}\p{Nd}_$.-]+""")

/** A `$name` in a filter, which the client evaluates without rewriting signals. */
private val FILTER_SIGNAL = regex("""\$[A-Za-z_][\w$]*""")
internal val WORD_CHAR_CLASS = regex("""\w""")
private val IDENT = regex("""^[A-Za-z_][A-Za-z0-9_-]*$""")
private val EVENT_IDENT = regex("""^[A-Za-z_][A-Za-z0-9_:-]*$""")
private val DISPLAY = regex("""(?:^|;)\s*display\s*:""", RegexOption.IGNORE_CASE)

/** What a name after `data-on-` that is no event says of the attribute meant: the pattern, and the attribute. */
private val NEAR_ON =
    listOf(
        regex("""signals?-(?:patch(?:es|ed)?|changed?|changes)""") to "on-signal-patch",
        regex("""intersect(?:s|ed|ion)|visible""") to "on-intersect",
        regex("""intervals?(?:-(\d+(?:ms|s)?))?""") to "on-interval",
    )

private val KEY_EVENTS = setOf("keydown", "keyup", "keypress")

/** Keys other libraries write after a dot, `keydown.enter`, and what `evt.key` is for them. */
private val KEY_NAMES =
    mapOf("enter" to "Enter", "escape" to "Escape", "esc" to "Escape", "tab" to "Tab", "space" to " ") +
        listOf("up", "down", "left", "right").associateWith { "Arrow" + it.replaceFirstChar(Char::uppercase) }

private val LITERALS =
    setOf(JsKind.NUMBER, JsKind.STRING, JsKind.WORD, JsKind.TEMPLATE, JsKind.UNARY, JsKind.OBJECT, JsKind.ARRAY, JsKind.REGEX)
private val EFFECTS = setOf(JsKind.CALL, JsKind.ASSIGN, JsKind.UPDATE)
private val SIGNAL_NAME = regex("""^[A-Za-z_$][A-Za-z0-9_.$-]*$""")

// A signal's name as the client reads one after `$`, without the `$`.
private val BARE_SIGNAL = regex("""[A-Za-z_]\w*(?:[.-]\w+)*""")
private val HAS_LOWERCASE = regex("""[a-z]""")

/** A JavaScript escape in a key as written: `\\` is a backslash, `\'` a quote. */
private val KEY_ESCAPE = regex("""(?s)\\(.)""")

/**
 * The path of a key of the object form, part by part as the keys are written and read as the
 * client gets them, for the bracket form: `{'a.b': {'c d': 1}}` is `$['a.b']['c d']`, `{'a\\b': 1}`
 * is the key a\b.
 */
private fun keyParts(k: ObjectKey): List<String> = k.parts.map { p -> KEY_ESCAPE.replace(p) { it.groupValues[1] } }

private val NO_FUNCTION_NAMES = setOf("undefined", "NaN", "Infinity")
private val LOGICAL = setOf("||", "&&", "??")

/**
 * Whether the JavaScript expression [parsed] is of is sure to give no function: a literal (a number, a
 * string, a template, a regular expression, an array with such an item), a unary operation, or
 * operands joined by an arithmetic, bitwise or comparison operator. A name, a call, `new`, a
 * conditional, an assignment, a comma and `||`, `&&` or `??` may give one, and are not judged; nor is
 * text that does not parse.
 */
internal fun certainlyNoFunction(parsed: Parsed): Boolean {
    val sure = HashSet<JsNode>()
    for (node in parsed.nodes) {
        val none =
            when (node.type) {
                JsKind.NUMBER, JsKind.STRING, JsKind.REGEX, JsKind.TEMPLATE, JsKind.UNARY, JsKind.UPDATE -> true

                JsKind.WORD -> node.name != "this"

                JsKind.IDENT -> node.name in NO_FUNCTION_NAMES

                JsKind.BINARY -> node.name !in LOGICAL

                // The client takes the functions out of an array as it does out of an object (`updateLeaves` in paths.ts).
                JsKind.ARRAY -> node.items.any { it in sure }

                else -> false
            }
        if (none) sure += node
    }
    return parsed.nodes.lastOrNull() in sure
}

/**
 * Whether the JavaScript expression [value] may give an object literal it holds: the value itself, or
 * what a conditional, a `||`, `&&` or `??`, or the last of a comma's gives, as in `({x: 1})`,
 * `$a ? {x: 1} : 0` and `null || {x: 1}`. An object passed to a call, put in an array or returned by a
 * function does not count; nor does text that does not parse.
 */
internal fun mayGiveObject(value: String): Boolean {
    val nodes = JsParser.expression(clientRewrite(value).js).nodes
    val gives = HashSet<JsNode>()
    for (node in nodes) {
        val may =
            when (node.type) {
                JsKind.OBJECT -> true
                JsKind.CONDITIONAL -> node.items[1] in gives || node.items[2] in gives
                JsKind.BINARY -> node.name in LOGICAL && node.items.any { it in gives }
                JsKind.SEQUENCE -> node.items.last() in gives
                else -> false
            }
        if (may) gives += node
    }
    return nodes.lastOrNull() in gives
}

/**
 * Does the value hold template syntax, so that it cannot be judged before rendering? A `${`
 * inside a JavaScript template literal is JavaScript's own and does not count; an engine whose
 * rules differ is read through [judgedValue].
 */
internal fun hasTemplateSyntax(value: String): Boolean {
    val quotes = QuoteScan(value)
    return TEMPLATE_SYNTAX.findAll(value).any { it.value != "\${" || quotes.at(it.range.first) != '`' }
}

/**
 * Whether the nonce [raw] is a template's: no base64 value holds `$`, `@`, `{` and their kin, so a value
 * with one is, `$nonce` in Velocity, `@nonce` in Razor or Twirl, `{nonce}` in Svelte.
 */
private fun templatedNonce(raw: String): Boolean = hasTemplateSyntax(raw) || decodeEntities(raw).text.any { it in "\$@{}[]<%#" }

/** The nonce [raw] as the browser compares it with a policy's nonce source: decoded, without the white space around it. */
private fun nonceValue(raw: String): String = decodeEntities(raw).text.trim { it.isHtmlSpace() }

/** The first attribute of the tag named [name], which the browser keeps. */
private fun Tag.attribute(name: String): Attribute? = attributes.firstOrNull { it.name.asciiLowercase() == name }

/**
 * The elements that may stand in the head: any other element, and `</body>`, `</html>` or `</br>`, starts the body. After
 * `</head>` a `<noscript>` starts it too, as the parser's "after head" mode has it.
 */
private val HEAD_ELEMENTS =
    setOf("html", "head", "base", "basefont", "bgsound", "link", "meta", "noframes", "script", "style", "template", "title", "noscript")

/** The end tag of a `<noscript>`, where its text ends. */
private val NOSCRIPT_END = regex("""</noscript(?:[\t\n\f\r /][^>]*)?>""", RegexOption.IGNORE_CASE)

/** A comment, a doctype or a processing instruction, which is no text of the document's. */
private val NO_TEXT = regex("""<!--[\s\S]*?(?:-->|$)|<[!?][^>]*>?""")

/**
 * What the HTML parser reads of the head of [src], the markup of [tags]: the `<meta>` tags before the first text or
 * element of the body, and every `<html>` tag, whose attributes the parser adds to the first where it lacks them.
 * What a `<template>` holds is inert, and a `<noscript>` holds text up to its end tag with scripting on: neither counts.
 * The text of a script, a style or a title is no body's, nor is a template's construct.
 */
private class HeadReading(
    src: String,
    tags: List<Tag>,
) {
    val metas = ArrayList<Tag>()
    val htmls = ArrayList<Tag>()

    init {
        var inert = 0
        var head = true
        var afterHead = false
        var text = 0
        var noscriptEnd = 0
        for (tag in tags) {
            if (tag.start < noscriptEnd) continue
            val template = tag.name == "template"
            if (inert > 0) {
                if (template && tag.closing) {
                    inert--
                } else if (template && !tag.selfClosing) {
                    inert++
                }
            } else {
                if (head && text >= 0 && startsBody(src.substring(text, tag.start))) head = false
                when {
                    tag.closing && tag.name == "head" -> afterHead = true
                    tag.closing -> if (tag.name == "body" || tag.name == "html" || tag.name == "br") head = false
                    tag.name == "html" -> htmls += tag
                    tag.name !in HEAD_ELEMENTS || (afterHead && tag.name == "noscript") -> head = false
                    tag.name == "meta" -> if (head) metas += tag
                    template -> if (!tag.selfClosing) inert++
                }
            }
            text =
                when {
                    tag.closing -> tag.end
                    tag.name == "noscript" -> NOSCRIPT_END.find(src, tag.end)?.let { it.range.last + 1 } ?: src.length
                    tag.name == "script" || tag.name == "style" || tag.name == "title" -> -1
                    else -> tag.end
                }
            if (!tag.closing && tag.name == "noscript") noscriptEnd = text
        }
    }

    private fun startsBody(text: String): Boolean {
        val chars = text.replace(NO_TEXT, "").toCharArray()
        for (r in templatePlaceholders(chars.concatToString())) chars.fill(' ', r.first, r.last + 1)
        return chars.any { !it.isHtmlSpace() }
    }
}

/**
 * Whether [source], the markup of [tag] from its `<`, holds template syntax between its attributes, where an engine may
 * write attributes of its own. A value in quotes writes none, so what is in it does not count here, unless it holds a
 * construct that decides what is written ([holdsControl]), which may open in one value and close in another. A value is
 * read as a value, by [hasTemplateSyntax], where what it holds matters.
 */
internal fun tagHasTemplateSyntax(
    tag: Tag,
    source: String,
): Boolean {
    val between = source.toCharArray()
    for (a in tag.attributes) {
        if (a.value == null || !a.quoted || holdsControl(a.value)) continue
        between.fill(' ', a.valueStart - tag.start, a.valueEnd - tag.start)
    }
    return hasTemplateSyntax(between.concatToString())
}

/** Whether [value] holds template syntax besides the [PLACEHOLDER] of a Kotlin template, which the expression checks read around. */
internal fun hasForeignTemplateSyntax(value: String): Boolean = hasTemplateSyntax(value.replace(PLACEHOLDER, "kt____"))

/**
 * The issues of [text], an expression with a [PLACEHOLDER] where a Kotlin template writes a
 * value the code computes: none on a placeholder, whose text is not the value's, and the rest judged
 * as ever. Where a placeholder in code may be a signal the author meant, `$count` read by Kotlin, as
 * [signalMeant] says of its offset, the syntax is that reading's too and no syntax error is told.
 */
internal fun aroundPlaceholders(
    text: String,
    issues: List<Issue>,
    signalMeant: (Int) -> Boolean = { true },
): List<Issue> {
    if (PLACEHOLDER !in text) return issues
    val at = generateSequence(text.indexOf(PLACEHOLDER)) { text.indexOf(PLACEHOLDER, it + 1).takeIf { n -> n >= 0 } }.toList()
    val regions by lazy(LazyThreadSafetyMode.NONE) { jsRegions(text) }
    val syntax = issues.none { it.code == IssueCode.EXPRESSION_SYNTAX } || at.none { regions[it] == Region.CODE && signalMeant(it) }
    return issues.filter { i ->
        (syntax || i.code != IssueCode.EXPRESSION_SYNTAX) &&
            at.none { i.start < it + PLACEHOLDER.length && i.end > it }
    }
}

/** Whether a template construct starts at [at] in a tag's text, where it cuts the attribute name before it short: `${`, `{{`, `<%`. */
private fun cutByTemplate(
    tagSource: String,
    at: Int,
): Boolean = tagSource.getOrNull(at) == '{' || (at < tagSource.length && templateConstructEnd(tagSource, at) > at)

/** What a signal's read follows where an expression starts: nothing, an operator or an opening bracket. */
private const val EXPRESSION_STARTS = "(!&|=+-*/%<>?:,[{;"

/** A Kotlin template, `$name` or `${...}`, in a name written in Kotlin source. */
private val KOTLIN_TEMPLATE = regex("""\$[A-Za-z_{]""")

@InternalStreamlordApi
public data class Attribute(
    val name: String,
    val nameStart: Int,
    val value: String?,
    val valueStart: Int,
    val quoted: Boolean,
) {
    val nameEnd: Int get() = nameStart + name.length
    val valueEnd: Int get() = valueStart + (value?.length ?: 0)
}

@InternalStreamlordApi
public data class Tag(
    val name: String,
    val start: Int,
    val end: Int,
    val closing: Boolean,
    val selfClosing: Boolean,
    val attributes: List<Attribute>,
)

@InternalStreamlordApi
public data class Tokens(
    val tags: List<Tag>,
)

/**
 * The tags of [html], as core's [walkMarkup] reads them: the one
 * reading the checks share with the caret, the browser's as it parses a patch. With [templates], as
 * in a template or an HTML file, the comments and tags of a template language are skipped; a Kotlin
 * string leaves them to the browser, which reads `{# #}` and `<#--` as text and the tags in them as tags.
 */
@InternalStreamlordApi
public fun tokenize(
    html: String,
    templates: Boolean = true,
): Tokens = walked(html, templates).tokens

/**
 * [tokenize] of a file [engine] writes into: with [templates], a comment of the engine's own that closes,
 * `@* *@` in Razor or `{{-- --}}` in Blade, holds no tags either, over lines too. In a file of no known
 * engine such an opener may be other code, and is read; without [templates] the engine is not asked.
 */
@InternalStreamlordApi
public fun tokenize(
    html: String,
    templates: Boolean,
    engine: TemplateEngine?,
): Tokens = walked(html, templates, engine).tokens

/**
 * What one walk of a page gives: its [tokens], and the [code] the template engine runs where the walk
 * reads no markup, which may write attributes of its own: template code between a tag's attributes,
 * `<div <%= attrs %>>`, and PHP in text, `<?php echo "<div ...>" ?>`, each from its start to its end.
 */
internal class Walked(
    val tokens: Tokens,
    val code: List<IntRange>,
    /** The template comments the walk passes over, `{# #}` or `@* *@`, which hold nothing of the page. */
    val templateComments: List<IntRange> = emptyList(),
    /** Each tag's elements in the browser's tree, by where the tag starts: its own first, then its copies. */
    val elements: Map<Int, List<Placed>> = emptyMap(),
    /**
     * Where each start tag starts that the browser drops, whose attributes no element of its tree takes, or of which
     * Datastar patches in no element: in a patch, each after a `</template>` that ends the template Datastar parses it in.
     */
    val dropped: Set<Int> = emptySet(),
    /** In a patch, where the `</template>` starts that ends the template Datastar parses it in, or -1 ([MarkupVisitor.patchEnded]). */
    val patchEnd: Int = -1,
) {
    /** The element the browser's tree puts each opening tag's own element in, by where the tag starts, or null at the top. */
    val parents: Map<Int, Tag?>

    init {
        // Built here, not on first use: a walk is kept for the text last read and read from several threads.
        val byStart = tokens.tags.filter { !it.closing }.associateBy { it.start }
        parents =
            byStart.keys.associateWith { start ->
                elements[start]
                    ?.firstOrNull()
                    ?.parent
                    ?.takeIf { it >= 0 }
                    ?.let(byStart::get)
            }
    }
}

/** An element in the browser's tree: the tag of the element it stands in, or -1 for none, and which of that tag's elements. */
internal class Placed(
    val parent: Int,
    val parentCopy: Int,
)

/**
 * Whether a template comment the walk passes over starts at [at] in [html]: one every template file has, `{# #}`,
 * `{{! }}`, `<#-- -->` or `<%-- --%>`, or one of the engine's own [comments], Go's in the form that trims the space too.
 */
private fun isTemplateComment(
    html: String,
    at: Int,
    comments: Set<String>,
): Boolean =
    TEMPLATE_COMMENT_OPENERS.any { html.startsWith(it, at) } || comments.any { html.startsWith(it, at) } ||
        ("{{/*" in comments && html.startsWith("{{- /*", at))

private val TEMPLATE_COMMENT_OPENERS = listOf("{#", "{{!", "<#--", "<%--")

/** [tokenize]'s walk of [html] with what it passes over as code. */
internal fun walked(
    html: String,
    templates: Boolean = true,
    engine: TemplateEngine? = null,
): Walked {
    // A file's reads and what it writes at run time both read its tags: they are kept for the text last read.
    val comments = if (templates) setOfNotNull(engine?.comment) else emptySet()
    lastWalk?.let { (key, walk) -> if (key.templates == templates && key.comments == comments && key.html == html) return walk }
    return readTokens(html, templates, comments).also { lastWalk = WalkKey(html, templates, comments) to it }
}

private class WalkKey(
    val html: String,
    val templates: Boolean,
    val comments: Set<String>,
)

@Volatile
private var lastWalk: Pair<WalkKey, Walked>? = null

private fun readTokens(
    html: String,
    templates: Boolean,
    comments: Set<String>,
): Walked {
    val tags = ArrayList<Tag>()
    val code = ArrayList<IntRange>()
    val skipped = ArrayList<IntRange>()
    val elements = HashMap<Int, ArrayList<Placed>>()
    val dropped = HashSet<Int>()
    var patchEnd = -1
    walkMarkup(
        withTemplateTagNames(html),
        object : MarkupVisitor {
            val attributes = ArrayList<Attribute>()

            override fun attribute(
                tag: String,
                name: String,
                nameStart: Int,
                valueStart: Int,
                valueEnd: Int,
                quoted: Boolean,
            ) {
                val value = if (valueStart < 0) null else html.substring(valueStart, valueEnd)
                attributes += Attribute(name, nameStart, value, valueStart, quoted)
            }

            override fun startTag(
                name: String,
                start: Int,
                end: Int,
                selfClosing: Boolean,
                rawText: Boolean,
            ) {
                val written = html.substring(start + 1, start + 1 + name.length).asciiLowercase()
                tags += Tag(written, start, end, false, (selfClosing && !rawText) || written in VOID, attributes.toList())
                attributes.clear()
            }

            override fun endTag(
                name: String,
                start: Int,
                end: Int,
            ) {
                attributes.clear()
                tags += Tag(html.substring(start + 2, start + 2 + name.length).asciiLowercase(), start, end, true, false, emptyList())
            }

            override fun templateCode(
                start: Int,
                end: Int,
            ) {
                code += start until end
            }

            override fun parent(
                start: Int,
                copy: Int,
                parent: Int,
                parentCopy: Int,
            ) {
                val list = elements.getOrPut(start) { ArrayList() }
                while (list.size <= copy) list += Placed(-1, 0)
                list[copy] = Placed(parent, parentCopy)
            }

            override fun dropped(start: Int) {
                dropped += start
            }

            override fun patchEnded(start: Int) {
                patchEnd = start
            }

            override fun declaration(
                start: Int,
                end: Int,
            ) {
                if (templates && html.startsWith("<?", start)) code += start until end
                if (templates && isTemplateComment(html, start, comments)) skipped += start until end
            }
        },
        templates,
        comments,
        parents = true,
    )
    // A quote the markup never closes may be one a template's value opens, `{{ "<a title='" }}`: the browser would drop
    // its tag with all that follows, but what follows may reach the page, so the tag is still read.
    tags
        .lastOrNull { !it.closing }
        ?.takeIf { tag -> tag.attributes.lastOrNull()?.let { it.quoted && it.valueEnd >= html.length } == true }
        ?.let { dropped -= it.start }
    return Walked(Tokens(tags), code, skipped, elements, dropped, patchEnd)
}

/**
 * The start tags of [tags] whose attributes the client applies: not an element with
 * `data-ignore`, nor one inside it, nor one with `data-ignore__self` (shouldIgnore in engine.ts).
 * An element that carries the ignore attribute itself keeps that attribute alone, so that what is
 * wrong with it is still said. [elements] gives each tag's elements in the browser's tree, as core's walk reads
 * them: its own, the copies the tree builder makes of a formatting element left open, and those a `<selectedcontent>`
 * holds of the selected option's content, each of which carries the tag's attributes. A tag is applied where any of its elements stands outside every element with `data-ignore`.
 * A tag the browser drops ([dropped]), a `<td>` outside a table, applies nothing: no element carries its attributes.
 * Nor does one in a patch after a `</template>` that ends the template Datastar parses the patch in, since Datastar
 * patches in nothing that follows it.
 */
internal fun appliedTags(
    tags: List<Tag>,
    prefix: String,
    elements: Map<Int, List<Placed>>,
    dropped: Set<Int> = emptySet(),
): List<Tag> {
    val ignore = prefix + "ignore"
    val self = ignore + "__self"
    val ignoring =
        tags
            .filter { tag ->
                !tag.closing && tag.attributes.any { it.name.asciiLowercase() == ignore }
            }.mapTo(HashSet()) { it.start }

    // Whether an element, by its tag's start and which of the tag's elements it is, has data-ignore or stands in one
    // that has. The tree has no cycle, but a copy may stand in an element whose tag starts after its own: each answer
    // is found by going up and kept for every element on the way.
    val hidden = HashMap<Long, Boolean>()

    fun hides(
        start: Int,
        copy: Int,
    ): Boolean {
        val path = ArrayList<Long>()
        var s = start
        var c = copy
        var answer = false
        while (s >= 0) {
            val key = (s.toLong() shl 32) or c.toLong()
            val known = hidden[key]
            if (known != null) {
                answer = known
                break
            }
            path += key
            if (s in ignoring) {
                answer = true
                break
            }
            val placed = elements[s]?.getOrNull(c) ?: break
            s = placed.parent
            c = placed.parentCopy
        }
        for (key in path) hidden[key] = answer
        return answer
    }
    return tags.mapNotNull { tag ->
        if (tag.closing || tag.start in dropped) return@mapNotNull null
        val names = tag.attributes.map { it.name.asciiLowercase() }
        val inIgnored =
            ignore in names || elements[tag.start].orEmpty().ifEmpty { listOf(Placed(-1, 0)) }.all { hides(it.parent, it.parentCopy) }
        when {
            !inIgnored && self !in names -> {
                tag
            }

            ignore in names || self in names -> {
                tag.copy(attributes = tag.attributes.filter { it.name.asciiLowercase().let { n -> n == ignore || n == self } })
            }

            else -> {
                null
            }
        }
    }
}

/** Where the first `<form>` of [tags] starts that opens while another is open, a `</form>` not yet after it. */
private fun nestedForm(tags: List<Tag>): Int {
    var open = false
    for (tag in tags) {
        if (tag.name != "form") continue
        if (open && !tag.closing) return tag.start
        open = !tag.closing
    }
    return Int.MAX_VALUE
}

/**
 * The nearest `<form>` of each opening tag, the tag itself or an element it stands in as [parents] gives them, or
 * null. What is found is kept for every tag on the way, so each element is gone through once.
 */
private class FormsAround(
    private val parents: Map<Int, Tag?>,
) {
    private val found = HashMap<Int, Tag?>()

    fun of(tag: Tag): Tag? {
        val path = ArrayList<Tag>()
        var at: Tag? = tag
        var form: Tag? = null
        while (at != null) {
            if (at.name == "form") {
                form = at
                break
            }
            if (found.containsKey(at.start)) {
                form = found[at.start]
                break
            }
            path += at
            at = parents.getValue(at.start)
        }
        for (t in path) found[t.start] = form
        return form
    }
}

/**
 * A template's mark in the text of a page besides the constructs of [TEMPLATE_SYNTAX]: an `@` that starts any word,
 * as Razor's `@Model` and `@foreach` and Angular's `@switch` do, and a block of Svelte's or Smarty's, `{#if}`,
 * `{:else}`, `{/if}`. A `#` that starts a word is a link's text or a tag, `#top`: the directives of Velocity that write
 * on a condition, `#if` and `#foreach`, are in catalog/template-syntax.json.
 */
private val TEMPLATE_TEXT = regex("""(?<![^\s>])@\p{L}|\{[#:/@]""")

/** How the attributes of Thymeleaf, Vue, Alpine and AngularJS start: `th-if`, `data-th-if`, `v-if`, `x-if`, `ng-if`. */
private val ENGINE_PREFIX = regex("""(?:data-)?(?:th|v|x|ng)-""")

/**
 * Whether [name] is an engine's or a framework's attribute, which may write its element on a condition: `th:if`,
 * `data-th-if`, `v-if`, `*ngIf`, `:key`, `@click`. XML's own names, `xml:lang`, `xlink:href` and `xmlns:xlink`, are not.
 */
private fun engineAttribute(name: String): Boolean =
    ENGINE_PREFIX.matchesAt(name, 0) ||
        name.any { it in DIRECTIVE_CHARACTERS } ||
        (':' in name && !name.startsWith("xml:") && !name.startsWith("xlink:") && !name.startsWith("xmlns:"))

/** A policy's hash source, `'sha256-...'`, which turns `'unsafe-inline'` off beside it as a nonce source does. */
private val HASH_SOURCE = regex("""'sha(?:256|384|512)-.+'""", RegexOption.IGNORE_CASE)

/** A selector the analysis follows: one id, as `querySelector` reads `#name`. */
private val ID_SELECTOR = regex("""#[A-Za-z_][\w-]*""")

/** What a template engine's directive has where an attribute's name stands, `@auth`, `#if(x)`, `{{name}}` or `*ngIf`, and a name does not. */
private const val DIRECTIVE_CHARACTERS = "@#{}()%$[]*"

/**
 * A value of another library's: Knockout's or Vue's `name: value` binding, or words, as a share
 * button's text.
 */
private val FOREIGN_VALUE =
    regex(
        """\s*(?:[A-Za-z_][\w-]*\s*:\s*\S.*|[A-Za-z\x{80}-\x{10FFFF}][\w'.,!?\x{80}-\x{10FFFF}-]*""" +
            """(?:\s+[\w'.,!?\x{80}-\x{10FFFF}-]+)+)\s*""",
    )

/** `attributes["data-ignore"] = ...` in Kotlin under [prefix], kotlinx.html's own way to write what `dataIgnore()` writes. */
private fun ignoreIndex(prefix: String) = regex("""\battributes\s*\[\s*"${prefixPattern(prefix)}ignore(__self)?"\s*]""")

/**
 * Where a Kotlin file builds an element with `dataIgnore()` or `attributes["data-ignore"]`, which
 * the client leaves alone with all it holds: the DSL calls and strings at those offsets are not
 * judged, as markup under data-ignore is not. With `self` it is the element's own calls alone,
 * those of its block and none nested deeper.
 */
internal fun dslIgnored(
    src: String,
    lex: KotlinLex,
    foreign: (name: String, nameStart: Int) -> Boolean,
    prefix: String,
): (Int) -> Boolean {
    if (!src.contains("ignore", ignoreCase = true)) return { false }
    val blocks = Innermost(lex.blocks(src)) { it }
    val whole = ArrayList<IntRange>()
    val own = HashSet<IntRange>()

    fun add(
        at: Int,
        self: Boolean,
    ) {
        val block = blocks.around(at) ?: return
        if (self) own += block else whole += block
    }
    for (site in findCallSites(src, setOf("dataIgnore"), lex)) {
        if (foreign(site.name, site.nameStart)) continue
        add(site.nameStart, (site.named("self") ?: site.positional.firstOrNull())?.text?.trim() == "true")
    }
    for (m in ignoreIndex(prefix).findAll(src)) if (lex.mask[m.range.first]) add(m.range.first, m.groupValues[1].isNotEmpty())
    if (whole.isEmpty() && own.isEmpty()) return { false }
    return { at -> whole.any { at in it } || blocks.around(at) in own }
}

/**
 * The elements of SVG, as the HTML parser lowercases their names, but those HTML has too (`a`,
 * `script`, `style`, `title`): the ones an attribute with a capital belongs on.
 */
private val SVG_ELEMENTS =
    """
    animate animatemotion animatetransform circle clippath defs desc ellipse filter foreignobject g image line
    lineargradient marker mask metadata mpath path pattern polygon polyline radialgradient rect set stop svg switch
    symbol text textpath tspan use view
    """.split(' ', '\n')
        .filter { it.isNotEmpty() }
        .toSet()

/** Whether [name], a tag's name in lower case, is an SVG element's: one of [SVG_ELEMENTS] or a filter primitive, `fe...`. */
internal fun isSvgElement(name: String): Boolean = name in SVG_ELEMENTS || (name.startsWith("fe") && name.length > 2)

/** The `<` or `</` of a tag whose name is a Kotlin template's placeholder, which the browser would read as a name. */
private val KOTLIN_TAG_NAME = regex("""(</?)__kt__""")

/**
 * [html] with the placeholder of a Kotlin template as a tag's name, `<$tag>`, turned into a name of
 * the same length that starts with a letter: a tag all the same, since the browser sees a name there.
 * The checks and the caret both read the markup so.
 */
internal fun withTemplateTagNames(html: String): String =
    KOTLIN_TAG_NAME.replace(html) { it.groupValues[1] + "x" + it.value.substring(it.groupValues[1].length + 1) }

/**
 * The key to write, and the `__case` to add, so that a key the author typed with capitals comes
 * back as that name: `foo-bar` for a signal (Datastar reads it as camelCase), `widget-loaded__case.camel`
 * for an event or class (kebab by default), `aria-label` where the key is used as it is. An
 * explicit `__case` is kept: the key is still kebab-cased, because the browser lowercases it
 * either way. A signal key is read as camelCase, so `fooBar-baz` comes back as `fooBarBaz`, the
 * name the DSL's `signal()` reads from it too; [ClientCasing.readKey] says what. Null for an event or
 * class name that mixes capitals with a hyphen before a lower-case letter, `fooBar-baz` or `A-b`,
 * since the client's camel and pascal turn that hyphen into a capital too (`modifyCasing` in
 * text.ts) and no key gives it back; [ClientCasing.readsAs] says what it would read. Shared by the HTML
 * warning and the Kotlin wire hint.
 */
internal fun wireKey(
    key: String,
    keyCase: KeyCase?,
    explicitCase: String?,
): String? =
    if (keyCase == KeyCase.RAW && explicitCase == null) {
        ClientCasing.kebab(key)
    } else {
        ClientCasing.keyFor(key, explicitCase, keyCase?.takeIf { it != KeyCase.RAW }?.name?.lowercase())?.let { choice ->
            choice.key + (choice.case?.let { "__case.$it" } ?: "")
        }
    }

/** [wireKey] of a key of [spec], where a CSS property's gets a vendor's hyphen too. */
internal fun wireKey(
    key: String,
    spec: AttributeSpec,
    explicitCase: String?,
): String? = if (spec.name == "style" && explicitCase == null) AttributeKeys.cssProperty(key) else wireKey(key, spec.keyCase, explicitCase)

/** The [n]th way the catalog says [spec] is written, as an example under [prefix]: `data-on:click="..."`. */
private fun example(
    spec: AttributeSpec,
    n: Int,
    prefix: String,
): String =
    spec.forms
        .getOrElse(n) { "" }
        .replaceFirst(CatalogNames.PREFIX, prefix)
        .replace("<event>", "click")
        .replace("<signal>", "name")
        .replace("\"signal\"", "\"name\"")
        .replace("expr", "...")

/**
 * How [name], a signal's or a class's with a `__` in it, is written for [spec], as a sentence: in the object form, or as
 * the value of an attribute that takes a signal's name. Empty where no form takes it: an event, `__proto__`, which no
 * object holds, and a signal's path, whose dots the object form reads as part of one name.
 */
private fun underscoreForm(
    spec: AttributeSpec,
    prefix: String,
    name: String,
): String =
    when {
        "__proto__" in name || keyKind(spec) !in setOf(KeyKind.SIGNAL, KeyKind.CLASS) -> ""
        spec.valueKind == ValueKind.SIGNAL -> " Write a name with __ as the value: $prefix${spec.name}=\"$name\"."
        spec.valueKind != ValueKind.EXPRESSION || (keyKind(spec) == KeyKind.SIGNAL && '.' in name) -> ""
        else -> " Write a name with __ in the object form: ${objectExample(prefix + spec.name, name)}."
    }

/**
 * What `data-x:` with an empty key lacks besides the colon dropped: null when the attribute runs
 * without it as it stands, else the error the client raises.
 */
private fun emptyKeyNeeds(
    spec: AttributeSpec,
    hasValue: Boolean,
    cut: Boolean,
): String? =
    when {
        hasValue -> null
        spec.requires == Requires.VALUE && !cut -> "ValueRequired"
        spec.requires == Requires.EXCLUSIVE -> "KeyOrValueRequired"
        else -> null
    }

private fun emptyKeyAdvice(
    spec: AttributeSpec,
    prefix: String,
    hasValue: Boolean,
    cut: Boolean,
): String {
    if (spec.keyRequired) return "The key follows the colon, e.g. ${example(spec, 0, prefix)}."
    return when (emptyKeyNeeds(spec, hasValue, cut)) {
        "ValueRequired" -> {
            "Without the colon it is $prefix${spec.name}, which also needs a value; without one Datastar raises ValueRequired."
        }

        "KeyOrValueRequired" -> {
            "It needs a signal, as the key after the colon, e.g. ${example(spec, 0, prefix)}, or as the value without the colon, " +
                "e.g. ${example(spec, 1, prefix)}; without one Datastar raises KeyOrValueRequired."
        }

        else -> {
            "Without the colon it is $prefix${spec.name}."
        }
    }
}

/** The key as the client recases it: each value of the last `__case` in turn, or the attribute's default without one. */
internal fun clientCase(
    key: String,
    modifiers: List<ParsedModifier>,
    defaultCase: String,
): String = ClientCasing.modifyCasing(key, modifiers.lastOrNull { it.name == "case" }?.args?.distinct(), defaultCase)

/**
 * The keys of the object form [text] written `$foo` without quotes, where one of the [judged] issues says it does not
 * parse: the client rewrites the `$foo` to a read of the signal, which is no key.
 */
internal fun dollarKeys(
    text: String,
    judged: List<Issue>,
): List<Issue> {
    val open = text.indexOf('{')
    if (open < 0 || text.substring(0, open).isNotBlank() || judged.none { it.code == IssueCode.EXPRESSION_SYNTAX }) return emptyList()
    return objectKeys(text.substring(open + 1)).filter { it.key.startsWith("$") && it.start == it.nameStart }.map { k ->
        val bare = k.key.trimStart('$')
        val start = open + 1 + k.start
        Issue(
            start,
            open + 1 + k.end,
            "A key is written without the \$: Datastar rewrites ${k.key} here to ${clientRewrite(k.key).js}, which is no key, " +
                "so the expression does not compile. Write $bare.",
            Severity.ERROR,
            IssueCode.EXPRESSION_SYNTAX,
            listOf(Fix("Change to $bare", start, start + k.key.length - bare.length, "", certain = true)),
        )
    }
}

/** The DOM event a [key] in lower case names as the DOM's own property does, `click` of `onclick`; null for any other. */
internal fun Catalog.eventWithoutOn(key: String): String? =
    key.removePrefix("on").takeIf { bare ->
        bare != key && domEvents.any { it.name == bare } && domEvents.none { it.name == key }
    }

/** The event the attribute named [name] listens for, as the client recases its key, or null where it is no data-on with a key. */
internal fun Catalog.listensFor(
    name: String,
    prefix: String,
): String? {
    val parsed = parseAttributeName(name.asciiLowercase(), prefix) ?: return null
    if (parsed.spec?.name != "on" || parsed.key.isNullOrEmpty()) return null
    return clientCase(parsed.key, parsed.modifiers, "kebab")
}

/**
 * The DOM event [key] is once lowercased, where it is written with a capital and only its lower
 * case names one: `keyDown` is keydown, `DOMContentLoaded` is itself. Null otherwise.
 */
internal fun Catalog.lowercaseDomEvent(key: String): String? {
    val lower = key.asciiLowercase()
    if (lower == key || domEvents.none { it.name == lower } || domEvents.any { it.name == key }) return null
    return lower
}

/** The DOM event in mixed case that [key], written in lower case, is not: webkitanimationend for webkitAnimationEnd. */
internal fun Catalog.mixedCaseDomEvent(key: String): String? =
    domEvents.firstOrNull { it.name != key && it.name.asciiLowercase() == key }?.name

/**
 * The event a DSL call's expression is run for: `dataOnFetch`'s, the one `dataOn` is handed as a
 * literal, or the one a helper of data-on is named for, `dataOnKeydown`'s keydown.
 */
internal fun dslEvent(site: CallSite): String? =
    when (site.name) {
        "dataOnFetch" -> {
            DATASTAR_FETCH
        }

        "dataOn" -> {
            (site.named("event") ?: site.positional.firstOrNull())?.string?.takeIf { it.interpolations.isEmpty() }?.text
        }

        else -> {
            site.name
                .takeIf { Catalog.default.attributesByKotlin[it]?.name == "on" }
                ?.removePrefix("dataOn")
                ?.lowercase()
        }
    }

/** The event Datastar dispatches at each step of a backend action's request. */
internal const val DATASTAR_FETCH = "datastar-fetch"

/** What a key is to Datastar: the noun the messages and the hover use, from `keyCase` in the catalog. */
internal enum class KeyKind { SIGNAL, EVENT, CLASS, RAW }

internal fun keyKind(spec: AttributeSpec): KeyKind =
    when (spec.keyCase) {
        KeyCase.CAMEL -> KeyKind.SIGNAL
        KeyCase.KEBAB -> if (spec.name == "on") KeyKind.EVENT else KeyKind.CLASS
        else -> KeyKind.RAW
    }

/**
 * How Datastar reads a key written as [wire]: "the signal $fooBar", "the event widgetLoaded",
 * "the class isOpen", or, for a raw key, the key itself. One wording for the HTML warning, the
 * Kotlin wire hint and the hover note.
 */
internal fun keyReading(
    spec: AttributeSpec,
    name: String,
    wire: String,
): String =
    when (keyKind(spec)) {
        KeyKind.SIGNAL -> "the signal \$$name"
        KeyKind.EVENT -> "the event $name"
        KeyKind.CLASS -> "the class $name"
        KeyKind.RAW -> "the ${rawNoun(spec)} ${wire.substringBefore("__")}"
    }

/** What a key used as it stands names: an attribute, a CSS property, or the key `data-persist` stores the signals under. */
private fun rawNoun(spec: AttributeSpec): String =
    when {
        spec.keyIsAttributeName -> "attribute"
        spec.name == "style" -> "property"
        else -> "storage key"
    }

/** What a style property written with a capital is in CSS, as a sentence; empty for any other key. */
internal fun rawKeyNote(
    spec: AttributeSpec,
    prefix: String,
    key: String,
): String {
    if (spec.name != "style") return ""
    val css = AttributeKeys.cssProperty(key)
    // The object form writes a key kebab-case too (style.ts:50 in 1.0.5), so no form keeps a capital.
    return if (key.startsWith("--")) {
        " No form keeps a capital in a custom property: name it in kebab-case, here and in the CSS, as $css."
    } else {
        " A CSS property is written in kebab-case: $prefix${spec.name}:$css."
    }
}

/** The names data-on alone hands its expression. */
private val EVENT_READ = regex("""\b(?:evt|event)\b""")

private const val PROPERTY_MODIFIER = "__prop."

/** What is said of a request sent by an effect whose element has an indicator; [ready] where the indicator listens from the first. */
internal fun indicatorLoopMessage(
    effect: String,
    indicator: String,
    init: String,
    ready: Boolean,
): String =
    (
        if (ready) {
            "A request sent by $effect sets the signal of $indicator while the effect runs, so the effect reads that signal as well " +
                "and sends the request again and again. "
        } else {
            "A request $effect sends as it is applied starts before $indicator exists, which misses it, and a later one sets the " +
                "indicator's signal while the effect runs, so the effect sends it again and again. "
        }
    ) + "Send it from $init${if (ready) "" else ", after $indicator"}, or put it in @peek(() => ...)."

/** The modifiers of `data-on` with which it hears events sent to other elements than its own. */
private val LISTENS_ELSEWHERE = setOf("window", "document", "outside", "capture")

/** The markup and attribute rules, bound to one catalog. */
@InternalStreamlordApi
public class MarkupValidator(
    private val catalog: Catalog = Catalog.default,
) {
    private val expressions = ExpressionValidator(catalog)

    /** Every modifier's name, whichever attribute takes it. */
    private val modifierNames = catalog.attributes.flatMapTo(HashSet()) { a -> a.modifiers.map { it.name } }

    /** The actions the catalog lists as sending a request. */
    private val backendActions = catalog.actions.filter { it.kind == "backend" }.map { it.name }

    /** A call to one of them, written as Datastar parses it: no space before the parenthesis. */
    private val backendAction = regex("@(?:" + backendActions.joinToString("|") { Regex.escape(it) } + ")\\(")

    /** Validate the Datastar attributes on one tag. */
    public fun validateAttributes(
        tag: Tag,
        prefix: String,
    ): List<Issue> = validateAttributes(tag, prefix, null)

    /**
     * The one Datastar attribute the bare name of [attr] is one edit from, two letters swapped
     * among them, where something says the author meant Datastar. `data-test`, `data-kind` and
     * `data-unit` are honest names one edit from Datastar's, so the name alone says nothing. The
     * value says it where it reads a signal or calls an action of the catalog, as the client
     * finds them, at a place an expression could start, and holds no template of its own: `$5`,
     * `costs $five`, `{{ $foo }}` and `@if($x)` are money and another language. No value says it
     * where that attribute is written without one. An attribute that needs a key is never meant by
     * a name without one.
     */
    private fun meantAttribute(
        base: String,
        attr: Attribute,
    ): AttributeSpec? {
        val value = decodeEntities(attr.value.orEmpty()).text
        val near =
            catalog.attributes.filter { ElementsGuard.oneEditAway(base, it.name, swaps = true) }.singleOrNull()
                // data-show-if, data-init-load="@get('/x')": what follows the hyphen says when, not which attribute.
                ?: hyphenated(base)?.takeIf { it ->
                    value.isNotEmpty() &&
                        (base.removePrefix(it.name) in setOf("-if", "-when") || clientRewrite(value).rewrites.any { r -> !r.signal })
                } ?: return null
        if (near.keyRequired) return null
        if (value.isEmpty()) return near.takeIf { it.valueKind == ValueKind.NONE || it.valueKind == ValueKind.FILTER }
        return near.takeIf { readsAsDatastar(value) }
    }

    /** The attribute without a key that [base] starts with the name of, and a hyphen after it: `text-foo`, which the client looks up whole. */
    private fun hyphenated(base: String): AttributeSpec? =
        catalog.attributes.filter { !it.keyed && base.startsWith(it.name + "-") }.maxByOrNull { it.name.length }

    /**
     * `data-show-more="$open"`: an attribute of the author's own whose value reads a signal, which only `data-attr` sets
     * it from. A hint without a fix, since only the author knows which was meant.
     */
    private fun ownAttribute(
        attr: Attribute,
        base: String,
        prefix: String,
    ): Issue? {
        val value = attr.value ?: return null
        if (hyphenated(base) == null || !readsAsDatastar(decodeEntities(value).text)) return null
        val name = attr.name.asciiLowercase()
        return Issue(
            attr.nameStart,
            attr.nameEnd,
            "$name is not a Datastar attribute, so Datastar does not run its value. " +
                "To set the attribute from a signal, write ${prefix}attr:$name=${quoted(value)}.",
            Severity.HINT,
            IssueCode.UNKNOWN_ATTRIBUTE,
        )
    }

    /** The text of a fix as an attribute in [quote] holds it. */
    private fun inAttribute(
        text: String,
        quote: Char?,
    ): String = if (quote == null) text else text.replace(quote.toString(), if (quote == '"') "&quot;" else "&#39;")

    /** [value] in the quotes it does not hold. */
    private fun quoted(value: String): String = if ('"' in value) "'$value'" else "\"$value\""

    /** The key to write for a name written as [key], one with capitals with the hyphens they need, and the `__case` it needs where [case] is none. */
    private fun keyToWrite(
        spec: AttributeSpec,
        key: String,
        case: String?,
    ): String {
        val lower = key.asciiLowercase()
        return when {
            spec.keyIsAttributeName -> AttributeKeys.attributeName(key)
            !HAS_CAPITAL.containsMatchIn(key) || !HAS_LOWERCASE.containsMatchIn(key) -> lower
            keyKind(spec) == KeyKind.EVENT && case == null -> catalog.lowercaseDomEvent(key) ?: wireKey(key, spec, null) ?: lower
            else -> wireKey(key, spec, case)?.removeSuffix("__case.$case") ?: lower
        }
    }

    /**
     * `data-on-click`, `data-bind-value`: the key after a hyphen, as Datastar took it before 1.0, or a slip of an
     * attribute whose own name starts with `on-`, `data-on-intersects`. A name of the author's own may look the
     * same, `data-class-name="foo"`, so the name or the value has to say Datastar: a known event, a signal's
     * name with no value beside it, or a value that reads as the attribute's.
     */
    private fun hyphenForColon(
        attr: Attribute,
        parsed: ParsedAttribute,
        prefix: String,
    ): Issue? {
        val base = parsed.base
        val dash = base.indexOf('-')
        // data-on- has no key yet to move after a colon: a name half typed.
        if (parsed.key != null || dash <= 0 || dash == base.length - 1) return null
        val spec = catalog.attributesByName[base.substring(0, dash)]?.takeIf { it.keyed } ?: return null
        val from = prefix.length + dash + 1
        val written = attr.name.substring(from, prefix.length + base.length)
        val rest = written.asciiLowercase()
        val baseEnd = attr.nameStart + prefix.length + base.length

        fun issue(
            message: String,
            fix: Fix,
        ) = Issue(attr.nameStart, attr.nameEnd, message, Severity.WARNING, IssueCode.UNKNOWN_ATTRIBUTE, listOf(fix))
        if (spec.name == "on") {
            for ((slip, name) in NEAR_ON) {
                val m = slip.matchEntire(rest) ?: continue
                val duration = m.groupValues.getOrNull(1).orEmpty()
                val fixed = prefix + name + if (duration.isEmpty()) "" else "__duration.$duration"
                return issue(
                    "Unknown Datastar attribute $prefix$base. Did you mean $fixed?",
                    Fix("Change to $fixed", attr.nameStart, baseEnd, fixed),
                )
            }
        }
        if (!saysDatastar(spec, rest, decodeEntities(attr.value.orEmpty()).text)) return null
        val former = "$prefix$base is Datastar's pre-1.0 syntax, which 1.0 ignores."
        if (spec.name == "on" && rest == "load") {
            val init = catalog.attributesByName.getValue("init")
            val kept = parsed.modifiers.filter { m -> init.modifiers.any { it.name == m.name } }.joinToString("") { "__${it.text}" }
            val fixed = "${prefix}init"
            return issue(
                "$former An expression run when the element appears is $fixed.",
                Fix("Change to $fixed", attr.nameStart, attr.nameEnd, fixed + kept),
            )
        }
        val case = parsed.modifiers.firstOrNull { it.name == "case" }
        val key = (if (spec.name == "on") dottedModifiers(spec, rest) else null) ?: keyToWrite(spec, written, case?.args?.firstOrNull())
        if (HAS_CAPITAL.containsMatchIn(key)) {
            val fix = objectFormFix(attr, prefix + spec.name, key) ?: return null
            return issue(
                "$former SVG reads $key, a name with a capital, which the object form keeps: ${objectExample(prefix + spec.name, key)}.",
                fix,
            )
        }
        val fixed = "$prefix${spec.name}:$key"
        return issue("$former The key follows a colon: $fixed.", Fix("Change to $fixed", attr.nameStart, baseEnd, fixed))
    }

    /**
     * `data-on-interval.500ms`: a modifier after a dot on an attribute that takes no key, whose name Datastar then does not
     * know. A name of the author's own may hold a dot too, so without a modifier after it the value has to say Datastar.
     */
    private fun dottedAttribute(
        attr: Attribute,
        base: String,
        prefix: String,
    ): Issue? {
        val spec =
            catalog.attributesByName[base.substringBefore('.')]?.takeIf { '.' in base && !it.keyed && it.modifiers.isNotEmpty() }
                ?: return null
        val fixed = dottedModifiers(spec, base)?.let { prefix + it }
        if (fixed == null && !readsAsDatastar(decodeEntities(attr.value.orEmpty()).text)) return null
        val written = "$prefix$base"
        return Issue(
            attr.nameStart,
            attr.nameEnd,
            "Datastar reads the dots as part of the name, so it ignores $written. A modifier follows two underscores" +
                "${if (fixed == null) ", as in" else ":"} ${fixed ?: "$prefix${spec.name}__${spec.modifiers.first().name}"}.",
            Severity.WARNING,
            IssueCode.UNKNOWN_ATTRIBUTE,
            listOfNotNull(fixed?.let { Fix("Change to $it", attr.nameStart, attr.nameStart + written.length, it) }),
        )
    }

    /**
     * `data-on:click="@get("/x")"`: a quote inside the value of [attr], in the tag [tagSource], which ends the attribute early.
     * Told only where what stands up to a later quote, with the other kind inside, is an expression that compiles and the value
     * as it is is none.
     */
    private fun cutByQuote(
        tag: Tag,
        attr: Attribute,
        tagSource: String?,
        spec: AttributeSpec,
        prefix: String,
    ): Issue? {
        if (tagSource == null || !attr.quoted || attr.value == null || spec.valueKind != ValueKind.EXPRESSION) return null
        val from = attr.valueStart - tag.start
        val cut = attr.valueEnd - tag.start
        val quote = tagSource.getOrNull(cut)?.takeIf { it == '"' || it == '\'' } ?: return null

        fun ends(at: Int) =
            tagSource.getOrNull(at + 1).let { it == null || it.isWhitespace() || it == '>' } || tagSource.startsWith("/>", at + 1)

        fun compiles(value: String) =
            value.isNotBlank() &&
                expressions.validate(decodeEntities(value).text, attribute = spec, prefix = prefix).none { it.severity == Severity.ERROR }
        if (ends(cut) || compiles(attr.value)) return null
        val other = if (quote == '"') '\'' else '"'
        val inner = ArrayList<Int>()
        var at = cut
        while (at >= 0) {
            val value = tagSource.substring(from, at)
            if (inner.size % 2 == 0 && inner.isNotEmpty() && ends(at)) {
                val written = value.replace(quote, other)
                if (hasTemplateSyntax(written) || !compiles(written)) return null
                val edits = inner.drop(1).map { Edit(tag.start + it, tag.start + it + 1, other.toString()) }
                val first = tag.start + inner.first()
                val gets = if (attr.value.isEmpty()) "nothing" else "only ${shortened(attr.value)}"
                return Issue(
                    first,
                    first + 1,
                    "This $quote ends the attribute, so Datastar gets $gets. Write $other inside it: ${shortened(written)}.",
                    Severity.ERROR,
                    IssueCode.EXPRESSION_SYNTAX,
                    listOf(Fix("Change the quotes inside to $other", first, first + 1, other.toString(), edits, certain = true)),
                )
            }
            inner += at
            at = tagSource.indexOf(quote, at + 1)
        }
        return null
    }

    /** Whether the key [rest] or the [value] of what looks like [spec] with a hyphen for its colon says Datastar is meant. */
    private fun saysDatastar(
        spec: AttributeSpec,
        rest: String,
        value: String,
    ): Boolean {
        if (spec.valueKind == ValueKind.SIGNAL) return value.isEmpty()
        if (readsAsDatastar(value)) return true
        // The first statement alone: `save(); close()`.
        val kind by lazy(LazyThreadSafetyMode.NONE) {
            JsParser
                .expression(clientRewrite(value.substringBefore(';')).js)
                .takeIf { it.error == null }
                ?.nodes
                ?.lastOrNull()
                ?.type
        }
        return when (spec.name) {
            "on" -> {
                rest.substringBefore('.').let { e -> e.startsWith("datastar-") || catalog.domEvents.any { it.name == e } } ||
                    kind in EFFECTS
            }

            "signals" -> {
                value.isEmpty() || kind in LITERALS
            }

            "computed" -> {
                kind in LITERALS
            }

            else -> {
                false
            }
        }
    }

    /**
     * Whether [value] reads a signal or calls an action of the catalog, as the client finds them, at
     * a place an expression could start, with no template of its own: `$5`, `costs $five`,
     * `{{ $foo }}` and `@if($x)` are money and another language.
     */
    private fun readsAsDatastar(value: String): Boolean {
        val read = clientRewrite(value).rewrites
        return !hasTemplateSyntax(
            value,
        ) && "<?" !in value && "<%" !in value && read.all { it.signal || it.name in catalog.actionsByName } &&
            read.any { r ->
                !r.signal ||
                    (
                        r.name.first().let { it.isLetter() || it == '_' } &&
                            value.lastNonSpaceBefore(r.start).let { it == null || it in EXPRESSION_STARTS }
                    )
            }
    }

    /**
     * What to do where [value] of the attribute [name] fails as Datastar's and reads nothing of it,
     * as Knockout's `data-bind="text: name"` and a share button's `data-text="Check this out"` do:
     * keep Datastar off the element. Empty where the value reads a signal or calls an action.
     */
    private fun foreignNote(
        name: String,
        prefix: String,
        value: String,
    ): String {
        if (FOREIGN_VALUE.matchEntire(value) == null || clientRewrite(value).rewrites.isNotEmpty()) return ""
        val alias = if (prefix == CatalogNames.PREFIX) ", or an aliased bundle," else ""
        return " If ${name.asciiLowercase()} is another library's here, ${prefix}ignore on the element$alias keeps Datastar off it."
    }

    /**
     * A plain `data-*` Datastar attribute where the prefix is an alias: the aliased client reads
     * only names with the alias and ignores this one. Another library may use the same plain names,
     * which is why one aliases, so only a key, a modifier or a value that reads as Datastar's says
     * the author meant Datastar.
     */
    private fun plainUnderAlias(
        attr: Attribute,
        lower: String,
        prefix: String,
        prefixSetting: String,
    ): Issue? {
        if (prefix == CatalogNames.PREFIX || !lower.startsWith(CatalogNames.PREFIX)) return null
        val parsed = catalog.parseAttributeName(lower, CatalogNames.PREFIX)?.takeIf { it.spec != null } ?: return null
        val value = attr.value?.let { decodeEntities(it).text }.orEmpty()
        // A value the client reads as a signal's name says Datastar only where it is one: Knockout's data-bind="text: name" is not.
        val datastar =
            if (parsed.spec!!.valueKind == ValueKind.SIGNAL) BARE_SIGNAL.matchEntire(value.trim()) != null else readsAsDatastar(value)
        if (parsed.key == null && parsed.modifiers.isEmpty() && !datastar) return null
        val aliased = prefix + attr.name.substring(CatalogNames.PREFIX.length)
        return Issue(
            attr.nameStart,
            attr.nameEnd,
            "The prefix is set to $prefix, so Datastar ignores ${attr.name}. Check $prefixSetting.",
            Severity.WARNING,
            IssueCode.PREFIX_MISMATCH,
            fixes = listOf(Fix("Change to $aliased", attr.nameStart, attr.nameStart + CatalogNames.PREFIX.length, prefix, certain = true)),
        )
    }

    /**
     * Validate the Datastar attributes on one tag, whose text is [tagSource]: with it, a template
     * construct the tokenizer stepped over inside the tag is seen too. [kotlin] says the names are
     * written in Kotlin source, where `$name` and `${...}` are templates.
     */
    public fun validateAttributes(
        tag: Tag,
        prefix: String,
        tagSource: String?,
        page: PageNames = PageNames.NONE,
        kotlin: Boolean = false,
        prefixSetting: String = PREFIX_SETTING,
        movable: Boolean = true,
        engine: TemplateEngine? = null,
        inBraces: Set<String> = emptySet(),
    ): List<Issue> {
        val issues = ArrayList<Issue>()
        for (attr in tag.attributes) {
            val lower = attr.name.asciiLowercase()
            // data-star-rating is another library's: only a name the aliased bundle reads is an aliased Datastar attribute.
            if (prefix == CatalogNames.PREFIX && lower.startsWith(CatalogNames.ALIASED_PREFIX) &&
                catalog.parseAttributeName(lower, CatalogNames.ALIASED_PREFIX)?.spec != null
            ) {
                issues +=
                    Issue(
                        attr.nameStart,
                        attr.nameEnd,
                        "This is an aliased Datastar attribute, but the prefix is set to data-. Check $prefixSetting.",
                        Severity.WARNING,
                        IssueCode.PREFIX_MISMATCH,
                    )
                continue
            }
            if (!lower.startsWith(prefix)) {
                plainUnderAlias(attr, lower, prefix, prefixSetting)?.let { issues += it }
                // th:data-text="${name}": Thymeleaf writes the attribute Datastar runs.
                if (!kotlin) issues += catalog.thymeleafValueIssues(attr, prefix)
                continue
            }
            val parsed = catalog.parseAttributeName(lower, prefix) ?: continue
            val nameEnd = attr.nameEnd
            val spec = parsed.spec
            // data-on:${evt}, data-signals:{{ name }}, attributes["data-bind:$key"], Razor's data-bind:@Model.Key: a template construct
            // cut the name short or stands in it, so the key, its modifiers and the value that went with
            // the name are not known until the page is rendered.
            val cut = tagSource != null && cutByTemplate(tagSource, nameEnd - tag.start)
            val templated =
                cut || hasTemplateSyntax(attr.name) || (kotlin && KOTLIN_TEMPLATE.containsMatchIn(attr.name)) ||
                    (engine == TemplateEngine.RAZOR && razorConstructs(attr.name).isNotEmpty())
            if (spec == null && templated) continue
            if (spec == null) {
                // The rule of the runtime guard, which a key or a modifier after the name makes stricter.
                val near =
                    ElementsGuard
                        .nearAttribute(parsed.base, lower.substring(prefix.length + parsed.base.length), !attr.value.isNullOrEmpty())
                        ?.let { catalog.attributesByName.getValue(it) }
                val baseEnd = attr.nameStart + prefix.length + parsed.base.length

                // A name the guard refuses is a mistake for certain; one it lets pass may be the author's own.
                fun nearName(
                    meant: AttributeSpec,
                    sure: Boolean,
                ): Issue {
                    val written = "$prefix${parsed.base}"
                    val message = if (sure) "Unknown Datastar attribute $written." else "$written is not a Datastar attribute."
                    return Issue(
                        start = attr.nameStart,
                        end = nameEnd,
                        message = "$message Did you mean $prefix${meant.name}?",
                        severity = if (sure) Severity.WARNING else Severity.HINT,
                        code = IssueCode.UNKNOWN_ATTRIBUTE,
                        fixes = listOf(Fix("Change to $prefix${meant.name}", attr.nameStart, baseEnd, "$prefix${meant.name}")),
                    )
                }
                if (near != null) {
                    issues += nearName(near, sure = true)
                    continue
                }
                val former = dottedAttribute(attr, parsed.base, prefix) ?: hyphenForColon(attr, parsed, prefix)
                if (former != null) {
                    issues += former
                } else if (parsed.key == null && catalog.eventWithoutOn(parsed.base) != null &&
                    readsAsDatastar(decodeEntities(attr.value.orEmpty()).text)
                ) {
                    val meant = "${prefix}on:" + catalog.eventWithoutOn(parsed.base)
                    issues +=
                        Issue(
                            attr.nameStart,
                            nameEnd,
                            "$prefix${parsed.base} is not a Datastar attribute, so its value never runs. Did you mean $meant?",
                            Severity.WARNING,
                            IssueCode.UNKNOWN_ATTRIBUTE,
                            listOf(Fix("Change to $meant", attr.nameStart, baseEnd, meant)),
                        )
                } else if (parsed.key == null && parsed.modifiers.isEmpty()) {
                    val meant = meantAttribute(parsed.base, attr)
                    (if (meant != null) nearName(meant, sure = false) else ownAttribute(attr, parsed.base, prefix))?.let { issues += it }
                }
                continue
            }
            val unknown = if (templated) emptyList() else parsed.modifiers.filter { m -> spec.modifiers.none { it.name == m.name } }
            if (parsed.key == "" && parsed.modifiers.firstOrNull() in unknown) {
                val name = attr.name.substring(attr.name.indexOf(':') + 1)
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "Datastar reads __ as the start of a modifier, so this has no key.${underscoreForm(spec, prefix, name)}",
                        Severity.WARNING,
                        IssueCode.UNKNOWN_ATTRIBUTE,
                    )
                continue
            }
            if (parsed.key == "" && !templated) {
                // data-indicator: the client splits the key off at a colon with something after it, so it
                // looks up an attribute named indicator:, finds none and leaves the element alone.
                val colonEnd = attr.nameStart + prefix.length + spec.name.length + 1
                issues +=
                    Issue(
                        start = attr.nameStart,
                        end = nameEnd,
                        message =
                            "$prefix${spec.name}: has an empty key, so Datastar reads ${spec.name}: as an attribute it does not have " +
                                "and does nothing with it. " + emptyKeyAdvice(spec, prefix, !attr.value.isNullOrEmpty(), cut),
                        severity = Severity.WARNING,
                        code = IssueCode.UNKNOWN_ATTRIBUTE,
                        // Only where the attribute runs without the colon: data-text with no value raises ValueRequired.
                        fixes =
                            if (spec.keyRequired || emptyKeyNeeds(spec, !attr.value.isNullOrEmpty(), cut) != null) {
                                emptyList()
                            } else {
                                listOf(Fix("Change to $prefix${spec.name}", colonEnd - 1, colonEnd, ""))
                            },
                    )
                continue
            }
            if (spec.pro) {
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "$prefix${spec.name} is a Datastar Pro attribute; it needs the Pro bundle.",
                        Severity.HINT,
                        IssueCode.PRO_ATTRIBUTE,
                    )
            }
            if (spec.keyRequired && parsed.key.isNullOrEmpty() && !templated) {
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "$prefix${spec.name} needs a key, e.g. ${example(spec, 0, prefix)}.",
                        Severity.ERROR,
                        IssueCode.MISSING_KEY,
                    )
            }
            if (!spec.keyed && parsed.key != null && parsed.key !in spec.keys && !templated) {
                // The client looks these up by their whole name rather than as a plugin, which would raise.
                val lookedUp = spec.valueKind == ValueKind.NONE || spec.valueKind == ValueKind.TEXT || spec.name == "on-signal-patch-filter"
                val write =
                    "$prefix${spec.name}" +
                        if (spec.valueKind == ValueKind.EXPRESSION || spec.valueKind == ValueKind.TEXT) "=\"...\"" else ""
                val outcome =
                    if (lookedUp) ", so Datastar does not read this one" else "; Datastar raises KeyNotAllowed and does not run it"
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "$prefix${spec.name} does not take a key$outcome. Write $write.",
                        Severity.ERROR,
                        IssueCode.UNEXPECTED_KEY,
                    )
            }
            val early = if (kotlin || templated) null else cutByQuote(tag, attr, tagSource, spec, prefix)
            if (early != null) {
                issues += early
                continue
            }
            if (spec.name == "bind" && !templated) propertyCase(attr)?.let { issues += it }
            if (parsed.key != null && !templated) issues += validateKeyCase(attr, parsed, spec, prefix, tag)
            val named = validateSignalNames(attr, parsed, spec, prefix, templated)
            issues += named
            if (!templated) issues += validateDottedKey(attr, parsed, spec, prefix)
            val hasKey = !parsed.key.isNullOrEmpty() || templated
            val hasValue = !attr.value.isNullOrEmpty()
            if (spec.requires == Requires.VALUE && !hasValue && !cut) {
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "$prefix${spec.name} needs a value; without one Datastar raises ValueRequired.",
                        Severity.ERROR,
                        IssueCode.MISSING_VALUE,
                    )
            }
            // The client merges no value, an empty one, null and undefined under the key alike: the signal is
            // removed, and __ifmissing leaves it as it is.
            val unset =
                if (spec.name == "signals" && !parsed.key.isNullOrEmpty() && !templated && !cut) {
                    when (attr.value?.trim()) {
                        null, "" -> "has no value"
                        "null" -> "is null"
                        "undefined" -> "is undefined"
                        else -> null
                    }
                } else {
                    null
                }
            if (unset != null) {
                val written = attr.name.substring(prefix.length + spec.name.length + 1)
                val signal = ClientCasing.readKey(written)
                val key = written.substringBefore("__")
                val case =
                    parsed.modifiers
                        .firstOrNull { it.name == "case" }
                        ?.args
                        ?.firstOrNull()
                val such = "$prefix${spec.name}:" + keyToWrite(spec, key, case) + written.drop(key.length)
                val does =
                    if (parsed.modifiers.any { it.name == "ifmissing" }) {
                        ", and with __ifmissing Datastar leaves $signal as it is"
                    } else {
                        ": Datastar removes $signal if it is there"
                    }
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "${attr.name} $unset, so it does not declare $signal$does. " +
                            "Give it the value it starts as, such as $such=\"''\".",
                        Severity.WARNING,
                        IssueCode.SIGNAL_NULL,
                    )
            }
            if (spec.requires == Requires.EXCLUSIVE && hasKey == hasValue) {
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        if (hasKey) {
                            "$prefix${spec.name} takes the signal as a key or as a value, not both; Datastar raises KeyAndValueProvided."
                        } else {
                            "$prefix${spec.name} needs a signal, as a key or as a value; without one Datastar raises KeyOrValueRequired."
                        },
                        Severity.ERROR,
                        if (hasKey) IssueCode.KEY_AND_VALUE else IssueCode.MISSING_KEY_OR_VALUE,
                    )
            }
            if (spec.onlyOn != null && tag.name !in spec.onlyOn) {
                issues +=
                    Issue(
                        attr.nameStart,
                        nameEnd,
                        "$prefix${spec.name} only works on <${spec.onlyOn.joinToString(">, <")}>.",
                        Severity.WARNING,
                        IssueCode.WRONG_ELEMENT,
                    )
            }
            // The client reads the nonce off <html> as it loads and throws for an empty one (csp.ts:9-16);
            // the policy's nonce-source takes a base64 value only, and a browser ignores any other.
            if (spec.name == "nonce" && tag.name == "html" && !templated) {
                val raw = attr.value.orEmpty()
                if (raw.isEmpty()) {
                    issues += Issue(attr.nameStart, nameEnd, CspNonce.problem("")!!, Severity.ERROR, IssueCode.MISSING_NONCE)
                } else if (!templatedNonce(raw)) {
                    CspNonce.problem(decodeEntities(raw).text)?.let { problem ->
                        // The policy match compares the nonce trimmed, so one with white space around it alone still runs.
                        val effect =
                            if (CspNonce.problem(nonceValue(raw)) == null) {
                                "Drop the white space around it."
                            } else {
                                "A browser ignores such a nonce in the policy and blocks what it would allow."
                            }
                        issues +=
                            Issue(
                                attr.valueStart,
                                attr.valueEnd,
                                "$problem. $effect",
                                Severity.WARNING,
                                IssueCode.INVALID_NONCE,
                            )
                    }
                }
            }
            // data-on:my__event: the event is the key before the first __, so the name the author may have
            // meant whole is cut there, and recased as __case says.
            val listensFor =
                if (spec.name == "on" && !parsed.key.isNullOrEmpty()) {
                    ", so it listens for the event ${clientCase(parsed.key, parsed.modifiers, "kebab")}"
                } else {
                    ""
                }
            val defaultCase =
                spec.keyCase
                    ?.takeIf { it != KeyCase.RAW }
                    ?.name
                    ?.lowercase() ?: "kebab"
            // The name the client reads from the key as it is written, and from the key without a __case.
            val readName = clientCase(parsed.key.orEmpty(), parsed.modifiers, defaultCase)
            val declares =
                if (keyKind(spec) == KeyKind.SIGNAL && !parsed.key.isNullOrEmpty()) {
                    val default = clientCase(parsed.key, emptyList(), defaultCase)
                    ", so it declares the signal \$$readName" +
                        if (readName != parsed.key || default == readName) "" else ", not \$$default"
                } else {
                    listensFor
                }
            // data-class:card__title: the name the author meant whole, cut where Datastar's modifiers start. A
            // modifier of another attribute, or one with an argument, was meant as a modifier: data-bind:x__debounce.500ms.
            val nameParts by lazy(LazyThreadSafetyMode.NONE) {
                !parsed.key.isNullOrEmpty() && unknown.none { it.args.isNotEmpty() || it.name in modifierNames }
            }
            val meant by lazy(LazyThreadSafetyMode.NONE) {
                val whole =
                    attr.name.substring(attr.name.indexOf(':') + 1).substringBefore("__") +
                        unknown.joinToString("") { "__" + attr.name.substring(it.offset, it.offset + it.text.length) }
                clientCase(whole, parsed.modifiers, defaultCase)
            }
            val form by lazy(LazyThreadSafetyMode.NONE) { underscoreForm(spec, prefix, meant) }
            for (mod in if (templated) emptyList() else parsed.modifiers) {
                val mend = attr.nameStart + mod.offset + mod.text.length
                // An empty modifier has no text to underline: the `__` that opens it is marked.
                val mstart = if (mod.text.isEmpty()) mend - 2 else mend - mod.text.length
                val mspec = spec.modifiers.firstOrNull { it.name == mod.name }
                if (mspec == null) {
                    // Datastar ignores a modifier it does not know and runs the handler anyway, so
                    // these are warnings. __debounce_150ms: an argument joined with an underscore,
                    // which Datastar reads as one unknown name. Arguments follow a dot.
                    val dotted = dottedArguments(mod.name, spec)
                    if (dotted != null) {
                        issues +=
                            Issue(
                                start = mstart,
                                end = mend,
                                message =
                                    "Unknown modifier __${mod.name} on $prefix${spec.name}, which Datastar ignores$listensFor. " +
                                        "A modifier's arguments follow a dot: __$dotted.",
                                severity = Severity.WARNING,
                                code = IssueCode.UNKNOWN_MODIFIER,
                                fixes = listOf(Fix("Change to __$dotted", mstart, mstart + mod.name.length, dotted)),
                            )
                        continue
                    }
                    val near = meantModifier(mod, spec)
                    if (near == null && nameParts && form.isNotEmpty()) {
                        if (mod !== unknown.first()) continue
                        val signal = keyKind(spec) == KeyKind.SIGNAL
                        issues +=
                            Issue(
                                mstart,
                                mend,
                                "Datastar reads __ as the start of a modifier, so this ${if (signal) "declares" else "sets"} " +
                                    "${keyReading(spec, readName, readName)}, not ${if (signal) "\$" else ""}$meant.$form",
                                Severity.WARNING,
                                IssueCode.UNKNOWN_MODIFIER,
                            )
                        continue
                    }
                    issues +=
                        Issue(
                            start = mstart,
                            end = mend,
                            message =
                                "Unknown modifier __${mod.name} on $prefix${spec.name}, which Datastar ignores$listensFor." +
                                    (near?.let { " Did you mean __$it?" } ?: ""),
                            severity = Severity.WARNING,
                            code = IssueCode.UNKNOWN_MODIFIER,
                            fixes = listOfNotNull(near?.let { Fix("Change to __$it", mstart, mstart + mod.name.length, it) }),
                        )
                    continue
                }
                // The modifiers are a Map in parseAttributeKey: the last one of a name is the one read.
                val last = parsed.modifiers.last { it.name == mod.name }
                if (last !== mod) {
                    if (last.args != mod.args) {
                        issues +=
                            Issue(
                                mstart,
                                mend,
                                "Datastar reads only the last __${mod.name}, __${last.text}, and ignores this one.",
                                Severity.WARNING,
                                IssueCode.MODIFIER_ARGS,
                            )
                    }
                    continue
                }
                // What a Pro plugin reads of a modifier its reference does not list is not known here.
                if (spec.pro && !mspec.listed) continue
                val present = parsed.modifiers.filter { it !== mod }.map { it.name }
                issues += validateModifierArgs(mspec, mod.args, mstart, mend, spec, present, declares)
            }
            val value = attr.value
            // An empty value is no value to the client, which raises ValueRequired where one is
            // needed and otherwise runs nothing: an empty expression, as a blank one is.
            if (value == "" && unset == null && spec.valueKind == ValueKind.EXPRESSION && spec.requires != Requires.VALUE) {
                issues += Issue(attr.nameStart, nameEnd, emptyExpression(spec), Severity.WARNING, IssueCode.EMPTY_EXPRESSION)
            }
            // A template tag that writes a value into what Datastar runs, data-text="'{{ name }}'"; in Kotlin `{{` is text.
            if (!kotlin && !cut) issues += catalog.templateValueIssues(tag, tagSource, attr, spec, parsed.key, prefix, engine, inBraces)
            // The value as the checks judge it, the file's engine's own syntax masked; null where it waits for rendering.
            val masked = value?.let { judgedValue(it, engine) }
            val expression = value?.let { judgedValue(it, engine, aroundPlaceholders = true) }
            // A blank value of a signal's key is told of above, as the value it lacks.
            val told = unset != null && expression?.isBlank() == true
            if (expression != null && spec.valueKind == ValueKind.EXPRESSION && expression.isNotEmpty() && !told) {
                val decoded = decodeEntities(expression)
                val quote = tagSource?.getOrNull(attr.valueStart - 1 - tag.start)?.takeIf { attr.quoted }

                fun source(
                    start: Int,
                    end: Int,
                ): Pair<Int, Int> {
                    val from = decoded.toSource(start)
                    return attr.valueStart + from to attr.valueStart + if (end > start) maxOf(decoded.toSource(end), from + 1) else from
                }
                val event =
                    if (spec.name == "on" &&
                        !parsed.key.isNullOrEmpty()
                    ) {
                        clientCase(parsed.key, parsed.modifiers, "kebab")
                    } else {
                        null
                    }
                val foreign = if (parsed.key == null && parsed.modifiers.isEmpty()) foreignNote(attr.name, prefix, decoded.text) else ""
                val objectForm = parsed.key == null && spec.keyed && !hasTemplateSyntax(value)
                val judged =
                    expressions.validate(
                        decoded.text,
                        page = page,
                        attribute = spec,
                        event = event,
                        prefix = prefix,
                        objectForm = objectForm,
                    )
                val dollars = if (objectForm) dollarKeys(decoded.text, judged) else emptyList()
                for (issue in dollars.ifEmpty { aroundPlaceholders(decoded.text, judged) }) {
                    if (spec.name == "computed" && issue.readsItself(decoded.text, parsed.key)) continue
                    val (start, end) = source(issue.start, issue.end)
                    issues +=
                        issue.copy(
                            start = start,
                            end = end,
                            message =
                                if (issue.code == IssueCode.EXPRESSION_SYNTAX && foreign.isNotEmpty() && dollars.isEmpty()) {
                                    issue.message.removeSuffix(".") + "." + foreign
                                } else {
                                    issue.message
                                },
                            fixes =
                                issue.fixes.map {
                                    source(it.start, it.end).let { (s, e) ->
                                        it.copy(start = s, end = e, text = inAttribute(it.text, quote))
                                    }
                                },
                        )
                }
            }
            if (masked != null && spec.valueKind == ValueKind.FILTER && masked.isNotBlank()) {
                issues += validateFilter(attr, spec, prefix)
            }
            if (spec.name == "computed" && parsed.key == null && masked != null && masked.isNotBlank()) {
                issues += validateComputedObject(attr, prefix)
            }
            if (value != null && masked != null && spec.valueKind == ValueKind.SIGNAL && value.isNotBlank() &&
                named.none { it.start >= attr.valueStart } && SIGNAL_NAME.matchEntire(value.trim()) == null
            ) {
                issues +=
                    Issue(
                        attr.valueStart,
                        attr.valueEnd,
                        "$prefix${spec.name} takes a signal name, not an expression." +
                            if (parsed.key == null && parsed.modifiers.isEmpty()) foreignNote(attr.name, prefix, value) else "",
                        Severity.WARNING,
                        IssueCode.SIGNAL_NAME_EXPECTED,
                    )
            }
            if (spec.valueKind == ValueKind.NONE && value != null && value.isNotBlank()) {
                issues +=
                    Issue(
                        attr.valueStart,
                        attr.valueEnd,
                        "$prefix${spec.name} takes no value, and works whatever the value is. To turn it off, remove the attribute.",
                        Severity.WARNING,
                        IssueCode.UNEXPECTED_VALUE,
                    )
            }
        }
        // attributes["..."] in Kotlin sets one attribute of an element whose others the code around it sets.
        if (!kotlin) issues += filterWithoutListener(tag, prefix)
        issues += indicatorWithoutAction(tag, prefix, tagSource)
        issues += indicatorAfterInit(tag, prefix, tagSource, movable)
        issues += indicatorLoop(tag, prefix)
        issues += showWithHidden(tag, prefix, tagSource)
        issues += repeatedAttributes(tag, prefix, tagSource)
        val bare = tag.attributes.filter { it.value != null && !it.quoted }
        if (bare.isEmpty()) return issues

        // A value without quotes ends at a space or a `>`, and a quote at its start would be the attribute's.
        fun breaks(fix: Fix) =
            bare.any { fix.start >= it.valueStart && fix.end <= it.valueEnd } && fix.text.any { it.isWhitespace() || it in "\"'`=<>" }
        return issues.map { issue -> if (issue.fixes.any(::breaks)) issue.copy(fixes = issue.fixes.filterNot(::breaks)) else issue }
    }

    /**
     * The checks that read the whole document [src] of [tags], of which the client applies [applied]: a
     * signal two indicators write, an indicator beside a form that may never end its request, a
     * `<meta>` policy Datastar cannot run under, and in a patch the `</template>` that ends Datastar's template, which
     * starts at [patchEnd]. [parents] gives the element each tag's element stands in, as core's
     * walk reads it. The fix that adds the nonce is offered where the text is [movable], as in [validateAttributes].
     * The indicator checks judge no element from the first `<form>` inside a form ([nestedForm]) on: a page drops
     * the inner one, a patch keeps both, and which the file is cannot always be told.
     */
    internal fun documentIssues(
        src: String,
        tags: List<Tag>,
        applied: List<Tag>,
        parents: Map<Int, Tag?>,
        prefix: String,
        movable: Boolean,
        patchEnd: Int = -1,
    ): List<Issue> {
        val nested = nestedForm(tags)
        val known = applied.takeWhile { it.start < nested }
        return sharedIndicators(src, tags, known, prefix) + indicatorsWithInvalidForm(src, tags, known, prefix, FormsAround(parents)) +
            metaPolicy(src, tags, applied, prefix, movable) + strayTemplateEnd(tags, patchEnd)
    }

    /**
     * The `</template>` of a patch that ends no `<template>` the file opened, which starts at [patchEnd]: it ends the
     * template Datastar parses the patch in, and Datastar patches in nothing after it, so what follows declares and
     * applies nothing. A partial may close a template another file opens, which the file cannot show, so it is a
     * warning, which a `<!--suppress -->` silences.
     */
    private fun strayTemplateEnd(
        tags: List<Tag>,
        patchEnd: Int,
    ): List<Issue> {
        if (patchEnd < 0) return emptyList()
        val end = tags.firstOrNull { it.closing && it.start == patchEnd } ?: return emptyList()
        return listOf(
            Issue(
                end.start,
                end.end,
                "This </template> ends no <template> the file opened, so it ends the one Datastar parses the patch in, and " +
                    "Datastar patches in nothing after it. Remove it, or, where another file opens the template it ends, " +
                    "silence it with <!--suppress ${topicOf(IssueCode.STRAY_TEMPLATE_END).inspection} -->.",
                Severity.WARNING,
                IssueCode.STRAY_TEMPLATE_END,
            ),
        )
    }

    /**
     * Whether [src], the markup of [tags], is plain HTML, which no template engine writes: none of it is a template's
     * construct ([TEMPLATE_SYNTAX]) outside the values of Datastar's attributes, which hold `@get` and braces of their
     * own, and none in those values or in a script as [hasTemplateSyntax] reads them; no text outside the tags, a script
     * and a style holds a mark of [TEMPLATE_TEXT]; no element is named with a colon, `<c:if>`, or is a `<template>`; and
     * no attribute but Datastar's is an engine's ([engineAttribute]). Plain markup that only looks templated,
     * `<p>Use @if</p>`, a CSS `@import` or a JSDoc `@param`, is taken for a template. With [own], a [SIGNAL_IN_BRACES]
     * counts for none, but in `data-signals`, whose values an engine writes.
     */
    private fun plainHtml(
        src: String,
        tags: List<Tag>,
        prefix: String,
        own: Boolean = false,
    ): Boolean {
        val outside = src.toCharArray()
        val text = StringBuilder(src.substring(0, tags.firstOrNull()?.start ?: src.length))
        for ((n, tag) in tags.withIndex()) {
            if (':' in tag.name || tag.name == "template") return false
            val next = tags.getOrNull(n + 1)?.start ?: src.length
            when {
                tag.closing || (tag.name != "script" && tag.name != "style") -> text.append(' ').append(src, tag.end, next)
                tag.name == "script" && hasTemplateSyntax(src.substring(tag.end, next)) -> return false
                tag.name == "script" -> outside.fill(' ', tag.end, next)
            }
            for (a in tag.attributes) {
                val name = a.name.asciiLowercase()
                if (catalog.parseAttributeName(name, prefix)?.spec == null) {
                    // A name under the bundle's prefix that is no Datastar attribute is a slip of one, `data-signal:count`, not an engine's.
                    val slip = name.startsWith(prefix) && !ENGINE_PREFIX.matchesAt(name, 0) && name.none { it in DIRECTIVE_CHARACTERS }
                    if (!slip && engineAttribute(name)) return false
                } else if (a.value != null) {
                    val value = if (own && !name.startsWith("${prefix}signals")) a.value.replace(SIGNAL_IN_BRACES, "") else a.value
                    if (hasTemplateSyntax(value)) return false
                    outside.fill(' ', a.valueStart, a.valueEnd)
                }
            }
        }
        return !TEMPLATE_SYNTAX.containsMatchIn(outside.concatToString()) && !TEMPLATE_TEXT.containsMatchIn(text)
    }

    /**
     * The signals [src] declares, where it is a page no template engine writes that has one of them in braces,
     * `data-text="{{ $name }}"`: there the braces are the author's idea of Datastar's syntax. Empty in any other page.
     */
    internal fun signalsInBraces(
        src: String,
        tags: List<Tag>,
        prefix: String,
        engine: TemplateEngine?,
    ): Set<String> {
        if (engine != null || !SIGNAL_IN_BRACES.containsMatchIn(src) || !plainHtml(src, tags, prefix, own = true)) return emptySet()
        return collectSignalDefinitions(Source(src, SourceLanguage.HTML, prefix))
    }

    /**
     * A second `data-indicator` that writes the signal another element's writes: each counts only its
     * own element's requests and sets the signal from its own count (indicator.ts), so the first
     * request to end sets the signal false while the other still runs. It is told only in [plainHtml],
     * where every element is written: a template may write the two in branches of which only one is
     * written, which the analysis cannot tell, so in a template none is told.
     */
    private fun sharedIndicators(
        src: String,
        tags: List<Tag>,
        applied: List<Tag>,
        prefix: String,
    ): List<Issue> {
        val plain by lazy(LazyThreadSafetyMode.NONE) { plainHtml(src, tags, prefix) }
        val seen = HashSet<String>()
        return applied.mapNotNull { tag ->
            val indicator = indicatorOf(tag, prefix) ?: return@mapNotNull null
            val parsed = catalog.parseAttributeName(indicator.name.asciiLowercase(), prefix) ?: return@mapNotNull null
            val signal = if (parsed.key.isNullOrEmpty()) indicator.value?.trim() else clientCase(parsed.key, parsed.modifiers, "camel")
            // A name Kotlin fills in is not known until the page renders.
            if (signal == null || PLACEHOLDER in signal || SIGNAL_NAME.matchEntire(signal) == null) return@mapNotNull null
            if (seen.add(signal) || !plain) return@mapNotNull null
            Issue(
                indicator.nameStart,
                indicator.nameEnd,
                "Another ${prefix}indicator writes the signal $signal too. Each counts only its own element's requests, " +
                    "so the first to end sets $signal false while the other still runs. Give each its own signal.",
                Severity.WARNING,
                IssueCode.INDICATOR_SHARED,
            )
        }
    }

    /**
     * A `<meta>` policy in the head that Datastar cannot run under, or needs less of. Without
     * `data-nonce` on `<html>` the client compiles each expression with `Function`, which a
     * `script-src` (or `default-src`) without `'unsafe-eval'` blocks; with one it compiles through
     * nonce scripts and never evaluates (csp.ts), which a policy blocks unless its `script-src-elem`
     * (or `script-src`, or `default-src`) allows the nonce. A browser enforces every policy, so one that
     * blocks is enough, and `'unsafe-eval'` counts only where no policy blocks. The policies and the
     * nonce are read as the parser reads them ([HeadReading]), and only a document with an `<html>` tag
     * and an attribute of Datastar's is judged.
     */
    private fun metaPolicy(
        src: String,
        tags: List<Tag>,
        applied: List<Tag>,
        prefix: String,
        movable: Boolean,
    ): List<Issue> {
        val read = HeadReading(src, tags)
        val html = read.htmls.firstOrNull() ?: return emptyList()
        if (applied.none { tag -> tag.attributes.any { catalog.parseAttributeName(it.name.asciiLowercase(), prefix)?.spec != null } }) {
            return emptyList()
        }
        val policies =
            read.metas.mapNotNull { meta ->
                // Compared as the parser compares it: ASCII case aside, exactly.
                val equiv = meta.attribute("http-equiv")?.value ?: return@mapNotNull null
                if (decodeEntities(equiv).text.asciiLowercase() != "content-security-policy") return@mapNotNull null
                val content = meta.attribute("content")?.takeIf { it.value != null } ?: return@mapNotNull null
                // The first directive of a name is the one a browser keeps.
                val directives =
                    decodeEntities(content.value!!)
                        .text
                        .split(';')
                        .map { directive -> directive.split(' ', '\t', '\n', '\r', '\u000C').filter { it.isNotEmpty() } }
                        .filter { it.isNotEmpty() }
                        .reversed()
                        .associate { it[0].asciiLowercase() to it.drop(1) }
                content to directives
            }
        // What `Function` is checked against, and what a script element is.
        val scripts = { directives: Map<String, List<String>> -> directives["script-src"] ?: directives["default-src"] }
        val elements = { directives: Map<String, List<String>> ->
            listOf("script-src-elem", "script-src", "default-src").firstOrNull { it in directives }
        }
        val evaluates = { sources: List<String> -> sources.any { it.equals("'unsafe-eval'", ignoreCase = true) } }
        // A later <html> tag adds the attributes the first lacks.
        val nonce = read.htmls.firstNotNullOfOrNull { it.attribute(prefix + "nonce") }
        if (nonce == null) {
            val source =
                policies.firstNotNullOfOrNull { (_, directives) ->
                    val sources = scripts(directives) ?: return@firstNotNullOfOrNull null
                    sources
                        .firstOrNull { it.length > 8 && it.startsWith("'nonce-", ignoreCase = true) && it.endsWith("'") }
                        ?.takeIf { !evaluates(sources) }
                } ?: return emptyList()
            val at = html.start + 1 + html.name.length
            val written = " ${prefix}nonce=\"${source.substring(7, source.length - 1)}\""
            return listOf(
                Issue(
                    html.start + 1,
                    at,
                    "The <meta> policy allows scripts by nonce, and <html> has no ${prefix}nonce, so Datastar compiles " +
                        "expressions with Function, which the policy blocks: every expression fails. Put the nonce on <html> as ${prefix}nonce.",
                    Severity.ERROR,
                    IssueCode.MISSING_NONCE,
                    listOfNotNull(Fix("Add ${prefix}nonce", at, at, written).takeIf { movable }),
                ),
            )
        }
        if (nonce.value.isNullOrEmpty()) return emptyList()
        val value = nonceValue(nonce.value)
        val templated = templatedNonce(nonce.value)
        // No policy takes such a nonce, which the check of the attribute says.
        if (!templated && CspNonce.problem(value) != null) return emptyList()
        // The script Datastar adds and removes again: a source of its nonce lets it run, as 'strict-dynamic' does
        // for one a trusted script adds, and so does 'unsafe-inline' where no nonce, hash or 'strict-dynamic' stands
        // beside it. A nonce a template writes is taken to be the policy's.
        val runs = { sources: List<String>? ->
            fun keyword(name: String) = sources!!.any { it.equals(name, ignoreCase = true) }
            val nonces = sources.orEmpty().filter { it.startsWith("'nonce-", ignoreCase = true) }
            sources == null || keyword("'strict-dynamic'") ||
                nonces.any { templated || templatedNonce(it) || it.substring(7) == "$value'" } ||
                (keyword("'unsafe-inline'") && nonces.isEmpty() && sources.none { HASH_SOURCE.matchEntire(it) != null })
        }
        policies.firstOrNull { (_, directives) -> !runs(elements(directives)?.let(directives::getValue)) }?.let { (content, directives) ->
            return listOf(
                Issue(
                    content.valueStart,
                    content.valueEnd,
                    "This <meta> policy does not allow scripts by the ${prefix}nonce on <html>, so it blocks the scripts Datastar " +
                        "compiles expressions through: every expression fails. Add 'nonce-$value' to its ${elements(directives)}.",
                    Severity.ERROR,
                    IssueCode.MISSING_NONCE,
                ),
            )
        }
        val evaluating = policies.mapNotNull { (content, directives) -> scripts(directives)?.let { content to it } }
        if (evaluating.isEmpty() || !evaluating.all { evaluates(it.second) }) return emptyList()
        val content = evaluating.first().first
        val raw = content.value!!.indexOf("'unsafe-eval'", ignoreCase = true)
        return listOf(
            Issue(
                if (raw < 0) content.valueStart else content.valueStart + raw,
                if (raw < 0) content.valueEnd else content.valueStart + raw + "'unsafe-eval'".length,
                "With ${prefix}nonce on <html>, Datastar compiles expressions through nonce scripts and never needs 'unsafe-eval', " +
                    "which lets any script on the page run eval. Drop it unless something else needs it.",
                Severity.WARNING,
                IssueCode.UNNEEDED_UNSAFE_EVAL,
            ),
        )
    }

    /**
     * `data-indicator` beside an action that sends a form, `contentType: 'form'`, from anything but
     * `data-on:submit`: while the form is invalid the client returns before the request ends and never
     * dispatches its end (fetch.ts), so the indicator stays on. The browser fires submit only for a
     * valid form. The form is the one the `selector` option names, or else the closest around the
     * element ([forms], the element itself or one it stands in); one with `novalidate` the client
     * does not check, and with none it throws and the request ends. A selector that is no id of an
     * element of the document is not followed.
     */
    private fun indicatorsWithInvalidForm(
        src: String,
        tags: List<Tag>,
        applied: List<Tag>,
        prefix: String,
        forms: FormsAround,
    ): List<Issue> {
        fun judged(tag: Tag) = !tagHasTemplateSyntax(tag, src.substring(tag.start, tag.end))

        // The first opening tag with each id, as the document's `#id` finds it.
        val byId by lazy(LazyThreadSafetyMode.NONE) {
            val out = HashMap<String, Tag>()
            for (t in tags) {
                if (t.closing) continue
                for (a in t.attributes) if (a.name.asciiLowercase() == "id") out.getOrPut(decodeEntities(a.value.orEmpty()).text) { t }
            }
            out
        }

        // The form the client validates for a call of [options], where it is known.
        fun form(
            tag: Tag,
            options: Map<String, Value>,
        ): Tag? {
            val selector = options["selector"]
            val id = selector?.text?.takeIf { ID_SELECTOR.matchEntire(it) != null }?.substring(1)
            val found =
                when {
                    selector == null || selector.written in setOf(Written.NULL, Written.UNDEFINED) || selector.text == "" -> {
                        forms.of(tag)
                    }

                    id != null -> {
                        byId[id]
                    }

                    else -> {
                        null
                    }
                }
            return found?.takeIf { f -> f.name == "form" && f.attributes.none { it.name.asciiLowercase() == "novalidate" } && judged(f) }
        }

        return applied.flatMap { tag ->
            if (indicatorOf(tag, prefix) == null || !judged(tag)) return@flatMap emptyList()
            tag.attributes.mapNotNull { attr ->
                val value = attr.value ?: return@mapNotNull null
                val parsed = catalog.parseAttributeName(attr.name.asciiLowercase(), prefix) ?: return@mapNotNull null
                val spec = parsed.spec?.takeIf { it.valueKind == ValueKind.EXPRESSION } ?: return@mapNotNull null
                val submits = spec.name == "on" && parsed.key != null && clientCase(parsed.key, parsed.modifiers, "kebab") == "submit"
                if (submits) return@mapNotNull null
                val calls = actionOptions(catalog, decodeEntities(value).text) { it in backendActions }
                if (calls.none { it?.get("contentType")?.text == "form" && form(tag, it) != null }) return@mapNotNull null
                Issue(
                    attr.nameStart,
                    attr.nameEnd,
                    "Datastar never ends this request while the form is invalid, so the indicator stays on. " +
                        "Move both the action and ${prefix}indicator to the form, with ${prefix}on:submit, " +
                        "which the browser fires only for a valid form.",
                    Severity.WARNING,
                    IssueCode.INDICATOR_INVALID_FORM,
                )
            }
        }
    }

    /**
     * `data-show` on an element with the `hidden` attribute: the client sets and removes only
     * `style.display` (show.ts), and the browser's own `[hidden] { display: none }` keeps the element
     * hidden when it is shown. A `data-attr` that may write `hidden` beside it is left alone.
     */
    private fun showWithHidden(
        tag: Tag,
        prefix: String,
        tagSource: String?,
    ): List<Issue> {
        val hidden = tag.attributes.firstOrNull { it.name.asciiLowercase() == "hidden" } ?: return emptyList()
        val parsed = tag.attributes.mapNotNull { catalog.parseAttributeName(it.name.asciiLowercase(), prefix) }
        val show = tag.attributes.firstOrNull { it.name.asciiLowercase() == "${prefix}show" } ?: return emptyList()
        // data-attr:hidden, or the object form, which may write any attribute, may remove it.
        val removes = parsed.any { it.spec?.name == "attr" && (it.key.isNullOrEmpty() || it.key == "hidden") }
        // A display of the element's own style outdoes the browser's [hidden] rule.
        val displayed = tag.attributes.any { it.name.asciiLowercase() == "style" && DISPLAY.containsMatchIn(it.value.orEmpty()) }
        if (removes || displayed) return emptyList()
        if (tagSource != null && tagHasTemplateSyntax(tag, tagSource)) return emptyList()
        val attr = "${prefix}attr:hidden"
        val value = show.value.orEmpty()
        val js = clientRewrite(decodeEntities(value).text).js
        val whole = JsParser.expression(js).error == null && !endsInLineComment(js)
        val written = "$attr=${quoted("!(${if (whole) value else "..."})")}"
        val end = show.valueEnd + if (show.quoted) 1 else 0
        return listOf(
            Issue(
                hidden.nameStart,
                hidden.nameEnd,
                "${prefix}show sets only style.display, so the hidden attribute keeps this element hidden when it is shown. " +
                    "Write $written instead of ${prefix}show.",
                Severity.WARNING,
                IssueCode.SHOW_WITH_HIDDEN,
                if (whole) listOf(Fix("Change to $attr", show.nameStart, end, written)) else emptyList(),
            ),
        )
    }

    /**
     * A Datastar attribute the element already has, in any capitals, with another value: the HTML
     * parser keeps the first attribute of a name and drops the rest, so the client never reads this
     * one. A template may write the name once in each branch, so a tag with its syntax is left alone,
     * and so is one with an engine's directive for a name, `@auth` or `#if(x)`.
     */
    private fun repeatedAttributes(
        tag: Tag,
        prefix: String,
        tagSource: String?,
    ): List<Issue> {
        if (tag.attributes.size < 2) return emptyList()
        val kept = HashMap<String, Attribute>()
        val issues =
            tag.attributes.mapNotNull { attr ->
                val lower = attr.name.asciiLowercase()
                val first = kept[lower] ?: return@mapNotNull null.also { kept[lower] = attr }
                val same = decodeEntities(first.value.orEmpty()).text == decodeEntities(attr.value.orEmpty()).text
                val parsed = catalog.parseAttributeName(lower, prefix)
                val spec = parsed?.spec
                if (same || spec == null) return@mapNotNull null
                // Statements go together, and so do the properties of two objects; two values that are read do not.
                val joins = spec.valueKind == ValueKind.EXPRESSION && (!spec.returnsValue || (spec.keyed && parsed.key == null))
                Issue(
                    attr.nameStart,
                    attr.nameEnd,
                    "The browser keeps the first $lower of an element and drops this one, so Datastar never reads it. " +
                        if (joins) "Move its value into the first." else "Keep one of them.",
                    Severity.WARNING,
                    IssueCode.REPEATED_ATTRIBUTE,
                )
            }
        if (issues.isEmpty() || tag.attributes.any { attr -> attr.name.any { it in DIRECTIVE_CHARACTERS } }) return emptyList()
        if (tagSource == null) return issues
        // A tag with no `>` yet runs on into the next one, whose name and attributes are then read as its own.
        val unclosed = tag.attributes.any { tagSource.getOrNull(it.nameStart - tag.start - 1) == '<' }
        return if (unclosed || tagHasTemplateSyntax(tag, tagSource)) emptyList() else issues
    }

    /** `data-on-signal-patch-filter` with no `data-on-signal-patch` beside it, the one plugin that reads it (onSignalPatch.ts). */
    private fun filterWithoutListener(
        tag: Tag,
        prefix: String,
    ): List<Issue> {
        val filter = tag.attributes.firstOrNull { it.name.asciiLowercase() == "${prefix}on-signal-patch-filter" } ?: return emptyList()
        if (tag.attributes.any { catalog.parseAttributeName(it.name.asciiLowercase(), prefix)?.spec?.name == "on-signal-patch" }) {
            return emptyList()
        }
        return listOf(
            Issue(
                filter.nameStart,
                filter.nameEnd,
                "${prefix}on-signal-patch-filter does nothing without ${prefix}on-signal-patch on the same element, which reads it.",
                Severity.WARNING,
                IssueCode.WRONG_ELEMENT,
            ),
        )
    }

    /**
     * Whether expression [js] calls a backend action as it runs: in its code, not in a string, nor
     * in a function it hands on, `setTimeout(() => @get('/x'))`, which sends later.
     */
    internal fun sendsAtOnce(js: String): Boolean {
        val rewritten = clientRewrite(js)
        if (rewritten.rewrites.none { !it.signal && it.name in backendActions }) return false
        val inFunctions = rewriteDepths(rewritten) ?: return false
        val regions = jsRegions(js)
        return rewritten.rewrites.withIndex().any { (n, r) ->
            !r.signal && r.name in backendActions && regions[r.start] == Region.CODE && inFunctions[n] == 0
        }
    }

    /** `data-bind:age__prop.valueAsNumber`: the browser lowercases the name, and an element has no property valueasnumber. */
    private fun propertyCase(attr: Attribute): Issue? {
        val at = attr.name.asciiLowercase().indexOf(PROPERTY_MODIFIER)
        if (at < 0) return null
        val from = at + PROPERTY_MODIFIER.length
        val property =
            attr.name
                .substring(from)
                .substringBefore("__")
                .substringBefore('.')
        if (!HAS_CAPITAL.containsMatchIn(property) || !HAS_LOWERCASE.containsMatchIn(property)) return null
        val kebab = ClientCasing.kebab(property)
        val start = attr.nameStart + from
        return Issue(
            start,
            start + property.length,
            "The browser lowercases attribute names, so Datastar binds to ${property.asciiLowercase()}, and not to $property. " +
                "Write $PROPERTY_MODIFIER$kebab.",
            Severity.WARNING,
            IssueCode.KEY_CASE,
            listOf(Fix("Change to $kebab", start, start + property.length, kebab)),
        )
    }

    /**
     * `data-effect` that sends a request, with `data-indicator` on the same element: the request sets the indicator's signal
     * while the effect runs, so the effect reads that signal too and sends again whenever a request ends.
     */
    private fun indicatorLoop(
        tag: Tag,
        prefix: String,
    ): List<Issue> {
        val indicator = indicatorOf(tag, prefix) ?: return emptyList()
        val effect = tag.attributes.firstOrNull { it.name.asciiLowercase() == "${prefix}effect" && it.value != null } ?: return emptyList()
        val js = decodeEntities(effect.value!!).text
        if (!sendsAtOnce(js)) return emptyList()
        val fix =
            if ('$' !in js) {
                Fix("Change to ${prefix}init", effect.nameStart, effect.nameEnd, "${prefix}init")
            } else {
                backendCall(js)?.takeIf { js == effect.value }?.let {
                    val from = effect.valueStart + it.first
                    val to = effect.valueStart + it.last + 1
                    Fix("Put the request in @peek", from, to, "@peek(() => ${js.substring(it)})")
                }
            }
        val message = indicatorLoopMessage("${prefix}effect", "${prefix}indicator", "${prefix}init", indicator.nameStart < effect.nameStart)
        return listOf(
            Issue(effect.nameStart, effect.nameEnd, message, Severity.WARNING, IssueCode.INDICATOR_LOOP, listOfNotNull(fix)),
        )
    }

    /** Where in [js] its one backend action is called, up to its closing parenthesis. */
    private fun backendCall(js: String): IntRange? {
        val regions = jsRegions(js)
        val start = backendAction.findAll(js).filter { regions[it.range.first] == Region.CODE }.singleOrNull() ?: return null
        var depth = 0
        for (at in start.range.last until js.length) {
            if (regions[at] != Region.CODE) continue
            if (js[at] == '(') depth++
            if (js[at] == ')' && --depth == 0) return start.range.first..at
        }
        return null
    }

    /** Whether the client runs the attribute [name] as it applies it: `data-init`, and an interval whose first run is `.leading`. */
    private fun runsAtOnce(
        name: String,
        prefix: String,
    ): Boolean {
        if (name == "${prefix}init") return true
        val interval = catalog.parseAttributeName(name, prefix)?.takeIf { it.spec?.name == "on-interval" } ?: return false
        return interval.modifiers.any { it.name == "duration" && "leading" in it.args }
    }

    /**
     * `data-init` that sends a request, before `data-indicator` on the same element: the client
     * applies an element's attributes in their order, and `data-init` runs at once, so the request
     * has started before the indicator listens for it, and the signal stays false. With a modifier
     * the init waits, a delay or a view transition, and the indicator is there in time. The fix moves
     * the indicator before the init; an interval with `.leading` runs at once too. Where the text is
     * not [movable], a Kotlin string that may write a quote, a backslash or a dollar escaped, only when it holds none.
     */
    private fun indicatorAfterInit(
        tag: Tag,
        prefix: String,
        tagSource: String?,
        movable: Boolean,
    ): List<Issue> {
        val attrs = tag.attributes
        val at =
            attrs.indexOfFirst {
                val lower = it.name.asciiLowercase()
                lower == "${prefix}indicator" || lower.startsWith("${prefix}indicator:") || lower.startsWith("${prefix}indicator__")
            }
        if (at < 0) return emptyList()
        val init =
            attrs.subList(0, at).firstOrNull {
                runsAtOnce(it.name.asciiLowercase(), prefix) && it.value != null && sendsAtOnce(decodeEntities(it.value).text)
            } ?: return emptyList()
        val first = init.name.asciiLowercase().substringBefore("__")
        val again = first != "${prefix}init"
        if (tagSource != null && tagHasTemplateSyntax(tag, tagSource)) return emptyList()
        val indicator = attrs[at]
        val fix =
            tagSource?.let { source ->
                fun local(offset: Int) = offset - tag.start
                val end = indicator.value?.let { indicator.valueEnd + if (indicator.quoted) 1 else 0 } ?: indicator.nameEnd
                val moved = source.substring(local(indicator.nameStart), local(end))
                var space = local(indicator.nameStart)
                while (space > local(init.nameStart) && source[space - 1].isWhitespace()) space--
                val replaced = source.substring(local(init.nameStart), local(end))
                // Right after a closing quote nothing parts the two, and moved so they would run together into one name.
                val between = source.substring(space, local(indicator.nameStart)).ifEmpty { " " }
                val text = moved + between + source.substring(local(init.nameStart), space)
                // In a Kotlin string a quote, a backslash or a dollar may be written escaped, which this text does not know.
                Fix("Move ${prefix}indicator before $first", init.nameStart, end, text, certain = true).takeIf {
                    movable || replaced.none { c -> c == '"' || c == '\\' || c == '$' || c == '\n' }
                }
            }
        return listOf(
            Issue(
                indicator.nameStart,
                indicator.nameEnd,
                "${prefix}indicator comes after $first, which starts its ${if (again) "first " else ""}request as Datastar applies it, " +
                    "before the indicator exists, so the signal stays false${if (again) " for that one" else ""}. Put ${prefix}indicator first.",
                Severity.WARNING,
                IssueCode.INDICATOR_ORDER,
                listOfNotNull(fix),
            ),
        )
    }

    /** The element's `data-indicator`, where the client makes one: with a key or a value, not both. */
    private fun indicatorOf(
        tag: Tag,
        prefix: String,
    ): Attribute? {
        val indicator =
            tag.attributes.firstOrNull {
                val lower = it.name.asciiLowercase()
                // data-indicator: with an empty key is no indicator at all, and says so on its own.
                lower == "${prefix}indicator" ||
                    lower.startsWith("${prefix}indicator__") ||
                    (lower.startsWith("${prefix}indicator:") && !catalog.parseAttributeName(lower, prefix)?.key.isNullOrEmpty())
            } ?: return null
        // With both a key and a value, or neither, Datastar raises before the indicator exists,
        // and the error on the same name says so.
        val hasKey = !catalog.parseAttributeName(indicator.name.asciiLowercase(), prefix)?.key.isNullOrEmpty()
        return indicator.takeIf { hasKey != !it.value.isNullOrEmpty() }
    }

    /**
     * `data-indicator` tracks the requests its own element sends: the client matches the fetch
     * event's element against it. On an element whose attributes send none, it never turns on.
     * Elements with template syntax in an attribute are left alone, since what they send is not
     * known until they are rendered.
     */
    private fun indicatorWithoutAction(
        tag: Tag,
        prefix: String,
        tagSource: String?,
    ): List<Issue> {
        val indicator = indicatorOf(tag, prefix) ?: return emptyList()
        // Template syntax between the attributes or in a value, or attributes spread into the tag by
        // name, leave what it sends unknown until rendered.
        if ((tagSource != null && tagHasTemplateSyntax(tag, tagSource)) ||
            tag.attributes.any { (it.value != null && hasTemplateSyntax(it.value)) || PLAIN_ATTRIBUTE_NAME.matchEntire(it.name) == null }
        ) {
            return emptyList()
        }
        val sends =
            tag.attributes.any {
                it.name.asciiLowercase().startsWith(prefix) && it.value != null &&
                    backendAction.containsMatchIn(decodeEntities(it.value).text)
            }
        if (sends) return emptyList()
        return listOf(
            Issue(
                indicator.nameStart,
                indicator.nameEnd,
                "${prefix}indicator tracks the requests this element sends, and nothing on it sends one. " +
                    "Put it on the element whose attribute calls " + backendActions.joinToString(", ") { "@$it" } + ".",
                Severity.WARNING,
                IssueCode.INDICATOR_WITHOUT_ACTION,
            ),
        )
    }

    /**
     * [key], an event with a modifier of [spec] after a dot as other libraries write it, with two underscores before each:
     * `click.debounce.500ms` is `click__debounce.500ms`, and `away` is `outside`. What stands after a modifier is its
     * argument where it takes it, and a duration alone is that of `__duration`: `on-interval.500ms`. Null where a part is neither.
     */
    private fun dottedModifiers(
        spec: AttributeSpec,
        key: String,
    ): String? {
        val pieces = key.split('.')
        if (pieces.size < 2 || pieces[0].isEmpty()) return null
        val out = StringBuilder(pieces[0])
        var last: Modifier? = null
        for (piece in pieces.drop(1)) {
            val name = if (piece == "away") "outside" else piece
            val modifier = spec.modifiers.firstOrNull { it.name == name }
            when {
                modifier != null -> {
                    out.append("__").append(name)
                    last = modifier
                }

                last == null && durationModifier(spec, piece) != null -> {
                    last = durationModifier(spec, piece)
                    out.append("__duration.").append(piece)
                }

                last?.type == ModifierType.DURATION && (piece in last.flags || DURATION.matchEntire(piece) != null) -> {
                    out.append('.').append(piece)
                }

                else -> {
                    return null
                }
            }
        }
        return out.toString()
    }

    /**
     * `data-on:click.prevent`: a modifier written after a dot, which Datastar reads as part of the
     * event name, so the listener waits for an event that never comes, and `data-on:keydown.enter`, a
     * key, which no modifier of Datastar's picks. An error, unlike an unknown modifier, which Datastar
     * ignores. Only for events; a dot in a signal key is a path.
     */
    private fun validateDottedKey(
        attr: Attribute,
        parsed: ParsedAttribute,
        spec: AttributeSpec,
        prefix: String,
    ): List<Issue> {
        val key = parsed.key ?: return emptyList()
        if ('.' !in key || keyKind(spec) != KeyKind.EVENT) return emptyList()
        val event = key.substringBefore('.')
        val fixed = dottedModifiers(spec, key)
        val pressed = if (event in KEY_EVENTS) KEY_NAMES[key.substringAfter('.')] else null
        val advice =
            when {
                fixed != null -> "A modifier follows two underscores: $prefix${spec.name}:$fixed."
                pressed != null -> "No modifier picks a key: test it in the expression, as evt.key === '$pressed' &&."
                else -> return emptyList()
            }
        val keyStart = attr.nameStart + attr.name.indexOf(':') + 1
        return listOf(
            Issue(
                start = keyStart,
                end = keyStart + key.length,
                message =
                    "Datastar reads $key as ${keyReading(spec, key, key)}, dots and all, so the expression never runs on $event. $advice",
                severity = Severity.ERROR,
                code = IssueCode.UNKNOWN_MODIFIER,
                fixes = listOfNotNull(fixed?.let { Fix("Change to $it", keyStart, keyStart + key.length, it) }),
            ),
        )
    }

    /**
     * The signal an attribute declares, when the client cannot hold it or no `$` reference reaches
     * it: the key as the client reads it ([ClientCasing.readKey]), the name in the value of `data-bind`,
     * `data-ref` and `data-indicator`, and the keys of the object form. The DSL holds a name to the
     * same rules (`SignalNames` in streamlord-core, `Casing.signalName` and `Casing.heldKey` in
     * streamlord-kotlinx-html).
     */
    private fun validateSignalNames(
        attr: Attribute,
        parsed: ParsedAttribute,
        spec: AttributeSpec,
        prefix: String,
        cut: Boolean,
    ): List<Issue> {
        if (keyKind(spec) != KeyKind.SIGNAL) return emptyList()
        val out = ArrayList<Issue>()
        val name = prefix + spec.name
        val colon = attr.name.indexOf(':')
        // data-signals:__proto__ has no key to the client: the `__` starts the modifiers, and no plugin is named `signals:`.
        if (!parsed.key.isNullOrEmpty() && colon >= 0 && !cut) {
            val written = attr.name.substring(colon + 1)
            val held = ClientCasing.readKey(written)
            val keyStart = attr.nameStart + colon + 1
            val keyEnd = keyStart + written.substringBefore("__").length
            // data-signals:constructor="{a: 1}" puts an object under the last part, which the client then writes into the built-in one.
            val objectUnder = spec.name == "signals" && mayGiveObject(decodeEntities(attr.value ?: "").text)
            val path = signalPathProblem(held, objectUnder)
            val reach = if (path == null) signalNameProblem(held) else null
            if (path != null || reach != null) {
                out +=
                    Issue(
                        keyStart,
                        keyEnd,
                        "Datastar's client reads this key as the signal $held, which ${path ?: reach}.",
                        if (path != null) Severity.ERROR else Severity.WARNING,
                        IssueCode.SIGNAL_NAME,
                        withoutDollar(held, keyStart, keyStart + written.indexOfFirst { it != '$' }, path),
                    )
            }
        }
        val value = attr.value
        if (value != null && value.isNotEmpty() && value.isBlank() && spec.valueKind == ValueKind.SIGNAL && parsed.key.isNullOrEmpty() &&
            !cut
        ) {
            // The client takes a blank value for one, and reads a signal by that name.
            out +=
                Issue(
                    attr.valueStart,
                    attr.valueStart + value.length,
                    "$name declares a signal named by spaces alone. Write the signal's name, such as $name=\"name\".",
                    Severity.ERROR,
                    IssueCode.SIGNAL_NAME,
                )
        }
        if (value == null || value.isBlank() || hasTemplateSyntax(value)) return out
        val decoded = decodeEntities(value)

        fun source(
            from: Int,
            to: Int,
        ): Pair<Int, Int> = attr.valueStart + decoded.toSource(from) to attr.valueStart + decoded.toSource(to)
        if (spec.valueKind == ValueKind.SIGNAL && NAME_LIKE.matchEntire(decoded.text) != null) {
            val held = decoded.text
            val path = signalPathProblem(held)
            val reach = if (path == null) signalNameProblem(held) else null
            if (path != null || reach != null) {
                val (start, end) = source(0, held.length)
                val (fs, fe) = source(0, held.indexOfFirst { it != '$' }.coerceAtLeast(0))
                out +=
                    Issue(
                        start,
                        end,
                        "$name declares the signal $held, as written, which ${path ?: reach}.",
                        if (path != null) Severity.ERROR else Severity.WARNING,
                        IssueCode.SIGNAL_NAME,
                        withoutDollar(held, fs, fe, path),
                    )
            }
        }
        val text = decoded.text
        val open = text.indexOf('{')
        if (parsed.key == null && (spec.name == "signals" || spec.name == "computed") && open >= 0 &&
            text.substring(0, open).isBlank() && text.trimEnd().endsWith("}")
        ) {
            val body = text.substring(open + 1, text.lastIndexOf('}'))
            for (k in objectKeys(body)) {
                val (start, end) = source(open + 1 + k.start, open + 1 + k.end)
                when {
                    k.key == "__proto__" -> {
                        out +=
                            Issue(
                                start,
                                end,
                                "In an object literal __proto__ sets the object's prototype, so Datastar gets no signal from it.",
                                Severity.WARNING,
                                IssueCode.SIGNAL_NAME,
                            )
                    }

                    k.objectUnder && k.key in SignalNames.PROTOTYPE_NAMES -> {
                        out +=
                            Issue(
                                start,
                                end,
                                "Every object already has ${k.key}. The client holds the signal, but the next request writes " +
                                    "the object under it into the built-in one and sends the page's signals without it.",
                                Severity.ERROR,
                                IssueCode.SIGNAL_NAME,
                            )
                    }

                    // $foo without quotes does not compile, which the expression's own check says.
                    k.key.startsWith("$") && k.start == k.nameStart -> {
                        continue
                    }

                    else -> {
                        val parts = keyParts(k)
                        signalNameProblem(k.key, parts)?.let {
                            out +=
                                Issue(
                                    start,
                                    end,
                                    "This declares the signal ${parts.joinToString(".")}, as written, which $it.",
                                    Severity.WARNING,
                                    IssueCode.SIGNAL_NAME,
                                )
                        }
                    }
                }
            }
        }
        return out
    }

    /** The fix that takes the `$` off the signal [held], from [start] to [end], where the name after it is one; [path] is why the client cannot hold it. */
    private fun withoutDollar(
        held: String,
        start: Int,
        end: Int,
        path: String?,
    ): List<Fix> {
        val bare = held.trimStart('$')
        if (path != null || bare == held || bare.isEmpty() || signalNameProblem(bare) != null) return emptyList()
        return listOf(Fix("Change to $bare", start, end, "", certain = true))
    }

    /**
     * `data-computed` without a key takes an object of functions (computed.ts in 1.0.5): any other
     * value declares nothing, and a value under a key that is no function raises ComputedExpectedFunction.
     * Only a value sure to be no function is judged: `fns`, `{total: $a ? f : g}` and
     * `{total: new Function(...)}` may well give one.
     */
    private fun validateComputedObject(
        attr: Attribute,
        prefix: String,
    ): List<Issue> {
        val value = attr.value ?: ""
        val decoded = decodeEntities(value)
        val text = decoded.text
        val open = text.indexOf('{')
        val name = "${prefix}computed"

        fun source(
            from: Int,
            to: Int,
        ): Pair<Int, Int> = attr.valueStart + decoded.toSource(from) to attr.valueStart + decoded.toSource(to)
        if (open < 0 || text.substring(0, open).isNotBlank()) {
            if (!certainlyNoFunction(JsParser.expression(clientRewrite(text).js))) return emptyList()
            val (start, end) = source(0, text.length)
            return listOf(
                Issue(
                    start,
                    end,
                    "Without a key, $name takes an object of functions, such as {total: () => \$a + 1}: Datastar declares no signal " +
                        "from this value, and raises ComputedExpectedFunction when it is a string. Name the signal in the key instead: $name:total.",
                    Severity.WARNING,
                    IssueCode.COMPUTED_VALUE,
                ),
            )
        }
        val close = text.lastIndexOf('}')
        val body = text.substring(open + 1, if (close < open) text.length else close)
        // Each value is read where it starts, as far as it goes: what stands after the next token need not parse.
        return objectKeys(
            body,
        ).filter { !it.objectUnder && !it.method && certainlyNoFunction(JsParser.expression(body, it.valueStart)) }.map {
            val (start, end) = source(open + 1 + it.start, open + 1 + it.end)
            Issue(
                start,
                end,
                "Without a key, each value of $name must be a function, such as ${body.substring(it.start, it.end)}: () => ...; " +
                    "Datastar raises ComputedExpectedFunction for ${it.key}.",
                Severity.ERROR,
                IssueCode.COMPUTED_VALUE,
            )
        }
    }

    /**
     * The value of `data-json-signals` and `data-on-signal-patch-filter`: JSON, or else JavaScript the
     * client evaluates as `return (value)` without rewriting signals (`jsStrToObject` in text.ts),
     * whose `include` and `exclude` become regular expressions (`filtered` in signals.ts).
     */
    private fun validateFilter(
        attr: Attribute,
        spec: AttributeSpec,
        prefix: String,
    ): List<Issue> {
        val value = attr.value ?: ""
        val decoded = decodeEntities(value)
        val text = decoded.text
        val name = prefix + spec.name

        fun source(
            from: Int,
            to: Int,
        ): Pair<Int, Int> = attr.valueStart + decoded.toSource(from) to attr.valueStart + decoded.toSource(maxOf(to, from + 1))
        val out = ArrayList<Issue>()
        val json = runCatching { JsonParser.parse(text) }.isSuccess
        val parsed = JsParser.expression(text)
        if (!json) {
            val err = parsed.error
            if (err != null) {
                val (start, end) = source(err.pos, err.raisedAt)
                return listOf(Issue(start, end, "Datastar filter: ${err.message}", Severity.ERROR, IssueCode.EXPRESSION_SYNTAX))
            }
            val regions = jsRegions(text)
            for (m in FILTER_SIGNAL.findAll(text)) {
                val at = m.range.first
                val before = text.getOrNull(at - 1)
                if (regions[at] != Region.CODE ||
                    (before != null && (before == '$' || WORD_CHAR_CLASS.matchEntire(before.toString()) != null))
                ) {
                    continue
                }
                val (start, end) = source(at, m.range.last + 1)
                out +=
                    Issue(
                        start,
                        end,
                        "Datastar evaluates the value of $name without signals, so ${m.value} is a JavaScript variable here, which does not exist.",
                        Severity.WARNING,
                        IssueCode.SIGNAL_NOT_READ,
                    )
            }
        }
        // The free plugins hand the value to filtered, as a backend action its filterSignals; Pro's are not read here.
        if (!spec.pro) {
            out +=
                filterValueIssues(catalog, text, parsed, ::source, name)
        }
        val filter =
            parsed.nodes
                .lastOrNull()
                ?.takeIf { it.type == JsKind.OBJECT }
                ?.items
                .orEmpty()
        for (issue in filterPatternIssues(text, filter, { it }, json)) {
            val (start, end) = source(issue.start, issue.end)
            out +=
                issue.copy(
                    start = start,
                    end = end,
                    fixes = issue.fixes.map { f -> source(f.start, f.end).let { (s, e) -> f.copy(start = s, end = e) } },
                )
        }
        return out
    }

    /**
     * [attr] as the object form of [name], which keeps the capitals of [key]; null where its value holds both quotes, or is
     * statements, which no property holds.
     */
    private fun objectFormFix(
        attr: Attribute,
        name: String,
        key: String,
    ): Fix? {
        val written = attr.value ?: return null
        val value = asProperty(written, decodeEntities(written).text) ?: return null
        val quote =
            when {
                '"' !in value -> '"'
                '\'' !in value -> '\''
                else -> return null
            }
        val end = attr.valueEnd + if (attr.quoted) 1 else 0
        return Fix("Use the object form", attr.nameStart, end, "$name=$quote{$key: $value}$quote")
    }

    /**
     * The browser lowercases attribute names, so a capital letter in a key never reaches Datastar:
     * `data-signals:fooBar` declares `$foobar`, `data-on:widgetLoaded` listens to `widgetloaded`.
     * The fix writes the key as [wireKey] says, so that the name the author typed is the name the
     * browser ends up with.
     */
    private fun validateKeyCase(
        attr: Attribute,
        parsed: ParsedAttribute,
        spec: AttributeSpec,
        prefix: String,
        tag: Tag,
    ): List<Issue> {
        val tagName = tag.name
        val colon = attr.name.indexOf(':')
        if (colon < 0 || spec.keyCase == null) return emptyList()
        val key = attr.name.substring(colon + 1).substringBefore("__")
        val keyStart = attr.nameStart + colon + 1
        val name = prefix + spec.name

        // The key-case issue on the key, with its fix.
        fun onKey(
            message: String,
            fix: Fix?,
            severity: Severity = Severity.WARNING,
        ) = listOf(Issue(keyStart, keyStart + key.length, message, severity, IssueCode.KEY_CASE, listOfNotNull(fix)))

        fun changeTo(written: String) = Fix("Change to $written", keyStart, keyStart + key.length, written)

        val lower = key.asciiLowercase()

        // A key the client uses as it stands, written with a capital: [right] is the name HTML, SVG or CSS has.
        fun raw(right: String): List<Issue> {
            val capital = HAS_CAPITAL.containsMatchIn(key)
            if (HAS_CAPITAL.containsMatchIn(right)) {
                val sets = if (capital) "The browser lowercases attribute names, so this sets $lower" else "This sets $key"
                val fix = objectFormFix(attr, name, right).takeIf { !spec.pro }
                return onKey(
                    "$sets, but SVG reads $right, a name with a capital, which the object form keeps: ${objectExample(name, right)}.",
                    fix,
                )
            }
            val reaches = right == lower
            val sets = "The browser lowercases attribute names, so this sets $lower" + if (reaches) "" else ", not $right"
            return onKey("$sets. Write $name:$right.", changeTo(right), if (reaches) Severity.HINT else Severity.WARNING)
        }

        // data-attr:view-box sets view-box: attr.ts sets the key as the browser hands it over, and SVG reads viewBox.
        if (spec.keyIsAttributeName && !spec.pro && !HAS_CAPITAL.containsMatchIn(key) && isSvgElement(tagName)) {
            val svg = AttributeKeys.attributeName(key)
            if (HAS_CAPITAL.containsMatchIn(svg)) return raw(svg)
        }
        val existing = parsed.modifiers.firstOrNull { it.name == "case" }
        val event = keyKind(spec) == KeyKind.EVENT && existing == null
        // data-on:webkitanimationend: the browser dispatches webkitAnimationEnd, which this never hears.
        val mixed = if (event) catalog.mixedCaseDomEvent(key) else null
        val wire = mixed?.let { wireKey(it, spec.keyCase, null) }
        if (wire != null) {
            return onKey("This listens for $key, which no browser fires: the event is $mixed. Write $name:$wire.", changeTo(wire))
        }
        // data-on:onClick, as the DOM's own property is named: Datastar adds no on, so this never hears a click.
        val bare = if (event) catalog.eventWithoutOn(lower) else null
        if (bare != null) {
            return onKey("The event is $bare, without on. Write $name:$bare.", changeTo(bare))
        }
        val near = if (event) catalog.nearDomEvent(lower) else null
        if (near != null) {
            val fix = Fix("Change to $near", keyStart, keyStart + key.length, near, preferred = false)
            val message = unknownEventMessage(lower, near)
            return listOf(Issue(keyStart, keyStart + key.length, message, Severity.WARNING, IssueCode.UNKNOWN_EVENT, listOf(fix)))
        }
        // __window listens elsewhere, and __capture hears what is sent to the elements inside.
        if (event && parsed.modifiers.none { it.name in LISTENS_ELSEWHERE }) {
            neverReaches(lower, tagName)?.let { (why, init) ->
                val instead = if (init) "What runs as the element appears goes in ${prefix}init." else "Put ${prefix}on:$lower on the form."
                val kept =
                    catalog.attributesByName
                        .getValue("init")
                        .modifiers
                        .map { it.name }
                val modifiers = parsed.modifiers.filter { it.name in kept }.joinToString("") { "__${it.text}" }
                val fix =
                    Fix("Change to ${prefix}init", attr.nameStart, attr.nameEnd, "${prefix}init$modifiers").takeIf {
                        init && tag.attributes.none { a -> a.name.asciiLowercase().startsWith("${prefix}init") } &&
                            !EVENT_READ.containsMatchIn(attr.value.orEmpty())
                    }
                return listOf(
                    Issue(attr.nameStart, attr.nameEnd, "$why $instead", Severity.WARNING, IssueCode.UNKNOWN_EVENT, listOfNotNull(fix)),
                )
            }
        }
        if (!HAS_CAPITAL.containsMatchIn(key)) return emptyList()
        // HTML written in capitals (DATA-ON:CLICK) is not camelCase: lowercased, the key is what the author meant.
        if (key.length > 1 && !HAS_LOWERCASE.containsMatchIn(key)) return emptyList()
        // data-on:keyDown works: the browser hands Datastar keydown, the event that fires.
        val dom = if (event) catalog.lowercaseDomEvent(key) else null
        if (dom != null) {
            val message = "The browser lowercases attribute names, so this listens for $dom, the DOM event. Write $name:$dom."
            return onKey(message, changeTo(dom), Severity.HINT)
        }
        if (spec.keyIsAttributeName) return raw(AttributeKeys.attributeName(key))
        if (keyKind(spec) == KeyKind.RAW) {
            if (spec.name == "style" && !key.startsWith("--")) return raw(AttributeKeys.cssProperty(key))
            val what = if (spec.name == "style") "this sets $lower" else "the ${rawNoun(spec)} is $lower"
            return onKey("The browser lowercases attribute names, so $what, not $key.${rawKeyNote(spec, prefix, key)}", null)
        }
        // A __case without a value recases nothing, which the check of the modifier says.
        if (existing != null && existing.args.none { it.isNotEmpty() }) return emptyList()
        // With an explicit __case already there, only the key itself changes, when that case gives the name back.
        val fixed =
            if (existing != null) {
                ClientCasing.kebab(key).takeIf { clientCase(it, listOf(existing), "camel") == key }
            } else {
                wireKey(key, spec, null)
            }
        val reaches = keyReading(spec, key.lowercase(), key.lowercase())
        if (fixed == null) {
            val noKey =
                if (existing != null) {
                    val written = "__case." + existing.args.joinToString(".")
                    "No key with $written gives $key back: the browser lowercases the key, and from ${ClientCasing.kebab(key)}$written " +
                        "Datastar reads ${clientCase(ClientCasing.kebab(key), listOf(existing), "camel")}."
                } else {
                    "No key gives $key back: with __case.camel or __case.pascal Datastar turns every hyphen before a " +
                        "lower-case letter into a capital and reads ${ClientCasing.readsAs(key)}."
                }
            return listOf(
                Issue(
                    start = keyStart,
                    end = keyStart + key.length,
                    message =
                        "The browser lowercases attribute names, so this reaches Datastar as $reaches, not $key. " +
                            "$noKey Write it in one case.",
                    severity = Severity.WARNING,
                    code = IssueCode.KEY_CASE,
                ),
            )
        }
        val keep =
            if (existing !=
                null
            ) {
                "__" + existing.name + (if (existing.args.isNotEmpty()) "." + existing.args.joinToString(".") else "")
            } else {
                ""
            }
        val camelNote = if (keyKind(spec) == KeyKind.SIGNAL) ", and Datastar reads a kebab-case signal key as camelCase" else ""
        return listOf(
            Issue(
                start = keyStart,
                end = keyStart + key.length,
                message =
                    "The browser lowercases attribute names, so this reaches Datastar as $reaches, not $key. " +
                        "Write $name:$fixed$keep: keys are kebab-case$camelNote.",
                severity = Severity.WARNING,
                code = IssueCode.KEY_CASE,
                fixes = listOf(Fix("Change to $fixed", keyStart, keyStart + key.length, fixed)),
            ),
        )
    }

    /** The `__duration` of [spec] where [written] is a duration alone, `500ms`, which is what it was meant for. */
    private fun durationModifier(
        spec: AttributeSpec,
        written: String,
    ): Modifier? = spec.modifiers.firstOrNull { it.name == "duration" }?.takeIf { DURATION.matchEntire(written) != null }

    /**
     * What the unknown modifier [mod] of [spec] was meant as, or null: a value of `__case` written as a modifier of its
     * own, `__missing`, or one a letter away. Only one that holds up with the arguments written, but for a wait,
     * whose duration only the author knows.
     */
    private fun meantModifier(
        mod: ParsedModifier,
        spec: AttributeSpec,
    ): String? {
        if (durationModifier(spec, mod.name)?.let { validateModifierArgs(it, listOf(mod.name) + mod.args, 0, 0, spec).isEmpty() } == true) {
            return "duration.${mod.name}"
        }
        val case = spec.modifiers.firstOrNull { it.name == "case" }
        if (case != null && mod.name in case.values && mod.args.isEmpty()) return "case.${mod.name}"
        val near =
            spec.modifiers.firstOrNull { it.name == "if${mod.name}" || ElementsGuard.oneEditAway(mod.name, it.name, swaps = true) }
                ?: return null
        val waits = near.type == ModifierType.DURATION && near.name != "duration" && mod.args.isEmpty()
        return near.name.takeIf { waits || validateModifierArgs(near, mod.args, 0, 0, spec).isEmpty() }
    }

    /**
     * `debounce_150ms` read as `debounce.150ms`, when the part before the first underscore is a
     * modifier of [spec] that takes arguments, the rest is plain words, and those words are
     * arguments it takes; null otherwise, so the fix never offers something that fails in turn.
     */
    private fun dottedArguments(
        name: String,
        spec: AttributeSpec,
    ): String? {
        val underscore = name.indexOf('_')
        if (underscore <= 0 || underscore == name.length - 1 || MODIFIER_WORD.matchEntire(name) == null) return null
        val head = name.substring(0, underscore)
        val modifier = spec.modifiers.firstOrNull { it.name == head } ?: return null
        if (modifier.type == ModifierType.FLAG) return null
        val args = name.substring(underscore + 1).split('_')
        if (validateModifierArgs(modifier, args, 0, 0, spec).isNotEmpty()) return null
        return head + "." + args.joinToString(".")
    }

    private fun validateModifierArgs(
        spec: Modifier,
        written: List<String>,
        start: Int,
        end: Int,
        attribute: AttributeSpec,
        present: Collection<String> = emptyList(),
        effect: String = "",
    ): List<Issue> {
        val issues = ArrayList<Issue>()
        // [effect] is what comes of a __case the client does not read, as the end of a sentence.
        // An empty tag after the value, as in __threshold.50., or the one of __once., is nothing the client reads.
        val args = written.filter { it.isNotEmpty() }

        fun fail(
            message: String,
            fixes: List<Fix> = emptyList(),
        ) {
            issues += Issue(start, end, message, Severity.ERROR, IssueCode.MODIFIER_ARGS, fixes = fixes)
        }

        // Arguments the client never reads: the modifier still does what it does, so these are warnings.
        fun ignored(
            message: String,
            fixes: List<Fix> = emptyList(),
        ) {
            issues += Issue(start, end, message, Severity.WARNING, IssueCode.MODIFIER_ARGS, fixes = fixes)
        }

        fun unknownFlag(f: String) {
            ignored(
                "Unknown flag .$f for __${spec.name}, which Datastar ignores. " +
                    "Allowed: ${spec.flags.joinToString(", ") { ".$it" }.ifEmpty { "none" }}.",
            )
        }
        spec.ignoredWith.firstOrNull { it in present }?.let {
            // __half__threshold.50: onIntersect.ts takes __half and never reads __threshold.
            ignored("Datastar ignores __${spec.name} with __$it.")
            return issues
        }
        if (spec.type in FIRST_TAG_READ && written.firstOrNull() == "" && args.isNotEmpty()) {
            // __debounce..500ms: the client reads the empty tag as the value and never comes to .500ms.
            // Without it, the modifier is the fix only if it holds up itself: __debounce..leading has no duration.
            // __threshold..5 is a fraction without its zero: half is 50 percent.
            val fraction =
                spec.type == ModifierType.INT && args.size == 1 && args[0].length == 1 && WHOLE_NUMBER.matchEntire(args[0]) != null
            val fixed = "." + args.joinToString(".") + if (fraction) "0" else ""
            val holds = validateModifierArgs(spec, args, start, end, attribute, present, effect).isEmpty()
            fail(
                "Datastar reads the first argument of __${spec.name}, which is empty here, and not .${args.first()}." +
                    if (holds) " Write __${spec.name}$fixed." else "",
                if (holds) listOf(Fix("Change to __${spec.name}$fixed", start + spec.name.length, end, fixed)) else emptyList(),
            )
            return issues
        }
        when (spec.type) {
            ModifierType.FLAG -> {
                // __prevent.stop: a second modifier joined with a dot, read as an argument.
                val dropped = "__${spec.name} takes no arguments; Datastar ignores ${args.joinToString("") { ".$it" }}."
                val siblings = attribute.modifiers.filter { it.type == ModifierType.FLAG && it.name != spec.name }.map { it.name }
                if (args.isNotEmpty() && args.all { it in siblings }) {
                    // Each once, and not one the attribute already has.
                    val joined = args.distinct().filter { it !in present }.joinToString("") { "__$it" }
                    val at = start + spec.name.length
                    if (joined.isEmpty()) {
                        ignored(dropped, listOf(Fix("Change to __${spec.name}", at, end, "")))
                    } else {
                        ignored(
                            "$dropped Each modifier starts with two underscores: __${spec.name}$joined.",
                            listOf(Fix("Change to __${spec.name}$joined", at, end, joined)),
                        )
                    }
                } else if (args.isNotEmpty()) {
                    ignored(dropped)
                }
            }

            ModifierType.DURATION -> {
                val d = args.firstOrNull()
                val flags = args.drop(1)
                val later = flags.indexOfFirst { DURATION.matchEntire(it) != null }
                val at = start + spec.name.length
                if (d != null && DURATION.matchEntire(d) == null && d in spec.flags && later >= 0) {
                    // __debounce.leading.500ms: the client reads the first argument as the duration.
                    val ordered = listOf(flags[later], d) + flags.filterIndexed { k, _ -> k != later }
                    val fixed = "__${spec.name}.${ordered.joinToString(".")}"
                    val unknown = flags.filterIndexed { k, f -> k != later && f !in spec.flags }
                    // Only with every other argument a flag it knows is the reordered modifier the one meant:
                    // __debounce.leading.1.5s would become __debounce.1.leading.5s.
                    fail(
                        "Datastar reads the first argument of __${spec.name} as its duration, " +
                            "so with .$d first it reads none and does not wait. The duration comes first" +
                            (if (unknown.isEmpty()) ": $fixed." else "."),
                        if (unknown.isEmpty()) listOf(Fix("Change to $fixed", at, end, "." + ordered.joinToString("."))) else emptyList(),
                    )
                    for (f in unknown) {
                        if (DURATION.matchEntire(f) == null) unknownFlag(f)
                    }
                    return issues
                }
                val next = flags.firstOrNull()
                if (d != null && WHOLE_NUMBER.matchEntire(d) != null && next != null && DURATION.matchEntire(next) != null) {
                    // __debounce.1.5s: the dot ends the duration, which the client reads as 1 ms.
                    val seconds = next.endsWith("s") && !next.endsWith("ms")
                    val ms = "$d.${next.removeSuffix("ms").removeSuffix("s")}".toDouble() * if (seconds) 1000 else 1
                    val whole = if (ms == floor(ms) && !ms.isInfinite()) "${ms.toLong()}ms" else null
                    // With a flag it does not know after it, the whole duration would fail in turn, so it is no fix.
                    val fixable = whole != null && flags.drop(1).all { it in spec.flags }
                    fail(
                        "Datastar reads __${spec.name}.$d.$next as $d ms: a dot separates arguments, so a duration has no fraction." +
                            (whole?.let { " Write __${spec.name}.$it." } ?: ""),
                        if (fixable) {
                            listOf(
                                Fix("Change to __${spec.name}.$whole", at, at + 2 + d.length + next.length, ".$whole"),
                            )
                        } else {
                            emptyList()
                        },
                    )
                    for (f in flags.drop(1)) {
                        if (f !in spec.flags) unknownFlag(f)
                    }
                    return issues
                }
                // A flag alone stays after the duration that is missing: __duration.leading is __duration.1s.leading.
                val flag = if (d in spec.flags) ".$d" else ""
                val read = d?.takeIf { it.isNotEmpty() && DURATION.matchEntire(it) == null }?.let(::clientMs)?.takeIf { abs(it) < 1e15 }
                // onInterval.ts hands setInterval what tagToMs reads, 0 for no duration and for NaN.
                val wait =
                    when {
                        d.isNullOrEmpty() -> 0.0
                        DURATION.matchEntire(d) != null -> clientMs(d)
                        else -> read ?: 0.0
                    }
                if (attribute.name == "on-interval" && spec.name == "duration" && wait != null && wait <= 0) {
                    val how = if (d.isNullOrEmpty()) "without a duration" else "with __${spec.name}.$d"
                    ignored(
                        "Datastar runs the interval every 0 ms $how, as often as the browser allows. " +
                            "Write a duration such as __${spec.name}.1s$flag.",
                        if (d.isNullOrEmpty() && args.size <= 1) listOf(Fix("Add .1s", at, end, ".1s")) else emptyList(),
                    )
                } else if (d != null && read != null) {
                    // Not written as a duration, but read as one: __debounce.5x waits 5 ms.
                    val at = start + spec.name.length
                    val unit = OTHER_UNIT.matchEntire(d)?.takeIf { it.groupValues[2] != "m" || read < 100 }
                    val seconds =
                        unit?.let {
                            val times =
                                when (it.groupValues[2][0]) {
                                    's' -> 1
                                    'm' -> 60
                                    else -> 3600
                                }
                            "${jsFormat(read * times)}s"
                        }
                    val unknown = unit != null || (UNKNOWN_UNIT.matchEntire(d) != null && !d.endsWith("m") && !d.endsWith("msec"))
                    val fix = seconds ?: "${jsFormat(read)}ms".takeIf { !unknown && read >= 0 && read % 1 == 0.0 }
                    ignored(
                        (if (unknown) "Datastar knows only ms and s, and reads" else "Datastar reads") +
                            " __${spec.name}.$d as ${jsFormat(read)} ms" +
                            when {
                                fix != null -> ". Write __${spec.name}.$fix."
                                read < 0 -> " and does not wait. Write a duration such as __${spec.name}.5s."
                                else -> "."
                            },
                        fix?.let { listOf(Fix("Change to __${spec.name}.$it", at, at + 1 + d.length, ".$it")) } ?: emptyList(),
                    )
                } else if (d.isNullOrEmpty() || DURATION.matchEntire(d) == null) {
                    // tagToMs reads 0 for no tag and NaN for one with no number, which setTimeout takes as 0.
                    // A dot with nothing after it, __debounce., is no duration either, and the fix takes its place.
                    val such = "Write a duration such as __${spec.name}.500ms$flag or __${spec.name}.1s$flag."
                    ignored(
                        if (d.isNullOrEmpty()) {
                            "__${spec.name} without a duration waits 0 ms. $such"
                        } else {
                            "Datastar reads no duration from __${spec.name}.${args.joinToString(".")} and waits 0 ms. $such"
                        },
                        if (d.isNullOrEmpty() && args.size <= 1) listOf(Fix("Add .500ms", at, end, ".500ms")) else emptyList(),
                    )
                }
                for (f in args.drop(1)) {
                    if (f !in spec.flags) unknownFlag(f)
                }
            }

            ModifierType.ENUM -> {
                val v = args.firstOrNull()
                val rest = args.drop(1)
                val allowed = spec.values.joinToString(", ") { ".$it" }
                if (v == null || v !in spec.values) {
                    // The client leaves the key as it is for a case it has no function for.
                    if (spec.name == "case") {
                        val also = rest.filter { it !in ClientCasing.CASES }.joinToString("") { ".$it" }
                        val head =
                            if (!v.isNullOrEmpty()) {
                                "Unknown value .$v for __case, which Datastar ignores" + if (also.isEmpty()) "" else ", as it does $also"
                            } else {
                                "Datastar ignores __case without a value"
                            }
                        ignored("$head$effect. Allowed: $allowed.")
                    } else {
                        fail("__${spec.name} needs one of: $allowed.")
                    }
                }
                // __case.snake.pascal: modifyCasing applies each value in turn, and leaves the key as it is for one it has no function for.
                val unread = if (spec.name == "case") rest.filter { it !in ClientCasing.CASES } else rest
                if (unread.isNotEmpty() && v != null && v in spec.values) {
                    ignored(
                        if (spec.name == "case") {
                            val values = unread.joinToString("") { ".$it" }
                            "Unknown value $values for __case, which Datastar ignores$effect. Allowed: $allowed."
                        } else {
                            "__${spec.name} takes a single value; Datastar ignores ${rest.joinToString("") { ".$it" }}$effect."
                        },
                    )
                }
            }

            ModifierType.INT -> {
                // The client reads Number of the first tag and clamps it (onIntersect.ts); NaN fails in the observer.
                val v = args.firstOrNull()
                val n = jsNumber(v ?: "")
                val min = spec.min
                val max = spec.max
                if (n == null) {
                    val range = if (min != null) " between $min and $max" else ""
                    fail("__${spec.name} needs an integer$range, e.g. __${spec.name}.50.")
                } else if (v == null) {
                    ignored("Datastar reads __${spec.name} without a value as 0.")
                } else if (args.size > 1) {
                    // __threshold.0.5: tagFirst reads the tag before the dot.
                    val fraction = args.size == 2 && args.all { WHOLE_NUMBER.matchEntire(it) != null }
                    // A fraction of 1 in hundredths, 0.5 or 0.05, is a whole percentage, 50 or 5.
                    val hundredths = args[1].padEnd(2, '0')
                    val percent = if (fraction && v == "0" && hundredths.length == 2) hundredths.trimStart('0').ifEmpty { "0" } else null
                    ignored(
                        "Datastar reads __${spec.name}.${args.joinToString(".")} as ${jsFormat(n)}: a dot separates arguments" +
                            if (fraction) {
                                ", and the ${spec.name} is a ${if (percent != null) "percentage. Write __${spec.name}.$percent." else "whole percentage."}"
                            } else {
                                "."
                            },
                        percent?.let { listOf(Fix("Change to __${spec.name}.$it", start, end, "${spec.name}.$it")) } ?: emptyList(),
                    )
                } else if ((min != null && n < min) || (max != null && n > max)) {
                    ignored("Datastar clamps __${spec.name}.$v to ${if (min != null && n < min) min else max}.")
                }
            }

            ModifierType.IDENT -> {
                val v = args.firstOrNull()
                if (v == null || IDENT.matchEntire(v) == null) fail("__${spec.name} needs a name, e.g. __${spec.name}.value.")
                if (args.size > 1) ignored("Datastar reads only the first, .$v, and ignores ${args.drop(1).joinToString("") { ".$it" }}.")
            }

            ModifierType.IDENTS -> {
                if (args.isEmpty() || args.any { EVENT_IDENT.matchEntire(it) == null }) {
                    fail("__${spec.name} needs one or more names, e.g. __${spec.name}.input.blur.")
                }
            }
        }
        return issues
    }
}

/** The object form of [attribute] with [name] as its key, as an example: `data-attr="{viewBox: ...}"`. */
private fun objectExample(
    attribute: String,
    name: String,
): String = "$attribute=\"${AttributeKeys.objectForm(name)}\""

/** Whether code written right after [js] would be part of a `//` comment. */
internal fun endsInLineComment(js: String): Boolean = jsRegions("$js ").last() == Region.COMMENT

/**
 * [written], the source of the expression [text], as the value of a property: in parentheses where a comma would end the
 * property, `$a, $b`; null where it is statements, which no property holds.
 */
internal fun asProperty(
    written: String,
    text: String,
): String? {
    val js = clientRewrite(text).js
    val whole = JsParser.expression(js)
    if (endsInLineComment(js) || (whole.error != null && JsParser.error(js) == null)) return null
    val comma = whole.nodes.lastOrNull()?.let { it.type == JsKind.SEQUENCE && it.outerStart == it.start } == true
    return if (comma) "($written)" else written
}

/**
 * The fix that writes [site], `dataAttr("viewBox", "...")`, with one string in place of the two: the object form of
 * [name]. Null where the call has more than the two, or its expression is no string without templates.
 */
internal fun objectFormCall(
    site: CallSite,
    name: String,
    src: String,
): Fix? {
    val (first, second) = site.args.takeIf { it.size == 2 } ?: return null
    if (first.named != null || second.named !in setOf(null, "expression")) return null
    val s = second.string?.takeIf { it.interpolations.isEmpty() && !it.unterminated } ?: return null
    val value = asProperty(src.substring(s.contentStart, s.contentEnd), s.text) ?: return null
    val text = src.substring(s.start, s.contentStart) + "{$name: $value}" + src.substring(s.contentEnd, s.end)
    return Fix("Use the object form", first.start, s.end, text)
}
