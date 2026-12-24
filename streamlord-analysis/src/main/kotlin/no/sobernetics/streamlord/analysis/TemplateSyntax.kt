package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.json.JsonArray
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser

/**
 * The template engine that writes into a file before the browser reads it, where its rules are its
 * own. Every other engine's syntax, Pebble's, Twig's, PHP's, Thymeleaf's among them, is the same in
 * every HTML-side file (catalog/template-syntax.json). Each editor names it from its own file type.
 *
 * @property comment The opener of the engine's comment, which it removes with the markup in it, or null where
 *   the engine's comments are those every template file has (`{# #}`, `<#-- -->`). In a file of no known
 *   engine the same opener may be other code, `${arg#*=}` or `{{--count}}`, and is read.
 */
@InternalStreamlordApi
public enum class TemplateEngine(
    internal val comment: String?,
) {
    /** jte and kte: `${...}` is the engine's inside a JavaScript template too. */
    JTE(null),

    /** FreeMarker: as jte. */
    FREEMARKER(null),

    /** Velocity: as jte, and `#* *#` is a comment. */
    VELOCITY("#*"),

    /** Razor reads every `@` itself: `@name`, `@(...)`, `@{...}` and `@* *@` are C#, and `@@` writes the `@` Datastar reads. */
    RAZOR("@*"),

    /** Blade: `{{-- --}}` is a comment. */
    BLADE("{{--"),

    /** Go's html/template: `{{/* */}}` is a comment. */
    GO("{{/*"),

    /** ERB and EJS: `<%# %>` is a comment. */
    ERB("<%#"),
    ;

    internal val writesDollarBraces: Boolean get() = this == JTE || this == FREEMARKER || this == VELOCITY
}

/** The constructs of catalog/template-syntax.json: those that end at a closer, those that open a brace, and the directive words. */
private class Constructs(
    val pairs: List<Pair<String, String>>,
    val braces: List<String>,
    val directives: Map<String, List<String>>,
)

private val CONSTRUCTS: Constructs by lazy {
    val raw = JsonParser.parseObject(CatalogText.TEMPLATE_SYNTAX)
    val words = raw["directives"] as JsonObject
    Constructs(
        raw.array("pairs")!!.map { (it as JsonArray).strings().let { (open, close) -> open to close } },
        raw.array("braces")!!.strings(),
        words.keys.associateWith { words.array(it)!!.strings() },
    )
}

/** The directives of the catalog, each a sigil that stands first or after white space or a tag's end, not inside a word as in `a@template.no`, and its word. */
private val DIRECTIVES: List<String> by lazy {
    CONSTRUCTS.directives.map { (sigil, words) -> """(?<![^\s>])${Regex.escape(sigil)}(?:${words.joinToString("|")})\b""" }
}

/**
 * Where a template engine or a Kotlin template will substitute text, the expression cannot be
 * judged before rendering: the openers of catalog/template-syntax.json, its [DIRECTIVES], and the
 * placeholder for a Kotlin interpolation.
 */
internal val TEMPLATE_SYNTAX: Regex by lazy {
    val openers = (CONSTRUCTS.pairs.map { it.first } + CONSTRUCTS.braces).sortedByDescending { it.length }.map(Regex::escape)
    regex((openers + DIRECTIVES + PLACEHOLDER).joinToString("|"))
}

/**
 * Constructs that decide what is written and write nothing themselves: a `{% %}` statement, a
 * FreeMarker `<#if>` or `[#if]`, one of the [DIRECTIVES], a Mustache section `{{#x}}`, `{{/x}}`,
 * `{{^x}}` or `{{else}}`, a comment, `{{! }}` or `<%-- --%>`, and an ERB or JSP `<% %>` that is not
 * `<%=` or `<%-`.
 */
private val CONTROL: Regex by lazy {
    regex(
        (
            listOf(
                """\{%""",
                """</?#""",
                """\[#""",
                """\{\{\s*(?:[#/^!]|else\b)""",
                """<%(?![=-])""",
                """<%--""",
            ) + DIRECTIVES
        ).joinToString("|"),
    )
}

/** Statements among [CONTROL] that write another file's text where they stand. */
private val INCLUDES = regex("""\{%-?\s*(?:include|embed|url)\b|</?#include\b|\[#include\b|#(?:parse|include)\b|@template\b""")

/** A construct that leads to another branch: what stands on its other side is not written beside it. */
private val BRANCH = regex("""\b(?:else|elif|elseif|elsif)\b""")

/** Whether [value] holds a construct of [CONTROL], which decides what is written: one may open in a value and close in another. */
internal fun holdsControl(value: String): Boolean = CONTROL.containsMatchIn(value)

/** Whether the construct at [range] of [value], in a file of [engine], writes nothing where it stands. */
internal fun writesNothing(
    value: String,
    range: IntRange,
    engine: TemplateEngine?,
): Boolean {
    val at = range.first
    if (engine == TemplateEngine.RAZOR && (value.startsWith("@{", at) || value.startsWith("@*", at))) return true
    return CONTROL.matchAt(value, at) != null && INCLUDES.matchAt(value, at) == null
}

/** Whether the construct at [range] of [value] opens another branch, `{% else %}` or `{{else}}`. */
internal fun opensBranch(
    value: String,
    range: IntRange,
): Boolean = BRANCH.containsMatchIn(value.substring(range.first, range.last + 1))

/** Where the construct that starts at [s] of [value] ends. */
internal fun placeholderEnd(
    value: String,
    s: Int,
): Int {
    CONSTRUCTS.pairs.firstOrNull { value.startsWith(it.first, s) }?.let { (open, close) ->
        return value.indexOf(close, s + open.length).let { if (it < 0) value.length else it + close.length }
    }
    if (value.startsWith(PLACEHOLDER, s)) return s + PLACEHOLDER.length
    CONSTRUCTS.braces.firstOrNull { value.startsWith(it, s) }?.let { return balanced(value, s + it.length - 1, '{', '}') }
    // A directive: its word and the condition in parentheses after it.
    var j = s + 1
    while (j < value.length && value[j].isLetter()) j++
    return if (value.getOrNull(j) == '(') balanced(value, j, '(', ')') else j
}

/** The offset after the bracket that closes the one at [open], or the end. */
internal fun balanced(
    text: String,
    open: Int,
    opening: Char,
    closing: Char,
): Int {
    var depth = 0
    var j = open
    while (j < text.length) {
        if (text[j] == opening) depth++
        if (text[j] == closing && --depth == 0) return j + 1
        j++
    }
    return text.length
}

/** A Razor construct: an `@` that is not half of `@@`, before a name, a bracket or a comment's star. */
private val RAZOR_CODE = regex("""(?<!@)@(?!@)(?=[\p{L}_({*])""")

/**
 * Razor's constructs in [value]: each `@` of [RAZOR_CODE] to the end of its name and what it calls, or its brackets, and
 * the next one after it: the `@` that ends a comment, `@* note *@true`, opens none.
 */
internal fun razorConstructs(value: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    var m = RAZOR_CODE.find(value)
    while (m != null) {
        val s = m.range.first
        val end =
            when (value.getOrNull(s + 1)) {
                '(' -> {
                    balanced(value, s + 1, '(', ')')
                }

                '{' -> {
                    balanced(value, s + 1, '{', '}')
                }

                '*' -> {
                    value.indexOf("*@", s + 2).let { if (it < 0) value.length else it + 2 }
                }

                else -> {
                    var j = s + 1
                    while (j < value.length &&
                        (
                            value[j].isLetterOrDigit() || value[j] == '_' ||
                                (value[j] == '.' && value.getOrNull(j + 1)?.isLetter() == true)
                        )
                    ) {
                        j++
                    }
                    if (value.getOrNull(j) == '(') balanced(value, j, '(', ')') else j
                }
            }
        out += s until end
        m = RAZOR_CODE.find(value, maxOf(end, s + 1))
    }
    return out
}

/** The comment of Twig, Jinja, Pebble and Nunjucks, `{# #}`, which the walk passes over in every file's text too. */
private val BRACE_HASH_COMMENT = regex("""(?s)\{#.*?#}""")

/** Velocity's block comment, `#* *#`. */
private val VELOCITY_COMMENT = regex("""(?s)#\*.*?\*#""")

/**
 * The value as the checks judge it in a file of [engine], or null where an engine's syntax leaves it
 * to be judged after rendering. The engine's own constructs that stand where JavaScript allows
 * any text are masked, keeping every offset: Razor's `@@` is the `@` the browser reads, and a
 * `${...}` inside a JavaScript template in jte, FreeMarker or Velocity is text of the template.
 * A comment the engine removes, `{# #}` and Velocity's `#* *#`, is white space.
 * With [aroundPlaceholders], an expression is judged around the [PLACEHOLDER] of a Kotlin template.
 */
internal fun judgedValue(
    value: String,
    engine: TemplateEngine?,
    aroundPlaceholders: Boolean = false,
): String? {
    var text = value.replace(BRACE_HASH_COMMENT) { " ".repeat(it.value.length) }
    if (engine == TemplateEngine.VELOCITY) text = text.replace(VELOCITY_COMMENT) { " ".repeat(it.value.length) }
    if (engine == TemplateEngine.RAZOR) {
        if (razorConstructs(value).isNotEmpty()) return null
        text = text.replace("@@", " @")
    }
    if (engine?.writesDollarBraces == true) {
        val quotes = QuoteScan(text)
        val chars = text.toCharArray()
        for (m in TEMPLATE_SYNTAX.findAll(text)) {
            if (m.value != "\${" || quotes.at(m.range.first) != '`') continue
            for (k in m.range.first until balanced(text, m.range.first + 1, '{', '}')) chars[k] = '_'
        }
        text = chars.concatToString()
    }
    return text.takeUnless { if (aroundPlaceholders) hasForeignTemplateSyntax(it) else hasTemplateSyntax(it) }
}
