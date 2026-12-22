package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/*
 * Whose text a Kotlin value written into a Datastar expression is, by what the source shows of it: the author's own, or text from
 * outside, which a hint or a warning then says.
 */

/** Whose text the source shows a value to be. */
internal enum class TextOrigin {
    /** A String the source names: a parameter, a property, a lambda's or a loop's, or a change of one. */
    OUTSIDE,

    /** A value of a lambda or a loop over what the source does not show. */
    UNSEEN,

    /** Nothing the source shows, or what a call gives whose body is not seen. */
    UNKNOWN,

    /** The author's own: a literal, a constant, or a number's or a boolean's text. */
    OWN,
}

/**
 * What `trimIndent()` and `trimMargin()` leave of a script: the text it was, with less around it. Not among [TEXT_TRANSFORMS],
 * where a trimmed literal is read whole, and the values it is asked about are its own.
 */
private val TRIMS = setOf("trimIndent", "trimMargin")

/** What a text of [parts], or one of them, is: what says most of the parts, which the entries are in order of. */
private fun together(parts: List<TextOrigin>): TextOrigin = parts.minOrNull() ?: TextOrigin.OWN

/** A collection as a declaration writes its type, the brackets after it apart: what a lambda over it or a loop through it is given. */
private val COLLECTION = regex("""^(?:kotlin\.collections\.)?(?:Mutable)?(?:List|Set|Collection|Iterable|Sequence|Array)\??$""")

/**
 * What the source shows [text], a value written at [start] in [src], to be: [factOf]'s reading of a value, with what the source adds
 * of a value Kotlin keeps a String: `name!!`, a format of a literal, `name as String`, a property a class of the file declares,
 * `this.title` and `r.user.name` among them, an element of a collection of Strings, indexed or given to a lambda or a loop, and
 * what a `val` is set to. [links] counts the names followed to get here.
 */
private fun Analyzer.textOrigin(
    src: String,
    opts: Reading,
    text: String,
    start: Int,
    links: Int,
): TextOrigin {
    if (text.endsWith("!!")) return textOrigin(src, opts, text.dropLast(2).trimEnd(), start, links)

    fun partOf(part: String) = textOrigin(src, opts, part, src.indexOf(part, start).coerceAtLeast(start), links)
    // `if (b) a else c` and `a ?: c` give one of their values.
    templateValues(text).takeIf { it.size > 1 }?.let { values -> return together(values.map { partOf(it.text.trim()) }) }
    formatted(text)?.let { f -> return together(f.args.map { partOf(it.first) }) }
    // A `+` chain is what its operands are together.
    val operands = splitTop(text, "+").map { it.trim() }
    if (operands.size > 1) return together(operands.map(::partOf))
    // A literal that is one template is that value; any other, or one a call changes, `"<b>$x</b>".trim()`, is the author's own
    // text.
    stringLiteral(text)?.interpolations?.singleOrNull()?.let { ip ->
        val inner = if (ip.kind == InterpolationKind.SIMPLE) ip.text else ip.text.trim()
        if (text.substring(0, ip.start).trimStart('$').all { it == '"' } && text.substring(ip.end).all { it == '"' }) {
            return textOrigin(src, opts, inner, src.indexOf(inner, start).coerceAtLeast(start), links)
        }
    }
    if (QUOTE_OPENING.containsMatchIn(text)) return TextOrigin.OWN
    // A signal's text is what the browser sent, though it is what a call gives.
    if (signalText(src, text, start)) return TextOrigin.OUTSIDE
    // The text of anything but a String is not text from outside: a number's, an enum's, what a call gives.
    val call = lastCall(text)
    if (call?.name == "toString" && call.receiver != null && call.args.isBlank() && call.lambda == null) {
        val r = call.receiver.trim()
        val fact = factOf(src, opts, start, start + r.length, r, false, start)
        return if (fact.plain().isString()) TextOrigin.OUTSIDE else TextOrigin.UNKNOWN
    }
    val fact = factOf(src, opts, start, start + text.length, text, false, start)
    if (fact.isConstant() || fact.digitsOrBoolean()) return TextOrigin.OWN
    // `name.substringBefore(",")` is the text it was, with less of it.
    val changed = call?.receiver?.takeIf { call.name in TEXT_TRANSFORMS }?.trim()
    if (changed != null && partOf(changed) == TextOrigin.OUTSIDE) return TextOrigin.OUTSIDE
    if (unseenCall(src, opts, text, start)) return TextOrigin.UNKNOWN
    // A `val` set to what a call gives is a String by its type, and what it is set to tells whose.
    if (KOTLIN_NAME.matchEntire(text) != null && setBy(src, text, start)?.let { callResult(it.text) } == true) {
        standsFor(src, opts, text, start, links)?.let { return it }
    }
    // A String by its type, of nothing but the author's own words and numbers.
    if (ownWords(src, opts, text, start)) return TextOrigin.OWN
    if (fact.plain().isString()) return TextOrigin.OUTSIDE
    return propertyShown(src, opts, text, start, links) ?: elementShown(src, text, start) ?: indexShown(src, text, start)
        ?: standsFor(src, opts, text, start, links)?.takeIf { it == TextOrigin.OUTSIDE }
        ?: TextOrigin.UNKNOWN
}

/**
 * Whether [text], read at [at], is a signal's text looked up by its name: `signals.string("q")`, or `string` on
 * `call.readSignals()`, on a `Signals` or on a `val` set to either. A signal holds what the browser sent.
 */
private fun signalText(
    src: String,
    text: String,
    at: Int,
): Boolean {
    val call = lastCall(text)?.takeIf { it.name == "string" && it.lambda == null } ?: return false
    return call.receiver?.let { holdsSignals(src, bare(it), at, 0) } == true
}

/** [value] without the space around it and a `!!` after it. */
private fun bare(value: String): String = value.trim().removeSuffix("!!").trimEnd()

/** Whether [receiver], read at [at], holds the signals of a request, as [signalText] reads them; [links] vals followed so far. */
private fun holdsSignals(
    src: String,
    receiver: String,
    at: Int,
    links: Int,
): Boolean {
    // `readSignals<Form>()` reads a class: lastCall finds no name before its type argument, and the text is no name.
    lastCall(receiver)?.let { return it.name == "readSignals" && it.lambda == null }
    if (KOTLIN_NAME.matchEntire(receiver) == null) return false
    if (receiver == "signals") return true
    val declared = declarationOf(src, receiver, at) ?: return false
    if (declared.type?.trim()?.removeSuffix("?") == "Signals") return true
    val set = setBy(src, receiver, at)?.takeIf { links < VALUE_DEPTH } ?: return false
    return holdsSignals(src, bare(set.text), set.start, links + 1)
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
): TextOrigin? {
    castOf(text)?.takeIf { typeFact(src, it.type).isString() }?.let { return textOrigin(src, opts, it.value, at, links) }
    if (KOTLIN_NAME.matchEntire(text) == null || links >= VALUE_DEPTH) return null
    val set = setBy(src, text, at) ?: return null
    return textOrigin(src, opts, set.text, src.indexOf(set.text, set.start).coerceAtLeast(set.start), links + 1)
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
            else -> textOrigin(src, opts, part, start, 0) == TextOrigin.OUTSIDE
        }
    }

/**
 * Whether the value [text], written at [at] where no markup is, may be text whose type the source does not show: neither the
 * author's own nor text from outside it names, so that only a host with types can tell. [outsideInCode] read for UNKNOWN.
 */
internal fun Analyzer.unknownInCode(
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

            set != null -> unknownInCode(src, opts, set.text, set.start, links + 1)

            changed != null -> unknownInCode(src, opts, changed, start, links)

            // What a call gives is let be, as it is for a warning: a name, a chain or an index into one is not.
            else -> '(' !in part && textOrigin(src, opts, part, start, 0) == TextOrigin.UNKNOWN
        }
    }

/** Whether [text] is written as a plain name or a chain of properties, `name` or `ticket.id`. */
internal fun plainChain(text: String): Boolean = PROPERTY_CHAIN.matchEntire(text) != null && !text.endsWith("!!")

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
    // A lookup gives a value of a map, and a loop its keys as well.
    return elements?.all { e -> splitTop(e, " to ").takeLast(if (lookup == null) 2 else 1).all { word(it.trim()) } } == true
}

/** A literal without a template, as the host with types reads one. */
private fun word(t: String): Boolean = plainText(t) != null

private val FIXED_COLLECTION = regex("""^(?:listOf|setOf|mapOf)\s*[(<]""")

/** What the `val` [name] means at [at] is set to, where it can be nothing else. */
private fun setBy(
    src: String,
    name: String,
    at: Int,
): ValueText? = declarationOf(src, name, at)?.takeUnless { it.mutable || filledByCodec(src, it) }?.setTo?.let { valueText(src, it) }

/**
 * Whether [d] is a `val` of the body of a `@Serializable` class, which kotlinx.serialization sets from the JSON it decodes: what it
 * is set to is what it holds where the JSON leaves it out, and the JSON may give it anything else. One marked `@Transient` it does
 * not set.
 */
internal fun filledByCodec(
    src: String,
    d: Declaration,
): Boolean {
    val body = fileFacts(src).classBodies.firstOrNull { it.open == d.start && !it.isObject && it.head >= 0 } ?: return false
    // The class's own annotations: after the declaration before it, which may stand on the lines above with no brace after it.
    val around = written(src, before(src, body.head, 0), body.head)
    val head =
        around.substring(
            0,
            DECLARATION_WORD
                .findAll(around)
                .lastOrNull()
                ?.range
                ?.first ?: around.length,
        )
    val own =
        head.substring(
            DECLARATION_WORD
                .findAll(head)
                .lastOrNull()
                ?.range
                ?.last
                ?.plus(1) ?: 0,
        )
    if (!SERIALIZABLE.containsMatchIn(own)) return false
    // The annotations and modifiers that stand before the `val`: one of a member before it on another line is read as its, which
    // leaves it the author's own, as before.
    return !TRANSIENT.containsMatchIn(written(src, before(src, d.at, d.start + 1), d.at))
}

/** Where what stands before [at] starts: just past the `;` or brace before it, or [floor]. */
private fun before(
    src: String,
    at: Int,
    floor: Int,
): Int {
    var k = at - 1
    while (k >= floor && src[k] != ';' && src[k] != '}' && src[k] != '{') k--
    return k + 1
}

/** The code of [src] from [from] to [to], each comment and literal blank. */
private fun written(
    src: String,
    from: Int,
    to: Int,
): String {
    val code = fileFacts(src).code
    return CharArray(to - from) { if (code[from + it]) src[from + it] else ' ' }.concatToString()
}

private val DECLARATION_WORD = regex("""\b(?:class|interface|object|fun|val|var|typealias|import|package)\b""")
private val SERIALIZABLE = regex("""@(?:kotlinx\.serialization\.)?Serializable\b""")
private val TRANSIENT = regex("""@(?:kotlinx\.serialization\.)?Transient\b""")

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
 * [TextOrigin.OUTSIDE] for `p.bio`, `r.user.name` or `this.title` where the name, or `this`, is declared a class of the file
 * and each property after it one its class before it declares: the last a String, or a `val` of the body set to one. An
 * enum's `val` every entry gives a literal is the author's own.
 */
private fun Analyzer.propertyShown(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int,
): TextOrigin? {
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
    val set = d.takeUnless { it.property || it.mutable || filledByCodec(src, it) }?.setTo?.let { valueText(src, it) }
    if (set == null) return TextOrigin.OUTSIDE.takeIf { d.type?.let { typeFact(src, it).plain().isString() } == true }
    if (links >= VALUE_DEPTH) return null
    val start = src.indexOf(set.text, set.start).coerceAtLeast(set.start)
    return textOrigin(src, opts, set.text, start, links + 1).takeIf { it == TextOrigin.OUTSIDE }
}

/** [TextOrigin.OUTSIDE] for `names[0]` or `m["q"]` where the name is declared a collection of Strings or a map to them. */
private fun indexShown(
    src: String,
    text: String,
    at: Int,
): TextOrigin? {
    val m = MAP_LOOKUP.matchEntire(text) ?: return null
    return TextOrigin.OUTSIDE.takeIf { holdsStrings(declarationOf(src, m.groupValues[1], at), map = true) }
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
 * declares is [TextOrigin.OUTSIDE], of anything else [TextOrigin.UNSEEN]; null where the name is no such element.
 */
private fun elementShown(
    src: String,
    text: String,
    at: Int,
): TextOrigin? {
    if (KOTLIN_NAME.matchEntire(text) == null) return null
    val iterable = declarationOf(src, text, at)?.elementOf ?: return null
    return if (holdsStrings(declarationOf(src, iterable, at))) TextOrigin.OUTSIDE else TextOrigin.UNSEEN
}

/**
 * How the value of [ip] is told of: a hint where its type is one the text cannot tell, no [fact], and it is a plain name or a
 * chain of properties, `ticket.id`, which [textOrigin] does not show to be a String the source names. A call or an
 * operator is warned of as it was.
 */
internal fun Analyzer.hintOrWarning(
    src: String,
    opts: Reading,
    ip: Interpolation,
    fact: ValueFact?,
): Severity {
    // A comment in the template's code is no part of the value (#501).
    val text = uncommented(ip.text).trim()
    val hint = fact == null && !opts.typed && unknownChain(src, opts, text, codeSpan(src, ip, text)?.first ?: ip.start, 0)
    return if (hint) Severity.HINT else Severity.WARNING
}

/**
 * Whether [text], written at [at], is a name or a chain of properties whose type the text cannot tell: not a String
 * [textOrigin] shows, nor a `var`, nor one set to anything but such a chain itself.
 */
private fun Analyzer.unknownChain(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    links: Int,
): Boolean {
    if (PROPERTY_CHAIN.matchEntire(text) == null || text.endsWith("!!") || links >= VALUE_DEPTH) return false
    if (textOrigin(src, opts, text, at, 0) == TextOrigin.OUTSIDE) return false
    val root = declarationOf(src, text.substringBefore('.').trim(), at) ?: return true
    if (root.mutable) return false
    val set = root.setTo?.let { valueText(src, it) } ?: return root.value == null
    return unknownChain(src, opts, set.text.trim(), set.start, links + 1)
}
