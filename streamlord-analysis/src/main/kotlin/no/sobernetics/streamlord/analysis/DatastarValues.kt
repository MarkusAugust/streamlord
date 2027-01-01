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
private fun Analyzer.datastarAdvice(
    attribute: String?,
    ip: Interpolation,
    escaped: String?,
): String =
    if (catalog.parseAttributeName(attribute.orEmpty().asciiLowercase(), CatalogNames.PREFIX)?.spec?.name == "match-media" ||
        attribute?.substringBefore(':')?.endsWith("match-media") == true
    ) {
        "Write the query into the markup, or set it with the DSL's dataMatchMedia."
    } else if (escaped != null && !ip.unread) {
        escaped
    } else {
        "Put the value in an attribute of its own, such as data-label, and read it with el.dataset.label."
    }

/**
 * The whole literal rewritten as a `$$` literal (Kotlin 2.2+): every template of [signals], the ones the
 * trap catches, becomes a signal by staying as it is, every other template gains a dollar so it stays
 * Kotlin, and the `${'$'}` idiom becomes the plain dollar it always meant. [dollars] is how many the
 * literal needs; the text is made only when it is read.
 */
private fun Analyzer.multiDollarFix(
    s: KotlinString,
    src: String,
    signal: Interpolation,
    signals: Set<Int>,
    dollars: Int,
): Fix {
    val prefix = "$".repeat(dollars)
    return Fix.later("Make it a $prefix literal, where \$${signal.text} is a signal", s.start, s.end) {
        val templates = s.interpolations.associateBy { it.start }
        val out = StringBuilder(prefix).append(src.substring(s.start, s.contentStart).trimStart('$'))
        var i = s.contentStart
        while (i < s.contentEnd) {
            val template = templates[i]
            if (template != null) {
                // One that stays Kotlin's gains the dollars it now needs, and its code is copied as it is.
                if (i in
                    signals
                ) {
                    out.append('$').append(template.text.trim('`'))
                } else {
                    out.append("$".repeat(dollars - 1)).append(src, i, template.end)
                }
                i = template.end
            } else if (src.startsWith("\${'$'}", i)) {
                out.append('$')
                i += 6
            } else {
                out.append(src[i])
                i++
            }
        }
        out.append(src, s.contentEnd, s.end).toString()
    }
}

/** The most readings of one signal in a literal that one fix escapes together. */
internal const val MOST_ESCAPED = 20

/** Whether [ip] is a `$name` Kotlin reads: in a multi-dollar literal a single $ is text, and every template there is deliberate. */
internal fun swallows(ip: Interpolation): Boolean = ip.kind == InterpolationKind.SIMPLE && ip.dollars == 1

private val SCREAMING_NAME = regex("""[A-Z][A-Z0-9_]+""")
private val WRITTEN_AFTER = regex("""^(?:\.[A-Za-z_][A-Za-z0-9_]*)*\s*(?:\+\+|--|(?:\*\*|<<|>>>?|&&|\|\||\?\?|[-+*/%&|^])?=(?![=>]))""")
private val WRITTEN_BEFORE = regex("""(?:\+\+|--)\s*$""")
internal val LITERAL_SIGNAL = regex("""\$[A-Za-z_]""")

/** A parenthesis that groups, and calls nothing: `&& (`, `!(`, `(` first. */
private val OPENS_GROUP = regex("""(?:^|[^\w$)\]\s])\s*\($""")

/** How far around a template its expression is read for what is done with it. */
private const val AROUND = 200

/** What a `$name` in an expression is taken for. */
internal enum class Swallowed {
    /** The signal the author meant and Kotlin took. */
    SIGNAL,

    /** A number or a boolean of Kotlin's, where the page has no signal of that name: right as it stands, or one declared elsewhere. */
    EITHER,

    /** A value of Kotlin's, judged as `${'$'}{name}` is. */
    VALUE,
}

/**
 * Whether the value of [ip] continues the name of a signal whose dollar the author escaped: `\$row$id`, `\$form.${field}`.
 * A bare dollar right before it, `$$count` of a literal without a `$$` prefix, escapes nothing.
 */
internal fun namesSignal(
    s: KotlinString,
    src: String,
    ip: Interpolation,
): Boolean {
    var before = ip.decodedStart
    while (before > 0 && ip.decodedStart - before < AROUND && (s.text[before - 1].isIdentPart() || s.text[before - 1] == '.')) before--
    if (before == 0 || s.text[before - 1] != '$') return false
    return before < ip.decodedStart || src.getOrNull(ip.start - 1) != '$' || src.getOrNull(ip.start - 2) == '\\'
}

/**
 * What the `$name` [ip] is, where [regions] says what each character of the text is and [fact] what is known of the value.
 * It is Kotlin's own where it [names] the signal, `\$row$id`; where it is a constant, `$MAX`;
 * in the value of a signal's declaration, [declares]; and where it is a number or a boolean that is only read beside
 * an escaped signal, `\$count < $max`, whose author knows the escape.
 */
internal fun swallowed(
    s: KotlinString,
    ip: Interpolation,
    regions: ByteArray,
    fact: ValueFact?,
    declares: Boolean,
    // Whether it continues the name of a signal ([namesSignal]), or holds an expression ([heldExpression]).
    names: Boolean,
    // Whether Kotlin has a value of the name in sight, and the page no signal of it.
    onlyKotlins: () -> Boolean,
): Swallowed {
    val region = regions.getOrElse(ip.decodedStart) { Region.CODE }
    // No signal is named `this`: `"!($this)"` writes the receiver.
    if (ip.text == "this" || !swallows(ip) || region == Region.STRING || region == Region.TEMPLATE || declares ||
        names
    ) {
        return Swallowed.VALUE
    }
    // Beside a signal written as one, `\$slide == $i`, a name only Kotlin has is Kotlin's.
    if (!fact.writesItself()) return if (s.writesSignals && onlyKotlins()) Swallowed.VALUE else Swallowed.SIGNAL
    if (fact.isConstant() && SCREAMING_NAME.matchEntire(ip.text) != null) return Swallowed.VALUE
    val end = ip.decodedStart + PLACEHOLDER.length
    val after = s.text.substring(minOf(end, s.text.length), minOf(end + AROUND, s.text.length))
    val ahead = s.text.substring(maxOf(0, ip.decodedStart - AROUND), ip.decodedStart)
    return when {
        WRITTEN_AFTER.containsMatchIn(after) || WRITTEN_BEFORE.containsMatchIn(ahead) -> {
            Swallowed.SIGNAL
        }

        s.writesSignals -> {
            Swallowed.VALUE
        }

        s.interpolations.size == 1 && s.text.trim().removePrefix("!") == PLACEHOLDER -> {
            if (fact.digitsOrBoolean() && onlyKotlins()) Swallowed.EITHER else Swallowed.SIGNAL
        }

        // `\${$id}` in a template literal: Kotlin's value would need no `${}` around it.
        ahead.endsWith("\${") && after.startsWith("}") -> {
            Swallowed.SIGNAL
        }

        else -> {
            if (onlyKotlins()) Swallowed.EITHER else Swallowed.SIGNAL
        }
    }
}

/**
 * The trap of each `$name` in a literal, `kotlin-interpolation`, made when a placeholder asks for it:
 * what every placeholder of the literal shares is read once, when the first asks. [available] names the DSL helpers
 * a fix may write, each with its import; null where the literal is handed to a DSL call. [taken] says what each
 * template is taken for, so a fix writes all the signals as signals and not only the one it is offered on, and [own]
 * how Kotlin's own value of that name is written, where it has one in sight.
 */
internal fun Analyzer.traps(
    s: KotlinString,
    src: String,
    available: Set<String>? = null,
    own: (Interpolation) -> String?,
    taken: (Interpolation) -> Swallowed,
): (Interpolation) -> Issue? {
    val signals by lazy(LazyThreadSafetyMode.NONE) { s.interpolations.filter { taken(it) != Swallowed.VALUE } }
    val starts by lazy(LazyThreadSafetyMode.NONE) { signals.mapTo(HashSet()) { it.start } }
    val named by lazy(LazyThreadSafetyMode.NONE) { signals.groupBy { it.text } }
    // Literals joined with `+` are one string to the judgement, but a prefix makes only the first a `$$` literal.
    val whole = s.literals.isEmpty()
    val content by lazy(LazyThreadSafetyMode.NONE) { src.substring(s.contentStart, s.contentEnd) }
    // Enough dollars that no run in the text opens a template once `${'$'}` is a plain dollar: one more than the longest run.
    val dollars by lazy(LazyThreadSafetyMode.NONE) {
        val runs = DOLLAR_RUNS.findAll(content.replace("\${'$'}", "$"))
        maxOf(2, (runs.maxOfOrNull { it.value.length } ?: 0) + 1)
    }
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
        val meant = taken(ip)
        if (meant == Swallowed.VALUE) return@trap null
        val fixes = helpers.mapTo(ArrayList()) { it.second }
        if (whole) fixes += multiDollarFix(s, src, ip, starts, dollars)
        // A backslash escapes nothing in a raw string.
        val dollar = if (s.rawAt(ip)) "\${'$'}" else "\\$"
        val name = ip.text.trim('`')
        val escaped = dollar + name
        // `$a + $a` is one signal read twice, so both are escaped. Of many, only the one: a fix of each would hold them all.
        val again =
            named[ip.text]
                .orEmpty()
                .takeIf { it.size <= MOST_ESCAPED }
                .orEmpty()
                .filter { it !== ip }
        fixes +=
            Fix(
                "Escape as $escaped",
                ip.start,
                ip.end,
                escaped,
                again.map { Edit(it.start, it.end, (if (s.rawAt(it)) "\${'$'}" else "\\$") + name) },
            )
        val literal = "the string a ${"$".repeat(dollars)}\"...\" literal (Kotlin 2.2+), or escape the dollar as $escaped."
        // The message advises what the first fix writes, so the two never disagree.
        val advice =
            when {
                meant == Swallowed.EITHER -> {
                    if (whole) "For the signal, make $literal" else "For the signal, escape the dollar as $escaped."
                }

                helpers.isEmpty() -> {
                    if (whole) "Make $literal" else "Escape the dollar as $escaped."
                }

                s.text == PLACEHOLDER && own(ip) != null -> {
                    "Write ${helpers.first().first} instead of the string, or ${own(ip)} if you mean Kotlin's value."
                }

                else -> {
                    "Write ${helpers.first().first} instead of the string."
                }
            }
        val text = if (s.text != PLACEHOLDER) own(ip)?.takeIf { it.startsWith("js(") } else null
        var mark: Fix? = null
        val meansText =
            when {
                text == null -> {
                    ""
                }

                // `evt.key === 'Enter' && ($action)`: parentheses are written around code, which js would turn into text.
                s.text.startsWith(")", ip.decodedStart + PLACEHOLDER.length) &&
                    OPENS_GROUP.containsMatchIn(s.text.substring(maxOf(0, ip.decodedStart - AROUND), ip.decodedStart)) -> {
                    mark = markFix(src, name, ip.start)
                    " $MARK_YOUR_OWN"
                }

                else -> {
                    " If you mean Kotlin's text, write ${"$".repeat(ip.dollars)}{$text}."
                }
            }
        val fact =
            if (meant == Swallowed.EITHER) {
                "Kotlin fills in its own $name here, so the browser gets the server's value and not a signal."
            } else {
                "Kotlin fills in \$${ip.text} here, so the browser never gets the signal."
            }
        Issue(
            start = ip.start,
            end = ip.end,
            message = "$fact $advice$meansText",
            severity = if (meant == Swallowed.EITHER) Severity.HINT else Severity.ERROR,
            code = IssueCode.KOTLIN_INTERPOLATION,
            fixes = (if (meant == Swallowed.EITHER) fixes.map { it.copy(preferred = false) } else fixes) + listOfNotNull(mark),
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

/** An expression that is one request and nothing more, `@get('/x/$id')`: the action and its address. */
private val ONE_REQUEST = regex("""@([a-z]+)\(\s*'([^'"\\]*)'\s*\)""")

/** The call that writes [s] where the whole literal is one request, `get("/x/$id")` for `@get('/x/$id')`; null for any other. */
internal fun Analyzer.requestCall(
    s: KotlinString,
    src: String,
): String? {
    val content = src.substring(s.contentStart, s.contentEnd)
    val request = if (s.literals.isEmpty() && s.interpolations.all { it.dollars == 1 }) ONE_REQUEST.matchEntire(content) else null
    if (request == null) return null
    val helper = catalog.actions.firstOrNull { it.kind == "backend" && it.name == request.groupValues[1] }?.kotlin
    return helper?.let { "$it(\"${request.groupValues[2]}\")" }
}

/** How a value is written as text and not code: the [advice], and the [fix] that writes it, where there is one. */
internal class Escaped(
    val advice: String,
    val fix: Fix? = null,
)

/**
 * The DSL's way to write the value [ip], which stands in [region], as text and not code: [request], the call that writes the
 * whole literal ([requestCall]), or `js`, which takes a String, so of a value of another [fact] or none it says so. Null for a
 * call of the DSL's own, whose value is code: what it is given is the text.
 */
internal fun escapedWith(
    s: KotlinString,
    src: String,
    ip: Interpolation,
    request: String?,
    region: Byte,
    fact: ValueFact?,
): Escaped? {
    if (request != null) return Escaped("Write $request, which escapes the text, instead of the string.")
    // `'Hello ${js(name)}'`: js is right, and the quotes around it are not.
    val inQuotes = region == Region.STRING && JS_CALL.matchEntire(ip.text.trim()) != null
    if (!inQuotes && CALLS_HELPER.containsMatchIn(ip.text)) return null
    val sure = inQuotes || fact.isString()
    val write = if (sure) "Write" else "If it is text, write"
    val call = if (inQuotes) shortened(ip.text) else "js(${shortened(ip.text)})"
    if (ip.kind == InterpolationKind.OPERAND) {
        return Escaped("$write $call, without JavaScript's quotes around it: js writes the text as a quoted string.")
    }
    val shown = "$".repeat(ip.dollars) + "{$call}"
    return when (region) {
        Region.STRING -> {
            val quoted =
                jsInQuotes(s, ip)
                    ?: return Escaped("$write $shown, without JavaScript's quotes around it: js writes the text as a quoted string.")
            val from = if (quoted.first) quoted.open else ip.start
            val to = if (quoted.last) quoted.close + 1 else ip.end
            val before = if (quoted.first) "" else "${quoted.quote} + "
            val after = if (quoted.last) "" else " + ${quoted.quote}"
            val whole = before + "$".repeat(ip.dollars) + "{${if (inQuotes) ip.text.trim() else "js(${ip.text.trim()})"}}" + after
            // The JavaScript string as it is to be, where it is short enough to show.
            val all = src.substring(quoted.open, from) + before + shown + after + src.substring(to, quoted.close + 1)
            Escaped(
                "$write ${if (all.length <= SHOWN) all else before + shown + after}: js writes the text as a quoted string of its own" +
                    (if (quoted.first && quoted.last) ", so the quotes around it go." else "."),
                Fix(
                    if (inQuotes) "Take js out of the quotes" else "Write it with js",
                    from,
                    to,
                    whole,
                    importEdits(src, HTML_PACKAGE, "js"),
                ).takeIf { sure },
            )
        }

        Region.TEMPLATE -> {
            Escaped("$write ${if (s.rawAt(ip)) "\${'$'}" else "\\$"}{$shown} instead: js writes the text as a quoted string.")
        }

        else -> {
            Escaped("$write $shown: js writes the text as a quoted string.")
        }
    }
}

/** One call of `js`, and nothing beside it. */
private val JS_CALL = regex("""js\((?:[^()]|\([^()]*\))*\)""")

/** The longest JavaScript string a message shows whole. */
private const val SHOWN = 60

/** The JavaScript string around a value: its [quote]s in the source, [open] and [close], and whether the value is [first] or [last] in it. */
private class Quoted(
    val quote: Char,
    val open: Int,
    val close: Int,
    val first: Boolean,
    val last: Boolean,
)

/** The JavaScript string of [s] the value [ip] stands in; null where the literal does not hold both quotes around it. */
private fun jsInQuotes(
    s: KotlinString,
    ip: Interpolation,
): Quoted? {
    if (s.literals.isNotEmpty() || s.interpolations.size > MOST_ESCAPED) return null
    val text = s.text
    var open = -1
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (open < 0) {
            if (i >= ip.decodedStart) return null
            if (c == '\'' || c == '"') open = i
        } else if (c == '\\') {
            i++
        } else if (c == text[open]) {
            if (i > ip.decodedStart) break
            open = -1
        }
        i++
    }
    if (open < 0 || i >= text.length) return null
    val quote = text[open]
    // A quote written with a backslash in Kotlin is taken out by hand.
    if (quote == '"' && !s.raw) return null
    val end = ip.decodedStart + PLACEHOLDER.length
    return Quoted(quote, s.map[open], s.map[i], open + 1 == ip.decodedStart, end == i)
}

/** A Kotlin value written into [attribute], which Datastar runs: an attribute of the markup, or the one a DSL call writes. */
internal fun Analyzer.datastarIssue(
    ip: Interpolation,
    attribute: String,
    // A hint for one the text cannot type, written as a plain name or property chain ([hintOrWarning]).
    severity: Severity,
    // What the DSL writes the value with, where the file can call it ([escapedWith]).
    escaped: Escaped? = null,
): Issue =
    Issue(
        ip.start,
        ip.end,
        "${datastarAdvice(attribute, ip, escaped?.advice)} Datastar reads $attribute as code or as a signal's path, " +
            "so text in ${valueShown(ip)} could run" +
            if (escaped == null) ": only a number or a boolean is safe there." else ".",
        severity,
        IssueCode.UNSAFE_INTERPOLATION,
        listOfNotNull(escaped?.fix),
    )
