package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/** The most values a `var` is read with. */
internal const val VAR_VALUES = 20

private val WORD = regex("""[\p{L}_][\p{L}\p{Nd}_]*""")

/** A `var` declared with its type alone, `var e: String`, up to the end of its line. */
private val WITHOUT_VALUE = regex("""[\p{L}_][\p{L}\p{Nd}_]*[ \t]*:[ \t]*[\p{L}_][\p{L}\p{Nd}_.]*\??[ \t]*(?=[;\n])""")

private val DECLARES = setOf("val", "var", "fun")

/**
 * Reads what the local `var`s of a file are given. The text does not always say which of two of one name a line means, so a
 * `var` is read only where its name is nothing else as far as it is in sight: no parameter, loop's variable, member or other
 * local bears it, and it is written by `name = ` and `name += ` alone.
 */
internal class VarReader(
    private val facts: FileFacts,
) {
    private val text = facts.withoutComments

    fun read(): Map<Int, List<Span>> {
        val locals = facts.names.mapValues { (_, all) -> all.filter { it.mutable && it.start == it.at } }.filterValues { it.isNotEmpty() }
        if (locals.isEmpty()) return emptyMap()
        val places = HashMap<String, ArrayList<Int>>()
        for (m in WORD.findAll(text)) {
            // `"$e"` reads the name inside a text.
            val at = m.range.first
            val template = text.getOrNull(at - 1) == '$' && text.getOrNull(at - 2) != '\\'
            if ((facts.code[at] || template) && m.value in locals) places.getOrPut(m.value) { ArrayList() } += at
        }
        val out = HashMap<Int, List<Span>>()
        for ((name, all) in locals) {
            val declared =
                facts.names
                    .getValue(name)
                    .map { it.at }
                    .sorted()
            for (d in all) values(name, d, places[name].orEmpty(), declared)?.let { out[d.at] = it }
        }
        return out
    }

    private fun values(
        name: String,
        d: Declaration,
        places: List<Int>,
        declared: List<Int>,
    ): List<Span>? {
        // Another of the name in its sight.
        if (declared.getOrNull(firstAfter(declared, d.at)).let { it != null && it < d.end }) return null
        if (!text.startsWith(name, d.at)) return null
        val out = ArrayList<Span>()
        val first = d.assigned.firstOrNull { it.assignedAt < 0 }
        if (first != null) {
            out += first
        } else {
            // One the text does not show, a delegate's or after a type that is not read, is none that can be judged.
            val head = WITHOUT_VALUE.matchAt(text, d.at) ?: return null
            if (text.getOrNull(pastWhiteSpace(text, head.range.last + 1)).let { it == '=' || it == '.' } ||
                byAfter(head.range.last + 1)
            ) {
                return null
            }
        }
        for (i in firstAfter(places, d.at) until places.size) {
            val at = places[i]
            if (at >= d.end) break
            // `var e = e`: the one it is set from is another.
            if (first != null && at < first.end) return null
            when (val use = use(at, at + name.length)) {
                Use.READ -> {}

                Use.OTHER -> {
                    return null
                }

                else -> {
                    val from = pastWhiteSpace(text, at + name.length) + (if (use == Use.ADDED) 2 else 1)
                    out += d.assigned.firstOrNull { it.assignedAt == at }
                        ?: facts.reader
                            .value(from, name)
                            .firstOrNull()
                            ?.let { Span(it.start, it.end) }
                        ?: return null
                    if (out.size > VAR_VALUES) return null
                }
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private enum class Use { READ, SET, ADDED, OTHER }

    /** What the name from [at] to [end] is there for: [Use.OTHER] where it may be a declaration's, or be given what is not read. */
    private fun use(
        at: Int,
        end: Int,
    ): Use {
        var b = at - 1
        while (b >= 0 && text[b].isWhitespace()) b--
        val before = text.getOrNull(b)
        // A member of something else, or a name in a text.
        if (before == '.' || !facts.code[at]) return Use.READ
        val n = pastWhiteSpace(text, end)
        val next = text.getOrNull(n)
        val then = text.getOrNull(n + 1)
        val word = if (isWordPart(before)) text.substring(0, b + 1).takeLastWhile { isWordPart(it) } else ""
        val annotated = before == ')' || text.getOrNull(b - word.length) == '@'
        val steps = (next != null && next in "+-" && then == next) || (before != null && before in "+-" && text.getOrNull(b - 1) == before)
        return when {
            before == '`' || next == '`' || word in DECLARES || steps -> Use.OTHER

            (next == ':' && then != ':') || (next == '-' && then == '>') -> Use.OTHER

            // `for (e in names)`, or a test that reads it.
            text.startsWith("in", n) && !isWordPart(text.getOrNull(n + 2)) -> Use.OTHER

            // The parameter of a setter.
            before == '(' && text.startsWith("set", b - 3) -> Use.OTHER

            next == '=' && then != '=' -> if (text.getOrNull(facts.reader.openAround(at)) == '(') Use.READ else Use.SET

            next == '+' && then == '=' -> Use.ADDED

            next != null && next in "-*/%" && then == '=' -> Use.OTHER

            (next == ',' || next == ')') && annotated -> Use.OTHER

            next == ')' && setsPast(n) -> Use.OTHER

            else -> Use.READ
        }
    }

    /** Whether what follows the brackets that close from [at] on gives a value to what is in them: `(e) = text`. */
    private fun setsPast(at: Int): Boolean {
        var k = at
        while (text.getOrNull(k) == ')') k = pastWhiteSpace(text, k + 1)
        val c = text.getOrNull(k) ?: return false
        val then = text.getOrNull(k + 1)
        return (c == '=' && then != '=') || (c in "+-*/%" && then == '=') || (c in "+-" && then == c)
    }

    private fun byAfter(at: Int): Boolean =
        pastWhiteSpace(text, at).let { text.startsWith("by", it) && !isWordPart(text.getOrNull(it + 2)) }

    /** The place in [sorted] of the first that is past [at]. */
    private fun firstAfter(
        sorted: List<Int>,
        at: Int,
    ): Int = sorted.binarySearch(at + 1).let { if (it < 0) -it - 1 else it }
}
