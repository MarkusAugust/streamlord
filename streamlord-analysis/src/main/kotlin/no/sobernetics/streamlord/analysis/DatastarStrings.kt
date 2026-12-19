package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi

/**
 * A Kotlin string that is Datastar's, with what an editor colours and spells in it. Every offset is one of the
 * source, so a Kotlin escape or template in the string is already counted.
 */
@InternalStreamlordApi
public sealed interface DatastarString {
    public val string: KotlinString

    /** The parts of each Datastar attribute's name in the string. */
    public val parts: List<NameToken> get() = emptyList()

    /** The tokens of what Datastar reads in the string: an expression's, or a signal's name. */
    public val tokens: List<Token> get() = emptyList()

    /**
     * An expression: handed to a DSL call, set as an option of a backend action, or assigned to
     * `attributes["data-..."]`. Its [prose] is the text of its string literals, which is all a spell checker reads of it.
     */
    @InternalStreamlordApi
    public class Expression internal constructor(
        override val string: KotlinString,
        tokens: () -> List<Token>,
        prose: () -> List<IntRange>,
    ) : DatastarString {
        override val tokens: List<Token> by lazy(tokens)
        public val prose: List<IntRange> by lazy(prose)
    }

    /** A signal's name: the first argument of `dataBind` and its like, or the value of `attributes["data-bind"]`. */
    @InternalStreamlordApi
    public class SignalName internal constructor(
        override val string: KotlinString,
        tokens: () -> List<Token>,
    ) : DatastarString {
        override val tokens: List<Token> by lazy(tokens)
    }

    /** The key of `attributes["data-..."]`, one of the catalog's attributes. */
    @InternalStreamlordApi
    public class AttributeName internal constructor(
        override val string: KotlinString,
        override val parts: List<NameToken>,
    ) : DatastarString
}

/**
 * Every string of the Kotlin file [source] that is Datastar's, in the order of the file: what colouring and spelling
 * ask of a string. kotlinx.html's `attributes["data-..."]` is Datastar whatever the file can call. A DSL call's string is where the file can
 * call the DSL and [Source.foreign] does not say the call is somebody else's; an option such as `payloadExpr` is taken by
 * its name, wherever the file can call the DSL.
 */
@InternalStreamlordApi
public fun Analyzer.datastarStrings(source: Source): List<DatastarString> = holding(source.text) { readDatastarStrings(source) }

private fun Analyzer.readDatastarStrings(source: Source): List<DatastarString> {
    val src = source.text
    val lex = lex(src)
    val indexes = attributesIndexes(src, source.prefix)
    val values = indexes.mapNotNull { at -> at.value?.let { it.start to at } }.toMap()
    val keys = indexes.associateBy { it.nameStart }
    val modules = settle(source)
    val dsl = modules.dsl
    val names = signalNameStrings(source).mapTo(HashSet()) { it.start }
    val options = if (dsl) expressionOptions(src, lex).mapTo(HashSet()) { it.value.start } else emptySet()
    // A string is the expression of the call it is an argument of, so of the innermost: `dataOnClick(getExpr("..."))` is getExpr's.
    val handed = HashMap<Int, CallSite>()
    // Each literal of an expression joined with `+`, by where it starts: the chain is read as one, and each literal coloured as part of it.
    val joined = HashMap<Int, KotlinString>()

    fun join(chain: KotlinString) {
        for (l in chain.literals) joined[l.start] = chain
    }
    if (dsl) {
        for (site in findCallSites(src, catalog.expressionCallSites.keys, lex)) {
            for (s in joinedExpressionStrings(site, catalog.expressionCallSites.getValue(site.name), src, lex)) {
                handed[s.start] = site
                if (s.literals.isNotEmpty()) {
                    join(s)
                    for (l in s.literals) handed[l.start] = site
                }
            }
        }
        expressionOptions(src, lex).forEach { if (it.value.literals.isNotEmpty()) join(it.value) }
    }
    for (at in indexes) {
        if (!at.whole || datastarName(at.name, source.prefix)?.spec?.valueKind !in EXPRESSIONS) continue
        at.value?.takeIf { it.literals.isNotEmpty() }?.let(::join)
    }
    val out = ArrayList<DatastarString>()
    for (s in lex.strings) {
        val value = values[s.start]
        val key = keys[s.contentStart]
        val chain = joined[s.start]
        out +=
            when {
                chain != null -> {
                    val site = handed[s.start]
                    if (site != null && source.foreign(site.name, site.nameStart) == true) null else joinedExpression(src, chain, s)
                }

                value != null -> {
                    val kind = datastarName(value.name, source.prefix)?.spec?.valueKind
                    when {
                        !value.whole -> null
                        kind in EXPRESSIONS -> expression(src, s)
                        kind == ValueKind.SIGNAL -> DatastarString.SignalName(s) { signalNameTokens(s, 0, s.text) }
                        else -> null
                    }
                }

                key != null -> {
                    datastarName(key.name, source.prefix)?.let { name ->
                        DatastarString.AttributeName(
                            s,
                            name.parts.map { NameToken(key.nameStart + it.start, key.nameStart + it.end, it.part) },
                        )
                    }
                }

                s.start in names -> {
                    DatastarString.SignalName(s) { signalNameTokens(s, 0, s.text) }
                }

                s.start in options -> {
                    expression(src, s)
                }

                else -> {
                    handed[s.start]?.takeUnless { source.foreign(it.name, it.nameStart) == true }?.let { expression(src, s) }
                }
            } ?: continue
    }
    return out
}

/** The kinds of value Datastar reads as an expression: a filter is an object literal. */
private val EXPRESSIONS = setOf(ValueKind.EXPRESSION, ValueKind.FILTER)

/** A Datastar attribute's name: the [parts] to colour, as offsets into the name, and how its value is read. */
@InternalStreamlordApi
public class DatastarName internal constructor(
    internal val spec: AttributeSpec,
    public val parts: List<NameToken>,
) {
    /**
     * The tokens of [value] as it is written in markup, as offsets into it: an expression's, or a signal's name. What
     * [opaque] covers is a template engine's, and gets none.
     */
    public fun valueTokens(
        value: String,
        opaque: List<IntRange> = emptyList(),
    ): List<Token> =
        when {
            value.isBlank() -> emptyList()
            spec.valueKind in EXPRESSIONS -> tokenizeExpression(value, opaque)
            spec.valueKind == ValueKind.SIGNAL -> tokenizeSignalName(value)
            else -> emptyList()
        }

    /**
     * What a spell checker reads of [value], as offsets into it: the strings of an expression, and nothing of a signal's
     * name. Null where the value is not Datastar's to read, a duration or the like, and is spelled as any attribute's.
     */
    public fun prose(value: String): List<IntRange>? =
        when (spec.valueKind) {
            in EXPRESSIONS -> proseRanges(value)
            ValueKind.SIGNAL -> emptyList()
            else -> null
        }
}

/**
 * [name] as one of the catalog's attributes, under [prefix] or under either bundle's, `data-` and `data-star-`, which are
 * Datastar's whatever the project's own is. Null for the page's own `data-color`, or a typo.
 */
@InternalStreamlordApi
public fun Analyzer.datastarName(
    name: String,
    prefix: String,
): DatastarName? {
    for (p in listOf(prefix, "data-", "data-star-").distinct()) {
        val spec = catalog.parseAttributeName(name.lowercase(), p)?.spec ?: continue
        val parts = tokenizeAttributeName(name, p) ?: continue
        return DatastarName(spec, parts)
    }
    return null
}

private fun expression(
    src: String,
    s: KotlinString,
) = DatastarString.Expression(s, { expressionTokens(src, s, 0, s.text.length) }, { prose(src, s) })

/** The [literal] of the `+` chain [chain], coloured with the tokens of the whole expression that fall in it. */
private fun joinedExpression(
    src: String,
    chain: KotlinString,
    literal: KotlinString,
) = DatastarString.Expression(
    literal,
    { joinedTokens(chain).filter { it.start >= literal.contentStart && it.end <= literal.contentEnd } },
    { prose(src, literal) },
)

/** The tokens of the expression a `+` chain makes, each where it stands in the source; a value joined in is Kotlin's to colour. */
private fun joinedTokens(chain: KotlinString): List<Token> {
    val opaque = chain.interpolations.map { it.decodedStart until it.decodedStart + PLACEHOLDER.length }
    return tokenizeExpression(chain.text, opaque).mapNotNull {
        if (it.end <= it.start) return@mapNotNull null
        val start = chain.map[it.start]
        val end = chain.map[it.end - 1] + 1
        // A token that runs over the join of two literals stands in neither, and is left uncoloured.
        if (chain.literals.none { l -> start >= l.contentStart && end <= l.contentEnd }) null else Token(start, end, it.kind)
    }
}

/** The tokens of the expression in the decoded range [from, to) of [s]. */
private fun expressionTokens(
    src: String,
    s: KotlinString,
    from: Int,
    to: Int,
): List<Token> {
    // The source text of the range is read, not the decoded text, so `${'$'}count` is seen as written.
    val range = s.toSource(from, to)
    val start = range.first
    val end = if (to >= s.text.length) s.contentEnd else range.last + 1
    if (end <= start || s.text.substring(minOf(from, s.text.length), minOf(to, s.text.length)).isBlank()) return emptyList()
    // A Kotlin template is Kotlin's: its own highlighter colours it, and Datastar never sees it as written.
    val templates = s.interpolations.filter { it.start < end && start < it.end }.map { (it.start - start) until (it.end - start) }
    return tokenizeExpression(src.substring(start, end), templates).map { Token(start + it.start, start + it.end, it.kind) }
}

/** The tokens of the signal's name [name], which starts at [from] of the decoded text of [s]; none around a Kotlin template. */
private fun signalNameTokens(
    s: KotlinString,
    from: Int,
    name: String,
): List<Token> {
    if (PLACEHOLDER in name) return emptyList()
    return tokenizeSignalName(name).map {
        val r = s.toSource(from + it.start, from + it.end)
        Token(r.first, r.last + 1, it.kind)
    }
}

/** The prose of the expression [s]: its strings as [proseRanges] finds them in the source, each cut at a Kotlin escape and around a Kotlin template. */
private fun prose(
    src: String,
    s: KotlinString,
): List<IntRange> {
    val out = ArrayList<IntRange>()
    for (range in proseRanges(src.substring(s.contentStart, s.contentEnd))) {
        var start = s.contentStart + range.first
        val end = s.contentStart + range.last + 1
        var i = start
        val pieces = ArrayList<IntRange>()
        while (i < end) {
            // `\n` ends a word, as a new line does: Kotlin's escape, or in a raw string JavaScript's own.
            if (src[i] != '\\') {
                i++
                continue
            }
            if (i > start) pieces += start until i
            i += if (src.getOrNull(i + 1) == 'u') 6 else 2
            start = minOf(i, end)
        }
        if (end > start) pieces += start until end
        // A Kotlin template inside the string is Kotlin's code, spelled where it is declared.
        for (piece in pieces) {
            var from = piece.first
            for (t in s.interpolations) {
                if (t.end <= from || t.start > piece.last) continue
                if (t.start > from) out += from until t.start
                from = t.end
            }
            if (from <= piece.last) out += from..piece.last
        }
    }
    return out
}
