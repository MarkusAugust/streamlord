package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.regex

/*
 * What the argument of core's `Trusted(...)` is, by what the source shows of it, and the issue of one that may hold text from
 * outside: Trusted writes its text unescaped and unchecked wherever it lands.
 */

/** What the source shows the argument of a `Trusted(...)` to be. */
internal enum class TrustedText {
    /** A String the source names: a parameter, a property, a lambda's or a loop's, or a change of one. */
    OUTSIDE,

    /** A value of a lambda or a loop over what the source does not show. */
    UNSEEN,

    /** Nothing the source shows, or what a call gives whose body is not seen: `Trusted` is the author's word for that. */
    UNKNOWN,

    /** The author's own: a literal, a constant, markup built here or held as a String, or a number's or a boolean's text. */
    OWN,
}

/**
 * What `trimIndent()` and `trimMargin()` leave of a script: the text it was, with less around it. Not among [TEXT_TRANSFORMS], where
 * a trimmed literal is read whole, since its margin tells whether it opens with a tag, and the values it is asked about are its own.
 */
private val TRIMS = setOf("trimIndent", "trimMargin")

/** What a text of [parts], or one of them, is: what says most of the parts, which the entries are in order of. */
private fun together(parts: List<TrustedText>): TrustedText = parts.minOrNull() ?: TrustedText.OWN

/** A mark of the block in code, `listOf(+name)`: a unary plus before a name, a call or a bracket. */
private val MARK_IN_CODE = regex("""(?:^|[(\[{,=])\s*\+(?!\+)\s*[\p{L}_("]""")

/** A collection as a declaration writes its type, the brackets after it apart: what a lambda over it or a loop through it is given. */
private val COLLECTION = regex("""^(?:kotlin\.collections\.)?(?:Mutable)?(?:List|Set|Collection|Iterable|Sequence|Array)\??$""")

/**
 * What the source shows [arg], the argument of a `Trusted(...)` in [src], to be: [factOf]'s reading of a value, with what the
 * source adds of a value Kotlin keeps a String: `name!!`, a format of a literal, `name as String`, a property a class of the
 * file declares, `this.title` and `r.user.name` among them, an element of a collection of Strings, indexed or given to a
 * lambda or a loop, and what a `val` is set to.
 * A literal, with templates or not, is Trusted's own text, whose templates are judged as the markup it vouches for.
 */
internal fun Analyzer.trustedText(
    src: String,
    opts: Reading,
    arg: Arg,
): TrustedText {
    val a = uncommented(src, arg)
    val text = a.text.trim()
    return trustedText(src, opts, text, a.start + a.text.indexOf(text), 0)
}

private fun Analyzer.trustedText(
    src: String,
    opts: Reading,
    text: String,
    start: Int,
    links: Int,
): TrustedText {
    if (text.endsWith("!!")) return trustedText(src, opts, text.dropLast(2).trimEnd(), start, links)

    fun partOf(part: String) = trustedText(src, opts, part, src.indexOf(part, start).coerceAtLeast(start), links)
    // `if (b) a else c` and `a ?: c` give one of their values.
    templateValues(text).takeIf { it.size > 1 }?.let { values -> return together(values.map { partOf(it.text.trim()) }) }
    formatted(text)?.let { f -> return together(f.args.map { partOf(it.first) }) }
    // Values marked in it are the block's, each judged where it lands.
    if (MARK_IN_CODE.containsMatchIn(text)) return TrustedText.OWN
    // A `+` chain is what its operands are together. One of markup, `"<b>" + name + "</b>"`,
    // is Trusted's own text as its literal twin is, its values judged as the markup it vouches for.
    val operands = splitTop(text, "+").map { it.trim() }
    if (operands.size > 1) {
        if (operands.any { stringLiteral(it)?.text?.contains('<') == true }) return TrustedText.OWN
        return together(operands.map(::partOf))
    }
    // A literal that is one template is that value; any other, or one a call changes, `"<b>$x</b>".trim()`, is Trusted's own
    // text, whose templates are judged as the markup it vouches for.
    stringLiteral(text)?.interpolations?.singleOrNull()?.let { ip ->
        val inner = if (ip.kind == InterpolationKind.SIMPLE) ip.text else ip.text.trim()
        if (text.substring(0, ip.start).trimStart('$').all { it == '"' } && text.substring(ip.end).all { it == '"' }) {
            return trustedText(src, opts, inner, src.indexOf(inner, start).coerceAtLeast(start), links)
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
    // `name.substringBefore(",")` is the text it was, with less of it.
    val changed = call?.receiver?.takeIf { call.name in TEXT_TRANSFORMS }?.trim()
    if (changed != null && partOf(changed) == TrustedText.OUTSIDE) return TrustedText.OUTSIDE
    if (unseenCall(src, opts, text, start)) return TrustedText.UNKNOWN
    // A `val` set to what a call gives is a String by its type, and what it is set to tells whose.
    if (KOTLIN_NAME.matchEntire(text) != null && setBy(src, text, start)?.let { callResult(it.text) } == true) {
        standsFor(src, opts, text, start, links)?.let { return it }
    }
    // A String by its type, of nothing but the author's own words and numbers.
    if (ownWords(src, opts, text, start)) return TrustedText.OWN
    if (fact.plain().isString()) return TrustedText.OUTSIDE
    return propertyShown(src, opts, text, start, links) ?: elementShown(src, text, start) ?: indexShown(src, text, start)
        ?: standsFor(src, opts, text, start, links)?.takeIf { it == TrustedText.OUTSIDE }
        ?: TrustedText.UNKNOWN
}

/**
 * What the value [text], written at [at], stands for: the String `name as String` casts, or what a `val` it names is set to,
 * read where it is set; [links] vals followed so far. Null for anything else.
 */
private fun Analyzer.standsFor(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int,
): TrustedText? {
    castOf(text)?.takeIf { typeFact(src, it.type).isString() }?.let { return trustedText(src, opts, it.value, at, links) }
    if (KOTLIN_NAME.matchEntire(text) == null || links >= VALUE_DEPTH) return null
    val set = setBy(src, text, at) ?: return null
    return trustedText(src, opts, set.text, src.indexOf(set.text, set.start).coerceAtLeast(set.start), links + 1)
}

/**
 * Whether [text], a value written at [start], is what another file's or a library's function gives, or a `val` set to that: the
 * author's own to answer for, whose making this file does not show. Not what Kotlin's or Java's own functions make of a text,
 * `name.trim()`: the editor tells whose the function is, and where it does not, its name does.
 */
internal fun Analyzer.givenByCall(
    src: String,
    opts: Reading,
    text: String,
    start: Int,
): Boolean {
    if (KOTLIN_NAME.matchEntire(text) != null) {
        val set = setBy(src, text, start) ?: return false
        return KOTLIN_NAME.matchEntire(set.text) == null &&
            givenByCall(src, opts, set.text, src.indexOf(set.text, set.start).coerceAtLeast(set.start))
    }
    // A call the text does know, a helper of Streamlord's handed a name, is what it writes.
    if (valueKind(src, text, start, opts.constants, sdk = opts.modules) != null) return false
    return templateValues(text).all { v ->
        val call = lastCall(v.text) ?: return false
        if (!wholeOperand(v.text)) return false
        val from = src.indexOf(v.text, start).coerceAtLeast(start)
        val told = opts.answer(from, from + v.text.length)?.takeIf { it.type != null }
        when {
            told == null -> {
                call.lambda == null && !MAKES_COLLECTION.containsMatchIn(call.name) && !madeHere(src, call, from) &&
                    !ofShownText(src, call, from)
            }

            told.declaredAt != null || told.type!!.substringBefore('<').removeSuffix("?") in fileFacts(src).classes -> {
                false
            }

            // A class of Kotlin's or Java's own, a String or a Map, writes no attributes.
            else -> {
                !KOTLINS_PACKAGE.containsMatchIn(told.declaration ?: "package ${told.type}")
            }
        }
    }
}

/**
 * Whether the value [text] at [start], marked alone among a tag's attributes, may be a Map, which interpolate writes as them: as
 * the editor tells of its type, and where it tells none, as far as the text does not show it to be something else.
 */
internal fun Analyzer.mayBeMap(
    src: String,
    opts: Reading,
    text: String,
    start: Int,
): Boolean {
    opts.map(start, start + text.length)?.let { return it }
    val operands = splitTop(if (text.startsWith("(") && text.endsWith(")")) text.drop(1).dropLast(1) else text, "+").map { it.trim() }
    if (operands.size > 1) return mayBeMap(src, opts, operands[0], src.indexOf(operands[0], start))
    // Cast to a Map, or to a class of the file's own, which may be one: any other type is not shown to be one.
    castOf(text)?.let { c -> return c.type.removeSuffix("?").let { MAP_TYPE.containsMatchIn(it) || it in fileFacts(src).classes } }
    if (KOTLIN_NAME.matchEntire(text) != null) {
        val d = declarationOf(src, text, start) ?: return false
        val type =
            d.type?.trim()
                ?: return setBy(
                    src,
                    text,
                    start,
                )?.let { mayBeMap(src, opts, it.text, src.indexOf(it.text, it.start).coerceAtLeast(it.start)) } ==
                    true
        return MAP_TYPE.containsMatchIn(type) ||
            (KOTLIN_NAME.matchEntire(type) != null && type != "Any" && COLLECTION.matchEntire(type) == null && typeFact(src, type) == null)
    }
    if (valueKind(src, text, start, opts.constants, sdk = opts.modules) != null) return false
    return templateValues(text).all { v ->
        val call = lastCall(v.text.replace(CALLS_TYPES, ""))
        if (call == null) {
            KOTLIN_NAME.matchEntire(v.text) != null && v.text != text &&
                mayBeMap(src, opts, v.text, src.indexOf(v.text, start).coerceAtLeast(start))
        } else {
            val from = src.indexOf(v.text, start).coerceAtLeast(start)
            (call.name == "orEmpty" || call.name !in KOTLINS_OWN) && !callsFileFunction(src, call.name, from, call.receiver) &&
                !holdsText(src, rootOf(call), from)
        }
    }
}

/** The type arguments of a call, `<String, Any?>` of `mutableMapOf<String, Any?>()`. */
private val CALLS_TYPES = regex("""<[\p{L}\p{Nd}_.,?<>* ]*>(?=\()""")

/** The declaration of Kotlin's or Java's own, by its package. */
private val KOTLINS_PACKAGE = regex("""^package (?:kotlin|java|javax)(?:\.|\s|$)""")

/** The functions of Kotlin's own that give a text they are handed, or one made of it, beside [TEXT_TRANSFORMS] and [STRING_CHANGES]. */
private val KOTLINS_OWN =
    TEXT_TRANSFORMS + STRING_CHANGES + setOf("first", "format", "get", "joinToString", "last", "plus", "single", "toString")

/** A function of Kotlin's that makes a collection of what it is handed, which no template writes as attributes: `mapOf`, `mutableListOf`. */
private val MAKES_COLLECTION = regex("""(?:[mM]ap|[lL]ist|[sS]et)Of$""")

/** The name [call] starts with, `names` of `names.sorted().first()`. */
private fun rootOf(call: Call): String = KOTLIN_NAME.matchAt(call.receiver.orEmpty().trim(), 0)?.value.orEmpty()

/** Whether the file shows the making of what [call], written at [at], gives: by a function or a class of its own, or a name it holds one in. */
private fun madeHere(
    src: String,
    call: Call,
    at: Int,
): Boolean =
    call.name in KOTLINS_OWN || callsFileFunction(src, call.name, at, call.receiver) || call.name in fileFacts(src).classes ||
        rootOf(call) in fileFacts(src).classes ||
        (call.receiver == null && declarationOf(src, call.name, at) != null)

/** Whether [call], written at [at], is of a text or of texts the file declares, or is handed one. */
private fun ofShownText(
    src: String,
    call: Call,
    at: Int,
): Boolean {
    if (holdsText(src, rootOf(call), at)) return true
    val code = lexKotlin(call.args).mask
    return KOTLIN_NAME.findAll(call.args).any { code[it.range.first] && holdsText(src, it.value, at) }
}

private fun holdsText(
    src: String,
    name: String,
    at: Int,
): Boolean {
    val d = declarationOf(src, name, at) ?: return false
    return holdsStrings(d, map = true) ||
        d.type
            ?.let { typeFact(src, it) }
            .plain()
            .isString()
}

/**
 * Whether every part of the value [text], written at [at], is the author's own or a number: a literal of such parts, a sum of them, a
 * `val` set to one or an element of a collection of them. What is not shown to be so is not.
 */
private fun Analyzer.ownWords(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int = 0,
): Boolean =
    partsOf(text).all { part ->
        val start = src.indexOf(part, at).coerceAtLeast(at)
        val fact = factOf(src, opts, start, start + part.length, part, false, start)
        val set = if (links < VALUE_DEPTH) setBy(src, part, start) else null
        plainString(part) || fact.isConstant() || fact.digitsOrBoolean() || elementOfOwn(src, part, start) ||
            (set != null && ownWords(src, opts, set.text, set.start, links + 1))
    }

/**
 * Whether text from outside is in the value [text], written at [at], where no markup is: in a script that is sent. A literal is what its
 * templates are and a `val` what it is set to; what a call gives is let be, unless it only changes the text.
 */
internal fun Analyzer.outsideInCode(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int = 0,
): Boolean =
    partsOf(text).any { part ->
        val start = src.indexOf(part, at).coerceAtLeast(at)
        val fact = factOf(src, opts, start, start + part.length, part, false, start)
        val set = if (links < VALUE_DEPTH) setBy(src, part, start) else null
        val changed = lastCall(part)?.takeIf { it.name in TEXT_TRANSFORMS || it.name in TRIMS }?.receiver
        when {
            fact.isConstant() || fact.digitsOrBoolean() || ownWords(src, opts, part, start) -> false
            set != null -> outsideInCode(src, opts, set.text, set.start, links + 1)
            changed != null -> outsideInCode(src, opts, changed, start, links)
            else -> trustedText(src, opts, part, start, 0) == TrustedText.OUTSIDE
        }
    }

/** What the value [text] is made of: each value an `if` or an `?:` may give, each operand of a sum and each template of a literal. */
private fun partsOf(text: String): List<String> {
    val values = templateValues(text).map { it.text.trim() }
    val parts = if (values.size > 1) values else splitTop(values[0], "+").map { it.trim() }
    if (parts.size > 1) return parts.flatMap(::partsOf)
    val literal = stringLiteral(parts[0]) ?: return parts.map { it.removeSuffix("!!") }
    return literal.interpolations.flatMap { partsOf(it.text.trim()) }
}

/** Whether [text] is an element of a list or a map the file makes of literals alone, indexed or given to a lambda or a loop. */
internal fun elementOfOwn(
    src: String,
    text: String,
    at: Int,
): Boolean {
    val lookup = MAP_LOOKUP.matchEntire(text)?.groupValues?.get(1)
    val declared = if (lookup == null) declarationOf(src, text, at) else null
    // An `it` is the element only in the lambda that was handed it: an inner lambda's own `it` the scan does not declare.
    if (text == "it" && declared != null && fileFacts(src).blockAround(at)?.first != declared.start) return false
    val name = lookup ?: declared?.elementOf ?: return false
    // One that can be changed may hold what is put into it.
    val made = setBy(src, name, at)?.text?.takeIf { FIXED_COLLECTION.containsMatchIn(it) } ?: return false
    val elements = collectionElements(made.replaceFirst("mapOf", "listOf"))
    // A lookup gives a value of a map, and a loop its keys as well. A word with a tag or an entity in it is markup.
    return elements?.all { e -> splitTop(e, " to ").takeLast(if (lookup == null) 2 else 1).all { word(it.trim()) } } == true
}

/** A literal without a template, a tag or an entity in it, as the host with types reads one. */
private fun word(t: String): Boolean = plainText(t)?.none { it == '<' || it == '&' } == true

private val FIXED_COLLECTION = regex("""^(?:listOf|setOf|mapOf)\s*[(<]""")

/** What the `val` [name] means at [at] is set to, where it can be nothing else. */
private fun setBy(
    src: String,
    name: String,
    at: Int,
): ValueText? = declarationOf(src, name, at)?.takeUnless { it.mutable }?.setTo?.let { valueText(src, it) }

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

/**
 * [TrustedText.OUTSIDE] for `p.bio`, `r.user.name` or `this.title` where the name, or `this`, is declared a class of the file
 * and each property after it one its class before it declares: the last a String, or a `val` of the body set to one. An
 * enum's `val` every entry gives a literal is the author's own.
 */
private fun Analyzer.propertyShown(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int,
): TrustedText? {
    val names = text.split('.').map { it.trim() }
    if (names.size < 2 || names.any { KOTLIN_NAME.matchEntire(it) == null }) return null
    var d = (if (names[0] == "this") thisAt(src, at) else declarationOf(src, names[0], at)) ?: return null
    var cls = ""
    for (name in names.drop(1)) {
        val type = d.type?.trim()?.removeSuffix("?") ?: return null
        cls = type.takeIf { KOTLIN_NAME.matchEntire(it) != null } ?: return null
        d = fileFacts(src).property(cls, name) ?: return null
    }
    if (enumLiteral(src, cls, at, names.last())) return null
    val set = d.takeUnless { it.property || it.mutable }?.setTo?.let { valueText(src, it) }
    if (set == null) return TrustedText.OUTSIDE.takeIf { d.type?.let { typeFact(src, it).plain().isString() } == true }
    if (links >= VALUE_DEPTH) return null
    val start = src.indexOf(set.text, set.start).coerceAtLeast(set.start)
    return trustedText(src, opts, set.text, start, links + 1).takeIf { it == TrustedText.OUTSIDE }
}

/** [TrustedText.OUTSIDE] for `names[0]` or `m["q"]` where the name is declared a collection of Strings or a map to them. */
private fun indexShown(
    src: String,
    text: String,
    at: Int,
): TrustedText? {
    val m = MAP_LOOKUP.matchEntire(text) ?: return null
    return TrustedText.OUTSIDE.takeIf { holdsStrings(declarationOf(src, m.groupValues[1], at), map = true) }
}

/** Whether [d] is declared a collection of Strings or, where [map], a map whose values are Strings. */
private fun holdsStrings(
    d: Declaration?,
    map: Boolean = false,
): Boolean {
    val type = d?.type?.trim() ?: return false
    val element =
        when {
            COLLECTION.matchEntire(type) != null -> d.typeArguments
            map && MAP_TYPE.containsMatchIn(type) -> d.typeArguments?.let { splitTop(it, ",").last() }
            else -> null
        }
    return element?.trim()?.removeSuffix("?") == "String"
}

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
    return if (holdsStrings(declarationOf(src, iterable, at))) TrustedText.OUTSIDE else TrustedText.UNSEEN
}

/**
 * The issue of `Trusted(x)`, the call at [site] with the argument [arg], where the source shows x may hold text from outside:
 * a warning for a String it names, a hint for what it cannot see. [advice] says what to do with x instead, with [VALUE] where it names x, and [place] where x lands if escaping is not enough there.
 */
internal fun trustedOutsideIssue(
    src: String,
    site: CallSite,
    arg: Arg,
    text: TrustedText,
    advice: String,
    fix: Fix? = null,
    place: String? = null,
): Issue {
    val end = site.closeParen + 1
    // A name is written as it is, and anything else, `it` too, as code among words.
    val value = shortened(uncommented(src, arg).text.trim()).let { if (it != "it" && PLAIN_NAMES.matchEntire(it) != null) it else "`$it`" }
    val call = shortened(src.substring(site.nameStart, end))
    val message =
        advice.replace(VALUE, value) +
            if (place == null) " $call does not escape it." else " $call writes $value as it is, and escaping is not enough in $place."
    val severity = if (text == TrustedText.OUTSIDE) Severity.WARNING else Severity.HINT
    return Issue(site.nameStart, end, message, severity, IssueCode.TRUSTED_OUTSIDE_TEXT, listOfNotNull(fix))
}

/** A name, or names read one of the other: `order.note`. */
private val PLAIN_NAMES = regex("""[\p{L}_][\p{L}\p{Nd}_.]*""")

/** Where [trustedOutsideIssue]'s advice names the value. */
internal const val VALUE = "\u0000"

/** What to do with x where interpolate escapes x itself: mark it in a block, pass it to the placeholder form, mark it in one. */
internal const val MARK_IT = "Mark $VALUE itself with + instead, unless it is markup you built."
internal const val PASS_IT = "Pass $VALUE itself to interpolate instead, unless it is markup you built."
internal const val MARK_IT_IN_INTERPOLATE = "Mark $VALUE itself with + in interpolate { } instead, unless it is markup you built."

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

/**
 * How the value of [ip] is told of: a hint where its type is one the text cannot tell, no [fact], and it is a plain name or a
 * chain of properties, `ticket.id`, which Trusted's reading does not show to be a String the source names. A call or an
 * operator is warned of as it was.
 */
internal fun Analyzer.hintOrWarning(
    src: String,
    opts: Reading,
    ip: Interpolation,
    fact: ValueFact?,
): Severity {
    val text = ip.text.trim()
    val hint = fact == null && !opts.typed && unknownChain(src, opts, text, codeSpan(src, ip, text)?.first ?: ip.start, 0)
    return if (hint) Severity.HINT else Severity.WARNING
}

/**
 * Whether [text], written at [at], is a name or a chain of properties whose type the text cannot tell: not a String Trusted's
 * reading shows, nor a `var`, nor one set to anything but such a chain itself.
 */
private fun Analyzer.unknownChain(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int,
): Boolean {
    if (PROPERTY_CHAIN.matchEntire(text) == null || text.endsWith("!!") || links >= VALUE_DEPTH) return false
    if (trustedText(src, opts, text, at, 0) == TrustedText.OUTSIDE) return false
    val root = declarationOf(src, text.substringBefore('.').trim(), at) ?: return true
    if (root.mutable) return false
    val set = root.setTo?.let { valueText(src, it) } ?: return root.value == null
    return unknownChain(src, opts, set.text.trim(), set.start, links + 1)
}
