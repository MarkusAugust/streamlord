package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/*
 * A map or a pair whose values are expressions, `headerExprs = mapOf("X-Id" to id) + extra`, and the attributes kotlinx.html is
 * given in one, `attributes += "data-text" to name`: where each value is written, for the checks to judge it there.
 */

/** What makes the parts a destructuring takes, in their order. */
private val MAKES_PARTS = setOf("Triple", "listOf", "arrayOf")

/** A key and its value as the source writes them. */
internal class WrittenPair(
    val key: Span,
    val value: Span,
)

/** The key of a pair and the `to` after it. */
private val KEY_BEFORE = regex("""^[\s\S]*?\sto\s+""")

private val EMPTY_MAPS = setOf("emptyMap")
private val MAKES_MAP = MAP_CALLS + "sortedMapOf"

/** What makes a list of the pairs it is given. */
private val LISTS_PAIRS = setOf("listOf", "setOf", "sequenceOf", "arrayOf")

/** What makes a map that may be given more later. */
internal val HOLDS_MORE = regex("""\b(?:mutableMapOf|hashMapOf|linkedMapOf|sortedMapOf|HashMap|LinkedHashMap|TreeMap|toMutableMap)\b""")

/** Kotlin's functions that give the values of the map or the pairs they are called on, or some of them: with a lambda, and without. */
private val KEEP_BY_LAMBDA = setOf("filterKeys", "filterValues", "filter", "filterNot", "takeIf", "takeUnless", "also")
private val KEEP_VALUES = setOf("toMap", "orEmpty", "toList")

/** Those that give a value for each element by a lambda: the value itself, or the pair with its key. */
private val GIVES_VALUES = setOf("associateWith", "mapValues", "associate")

/** The map being built, by `this`. */
private val ON_THIS_MAP = regex("""\bthis(?:@buildMap)?(?![\p{L}\p{Nd}_@])""")

/** What puts a value into the map being built, by its key. */
private val PUTS = setOf("put", "set")

/** What may write to the map in a way that is not read: a reference to `put`, `getOrPut`, `associateTo(this)`. */
private val WRITES_OTHERWISE =
    regex("""::|(?<![\p{L}\p{Nd}_])(?:putIfAbsent|getOrPut|compute\w*|merge|plusAssign|replace\w*|[a-z]\w*To)\s*[({]""")

/** A call that starts a statement, `addToken()`, which may be a function on the map. */
private val STARTS_WITH_CALL = regex("""(?:^|[{};\n]|->)[ \t]*([\p{L}_][\p{L}\p{Nd}_]*)\s*[({]""")
private val WRITES_NOTHING = setOf("if", "for", "while", "when", "else", "do", "println", "print", "require", "check", "repeat")

private val PAIRED_BY_CALL = regex("""\.\s*to\s*\(""")

private const val MAP_DEPTH = 6

/** Reads the maps and pairs of [src]. */
internal class ExpressionMaps(
    private val src: String,
) {
    private val code = fileFacts(src).code
    private val reader = fileFacts(src).reader
    private val types = fileFacts(src).types

    /** The source with a blank for each character of a comment, so a quote there is none. */
    private val bare = fileFacts(src).withoutComments

    /** What each `val` that holds a map gave when it was read, by where that starts: its values are told of once. */
    private val held = HashMap<Int, Boolean>()

    /** The call that ends what is written in [at], its type arguments left out: `mapOf<String, String>("X" to id)`. */
    private fun call(at: Span): Call? {
        val t = bare.substring(at.start, at.end)
        val d = depths(t)
        val k = t.indices.lastOrNull { t[it] == '<' && d[it] == 0 && types[at.start + it] > at.start + it }
        if (k != null) {
            val untyped = lastCall(t.removeRange(k, types[at.start + k] + 1 - at.start))
            if (untyped != null && (untyped.receiver?.length ?: 0) <= k) return untyped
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
        val t = bare.substring(at.start, at.end)
        if (depth > MAP_DEPTH) return null
        if (self != null && (t == self || t == "this.$self")) return emptyList()
        val branches = templateValues(t).map { it.text.trim() }
        if (branches.size > 1 || branches.first() != t) return each(branches, at, named, self, depth)
        // `+` binds before `to`: `"X" to a + b` is one pair.
        pair(at.start, at.end)?.let { return listOf(ExpressionPlace(it.value.start, it.value.end, named)) }
        val parts = splitTop(t, "+").map { it.trim() }
        if (parts.size > 1 && parts.none { it.isEmpty() }) return each(parts, at, named, self, depth)
        if (KOTLIN_NAME.matchEntire(t) != null) {
            val set = declarationOf(src, t, at.start)?.takeUnless { it.mutable }?.setTo ?: return null
            held[set.start]?.let { read -> return if (read) emptyList() else null }
            // One that can be given more after it is made is not read where it is made.
            val holdsMore = HOLDS_MORE.containsMatchIn(src.substring(set.start, maxOf(set.start, set.end)))
            return (if (holdsMore) null else values(set.start, set.end, named, null, depth + 1)).also { held[set.start] = it != null }
        }
        // `headerExprs - "X"` leaves the others as they are.
        val less = splitTop(t, "-")
        if (less.size > 1) return values(at.start, at.start + less[0].length, named, self, depth + 1)
        val call = call(at) ?: return null
        if (call.receiver == null && callsFileFunction(src, call.name, at.start)) return null
        val lambda = call.lambda
        val opens = at.end - 2 - (lambda?.length ?: 0)

        fun ofReceiver() = values(at.start, at.start + call.receiver!!.length, named, self, depth + 1)

        fun gives() = reader.lambdaGives(opens, call.name, named)

        if (call.receiver == null) {
            return when {
                call.name in EMPTY_MAPS -> {
                    emptyList()
                }

                call.name == "buildMap" && lambda != null -> {
                    built(opens + 1, at.end - 1, named, depth)
                }

                call.name == "run" && lambda != null -> {
                    all(gives().map { Span(it.start, it.end) }) {
                        values(
                            it.start,
                            it.end,
                            named,
                            self,
                            depth + 1,
                        )
                    }
                }

                call.name in MAKES_MAP && lambda == null -> {
                    arguments(at).flatMap { given(it, named, depth) }
                }

                call.name in LISTS_PAIRS && lambda == null -> {
                    all(arguments(at)) { ofPair(it, named) }
                }

                else -> {
                    null
                }
            }
        }
        return when {
            lambda != null && call.args.isBlank() && call.name in KEEP_BY_LAMBDA -> {
                // `mutableMapOf(...).also { it["X"] = id }` is given more there.
                if (call.name == "also" && HOLDS_MORE.containsMatchIn(call.receiver)) null else ofReceiver()
            }

            lambda == null && call.args.isBlank() && call.name in KEEP_VALUES -> {
                ofReceiver()
            }

            lambda == null && call.name == "minus" -> {
                ofReceiver()
            }

            lambda == null && call.name == "plus" -> {
                ofReceiver()?.let { on -> arguments(at).singleOrNull()?.let { on + given(it, named, depth) } }
            }

            // `names.associateWith { signal(it) }`: what the lambda gives for each.
            lambda != null && call.args.isBlank() && call.name in GIVES_VALUES -> {
                if (call.name == "associate") gives().flatMap { given(Span(it.start, it.end), named, depth) } else gives()
            }

            lambda != null && call.args.isBlank() && call.name == "map" -> {
                all(gives().map { Span(it.start, it.end) }) { ofPair(it, named) }
            }

            else -> {
                null
            }
        }
    }

    /** What [read] gives of each of [parts], null where there are none or one of them is not read. */
    private fun all(
        parts: List<Span>,
        read: (Span) -> List<ExpressionPlace>?,
    ): List<ExpressionPlace>? = parts.map { read(it) ?: return null }.takeIf { it.isNotEmpty() }?.flatten()

    private fun ofPair(
        at: Span,
        named: String,
    ): List<ExpressionPlace>? = pair(at.start, at.end)?.let { listOf(ExpressionPlace(it.value.start, it.value.end, named)) }

    /**
     * What the name in the given [place] of a destructuring is set to, where the whole, [set], is a pair or a list written there:
     * `signal("b")` of `val (a, b) = signal("a") to signal("b")`.
     */
    fun component(
        set: Span,
        place: Int,
    ): ValueText? {
        val at = trimmed(set.start, set.end) ?: return null
        val t = bare.substring(at.start, at.end)
        // `p ?: x to y` may be either side's.
        if (templateValues(t).singleOrNull()?.text?.trim() != t) return null
        val pair = pair(at.start, at.end)
        val part =
            if (pair != null) {
                listOf(pair.key, pair.value).getOrNull(place)
            } else {
                val call = call(at)?.takeIf { it.receiver == null && it.lambda == null && it.name in MAKES_PARTS } ?: return null
                if (splitTop(t, "+").size > 1 || callsFileFunction(src, call.name, at.start) || fileFacts(src).declaresPair) return null
                val parts = arguments(at).take(place + 1)
                // What a spread holds takes any number of places.
                parts.getOrNull(place)?.takeIf { parts.none { p -> src[p.start] == '*' } }
            } ?: return null
        return trimmed(part.start, part.end)?.let { ValueText(bare.substring(it.start, it.end), it.start, it.end) }
    }

    /** The pairs from [start] to [end]: one, or those a `mapOf` is given. */
    fun pairs(
        start: Int,
        end: Int,
    ): List<WrittenPair> {
        val at = trimmed(start, end) ?: return emptyList()
        pair(at.start, at.end)?.let { return listOf(it) }
        val call = call(at) ?: return emptyList()
        if (call.receiver != null || call.name !in MAKES_MAP || call.lambda != null) return emptyList()
        return arguments(at).mapNotNull { pair(it.start, it.end) }
    }

    /** `"X" to value` or `Pair("X", value)`. */
    private fun pair(
        start: Int,
        end: Int,
    ): WrittenPair? {
        val at = trimmed(start, end) ?: return null
        val t = bare.substring(at.start, at.end)
        if (templateValues(t).size > 1) return null
        if (t.endsWith(")") && PAIRED_BY_CALL.containsMatchIn(t)) {
            val call = call(at)
            if (call?.name == "to" && call.receiver != null && call.lambda == null) {
                return WrittenPair(Span(at.start, at.start + call.receiver.length), arguments(at).singleOrNull() ?: return null)
            }
        }
        if (t.startsWith("Pair") && !fileFacts(src).declaresPair &&
            call(at)?.let { it.name == "Pair" && it.receiver == null && it.lambda == null } == true
        ) {
            val (key, value) = arguments(at).takeIf { it.size == 2 } ?: return null
            return WrittenPair(key, value)
        }
        // A key may hold the word too, `"go to x" to id`.
        val after = (if (isStringStart(src, at.start)) readKotlinStringAt(src, at.start)?.end else null) ?: at.start
        if (after > at.end) return null
        val head = KEY_BEFORE.find(bare.substring(after, at.end)) ?: return null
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
            val k = bare.indexOf(text, from).takeIf { it >= 0 && it + text.length <= at.end } ?: return null
            from = k + text.length
            if (text == "null") continue
            val inside = values(k, from, named, self, depth + 1)
            if (inside != null) read = true
            out += inside ?: listOf(ExpressionPlace(k, from, named))
        }
        return out.takeIf { read }
    }

    /**
     * The values the lambda of a `buildMap`, from [start] to [end], puts in; null where it may be given one in a way that is not
     * read, by a function on the map or through `this`.
     */
    private fun built(
        start: Int,
        end: Int,
        named: String,
        depth: Int,
    ): List<ExpressionPlace>? {
        val body = bare.substring(start, end)
        val mask = code.copyOfRange(start, end)
        val rest = StringBuilder(body)
        for (k in body.indices) if (!mask[k]) rest[k] = ' '
        val out = ArrayList<ExpressionPlace>()

        // What is read is no more looked at.
        fun read(
            from: Int,
            to: Int,
        ) {
            for (k in from until to) rest[k] = ';'
        }
        var past = 0
        for (site in findCallSites(body, PUTS + "putAll", KotlinLex(emptyList(), mask))) {
            // `put("X", set("open", true))`: the DSL's own, in what the map is given.
            if (site.nameStart < past) continue
            var from = site.nameStart
            val before = codeBefore(body, mask, from)
            if (body.getOrNull(before) == '.') {
                val on = ON_THIS_MAP.findAll(body.substring(maxOf(0, before - RECEIVER_REACH), before)).lastOrNull()
                val at = on?.let { maxOf(0, before - RECEIVER_REACH) + it.range.first }
                // Another map's.
                if (at == null || body.substring(at + on.value.length, before).isNotBlank()) continue
                from = at
            }
            past = site.closeParen
            val all = site.name == "putAll"
            val arg =
                (if (all) site.named("from") ?: site.positional.singleOrNull() else site.named("value") ?: site.positional.getOrNull(1))
                    ?: return null
            val at = Span(start + arg.start, start + arg.end)
            out += if (all) given(at, named, depth) else listOf(ExpressionPlace(at.start, at.end, named))
            read(from, site.closeParen + 1)
        }
        for (m in ON_THIS_MAP.findAll(body)) {
            if (rest[m.range.first] != body[m.range.first]) continue
            val open = pastWhiteSpace(body, m.range.last + 1).takeIf { body.getOrNull(it) == '[' } ?: return null
            val close = matching(body, mask, open).takeIf { it >= 0 } ?: return null
            val equals = pastWhiteSpace(body, close + 1)
            if (body.getOrNull(equals) != '=' || body.getOrNull(equals + 1) == '=') return null
            val value = reader.value(start + equals + 1, named).firstOrNull() ?: return null
            out += value
            read(m.range.first, minOf(value.end - start, body.length))
        }
        if (WRITES_OTHERWISE.containsMatchIn(rest)) return null
        if (STARTS_WITH_CALL.findAll(rest).any { it.groupValues[1] !in WRITES_NOTHING }) return null
        return out.sortedBy { it.start }
    }

    /** The arguments of the call that ends [at]. */
    private fun arguments(at: Span): List<Span> {
        val open = matching(src, code, at.end - 1)
        if (open < at.start) return emptyList()
        return parseArgs(src, open, code) { fileFacts(src).types }?.args.orEmpty().map { Span(it.start, it.end) }
    }

    /** What is written from [start] to [end] without the comments and the brackets around it. */
    private fun trimmed(
        start: Int,
        end: Int,
    ): Span? {
        var from = skipTrivia(src, start, end)
        if (from >= end) return null
        var to = uncommented(src, Arg(from, end, null, src.substring(from, end), null)).end
        while (src[from] == '(' && code[from] && matching(src, code, from) == to - 1) {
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

/** The longest value `attributes +=` is read of: brackets left open would each be read to the end of the file. */
private const val ADDED_REACH = 20_000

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
    val maps = ExpressionMaps(src)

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
        for (v in reader.value(m.range.last + 1, "")) {
            if (v.end - v.start < ADDED_REACH && reader.closes(v)) maps.pairs(v.start, v.end).forEach { add(it.key, it.value) }
        }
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
