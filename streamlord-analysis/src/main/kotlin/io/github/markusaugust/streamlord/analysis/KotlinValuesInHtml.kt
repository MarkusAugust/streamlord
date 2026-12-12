package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.catalog.CatalogNames
import io.github.markusaugust.streamlord.core.client.asciiLowercase
import io.github.markusaugust.streamlord.core.client.regex

/*
 * A Kotlin value written into HTML, and calls to interpolate: where each value lands as core reads
 * the markup, what interpolate would do with it, and the message and the fixes for each place.
 */

// A run of dollars, and the dollar and brace that open a template.
private val DOLLAR_RUNS = regex("""\$+""")
private val BRACED_TEMPLATE = regex("""\$\{""")

/** The DSL helper that says the same as a whole-string expression, when there is one, by its name. */
private val HELPERS: List<Pair<Regex, String>> =
    listOf(
        regex("""^\$([A-Za-z_][A-Za-z0-9_.]*)$""") to "signal",
        regex("""^\$([A-Za-z_][A-Za-z0-9_.]*)\+\+$""") to "increment",
        regex("""^\$([A-Za-z_][A-Za-z0-9_.]*)--$""") to "decrement",
        regex("""^!\$([A-Za-z_][A-Za-z0-9_.]*)$""") to "not",
        regex("""^\$([A-Za-z_][A-Za-z0-9_.]*) = !\$\1$""") to "toggle",
    )

/** What [value], written from [start], is as far as is known: null where it may be anything. */
private fun valueKind(
    src: String,
    opts: Reading,
    start: Int,
    value: String,
    at: Int,
): ArgKind? {
    val fact = opts.fact(start, start + value.length)
    // A constant is a String by its type alone.
    if (fact.isConstant() && opts.answer(start, start + value.length)?.type == "kotlin.String") return ArgKind.STRING
    return if (fact.isOther()) null else fact.argKind() ?: argKind(src, value, value.startsWith("\""), at)
}

/** What [text], an expression, marks with `+`, as written and without parentheses around all of it; null where nothing is marked. */
internal fun marked(text: String): String? =
    text
        .trim()
        .takeIf { it.startsWith("+") && !it.startsWith("++") }
        ?.drop(1)
        ?.trim()
        ?.let { if (it.startsWith("(") && closing(it, depths(it), 0) == it.length) it.substring(1, it.length - 1).trim() else it }
        ?.takeIf { it.isNotEmpty() }

/** Where in [t] what the scope function [call] ending it is called on is written: its receiver, `with`'s argument; null for `run` alone. */
private fun calledOn(
    t: String,
    call: Call,
): IntRange? {
    call.receiver?.let { return 0 until it.length }
    if (call.name != "with") return null
    val open = t.indexOf('(') + 1
    val lead = call.args.length - call.args.trimStart().length
    return open + lead until open + call.args.trimEnd().length
}

/** Where [code], the code of [ip] as written, stands in [src], or null where it is not inside the template. */
internal fun codeSpan(
    src: String,
    ip: Interpolation,
    code: String,
): IntRange? {
    val p = src.indexOf(code, ip.start)
    return if (p < 0 || p + code.length > ip.end) null else p until p + code.length
}

private val IF_START = regex("""^if\s*\(""")

/**
 * The kind of a value handed to `interpolate`: a literal, `Trusted(...)`, a call to
 * `interpolate` (its Html), a call of the file's own function by the type it is declared with, or a name the enclosing
 * declaration gives a type. Null when the text
 * does not show it. Not [valueKind] in ValueKinds.kt, which asks whose text a value is: this asks
 * the type interpolate's `admits` sees, so `1u` is UNSIGNED here and not a literal there.
 */
private fun argKind(
    src: String,
    text: String,
    literal: Boolean,
    at: Int,
): ArgKind? {
    val t = text.trim()
    if (literal) return ArgKind.STRING
    castOf(t)?.let { return typeFact(src, it.type).argKind() }
    if (KOTLIN_NUMBER.matchEntire(t) != null) return if (UNSIGNED_SUFFIX.containsMatchIn(t)) ArgKind.UNSIGNED else ArgKind.NUMBER
    if (t == "true" || t == "false") return ArgKind.BOOLEAN
    if (t == "null") return ArgKind.NULL
    if (CHAR_LITERAL.matchEntire(t) != null) return ArgKind.CHAR
    if (IF_START.containsMatchIn(t) && literalOnly(t)) return if ('"' in t) ArgKind.STRING else null
    if (coreCall(src, t, "Trusted") || (KOTLIN_NAME.matchEntire(t) != null && trustedName(src, t, at))) return ArgKind.TRUSTED
    // A call of the file's function whose one result is a Trusted.
    if (KOTLIN_NAME.matchEntire(t) == null && trustedSpan(src, t, at) != null) return ArgKind.TRUSTED
    if (coreCall(src, t, "interpolate")) return ArgKind.MARKUP
    // The String of the Html: interpolate(...).text.
    val html = TEXT_OF_VALUE.find(t)?.groupValues?.get(1)
    if (html != null && interpolateCall(src, html, at)) return ArgKind.STRING
    callKind(src, t, at, emptySet())?.argKind()?.let { return it }
    ownFunctionKind(src, t, at)?.argKind()?.let { return it }
    if (KOTLIN_NAME.matchEntire(t) == null) return null
    // `val name = "Gorvek"`: a String, though no type is written.
    val declared = declaredKind(src, t, at) ?: return if (declarationOf(src, t, at)?.string == true) ArgKind.STRING else null
    return declared.argKind()
}

/**
 * What to write instead of a value in a Datastar attribute: one in Pro's media query
 * is the query, which belongs in the markup or in the DSL's call; any other is read from an attribute of its own.
 */
private fun Analyzer.datastarAdvice(attribute: String?): String =
    if (catalog.parseAttributeName(attribute.orEmpty().asciiLowercase(), CatalogNames.PREFIX)?.spec?.name == "match-media" ||
        attribute?.substringBefore(':')?.endsWith("match-media") == true
    ) {
        "Write the query into the markup, or set it with the DSL's dataMatchMedia."
    } else {
        "Put the value in an attribute of its own, such as data-label, and read it with el.dataset.label."
    }

/**
 * The whole literal rewritten as a `$$` literal (Kotlin 2.2+): the flagged template becomes a
 * signal by staying as it is, every other template gains a dollar so it stays Kotlin, and the
 * `${'$'}` idiom becomes the plain dollar it always meant. [dollars] is how many the literal
 * needs; the text is made only when it is read.
 */
private fun Analyzer.multiDollarFix(
    s: KotlinString,
    src: String,
    signal: Interpolation,
    dollars: Int,
): Fix {
    val prefix = "$".repeat(dollars)
    return Fix.later("Make it a $prefix literal, where \$${signal.text} is a signal", s.start, s.end) {
        // A kept template gains the dollars it now needs; the dollars before it stay text, as they were.
        // The flagged one keeps its run, which is now text.
        val keep = s.interpolations.filter { it !== signal }.mapTo(HashSet()) { it.start }
        val out = StringBuilder(prefix).append(src.substring(s.start, s.contentStart).trimStart('$'))
        var i = s.contentStart
        while (i < s.contentEnd) {
            if (i in keep) out.append("$".repeat(dollars - 1))
            if (src.startsWith("\${'$'}", i)) {
                out.append('$')
                i += 6
                continue
            }
            out.append(src[i])
            i++
        }
        out.append(src, s.contentEnd, s.end).toString()
    }
}

/**
 * The trap of each `$name` in a literal, `kotlin-interpolation`, made when a placeholder asks for it:
 * what every placeholder of the literal shares is read once, when the first asks. [available] names the DSL helpers
 * a fix may write, each with its import; null where the literal is handed to a DSL call.
 */
internal fun Analyzer.traps(
    s: KotlinString,
    src: String,
    available: Set<String>? = null,
): (Interpolation) -> Issue? {
    // Literals joined with `+` are one string to the judgement, but a prefix makes only the first a `$$` literal.
    val whole = s.literals.isEmpty()
    val content by lazy(LazyThreadSafetyMode.NONE) { src.substring(s.contentStart, s.contentEnd) }
    // Enough dollars that no run already in the text opens a template: one more than the longest run.
    val dollars by lazy(LazyThreadSafetyMode.NONE) { maxOf(2, (DOLLAR_RUNS.findAll(content).maxOfOrNull { it.value.length } ?: 0) + 1) }
    // The literal as the author meant it, with every template read as a signal.
    val helpers by lazy(LazyThreadSafetyMode.NONE) {
        val found = ArrayList<Fix>()
        if (whole && !BRACED_TEMPLATE.containsMatchIn(content)) {
            // A helper is not a string: it replaces the literal together with the trim call after it.
            val end = s.end + (trimAfter(src, s)?.text?.length ?: 0)
            for ((re, helper) in HELPERS) {
                if (available != null && helper !in available) continue
                // The whole content: `$` alone would also match before a final line break.
                val m = re.matchEntire(content) ?: continue
                val call = "$helper(\"${m.groupValues[1]}\")"
                found.add(0, Fix("Use $call", s.start, end, call, importEdits(src, HTML_PACKAGE, helper)))
            }
        }
        found
    }
    // Where the DSL may be missing, signal(...) is advised only where it can be called.
    val advisesSignal = available == null || "signal" in available
    return trap@{ ip ->
        // In a multi-dollar literal a single $ is text, so there is no trap: every template there is deliberate.
        if (ip.kind != InterpolationKind.SIMPLE || ip.dollars > 1) return@trap null
        val fixes = ArrayList<Fix>(helpers)
        if (whole) fixes += multiDollarFix(s, src, ip, dollars)
        fixes += Fix("Escape as \${'$'}${ip.text}", ip.start, ip.start + 1, "\${'$'}")
        if (!s.rawAt(ip)) fixes += Fix("Escape as \\$${ip.text}", ip.start, ip.start, "\\")
        Issue(
            start = ip.start,
            end = ip.end,
            message =
                "Kotlin interpolates \$${ip.text} here; the browser will never see a signal. " +
                    (if (advisesSignal) "Write signal(\"${ip.text}\"), make" else "Make") +
                    " the literal \$\$\"...\" (Kotlin 2.2+), or escape as \${'$'}${ip.text}.",
            severity = Severity.ERROR,
            code = IssueCode.KOTLIN_INTERPOLATION,
            fixes = fixes,
        )
    }
}

/**
 * What the analysis knows of a placeholder's value: the editor's fact when it gives one, which no rule
 * of the text overrides; otherwise what the text shows, of the placeholder or of each value an `if`, a
 * `when` or an `?:` in it can give.
 */
internal fun Analyzer.factOf(
    s: KotlinString,
    src: String,
    opts: Reading,
    ip: Interpolation,
): ValueFact? = factOf(src, opts, ip.start, ip.end, ip.text, ip.kind == InterpolationKind.SIMPLE, s.start)

/**
 * [factOf] of the value [text] written at [start] to [end], read at [at]: a template's, or the argument of a call. A
 * [simple] template, `$name`, is one name.
 */
internal fun Analyzer.factOf(
    src: String,
    opts: Reading,
    start: Int,
    end: Int,
    text: String,
    simple: Boolean,
    at: Int,
): ValueFact? {
    val told = opts.fact(start, end)
    // A String's type says nothing of whose text it is: that the text shows.
    if (told != null && told != ValueFact.STRING && told != ValueFact.NULLABLE_STRING) return told
    val sdk = opts.modules
    val editor = opts.parts(start, end)
    val values = if (simple) listOf(TemplateValue(text, false)) else templateValues(text)
    val kinds = values.map { valueKind(src, it.text, at, opts.constants, it.nonNull, sdk, editor) }
    if (kinds.all { it.isConstant() }) return ValueFact.CONSTANT
    if (markupValue(src, text, at, sdk = sdk, editor = editor) || markupCollection(src, text, at, sdk)) return ValueFact.MARKUP
    val shown = weakest(kinds)
    // `"+$n"` is a String of digits: its type says no more of it than its parts, which the editor has typed too.
    if (shown.digitsOrBoolean() && values.all { LITERAL.matchEntire(it.text) != null || stringLiteral(it.text) != null }) return shown
    return told ?: shown
}

/** A Kotlin value written into [attribute], which Datastar runs: an attribute of the markup, or the one a DSL call writes. */
internal fun Analyzer.datastarIssue(
    ip: Interpolation,
    attribute: String,
    // A hint for one the text cannot type, written as a plain name or property chain ([hintOrWarning]).
    severity: Severity,
): Issue =
    Issue(
        ip.start,
        ip.end,
        "${datastarAdvice(attribute)} Datastar reads $attribute as code or as a signal's path, so text in ${valueShown(ip)} could run: " +
            "only a number or a boolean is safe there.",
        severity,
        IssueCode.UNSAFE_INTERPOLATION,
    )
