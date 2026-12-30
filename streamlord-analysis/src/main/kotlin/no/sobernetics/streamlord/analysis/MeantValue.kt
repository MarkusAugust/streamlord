package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.clientRewrite
import no.sobernetics.streamlord.core.client.regex

/*
 * What an author new to Datastar writes where it wants JavaScript, read only where the value does not compile: a sentence for
 * the string it has to be, and the pairs of an object without its braces.
 */

private const val WORD = """[\p{L}\p{M}\p{Nd}]+(?:['’-][\p{L}\p{M}\p{Nd}]+)*%?"""

/** A sentence of plain words, `Hello world` and `Click me, please!`, which no JavaScript that compiles is, as the words stand side by side. */
private val SENTENCE = regex("""$WORD(?:[,.!?:]?\s+$WORD)+[.!?…:]?|$WORD!""")

/** A pair of an object, its key bare or in quotes: a signal's written with its dollar, and one with a hyphen, a dot or a colon in it. */
private val PAIR = regex("""\s*(?:'([^'\\]+)'|"([^"\\]+)"|\$?([\p{L}_][\w-]*))\s*:(?![:])\s*(\S[\s\S]*?)\s*""")

/** The classes of a `class` attribute. */
private val CLASS_LIST = regex("""[\p{L}_-][\w:/.-]*(?:\s+[\p{L}_-][\w:/.-]*)+""")

/** What says the value of a style is an expression and no CSS: a signal, an action, a string, a choice or the element. */
private val EXPRESSION_SIGN = regex("""[$@'"`?]|\b(?:el|evt)\.""")

private val IDENTIFIER_KEY = regex("""[\p{L}_$][\w$]*""")

private val JS_CONSTANTS = setOf("true", "false", "null", "undefined", "NaN", "Infinity")

/**
 * What is wrong with [text], a value of [spec] that does not compile, and what to write, where it reads as words without quotes
 * or, in the form without a key, as an object without braces; null where it is neither.
 */
internal fun meantValue(
    text: String,
    spec: AttributeSpec,
    objectForm: Boolean,
    prefix: String,
): Issue? {
    val value = text.trim()
    val start = text.indexOf(value)

    fun issue(
        message: String,
        written: String?,
    ) = Issue(
        start,
        start + value.length,
        message,
        Severity.ERROR,
        IssueCode.EXPRESSION_SYNTAX,
        listOfNotNull(written?.let { Fix("Change to ${shortened(it)}", start, start + value.length, it) }),
    )
    if (spec.name == "text" && SENTENCE.matchEntire(value) != null) {
        val written = quoted(value)
        return issue("Datastar runs the value as code, so text needs quotes of its own: $written.", written)
    }
    if (!objectForm) return null
    val named = prefix + spec.name
    if (spec.name == "class" && CLASS_LIST.matchEntire(value) != null) {
        return issue(
            "$named takes an object that says when each class is on: {active: \$open}. A class that is always on goes in class.",
            null,
        )
    }
    val written = objectOf(value, spec) ?: return null
    val css = if (spec.name == "style" && '\'' in written) " with its CSS values in quotes" else ""
    return issue("$named takes an object$css, and its braces are missing. Write $written.", written)
}

/** The object the pairs of [value] make, each in the form [spec] takes, where that compiles. */
private fun objectOf(
    value: String,
    spec: AttributeSpec,
): String? {
    if (PAIR.matchEntire(value) == null) return null
    val css = spec.name == "style"
    val body = value.trimEnd(';', ',', ' ')
    val pairs =
        (if (css && ';' in body) body.split(';') else null)?.map { PAIR.matchEntire(it) ?: return null }
            ?: atCommas(body)
            // font-family: Arial, sans-serif
            ?: listOf(PAIR.matchEntire(body)?.takeIf { css } ?: return null)
    val written =
        pairs
            .map { m ->
                val key = m.groupValues.subList(1, 4).first { it.isNotEmpty() }
                val name = if (IDENTIFIER_KEY.matchEntire(key) != null) key else "'$key'"
                "$name: ${valueOf(m.groupValues[4], spec) ?: return null}"
            }.joinToString(", ", "{", "}")
    return written.takeIf { JsParser.expression(clientRewrite(it).js).error == null }
}

/** The pairs of [body] between its commas, or null where a piece between two is no pair. */
private fun atCommas(body: String): List<MatchResult>? {
    val cuts = listOf(-1) + Brackets(body, jsRegions(body)).topCommas + body.length
    return cuts.zipWithNext().map { (a, b) -> PAIR.matchEntire(body.substring(a + 1, b)) ?: return null }
}

/** [value] of a pair as [spec] takes it: a style's CSS and a signal's text in quotes, and a computed signal as the function it has to be. */
private fun valueOf(
    value: String,
    spec: AttributeSpec,
): String? =
    when (spec.name) {
        "style" -> {
            when {
                EXPRESSION_SIGN.containsMatchIn(value) -> value
                ':' in value -> null
                else -> quoted(value)
            }
        }

        "signals" -> {
            val text = SENTENCE.matchEntire(value) != null || (IDENTIFIER_KEY.matchEntire(value) != null && '$' !in value)
            if (text && value !in JS_CONSTANTS) quoted(value) else value
        }

        "computed" -> {
            if ("=>" in value || value.startsWith("function")) value else "() => $value".takeIf { value[0] != '{' }
        }

        else -> {
            value
        }
    }

/** [text] as a JavaScript string. */
private fun quoted(text: String): String = "'${text.replace("\\", "\\\\").replace("'", "\\'")}'"

/** A `<script>` element without attributes around the whole of a script, whose tags are the groups 1 and 3. */
private val SCRIPT_ELEMENT = regex("""(?i)\s*(<script\s*>)([\s\S]*?)(</script\s*>)\s*""")

private val SCRIPT_TAG = regex("""(?i)\s*<script[\s>]""")

/** `executeScript("<script>go()</script>")`: [script] of [function] written with the element Streamlord writes around it. */
internal fun scriptElementIssue(
    script: KotlinString,
    function: String,
): Issue? {
    val open = SCRIPT_TAG.matchAt(script.text, 0) ?: return null
    val whole = SCRIPT_ELEMENT.matchEntire(script.text)
    val r = script.toSource(open.range.first + script.text.indexOf('<'), script.text.indexOf('<') + "<script".length)
    val fix =
        whole?.let { m ->
            val (opening, _, closing) = m.destructured
            val from = script.text.indexOf('<')
            val to = script.text.lastIndexOf("</")
            val first = script.toSource(from, from + opening.length)
            val last = script.toSource(to, to + closing.length)
            Fix("Remove the tags", first.first, first.last + 1, "", listOf(Edit(last.first, last.last + 1, "")))
        }
    return Issue(
        r.first,
        r.last + 1,
        "$function takes JavaScript and writes the <script> element around it, so a tag here is a syntax error and nothing runs. " +
            "Write the code alone.",
        Severity.WARNING,
        IssueCode.SCRIPT_CLOSE,
        listOfNotNull(fix),
    )
}
