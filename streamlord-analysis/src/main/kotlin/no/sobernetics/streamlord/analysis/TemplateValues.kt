package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.regex

/*
 * A template tag that writes a value into an attribute Datastar runs as code, `data-text="'{{ name }}'"`: the browser undoes the
 * engine's escaping before Datastar reads the attribute, so whatever the value holds runs, inside a JavaScript string or out of
 * one. This is the DSL's value-as-expression ([valueAsExpressionIssues]) as markup has it. A tag that writes nothing, a
 * condition, a section or a comment, is silent, and so is any tag in an attribute Datastar takes as a name or as text,
 * `data-value="{{ name }}"` read with `el.dataset.value`, which is the safe form. A value written as JSON into `data-signals` is
 * silent too ([writesJson]), the usual way to start a page's signals. No other escaping filter counts as safe: the file shows neither which engine reads it, where `|e('js')` escapes for JavaScript in Twig and Pebble and for HTML alone in
 * Nunjucks, nor whether the engine escapes the value for the attribute too, which a JSON encoder's `"` needs.
 */

/** Whether Datastar runs what [spec] is given: an expression, and a filter, which it reads as JSON or else runs (jsStrToObject in text.ts). */
internal fun runsAsCode(spec: AttributeSpec): Boolean = spec.valueKind == ValueKind.EXPRESSION || spec.valueKind == ValueKind.FILTER

/** The words that open, continue or close a `{% %}` statement that writes nothing of its own; one that starts with `end` closes one. */
private val STATEMENT_WORDS =
    (
        "if elif elsif elseif else unless for empty break continue while set block extends macro call import from with without " +
            "autoescape raw verbatim comment spaceless apply filter load case when capture assign do sandbox deprecated guard cache " +
            "flush parallel ifchanged regroup plural"
    ).split(' ').toSet()

/** The words of a Go template's actions that write nothing of their own: `template` and `block` write a template, and are not here. */
private val GO_WORDS = setOf("if", "else", "end", "range", "with", "define", "break", "continue")

/** The words of a PHP block that only decides what is written, `<?php if ($a): ?>`. */
private val PHP_WORDS =
    setOf(
        "if",
        "else",
        "elseif",
        "endif",
        "foreach",
        "endforeach",
        "for",
        "endfor",
        "while",
        "endwhile",
        "switch",
        "case",
        "default",
        "endswitch",
    )

/** Razor's keywords and directives after an `@`, which write nothing of their own: `@if (a) { ... }`, `@model Page`. */
private val RAZOR_WORDS =
    (
        "if else for foreach while do switch try catch finally using lock section functions code model inject page layout " +
            "addTagHelper removeTagHelper tagHelperPrefix namespace implements inherits attribute preservewhitespace rendermode " +
            "typeparam helper"
    ).split(' ').toSet()

/** Velocity's directives in braces, `#{else}`, which write nothing as the bare ones do not. */
private val VELOCITY_BRACED = regex("""#\{(?:if|elseif|else|end|foreach|set|macro|break|stop)}""")

/** The word a construct's body starts with, after the markers that trim white space, and what stands after it. */
private val FIRST_WORD = regex("""^[-+~]?\s*([\p{L}_][\p{L}\p{Nd}_]*)(\s*\()?""")

/**
 * The word a construct's body starts with, or null where it starts with none. In an engine whose expressions call functions,
 * [calls], a word before a parenthesis is a call, `{{ range(3) }}` of Jinja, and null too; PHP's and Razor's `if (` is no call.
 */
private fun firstWord(
    body: String,
    calls: Boolean = true,
): String? =
    FIRST_WORD
        .find(body)
        ?.takeIf { !calls || it.groupValues[2].isEmpty() }
        ?.groupValues
        ?.get(1)

/**
 * Whether the construct at [range] of [value], in a file of [engine], writes a value where it stands: an echo of any engine,
 * `{{ x }}`, `${x}`, `<%= x %>`, `<?= $x ?>` or Razor's `@x`, and one that writes another file or a URL, `{% include %}` and
 * `{% url %}`. A condition, a loop, a section, an assignment and a comment write nothing, nor does Razor's `@@`.
 */
internal fun writesValue(
    value: String,
    range: IntRange,
    engine: TemplateEngine?,
): Boolean {
    val text = value.substring(range.first, range.last + 1)
    return when {
        text == PLACEHOLDER -> false

        engine == TemplateEngine.RAZOR && text.startsWith("@") -> razorWrites(text)

        text.startsWith("{{{") -> true

        text.startsWith("{{") -> mustacheWrites(text)

        text.startsWith("{%") -> firstWord(text.removePrefix("{%")).let { it != null && it !in STATEMENT_WORDS && !it.startsWith("end") }

        text.startsWith("<?") -> phpWrites(text)

        // The end of a macro FreeMarker calls, whose opener `<@m>` writes.
        text.startsWith("</@") -> false

        // Thymeleaf's link to a path of the author's, `@{/save}`: only an expression in it, `@{/x(id=${id})}`, writes from outside.
        text.startsWith("@{") -> THYMELEAF_VALUE.containsMatchIn(text)

        VELOCITY_BRACED.matchAt(text, 0) != null -> false

        else -> !writesNothing(value, range, engine)
    }
}

/** `{{ x }}` of Mustache, Handlebars, Jinja, Twig, Pebble, Go and Blade: all but a section, a comment, a delimiter change and Go's conditions. */
private fun mustacheWrites(text: String): Boolean {
    // Blade's comment.
    if (text.startsWith("{{--")) return !text.endsWith("--}}")
    val body = text.removePrefix("{{").trimStart('-', '~').trimStart()
    val c = body.firstOrNull() ?: return false
    // A section, its end, an inverted section, a comment (Go's `/*` among them) and a change of delimiters.
    if (c in "#/^!=") return false
    return firstWord(body) !in GO_WORDS
}

/** PHP's comments: `/* */`, and `//` or `#` to the end of the line, but not `#[`, which opens an attribute. */
private val PHP_COMMENT = regex("""(?s)/\*.*?(?:\*/|$)|(?://|#(?!\[))[^\n]*""")

/** The statements of PHP that write where they stand. */
private val PHP_ECHO = regex("""(?i)\b(?:echo|print|printf|vprintf|print_r|var_dump|var_export|readfile|fpassthru)\b""")

/** A statement of PHP that assigns a variable and writes nothing: `$open = true`, `$n += 1`, `$rows[] = $row`. */
private val PHP_ASSIGNMENT =
    regex("""^\$[\p{L}_][\p{L}\p{Nd}_]*(?:\[[^\]]*]|->[\p{L}_][\p{L}\p{Nd}_]*)*\s*(?:[-+*/.%&|^]|\*\*|\?\?|<<|>>)?=(?![=>])""")

/**
 * `<?= $x ?>` writes, as does a block of PHP with `echo`, `print` or a call in it, which may write. A block that holds
 * only comments, conditions, loops and assignments writes nothing: `<?php /* note */ ?>`, `<?php if ($a): ?>`.
 */
private fun phpWrites(text: String): Boolean {
    if (text.startsWith("<?=")) return true
    val body =
        text
            .removePrefix("<?")
            .removePrefix("php")
            .removeSuffix("?>")
            .replace(PHP_COMMENT, " ")
    if (PHP_ECHO.containsMatchIn(body)) return true
    return body.split(';').any { statement ->
        val s = statement.trim()
        s.isNotEmpty() && s[0] != '{' && s[0] != '}' && PHP_ASSIGNMENT.find(s) == null &&
            firstWord(s, calls = false)?.lowercase() !in PHP_WORDS
    }
}

/** Razor's `@name`, `@Model.Name` and `@(...)` write; `@@`, a code block `@{ }`, a comment and a keyword do not. */
private fun razorWrites(text: String): Boolean {
    if (text == "@" || text.startsWith("@{") || text.startsWith("@*")) return false
    return firstWord(text.removePrefix("@"), calls = false) !in RAZOR_WORDS
}

/**
 * Output the engine writes without escaping, by its opener or because it is told not to escape: a fix that copied it into an
 * attribute could break the attribute.
 */
private val RAW_OUTPUT = regex("""^(?:\{\{\{|\{\{&|<%-|<%==|!\{)|\|\s*(?:raw|safe)\b|Html\.Raw\(|\?no_esc\b""")

/** An escaping filter, which a fix that copied the tag into an attribute would leave escaped for JavaScript there, showing the wrong text. */
private val ESCAPED_FOR_CODE = regex("""(?i)json|js_string|escapejs|\b(?:e|escape)\s*\(""")

/** Escaping an engine is told to leave out after all, in Ruby and Python as in [RAW_OUTPUT]. */
private val UNESCAPED = regex("""\bhtml_safe\b|\braw\b|\|\s*safe\b""")

/** A value written as JSON: the filter or the function of an engine that its documentation gives for it, or a helper named for it. */
private val JSON_OUTPUT =
    regex(
        """(?i)\|\s*(?:json|to_?json|json_encode|dump)\b|^\{\{[-~]?\s*(?:must)?(?:to_?)?json\s+[^\s}]""" +
            """|\b(?:wp_)?json_encode\s*\(|\bJs::from\s*\(""" +
            """|\bto_?json\b\s*(?:\(|-?%>|\s*}})|\bJSON\.stringify\s*\(|\bJson(?:Serializer|Convert|\.Serialize)|\?cn?\s*}$""",
    )

/** JSON whose `"` the engine leaves as they are and whose `'` it escapes, as documented: Jinja's `tojson` and Razor's `Json.Serialize`. */
private val JSON_WITH_QUOTES = regex("""\|\s*tojson\b(?!.*\|\s*forceescape\b)|@\(?\s*Json\.Serialize\s*\(""")

/** JSON whose `'` is escaped too: by the escaping Twig, Nunjucks, Go, Blade, Rails and Razor do on their own, or by the call around it. */
private val JSON_WITHOUT_APOSTROPHES =
    regex("""\|\s*(?:json_encode|dump)\b|\|\s*(?:e|escape|forceescape)\b|\bENT_QUOTES\b|\besc_attr\s*\(|\bJson(?:Serializer|Convert)\.""")

/** PHP's own output, which escapes nothing without one of these around it. */
private val PHP_ESCAPED = regex("""\b(?:htmlspecialchars|htmlentities|esc_attr|e)\s*\(""")

/**
 * Whether the construct [text] of [engine] writes its value as JSON that an attribute in [quote] holds whole, so that Datastar
 * reads a value and never code. In double quotes any JSON does: were its own `"` not escaped, the first would end the attribute
 * on every page. In single quotes only an engine that escapes `'` does, since a text with one in it is what would.
 */
private fun writesJson(
    text: String,
    engine: TemplateEngine?,
    quote: Char?,
): Boolean {
    if (JSON_OUTPUT.find(text) == null) return false
    val quotesKept = JSON_WITH_QUOTES.find(text) != null
    if (quote == '\'' && quotesKept) return true
    if (RAW_OUTPUT.find(text) != null || UNESCAPED.find(text) != null) return false
    if (text.startsWith("<?") && PHP_ESCAPED.find(text) == null) return false
    return when (quote) {
        '"' -> true
        '\'' -> JSON_WITHOUT_APOSTROPHES.find(text) != null || engine == TemplateEngine.GO || engine == TemplateEngine.BLADE
        else -> false
    }
}

/** The attributes of `data-attr` that take a link, a script or a style, where a value read with `el.dataset` is as unsafe. */
private val LINK_OR_CODE = setOf("href", "src", "srcdoc", "style", "action", "formaction", "xlink:href")

/** How a construct opens and closes, which [templatedPath] reads past. */
private val CONSTRUCT_OPEN = regex("""^(?:\{\{\{|\{\{[-~&]?|\{%[-+~]?|<%[=-]{0,2}|<\?(?:=|php)?|\$!?\{|[#*@!]\{|\[=|@\(?|\[#|<#|<@)""")
private val CONSTRUCT_CLOSE = regex("""(?:[-~]?}}}?|[-+~]?%}|-?%>|\?>|[})\]>])$""")

/** A path of names the construct writes, `user.name`, `.Name` of Go, `$name` of Blade, before a filter, `name|upper` or `name?upper_case`. */
private val TEMPLATE_PATH = regex("""^[.$@]?([\p{L}_][\p{L}\p{Nd}_]*(?:\.[\p{L}_][\p{L}\p{Nd}_]*)*)\s*(?:$|[|?!])""")

/** The last name of the path the construct [text] writes, `displayName` of `{{ user.displayName }}`; null where it writes no path. */
private fun templatedPath(text: String): String? {
    val inner = text.replace(CONSTRUCT_OPEN, "").replace(CONSTRUCT_CLOSE, "").trim()
    return TEMPLATE_PATH
        .find(inner)
        ?.groupValues
        ?.get(1)
        ?.substringAfterLast('.')
}

/** How the value of `data-[name]` is read in an attribute Datastar runs, [typed] where a number has to stay one. */
private fun read(
    name: String,
    typed: Boolean,
): String {
    val read = "el.dataset.${ClientCasing.camel(name)}"
    return if (typed) "JSON.parse($read) where it is written as JSON, as a number is, or with $read where it is text" else read
}

/**
 * The message of a value [tag] that [writer] writes into the attribute [named] runs: where to put it instead, [suggested], read
 * with [read].
 */
private fun message(
    named: String,
    writer: String,
    tag: String,
    suggested: String,
    read: String,
): String = "${runs(named, writer, tag)} Put the value in an attribute of its own, such as $suggested, and read it with $read."

/** What is wrong with a value [tag] that [writer] writes into the attribute [named]. */
private fun runs(
    named: String,
    writer: String,
    tag: String,
): String =
    "Datastar runs $named as code, and $writer writes `${shortened(tag)}` into it, where escaping cannot help: the browser " +
        "undoes it first, and text from outside would run."

/** The advice for a filter, which the client evaluates with neither `el` nor signals. */
private const val NO_EL = "A filter cannot read the element, so write the pattern in the template itself."

/**
 * The `value-as-expression` warnings of [attr], an attribute of [tag] by [spec] with [key], whose text from its `<` is [tagSource]:
 * one for each construct of [engine] in its value that writes a value ([writesValue]), where Datastar runs the value. Where the
 * attribute shows or sets the value as text and the construct stands in a JavaScript string, a fix that is not preferred moves it
 * into a `data-*` attribute of its own and reads that with `el.dataset`. JSON in `data-signals` has none ([writesJson]).
 */
internal fun Catalog.templateValueIssues(
    tag: Tag,
    tagSource: String?,
    attr: Attribute,
    spec: AttributeSpec,
    key: String?,
    prefix: String,
    engine: TemplateEngine?,
    inBraces: Set<String> = emptySet(),
): List<Issue> {
    val value = attr.value ?: return emptyList()
    if (!runsAsCode(spec)) return emptyList()
    val constructs = templatePlaceholders(value, engine).distinctBy { it.first }
    val writing = constructs.filter { writesValue(value, it, engine) }
    if (writing.isEmpty()) return emptyList()
    val strings = JsStrings(value, constructs)
    val named = prefix + spec.name
    val shows = (spec.name in TEXT_ATTRIBUTES && key == null) || (spec.name in KEYED_TEXT_ATTRIBUTES && key != null)
    val showsSafely = shows && !(spec.name == "attr" && (key!! in LINK_OR_CODE || key.startsWith("on")))
    val quote = tagSource?.getOrNull(attr.valueStart - 1 - tag.start)?.takeIf { attr.quoted }
    val issues = ArrayList<Issue>()
    for (r in writing) {
        val text = value.substring(r.first, r.last + 1)
        val string = strings.around(r.first)
        val signal = SIGNAL_IN_BRACES.matchEntire(text)?.let { it.groupValues[1] + it.groupValues[2] }
        if (string == null && signal != null && signal.substringBefore('.') in inBraces) {
            issues += bracesIssue(attr, r, text, signal)
            continue
        }
        val whole = string == null && !touches(value, r)
        // `el.dataset.open` is text, and "false" counts as true: only what is shown or set as text is read as it is.
        val typed = whole && spec.name !in TEXT_ATTRIBUTES && spec.name != "style"
        if (whole && spec.name == SIGNALS && writesJson(text, engine, quote)) {
            if (quote == '"' && value.trim() == text &&
                JSON_WITH_QUOTES.find(text) != null
            ) {
                issues += quotedJson(attr, r, text, named, value)
            }
            continue
        }
        val name = datasetAttribute(templatedPath(text), prefix)
        val read = "el.dataset.${ClientCasing.camel(name)}"
        val fix =
            if (showsSafely && quote != null && '&' !in value && RAW_OUTPUT.find(text) == null && ESCAPED_FOR_CODE.find(text) == null &&
                tag.attributes.none { it.name.asciiLowercase() == "data-$name" }
            ) {
                string?.let { moveFix(value, attr, r, it, text, name, read, quote) }
            } else {
                null
            }
        issues +=
            Issue(
                attr.valueStart + r.first,
                attr.valueStart + r.last + 1,
                if (spec.valueKind == ValueKind.FILTER) {
                    "${runs(named, "the template", text)} $NO_EL"
                } else {
                    message(named, "the template", text, "data-$name", read(name, typed)) +
                        if (typed && spec.name != SIGNALS && value.trim() == text) OWN_EXPRESSION else ""
                },
                Severity.WARNING,
                IssueCode.VALUE_AS_EXPRESSION,
                listOfNotNull(fix),
            )
    }
    return issues
}

/** What is said of a tag that is the whole value, which may write an expression of the author's own. */
private const val OWN_EXPRESSION =
    " If it writes an expression of your own, <!--suppress KotlinInterpolationInspection --> before the element says so."

/** A signal's name in the braces of another library, `{{ $name }}` or `${name}`. */
internal val SIGNAL_IN_BRACES = regex("""\{\{\s*\$([A-Za-z_][\w.]*)\s*}}|\$\{\s*\$?([A-Za-z_][\w.]*)\s*}""")

/** The error of [text] at [r], the [signal] of the page in braces Datastar has no meaning for, and the fix that writes it as Datastar reads it. */
private fun bracesIssue(
    attr: Attribute,
    r: IntRange,
    text: String,
    signal: String,
): Issue {
    val start = attr.valueStart + r.first
    val end = attr.valueStart + r.last + 1
    val braces = if (text.startsWith("{{")) "{{ }}" else "\${ }"
    return Issue(
        start,
        end,
        "Datastar has no $braces: the value is JavaScript already, and a signal in it is \$$signal.",
        Severity.ERROR,
        IssueCode.EXPRESSION_SYNTAX,
        listOf(Fix("Change to \$$signal", start, end, "\$$signal")),
    )
}

/** Whether the construct at [r] writes a part of a name or a number, `page{{ n }}`, `${{ name }}`, rather than a value of its own. */
private fun touches(
    value: String,
    r: IntRange,
): Boolean = listOfNotNull(value.getOrNull(r.first - 1), value.getOrNull(r.last + 1)).any { it.isLetterOrDigit() || it in "_$.@" }

/** The warning of JSON written with its quotes as they are, [text] at [r], into [attr] in double quotes, and the fix that puts it in single ones. */
private fun quotedJson(
    attr: Attribute,
    r: IntRange,
    text: String,
    named: String,
    value: String,
): Issue =
    Issue(
        attr.valueStart + r.first,
        attr.valueStart + r.last + 1,
        "`${shortened(text)}` leaves the \" of its JSON as they are, and the first ends the attribute, so $named gets a piece of it. " +
            "Write the attribute in single quotes, which it does escape: $named='...'.",
        Severity.WARNING,
        IssueCode.VALUE_AS_EXPRESSION,
        listOfNotNull(
            Fix(
                "Change to single quotes",
                attr.valueStart - 1,
                attr.valueStart,
                "'",
                listOf(Edit(attr.valueEnd, attr.valueEnd + 1, "'")),
            ).takeIf { '\'' !in value },
        ),
    )

/**
 * The fix that writes the construct [text] at [r] of [attr]'s value into `data-[name]` before [attr], in [quote] as [attr] is,
 * and has the JavaScript [string] it stands in read it with [read] instead, the text around it joined on with `+`. A choice of
 * the author's, so not preferred. None where the string is a JavaScript template with code in it, which a `+` would cut.
 */
private fun moveFix(
    value: String,
    attr: Attribute,
    r: IntRange,
    string: IntRange,
    text: String,
    name: String,
    read: String,
    quote: Char,
): Fix? {
    val q = value[string.first]
    val before = value.substring(string.first + 1, r.first)
    val after = value.substring(r.last + 1, string.last)
    if (q == '`' && ("\${" in before || "\${" in after)) return null
    val joined =
        listOfNotNull(before.takeIf { it.isNotEmpty() }?.let { "$q$it$q" }, read, after.takeIf { it.isNotEmpty() }?.let { "$q$it$q" })
    return Fix(
        "Move the value into data-$name",
        attr.valueStart + string.first,
        attr.valueStart + string.last + 1,
        joined.joinToString(" + "),
        listOf(Edit(attr.nameStart, attr.nameStart, "data-$name=$quote$text$quote ")),
        preferred = false,
    )
}

/** The JavaScript strings of an expression whose template [constructs] stand for text of their own. */
private class JsStrings(
    value: String,
    constructs: List<IntRange>,
) {
    private val text = value.toCharArray().also { chars -> for (r in constructs) chars.fill('_', r.first, r.last + 1) }

    /** The string the offset [at] stands in, from its opening quote to the one that closes it; null outside one, or in one left open. */
    fun around(at: Int): IntRange? {
        var open = -1
        var i = 0
        while (i < at) {
            val c = text[i]
            if (open >= 0 && c == '\\') {
                i += 2
                continue
            }
            if (open >= 0) {
                if (c == text[open]) open = -1
            } else if (c == '\'' || c == '"' || c == '`') {
                open = i
            }
            i++
        }
        if (open < 0) return null
        var j = at
        while (j < text.size) {
            if (text[j] == '\\') {
                j += 2
                continue
            }
            if (text[j] == text[open]) return open..j
            j++
        }
        return null
    }
}

/** The Thymeleaf expressions that write a value from the model: a variable expression `${...}` and a selection `*{...}`. */
private val THYMELEAF_VALUE = regex("""[$*]\{""")

/**
 * The variable and selection expressions in [value], a Thymeleaf attribute's expression, that are evaluated: all but those in a
 * text literal, `'...'`, which Thymeleaf writes as it stands. One in a literal substitution, `|@get('/x/${id}')|`, is.
 */
private fun thymeleafValues(
    value: String,
    from: Int,
    to: Int,
): List<IntRange> {
    val out = ArrayList<IntRange>()
    var literal = false
    var substitution = false
    var i = from
    while (i < to) {
        val c = value[i]
        if (!literal && THYMELEAF_VALUE.matchAt(value, i) != null) {
            val end = minOf(balanced(value, i + 1, '{', '}'), to)
            out += i until end
            i = end
            continue
        }
        when {
            literal && c == '\\' -> i++
            literal -> if (c == '\'') literal = false
            substitution -> if (c == '|') substitution = false
            c == '\'' -> literal = true
            c == '|' -> substitution = true
        }
        i++
    }
    return out
}

/** Where [value], the list of a `th:attr`, holds each of its `name=expression` pairs: commas inside brackets and literals split none. */
private fun attrPairs(value: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    var depth = 0
    var literal = false
    var start = 0
    var i = 0
    while (i < value.length) {
        val c = value[i]
        when {
            literal && c == '\\' -> {
                i++
            }

            literal -> {
                if (c == '\'') literal = false
            }

            c == '\'' -> {
                literal = true
            }

            c == '(' || c == '{' || c == '[' -> {
                depth++
            }

            c == ')' || c == '}' || c == ']' -> {
                depth--
            }

            c == ',' && depth == 0 -> {
                out += start until i
                start = i + 1
            }
        }
        i++
    }
    out += start until value.length
    return out
}

/**
 * The `value-as-expression` warnings of [attr] where it is a Thymeleaf attribute that writes a Datastar attribute Datastar runs:
 * `th:data-text="${name}"`, or `th:attr="data-show=${open}"`. Each variable or selection expression in what it writes
 * is one, without a fix.
 */
internal fun Catalog.thymeleafValueIssues(
    attr: Attribute,
    prefix: String,
): List<Issue> {
    val value = attr.value ?: return emptyList()
    val lower = attr.name.asciiLowercase()
    if (!lower.startsWith("th:") || ('$' !in value && '*' !in value)) return emptyList()
    val written = lower.removePrefix("th:")
    val targets =
        if (written == "attr") {
            attrPairs(value).mapNotNull { pair ->
                val eq = value.indexOf('=', pair.first).takeIf { it in pair } ?: return@mapNotNull null
                Triple(value.substring(pair.first, eq).trim().asciiLowercase(), eq + 1, pair.last + 1)
            }
        } else {
            listOf(Triple(written, 0, value.length))
        }
    val out = ArrayList<Issue>()
    for ((name, from, to) in targets) {
        val spec = parseAttributeName(name, prefix)?.spec ?: continue
        if (!runsAsCode(spec)) continue
        for (r in thymeleafValues(value, from, to)) {
            val text = value.substring(r.first, r.last + 1)
            val own = datasetAttribute(templatedPath(text), prefix)
            out +=
                Issue(
                    attr.valueStart + r.first,
                    attr.valueStart + r.last + 1,
                    message(prefix + spec.name, attr.name, text, "th:data-$own", read(own, typed = spec.name == SIGNALS)),
                    Severity.WARNING,
                    IssueCode.VALUE_AS_EXPRESSION,
                )
        }
    }
    return out
}
