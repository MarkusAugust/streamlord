package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.regex

/*
 * A Kotlin value written into a Datastar expression: what the text and the editor show it to be, the `$` trap, and the message
 * and the fixes for each.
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

/** Where [code], the code of [ip] as written, stands in [src], or null where it is not inside the template. */
internal fun codeSpan(
    src: String,
    ip: Interpolation,
    code: String,
): IntRange? {
    val p = src.indexOf(code, ip.start)
    return if (p < 0 || p + code.length > ip.end) null else p until p + code.length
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
    // The literal as the author meant it, with every template read as a signal: the call that says it, and its fix.
    val helpers by lazy(LazyThreadSafetyMode.NONE) {
        val found = ArrayList<Pair<String, Fix>>()
        if (whole && !BRACED_TEMPLATE.containsMatchIn(content)) {
            // A helper is not a string: it replaces the literal together with the trim call after it.
            val end = s.end + (trimAfter(src, s)?.text?.length ?: 0)
            for ((re, helper) in HELPERS) {
                if (available != null && helper !in available) continue
                // The whole content: `$` alone would also match before a final line break.
                val m = re.matchEntire(content) ?: continue
                val call = "$helper(\"${m.groupValues[1]}\")"
                found.add(0, call to Fix("Use $call", s.start, end, call, importEdits(src, HTML_PACKAGE, helper)))
            }
        }
        found
    }
    return trap@{ ip ->
        // In a multi-dollar literal a single $ is text, so there is no trap: every template there is deliberate.
        if (ip.kind != InterpolationKind.SIMPLE || ip.dollars > 1) return@trap null
        val fixes = helpers.mapTo(ArrayList()) { it.second }
        if (whole) fixes += multiDollarFix(s, src, ip, dollars)
        // A backslash escapes nothing in a raw string.
        val dollar = if (s.rawAt(ip)) "\${'$'}" else "\\$"
        val escaped = dollar + ip.text
        fixes += Fix("Escape as $escaped", ip.start, ip.start + 1, dollar)
        // The message advises what the first fix writes, so the two never disagree.
        val advice =
            when {
                helpers.isNotEmpty() -> "Write ${helpers.first().first} instead of the string."
                whole -> "Make the string a ${"$".repeat(dollars)}\"...\" literal (Kotlin 2.2+), or escape the dollar as $escaped."
                else -> "Escape the dollar as $escaped."
            }
        Issue(
            start = ip.start,
            end = ip.end,
            message = "Kotlin fills in \$${ip.text} here, so the browser never gets the signal. $advice",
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
    // A comment in a template's code is no part of its value: `${a /* note */}` is `a` (#501).
    val read = uncommented(text).trim()
    val values = if (simple) listOf(TemplateValue(read, false)) else templateValues(read)
    val kinds = values.map { valueKind(src, it.text, at, opts.constants, it.nonNull, sdk, editor) }
    if (kinds.all { it.isConstant() }) return ValueFact.CONSTANT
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
