package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.regex

/*
 * What the argument of core's `Trusted(...)` is, by what the source shows of it, and the issue of one that may hold text from
 * outside: Trusted writes its text unescaped and unchecked wherever it lands.
 */

/** What the source shows the argument of a `Trusted(...)` to be. */
internal enum class TrustedText {
    /** The author's own: a literal, a constant, markup built here or held as a String, or a number's or a boolean's text. */
    OWN,

    /** A String the source names: a parameter, a property, a lambda's or a loop's, or a change of one. */
    OUTSIDE,

    /** What a call gives whose body is not seen, or a value of a lambda or a loop over what the source does not show. */
    UNSEEN,

    /** Nothing the source shows. */
    UNKNOWN,
}

/** A mark of the block in code, `listOf(+name)`: a unary plus before a name, a call or a bracket. */
private val MARK_IN_CODE = regex("""(?:^|[(\[{,=])\s*\+(?!\+)\s*[\p{L}_("]""")

/** A format of a literal, `"<b>%s</b>".format(name)`: what its values give. */
private val FORMAT = regex("""^("(?:[^"\\$]|\\.)*")\.format\((.*)\)$""")

/** A collection as a declaration writes its type, the brackets after it apart: what a lambda over it or a loop through it is given. */
private val COLLECTION = regex("""^(?:kotlin\.collections\.)?(?:Mutable)?(?:List|Set|Collection|Iterable|Sequence|Array)\??$""")

/**
 * What the source shows [arg], the argument of a `Trusted(...)` in [src], to be: [factOf]'s reading of a value, with what the
 * source adds of a value Kotlin keeps a String: `name!!`, a format of a
 * literal, a property a class of the file declares, and an element of a collection of Strings a lambda or a loop is given.
 * A literal, with templates or not, is Trusted's own text, whose templates are judged as the markup it vouches for.
 */
internal fun Analyzer.trustedText(
    src: String,
    opts: Reading,
    arg: Arg,
): TrustedText {
    val a = uncommented(src, arg)
    val text = a.text.trim()
    return trustedText(src, opts, text, a.start + a.text.indexOf(text))
}

private fun Analyzer.trustedText(
    src: String,
    opts: Reading,
    text: String,
    start: Int,
): TrustedText {
    if (text.endsWith("!!")) return trustedText(src, opts, text.dropLast(2).trimEnd(), start)
    FORMAT.matchEntire(text)?.let { m ->
        val given = splitTop(m.groupValues[2], ",").map { it.trim() }
        val read = given.map { trustedText(src, opts, it, src.indexOf(it, start).coerceAtLeast(start)) }
        return read.firstOrNull { it != TrustedText.OWN } ?: TrustedText.OWN
    }
    // Values marked in it are the block's, each judged where it lands.
    if (MARK_IN_CODE.containsMatchIn(text)) return TrustedText.OWN
    // A `+` chain is what its operands are: the first that is not the author's own. One of markup, `"<b>" + name + "</b>"`,
    // is Trusted's own text as its literal twin is, its values judged as the markup it vouches for.
    val operands = splitTop(text, "+").map { it.trim() }
    if (operands.size > 1) {
        if (operands.any { stringLiteral(it)?.text?.contains('<') == true }) return TrustedText.OWN
        val read = operands.map { trustedText(src, opts, it, src.indexOf(it, start).coerceAtLeast(start)) }
        return read.firstOrNull { it != TrustedText.OWN } ?: TrustedText.OWN
    }
    // A literal that is one template is that value; any other, or one a call changes, `"<b>$x</b>".trim()`, is Trusted's own
    // text, whose templates are judged as the markup it vouches for.
    stringLiteral(text)?.interpolations?.singleOrNull()?.let { ip ->
        val inner = if (ip.kind == InterpolationKind.SIMPLE) ip.text else ip.text.trim()
        if (text.substring(0, ip.start).trimStart('$').all { it == '"' } && text.substring(ip.end).all { it == '"' }) {
            return trustedText(src, opts, inner, src.indexOf(inner, start).coerceAtLeast(start))
        }
    }
    if (QUOTE_OPENING.containsMatchIn(text)) return TrustedText.OWN
    // The text of anything but a String is not text from outside: a number's, an enum's, what a call gives.
    val call = lastCall(text)
    if (call?.name == "toString" && call.receiver != null && call.args.isBlank() && call.lambda == null) {
        val r = call.receiver.trim()
        val fact = factOf(src, opts, start, start + r.length, r, false, start)
        return if (fact.plain().isString()) TrustedText.OUTSIDE else TrustedText.UNKNOWN
    }
    val fact = factOf(src, opts, start, start + text.length, text, false, start)
    if (fact.isConstant() || fact.isMarkup() || fact.digitsOrBoolean()) return TrustedText.OWN
    if (unseenCall(src, opts, text, start)) return TrustedText.UNSEEN
    if (fact.plain().isString()) return TrustedText.OUTSIDE
    return propertyShown(src, text, start) ?: elementShown(src, text, start) ?: TrustedText.UNKNOWN
}

/**
 * Whether every value [text] may give, read at [at], is what a call gives whose body the source does not show it: no change
 * of a String or a number [callKind] reads, `name.uppercase()`, `n.toString()`.
 */
internal fun unseenCall(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
): Boolean = callResult(text) && templateValues(text).all { callKind(src, it.text, at, opts.constants, opts.modules) == null }

/** [TrustedText.OUTSIDE] for `p.bio` where `p` is declared a class of the file whose `val` or `var` `bio` is a String. */
private fun propertyShown(
    src: String,
    text: String,
    at: Int,
): TrustedText? {
    val m = PROPERTY_OF_NAME.matchEntire(text) ?: return null
    val type = declarationOf(src, m.groupValues[1], at)?.type?.trim()?.removeSuffix("?") ?: return null
    if (KOTLIN_NAME.matchEntire(type) == null) return null
    val declared = fileFacts(src).propertyType(type, m.groupValues[2]) ?: return null
    return TrustedText.OUTSIDE.takeIf { ValueFact.ofTypeName(declared).plain().isString() }
}

private val PROPERTY_OF_NAME = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\.([\p{L}_][\p{L}\p{Nd}_]*)""")

/**
 * What a name a lambda or a loop is given is, read from what it is given: an element of a collection of Strings the source
 * declares is [TrustedText.OUTSIDE], of anything else [TrustedText.UNSEEN]; null where the name is no such element.
 */
private fun elementShown(
    src: String,
    text: String,
    at: Int,
): TrustedText? {
    if (KOTLIN_NAME.matchEntire(text) == null) return null
    val iterable = declarationOf(src, text, at)?.elementOf ?: return null
    val d = declarationOf(src, iterable, at)
    val strings = d?.type?.trim()?.let { COLLECTION.matchEntire(it) } != null && d?.typeArguments?.trim()?.removeSuffix("?") == "String"
    return if (strings) TrustedText.OUTSIDE else TrustedText.UNSEEN
}

/**
 * The issue of `Trusted(x)`, the call at [site] with the argument [arg], where the source shows x may hold text from outside:
 * a warning for a String it names, a hint for what it cannot see. [advice] says what to do with x instead, written after
 * "If x can hold text from outside,", with [VALUE] where it names x.
 */
internal fun trustedOutsideIssue(
    src: String,
    site: CallSite,
    arg: Arg,
    text: TrustedText,
    advice: String,
    fix: Fix? = null,
): Issue {
    val end = site.closeParen + 1
    // `it` is named as a value, as a message names it among words.
    val value = shortened(uncommented(src, arg).text.trim()).let { if (it == "it") "the value `it`" else it }
    val message =
        "${shortened(src.substring(site.nameStart, end))} writes $value unescaped and unchecked wherever it lands. If $value can " +
            "hold text from outside, ${advice.replace(VALUE, value)}; Trusted is for markup you built."
    val severity = if (text == TrustedText.OUTSIDE) Severity.WARNING else Severity.HINT
    return Issue(site.nameStart, end, message, severity, IssueCode.TRUSTED_OUTSIDE_TEXT, listOfNotNull(fix))
}

/** Where [trustedOutsideIssue]'s advice names the value. */
internal const val VALUE = "\u0000"

/** What to do with x where interpolate escapes x itself: mark it in a block, pass it to the placeholder form, mark it in one. */
internal const val MARK_IT = "mark $VALUE itself with + instead"
internal const val PASS_IT = "pass $VALUE itself to interpolate instead"
internal const val MARK_IT_IN_INTERPOLATE = "mark $VALUE itself with + in interpolate { } instead"

/** Whether the source warns or hints of a `Trusted` given [text]: a String it names, or what it cannot see. */
internal fun TrustedText.said(): Boolean = this == TrustedText.OUTSIDE || this == TrustedText.UNSEEN

/**
 * The call of core's `Trusted` that [value], a value written at [start] to [end] (its package before it at most, a `+` it is
 * marked with aside), is whole; null where it is none, or the editor resolves it to another package.
 */
internal fun Analyzer.trustedCallAt(
    src: String,
    opts: Reading,
    start: Int,
    end: Int,
): Pair<CallSite, Arg>? {
    val calls = fileFacts(src).trustedCallsByEnd[end] ?: return null
    val call =
        calls.firstOrNull { (site, _) ->
            site.nameStart >= start &&
                src.substring(start, site.nameStart).all { it.isLetterOrDigit() || it in "._`" }
        } ?: return null
    return call.takeIf { !opts.fact(start, end).isOther() }
}

/**
 * The call of core's `Trusted` that the value written at [start] to [end] gives, and whether the value is that call: the call
 * itself, a `val` set to one and nothing more, or a call of the file's one function of that name whose one result is one.
 */
internal fun Analyzer.trustedGiven(
    src: String,
    opts: Reading,
    start: Int,
    end: Int,
): Pair<Pair<CallSite, Arg>, Boolean>? {
    trustedCallAt(src, opts, start, end)?.let { return it to true }
    if (fileFacts(src).trustedCalls.isEmpty()) return null
    val text = src.substring(start, end).trim()
    val at = start + src.substring(start, end).indexOf(text)
    val given = trustedSpan(src, text, at) ?: return null
    return trustedCallAt(src, opts, given.first, given.last + 1)?.let { it to false }
}

/**
 * Where the code [text], written at [at], is set to or gives a call of `Trusted`: what a `val` it names is set to, and nothing
 * more, or the one result of the file's one function it calls without a receiver; null for anything else. [first] takes
 * what a `var` or a property another may override is first set to, which may not be what it holds.
 */
internal fun trustedSpan(
    src: String,
    text: String,
    at: Int,
    first: Boolean = false,
): IntRange? {
    if (KOTLIN_NAME.matchEntire(text) != null) {
        val d =
            declarationOf(src, text, at)?.takeIf { it.trusted && it.markupAt >= 0 && (first || (!it.overridable && !it.mutable)) }
                ?: return null
        val end = fileFacts(src).callEnd(d.markupAt) ?: return null
        return d.markupAt until end
    }
    val call = lastCall(text)?.takeIf { it.receiver == null && it.lambda == null } ?: return null
    if (!text.startsWith(call.name)) return null
    val f = functionsNamed(src, call.name, at)?.singleOrNull() ?: return null
    val result = f.values.singleOrNull()?.let { valueText(src, it) } ?: return null
    val from = result.start + src.substring(result.start, result.end).indexOf(result.text)
    return (from until from + result.text.length).takeIf { coreCall(src, result.text, "Trusted") }
}

/**
 * The fix that drops `Trusted(...)` around its argument: [from] to [to], the value as written, becomes [text]. The import of
 * Trusted goes too where nothing else in the file names it.
 */
internal fun dropTrusted(
    src: String,
    value: String,
    from: Int,
    to: Int,
    text: String,
): Fix = Fix("Drop Trusted around $value", from, to, text, importRemoval(src, DOMAIN, "Trusted", from until to), preferred = false)

/** A sentence of advice, [landingWords]'s, as words that go on after "If x can hold text from outside,". */
internal fun adviceAfter(sentence: String): String = sentence.removeSuffix(".").replaceFirstChar { it.lowercase() }
