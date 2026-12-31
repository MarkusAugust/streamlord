package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/*
 * A map or a pair whose values are expressions, `headerExprs = mapOf("X-Id" to id) + extra`, and the attributes kotlinx.html is
 * given in one, `attributes += "data-text" to name`: where each value is written, for the checks to judge it there.
 */

/** A key and its value as the source writes them. */
internal class WrittenPair(
    val key: Span,
    val value: Span,
)

/** The key of a pair and the `to` after it. */
private val KEY_BEFORE = regex("""^[\s\S]*?\sto\s+""")

private val EMPTY_MAPS = setOf("emptyMap")

/** What makes a map that may be given more later. */
internal val HOLDS_MORE = regex("""\b(?:mutableMapOf|hashMapOf|linkedMapOf|HashMap|LinkedHashMap)\b""")

/** Kotlin's functions that give the values of the map or the pairs they are called on, or some of them. */
private val KEEP_VALUES = setOf("toMap", "orEmpty", "filterKeys", "filterValues", "filter", "filterNot", "toSortedMap")

/** Those that give a value for each element by a lambda: the value itself, or the pair with its key. */
private val GIVES_VALUES = setOf("associateWith", "mapValues", "associate")

/** `this["X"] = `, in the lambda of a `buildMap`. */
private val SET_ON_THIS = regex("""\bthis\s*\[[^\[\]]*]\s*=(?!=)""")

/** What puts a value into the map being built, by its key. */
private val PUTS = setOf("put", "set")

private const val MAP_DEPTH = 6

/** Reads the maps and pairs of [src]. */
internal class ExpressionMaps(
    private val src: String,
    private val lex: KotlinLex,
) {
    private val reader = fileFacts(src).reader
    private val types = fileFacts(src).types

    /** The call that ends what is written in [at], its type arguments left out: `mapOf<String, String>("X" to id)`. */
    private fun call(at: Span): Call? {
        val t = src.substring(at.start, at.end)
        val d = depths(t)
        val k = t.indices.lastOrNull { t[it] == '<' && d[it] == 0 && types[at.start + it] > at.start + it }
        if (k != null) {
            val bare = lastCall(t.removeRange(k, types[at.start + k] + 1 - at.start))
            if (bare != null && (bare.receiver?.length ?: 0) <= k) return bare
        }
        return lastCall(t)
    }

    /**
     * Each value of the map or the pairs written from [start] to [end], [named] in what is said of it. What is read as neither is
     * itself such a place, in a chain or a branch beside one that is; null where nothing there is one. The option [self] is
     * no value of its own, `headerExprs + ("X" to id)`.
     */
    fun values(
        start: Int,
        end: Int,
        named: String,
        self: String? = null,
        depth: Int = 0,
    ): List<ExpressionPlace>? {
        val at = trimmed(start, end) ?: return null
        val t = src.substring(at.start, at.end)
        if (depth > MAP_DEPTH) return null
        if (self != null && (t == self || t == "this.$self")) return emptyList()
        val branches = templateValues(t).map { it.text.trim() }
        if (branches.size > 1 || branches.first() != t) return each(branches, at, named, self, depth)
        // `+` binds before `to`: `"X" to a + b` is one pair.
        pair(at.start, at.end)?.let { return listOf(ExpressionPlace(it.value.start, it.value.end, named)) }
        val parts = splitTop(t, "+").map { it.trim() }
        if (parts.size > 1 && parts.none { it.isEmpty() }) return each(parts, at, named, self, depth)
        if (KOTLIN_NAME.matchEntire(t) != null) {
            val held = declarationOf(src, t, at.start)?.takeUnless { it.mutable }?.setTo ?: return null
            // One that can be given more after it is made is not read where it is made.
            if (HOLDS_MORE.containsMatchIn(src.substring(held.start, maxOf(held.start, held.end)))) return null
            return values(held.start, held.end, named, null, depth + 1)
        }
        val call = call(at) ?: return null
        if (call.receiver == null && callsFileFunction(src, call.name, at.start)) return null
        return when {
            call.receiver != null && call.name in KEEP_VALUES -> {
                values(at.start, at.start + call.receiver.length, named, self, depth + 1)
            }

            // `names.associateWith { signal(it) }`: what the lambda gives for each.
            call.receiver != null && call.lambda != null && call.name in GIVES_VALUES -> {
                val each = reader.lambdaGives(at.end - 2 - call.lambda.length, call.name, named)
                if (call.name ==
                    "associate"
                ) {
                    each.map { e -> pair(e.start, e.end)?.value?.let { ExpressionPlace(it.start, it.end, named) } ?: e }
                } else {
                    each
                }
            }

            call.receiver != null -> {
                null
            }

            call.name in EMPTY_MAPS -> {
                emptyList()
            }

            call.name == "buildMap" && call.lambda != null -> {
                built(at.end - 1 - call.lambda.length, at.end - 1, named, depth)
            }

            call.name in MAP_CALLS && call.lambda == null -> {
                arguments(at).flatMap { given(it, named, depth) }
            }

            else -> {
                null
            }
        }
    }

    /** The pairs from [start] to [end]: one, or those a `mapOf` is given. */
    fun pairs(
        start: Int,
        end: Int,
    ): List<WrittenPair> {
        val at = trimmed(start, end) ?: return emptyList()
        pair(at.start, at.end)?.let { return listOf(it) }
        val call = call(at) ?: return emptyList()
        if (call.receiver != null || call.name !in MAP_CALLS || call.lambda != null) return emptyList()
        return arguments(at).mapNotNull { pair(it.start, it.end) }
    }

    /** `"X" to value` or `Pair("X", value)`. */
    private fun pair(
        start: Int,
        end: Int,
    ): WrittenPair? {
        val at = trimmed(start, end) ?: return null
        val t = src.substring(at.start, at.end)
        if (t.startsWith("Pair") && !fileFacts(src).declaresPair &&
            call(at)?.let { it.name == "Pair" && it.receiver == null && it.lambda == null } == true
        ) {
            val (key, value) = arguments(at).takeIf { it.size == 2 } ?: return null
            return WrittenPair(key, value)
        }
        // A key may hold the word too, `"go to x" to id`.
        val after = lex.stringAt(at.start + 1)?.takeIf { it.start == at.start }?.end ?: at.start
        if (after > at.end) return null
        val head = KEY_BEFORE.find(src.substring(after, at.end)) ?: return null
        // The word in brackets, or in a literal, is of something within.
        val d = depths(t)
        val to = after + head.value.trimEnd().length - 2 - at.start
        if (d[to] != 0) return null
        return WrittenPair(trimmed(at.start, at.start + to) ?: return null, Span(after + head.value.length, at.end))
    }

    private fun given(
        at: Span,
        named: String,
        depth: Int,
    ): List<ExpressionPlace> = values(at.start, at.end, named, null, depth + 1) ?: listOf(ExpressionPlace(at.start, at.end, named))

    /** What each of [texts], written one after the other in [at], gives; null where none of them is a map or a pair. */
    private fun each(
        texts: List<String>,
        at: Span,
        named: String,
        self: String?,
        depth: Int,
    ): List<ExpressionPlace>? {
        var from = at.start
        var read = false
        val out = ArrayList<ExpressionPlace>()
        for (text in texts) {
            val k = src.indexOf(text, from).takeIf { it >= 0 && it + text.length <= at.end } ?: return null
            from = k + text.length
            if (text == "null") continue
            val inside = values(k, from, named, self, depth + 1)
            if (inside != null) read = true
            out += inside ?: listOf(ExpressionPlace(k, from, named))
        }
        return out.takeIf { read }
    }

    /** The values the lambda of a `buildMap`, from [start] to [end], puts in. */
    private fun built(
        start: Int,
        end: Int,
        named: String,
        depth: Int,
    ): List<ExpressionPlace> {
        val body = src.substring(start, end)
        val inside = KotlinLex(emptyList(), lex.mask.copyOfRange(start, end))
        val out = ArrayList<ExpressionPlace>()
        var past = 0
        for (site in findCallSites(body, PUTS + "putAll", inside)) {
            // `put("X", set("open", true))`: the DSL's own, in what the map is given.
            if (site.nameStart < past) continue
            past = site.closeParen
            val arg = site.positional.getOrNull(if (site.name == "putAll") 0 else 1) ?: continue
            if (site.name == "putAll") {
                out += given(Span(start + arg.start, start + arg.end), named, depth)
            } else {
                out += ExpressionPlace(start + arg.start, start + arg.end, named)
            }
        }
        for (m in SET_ON_THIS.findAll(body)) if (inside.mask[m.range.first]) out += reader.value(start + m.range.last + 1, named)
        return out.sortedBy { it.start }
    }

    /** The arguments of the call that ends [at]. */
    private fun arguments(at: Span): List<Span> {
        val open = matching(src, lex.mask, at.end - 1)
        if (open < at.start) return emptyList()
        return parseArgs(src, open, lex.mask) { fileFacts(src).types }?.args.orEmpty().map { Span(it.start, it.end) }
    }

    /** What is written from [start] to [end] without the comments and the brackets around it. */
    private fun trimmed(
        start: Int,
        end: Int,
    ): Span? {
        var from = skipTrivia(src, start, end)
        if (from >= end) return null
        var to = uncommented(src, Arg(from, end, null, src.substring(from, end), null)).end
        while (src[from] == '(' && lex.mask[from] && matching(src, lex.mask, from) == to - 1) {
            from = skipTrivia(src, from + 1, to - 1)
            if (from >= to - 1) return null
            to = uncommented(src, Arg(from, to - 1, null, src.substring(from, to - 1), null)).end
        }
        return if (from < to) Span(from, to) else null
    }
}

/** An attribute kotlinx.html is given by its map: its [name], and where the name and the value are written. */
internal class AttributeGiven(
    val name: String,
    val nameStart: Int,
    val value: Span,
)

private val ON_ATTRIBUTES = regex("""\battributes\s*\??\.\s*\z""")
private val ADDED_TO_ATTRIBUTES = regex("""\battributes\s*\+=""")
private val SET_BY_CONSTANT = regex("""\battributes\s*\[\s*([\p{L}_][\p{L}\p{Nd}_]*)\s*]\s*=(?!=)""")
private val GIVES_ATTRIBUTES = setOf("put", "set", "putAll")

/** How far before a call its receiver is read. */
private const val RECEIVER_REACH = 40

/**
 * The attributes [src] writes on kotlinx.html's map in another way than `attributes["data-text"] = name`: `attributes.put("data-text",
 * name)`, `.set`, `.putAll` and `+=` of pairs, and `attributes[KEY] = name` where the file has the constant.
 */
internal fun attributesGiven(
    src: String,
    lex: KotlinLex,
): List<AttributeGiven> {
    if ("attributes" !in src) return emptyList()
    val out = ArrayList<AttributeGiven>()
    val maps = ExpressionMaps(src, lex)

    fun add(
        key: Span,
        value: Span,
    ) {
        val name =
            lex.stringAt(key.start + 1)?.takeIf { it.start == key.start && it.end == key.end && it.interpolations.isEmpty() } ?: return
        out += AttributeGiven(name.text, name.contentStart, value)
    }
    for (site in findCallSites(src, GIVES_ATTRIBUTES, lex)) {
        if (!ON_ATTRIBUTES.containsMatchIn(src.substring(maxOf(0, site.nameStart - RECEIVER_REACH), site.nameStart))) continue
        val args = site.positional
        if (site.name == "putAll") {
            args.singleOrNull()?.let { a -> maps.pairs(a.start, a.end).forEach { add(it.key, it.value) } }
        } else if (args.size == 2) {
            add(Span(args[0].start, args[0].end), Span(args[1].start, args[1].end))
        }
    }
    val reader = fileFacts(src).reader
    for (m in ADDED_TO_ATTRIBUTES.findAll(src)) {
        if (!lex.mask[m.range.first]) continue
        for (v in reader.value(m.range.last + 1, "")) maps.pairs(v.start, v.end).forEach { add(it.key, it.value) }
    }
    for (m in SET_BY_CONSTANT.findAll(src)) {
        if (!lex.mask[m.range.first]) continue
        val name = m.groupValues[1]
        val text = declarationOf(src, name, m.range.first)?.text?.let(::stringLiteral)?.text ?: continue
        val value = reader.value(m.range.last + 1, "").firstOrNull() ?: continue
        out += AttributeGiven(text, -1, Span(value.start, value.end))
    }
    return out
}
