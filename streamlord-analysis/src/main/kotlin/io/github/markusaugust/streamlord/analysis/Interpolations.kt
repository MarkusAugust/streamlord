package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.regex

/*
 * The pieces of the interpolation judgement that are about Kotlin rather than about Datastar:
 * which values are joined into an HTML string, which of them the analysis can see are safe or
 * are markup themselves, what the text looks like once `trimMargin` has run, and the rewrite to
 * `interpolate`. Where a placeholder lands is core's `valueLandings`.
 */

// A trim call, read to its end where it has no argument or a margin written as a literal, by position or by name.
private val TRIM = regex("""\s*\.\s*trim(Indent|Margin)\s*\((\s*(?:$MARGIN_ARGUMENT)?\))?""")
internal val KOTLIN_NAME = regex("""[\p{L}_][\p{L}\p{Nd}_]*""")
internal val LITERAL = regex("""(?:-?\d[\d_]*(?:\.\d+)?[LlFfDd]?|true|false|null)""")
internal val STRING_LITERAL = regex(""""(?:[^"\\$]|\\.)*"""")

internal val UNSIGNED_SUFFIX = regex("""[uU][lL]?$""")
private val WORD_CHAR = regex("""[\p{L}\p{Nd}_]""")

/** An expression as a message quotes it: on one line, and cut short past 30 characters. */
internal fun shortened(text: String): String {
    val e = text.trim().replace(SPACES, " ")
    return if (e.length <= 30) e else e.substring(0, 29) + "…"
}

internal val SPACES = regex("""\s+""")

/**
 * How many dollars open the template, as its own literal has it: literals joined with `+` each
 * have their own prefix, so the string they make says nothing of it. None for a value joined with `+`.
 */
internal val Interpolation.dollars: Int
    get() =
        when (kind) {
            InterpolationKind.SIMPLE -> end - start - text.length
            InterpolationKind.BRACED -> end - start - text.length - 2
            InterpolationKind.OPERAND -> 0
        }

/** How a placeholder is named in a message, as it is written: `$name`, `${expr}` shortened, or an operand of `+` as the value it is. */
internal fun valueShown(ip: Interpolation): String {
    if (ip.kind == InterpolationKind.SIMPLE) return "$".repeat(ip.dollars) + ip.text
    if (ip.unread) return "the joined value"
    if (ip.kind == InterpolationKind.OPERAND) return "the value `${shortened(ip.text)}`"
    return "$".repeat(ip.dollars) + "{" + shortened(ip.text) + "}"
}

/** Whether the literal [ip] is written in is a raw one: the literals of a `+` chain may differ. */
internal fun KotlinString.rawAt(ip: Interpolation): Boolean = literals.firstOrNull { ip.start >= it.start && ip.end <= it.end }?.raw ?: raw

/**
 * The string's text as `trimMargin` leaves it for the markup checks: each margin marker at the
 * start of a line becomes a space, so nothing moves and the map still holds. In a `+` chain each
 * literal is trimmed by the call after it alone, as Kotlin binds it.
 */
internal fun markupView(
    src: String,
    s: KotlinString,
): String {
    val literals = s.literals.ifEmpty { listOf(s) }
    val margins = literals.map { trimAfter(src, it)?.margin ?: marginAround(src, it).orEmpty() }
    if (margins.all { it.isEmpty() }) return s.text
    val out = StringBuilder()
    // The literal the text at [i] is written in, by the source it maps to: each starts a first line of its own.
    var part = -1
    var lineStart = true
    var i = 0
    while (i < s.text.length) {
        while (part + 1 < literals.size && s.map[i] >= literals[part + 1].contentStart) {
            part++
            lineStart = true
        }
        val marker = if (part >= 0 && s.map[i] < literals[part].contentEnd) margins[part] else ""
        val c = s.text[i]
        if (lineStart && c != ' ' && c != '\t') {
            lineStart = false
            if (marker.isNotEmpty() && s.text.startsWith(marker, i)) {
                out.append(" ".repeat(marker.length))
                i += marker.length
                continue
            }
        }
        if (c == '\n') lineStart = true
        out.append(c)
        i++
    }
    return out.toString()
}

/**
 * The trim call after a literal: [text] as it is written, null where its argument is no literal,
 * which nothing here reads; [margin] is what `trimMargin` strips, and null for `trimIndent`.
 */
internal class Trim(
    val text: String?,
    val margin: String?,
)

/** The trim call that follows the literal, or null where none does: one after a `+` chain is its last literal's, and none of the chain's. */
internal fun trimAfter(
    src: String,
    s: KotlinString,
): Trim? {
    if (s.literals.isNotEmpty()) return null
    return trimAt(src, s.end)
}

/** What a trim call after brackets around the literal alone strips from it: `("""…""").trimMargin("#")`. */
private fun marginAround(
    src: String,
    s: KotlinString,
): String? {
    var start = s.start
    var end = s.end
    while (true) {
        val open = (start - 1 downTo 0).firstOrNull { !src[it].isWhitespace() } ?: -1
        val close = (end until src.length).firstOrNull { !src[it].isWhitespace() } ?: src.length
        if (open < 0 || src[open] != '(' || close == src.length || src[close] != ')') break
        // A bracket after `//` on its line is in a comment; on the line of what it wraps it cannot be.
        val ownLine = (open + 1 until start).none { src[it] == '\n' }
        if (!ownLine && "//" in src.substring(src.lastIndexOf('\n', open) + 1, open)) break
        start = open
        end = close + 1
    }
    if (start == s.start) return null
    val trim = trimAt(src, end) ?: return null
    return trim.margin.takeIf { groups(src, start) }
}

// Brackets after a name, a call, an index, type arguments, a lambda, `!!`, a string or a comment are taken
// for a call's own, and what the call returns is trimmed. Of names only `return` and `else` come before
// brackets that group, and of `>` only `->`.
private fun groups(
    src: String,
    open: Int,
): Boolean {
    val before = (open - 1 downTo 0).firstOrNull { !src[it].isWhitespace() } ?: return true
    if (src[before] == '>' && before > 0 && src[before - 1] == '-') return true
    if (src[before].isLetterOrDigit() || src[before] == '_') {
        val from = (before downTo 0).firstOrNull { !src[it].isLetterOrDigit() && src[it] != '_' }?.plus(1) ?: 0
        return src.substring(from, before + 1) in GROUPING_WORDS
    }
    return src[before] !in "`)]>}!\"/"
}

private val GROUPING_WORDS = setOf("return", "else")

private fun trimAt(
    src: String,
    at: Int,
): Trim? {
    val call = TRIM.matchAt(src, at) ?: return null
    if (call.groups[2] == null) return Trim(null, null)
    return Trim(call.value, if (call.groupValues[1] == "Margin") call.groups[3]?.value ?: "|" else null)
}

/** Every literal the lexer found, and those inside their templates. */
internal fun withNested(strings: List<KotlinString>): List<KotlinString> {
    val out = ArrayList<KotlinString>()

    fun visit(s: KotlinString) {
        out += s
        for (n in s.nested) visit(n)
    }
    for (s in strings) visit(s)
    return out
}

/**
 * A braced template whose every result is a literal the author wrote: `${if (n == 1) "error"
 * else "errors"}`, a number, `true`. Its value is markup the source spells out.
 */
internal fun literalOnly(expr: String): Boolean = templateValues(expr).all { LITERAL.matchEntire(it.text) != null || plainString(it.text) }

internal val QUOTE_OPENING = regex("""^\$*"""")

/** [t] read as one whole string literal, its templates and all, or null when it is anything more or less. */
internal fun stringLiteral(t: String): KotlinString? {
    if (!QUOTE_OPENING.containsMatchIn(t)) return null
    return readKotlinStringAt(t, 0)?.takeIf { !it.unterminated && it.end == t.length }
}

/** Whether [t] is one string literal without a template: `"x"`, and `"$"` too, whose dollar opens none. */
internal fun plainString(t: String): Boolean = STRING_LITERAL.matchEntire(t) != null || plainText(t) != null

/** The text of [t] where it is one string literal without a template, as Kotlin reads it; null for anything else. */
internal fun plainText(t: String): String? = stringLiteral(t)?.takeIf { it.interpolations.isEmpty() }?.text

private fun wordAt(
    e: String,
    at: Int,
    w: String,
): Boolean =
    e.startsWith(w, at) &&
        WORD_CHAR.matchEntire(e.getOrNull(at - 1)?.toString() ?: "") == null &&
        WORD_CHAR.matchEntire(e.getOrNull(at + w.length)?.toString() ?: "") == null

/** Just past the string or character literal that opens at [at], templates and all. */
internal fun literalEnd(
    e: String,
    at: Int,
): Int {
    if (e[at] == '\'') {
        val close = e.indexOf('\'', at + (if (e.getOrNull(at + 1) == '\\') 3 else 2))
        return if (close < 0) e.length else close + 1
    }
    val raw = e.startsWith("\"\"\"", at)
    var j = at + (if (raw) 3 else 1)
    while (j < e.length) {
        if (!raw && e[j] == '\\') {
            j += 2
        } else if (e.startsWith("\${", j)) {
            var depth = 1
            j += 2
            while (j < e.length && depth > 0) {
                if (e[j] == '"' || e[j] == '\'') {
                    j = literalEnd(e, j)
                    continue
                }
                // A brace or a quote in a comment of the template's code is neither.
                if (e.startsWith("//", j) || e.startsWith("/*", j)) {
                    j = commentEnd(e, j)
                    continue
                }
                if (e[j] == '{') {
                    depth++
                } else if (e[j] == '}') {
                    depth--
                }
                j++
            }
        } else if (if (raw) e.startsWith("\"\"\"", j) else e[j] == '"') {
            return j + (if (raw) 3 else 1)
        } else {
            j++
        }
    }
    return e.length
}

/** How deep in brackets each character of [e] stands, a bracket counting as outside itself; -1 inside a literal. */
internal fun depths(e: String): IntArray {
    val out = IntArray(e.length) { -1 }
    var depth = 0
    var i = 0
    while (i < e.length) {
        val c = e[i]
        if (c == '"' || c == '\'') {
            i = literalEnd(e, i)
            continue
        }
        if (c == ')' || c == ']' || c == '}') depth--
        out[i] = depth
        if (c == '(' || c == '[' || c == '{') depth++
        i++
    }
    return out
}

/** Just past the bracket that closes the one at [open], or -1. */
internal fun closing(
    e: String,
    d: IntArray,
    open: Int,
): Int {
    for (k in open + 1 until e.length) if (d[k] == d[open] && e[k] in ")]}") return k + 1
    return -1
}

/** A call that makes a list, a set or an array of the values it is given. */
private val COLLECTION_CALL =
    regex(
        """(?<![\p{L}\p{Nd}_.])""" +
            """(?:listOf|mutableListOf|arrayListOf|setOf|mutableSetOf|arrayOf|(?:int|long|short|byte|double|float|boolean|char)ArrayOf)""" +
            """\s*(?:<[^()]*>)?\s*\(""",
    )

/** The elements of [text] when it is one call that makes a list, a set or an array of them, `listOf(a, b)`; null otherwise. */
internal fun collectionElements(text: String): List<String>? {
    val t = text.trim()
    val open = (COLLECTION_CALL.matchAt(t, 0) ?: return null).range.last
    if (closing(t, depths(t), open) != t.length) return null
    return splitTop(t.substring(open + 1, t.length - 1), ",").map { it.trim() }.filter { it.isNotEmpty() }
}

/** A branch as the value it gives: a block of one expression is that expression. */
private fun unblock(v: String): String {
    val t = v.trim()
    return if (t.startsWith("{") && closing(t, depths(t), 0) == t.length) t.substring(1, t.length - 1).trim() else t
}

/**
 * The values an `if` or a `when` can result in, as written, a branch that is itself one read in
 * turn: `if (b) "x" else q` gives `"x"` and `q`. Null when the expression is neither, or one this
 * reading cannot take apart.
 */
internal fun branches(expr: String): List<String>? {
    val e = expr.trim()
    val d = depths(e)

    fun expand(v: String): List<String> {
        val t = unblock(v)
        return branches(t) ?: listOf(t)
    }

    fun skipSpace(from: Int): Int {
        var k = from
        while (k < e.length && e[k].isWhitespace()) k++
        return k
    }
    if (wordAt(e, 0, "if")) {
        val open = skipSpace(2)
        if (e.getOrNull(open) != '(') return null
        val close = closing(e, d, open)
        if (close < 0) return null
        for (k in close until e.length) {
            if (d[k] == 0 && wordAt(e, k, "else")) return expand(e.substring(close, k)) + expand(e.substring(k + 4))
        }
        return null
    }
    if (wordAt(e, 0, "when")) {
        var open = skipSpace(4)
        if (e.getOrNull(open) == '(') {
            open = closing(e, d, open)
            if (open < 0) return null
            open = skipSpace(open)
        }
        if (e.getOrNull(open) != '{' || closing(e, d, open) != e.length) return null
        // The branches are found in the code, comments blank; their values are taken as written.
        val code = withoutComments(e, lexKotlin(e).comments)
        val values = ArrayList<String>()
        var entry = open + 1
        var arrow = -1
        var k = open + 1
        while (k < e.length) {
            if (d[k] == 1 && arrow < 0 && code.startsWith("->", k)) {
                arrow = k
                k += 2
                continue
            }
            // A branch goes on past a line break that does not end its expression: after its arrow, an operator or an if's head.
            val ends = d[k] == 1 && (code[k] == ';' || (code[k] == '\n' && !(arrow >= 0 && branchGoesOn(code, arrow + 2, k))))
            if (k == e.length - 1 || ends) {
                if (arrow >= 0) {
                    values += expand(e.substring(arrow + 2, k))
                } else if (code.substring(entry, k).isNotBlank()) {
                    return null
                }
                arrow = -1
                entry = k + 1
            }
            k++
        }
        return values.takeIf { it.isNotEmpty() }
    }
    return null
}

/** Whether the `when` branch of [code] from [from] goes on past the line break at [at], as [goesOn] reads a line break. */
private fun branchGoesOn(
    code: String,
    from: Int,
    at: Int,
): Boolean {
    var next = at + 1
    while (next < code.length && code[next].isWhitespace()) next++
    return goesOn(code.substring(from, at).trim(), code.substring(next, minOf(code.length, next + LOOK_PAST)))
}

/** How much of the code past a line break [branchGoesOn] reads: enough for an operator or `else ->`. */
private const val LOOK_PAST = 80

/**
 * The `+` chain the literal [first] stands in, read as one string: each literal's text, and a placeholder
 * for each value joined to them, mapped back to the source. The values are read as Kotlin has
 * them ([Operands]): what is joined before the first literal is one value, a chain in brackets
 * that starts with a literal is read through, and an `if` goes on to the end of the expression.
 * A call or an index after a literal is passed over and noted ([KotlinString.called]), and so is
 * anything joined that could not be read as a value ([KotlinString.unread]). Null when the
 * literal is joined to nothing. [mask] is the lexer's: `false` inside literals and comments.
 */
internal fun chainFrom(
    src: String,
    first: KotlinString,
    mask: BooleanArray,
): KotlinString? {
    val read = Operands(src, mask)
    val text = StringBuilder()
    val map = ArrayList<Int>()
    val interpolations = ArrayList<Interpolation>()
    val literals = ArrayList<KotlinString>()
    var called = false
    var unread = false
    // Where the last part read ends, and where its text does: a literal's before its closing quotes.
    var end = 0
    var contentEnd = 0

    fun value(
        start: Int,
        to: Int,
        whole: Boolean = true,
    ) {
        interpolations += Interpolation(start, to, InterpolationKind.OPERAND, src.substring(start, to), text.length, !whole)
        repeat(PLACEHOLDER.length) { map += start }
        text.append(PLACEHOLDER)
        end = to
        contentEnd = to
    }

    // The literal and what is joined after it, up to [newlines]: whether a line break ends nothing, as inside brackets.
    fun parts(
        literal: KotlinString,
        newlines: () -> Boolean,
    ) {
        var lit = literal
        while (true) {
            for (ip in lit.interpolations) interpolations += ip.copy(decodedStart = ip.decodedStart + text.length)
            for (c in lit.text.indices) map += lit.map[c]
            text.append(lit.text)
            // A list joined with literals is read from them.
            literals += lit.literals.ifEmpty { listOf(lit) }
            end = lit.end
            contentEnd = lit.contentEnd
            // The calls and indexes after a literal, `.trim()`, `[0]`, `!!`, are that literal's alone.
            var i = read.postfixEnd(end, false)
            if (i != end) called = true
            while (true) {
                var plus = read.skip(i, false)
                if (src.getOrNull(plus).let { it == '\n' || it == '\r' } && newlines()) plus = read.skip(i, true)
                if (!plusAt(src, plus)) return
                val k = read.skip(plus + 1, true)
                if (isStringStart(src, k)) {
                    lit = readKotlinStringAt(src, k)?.takeIf { !it.unterminated } ?: return
                    break
                }
                val close = if (src.getOrNull(k) == '(') read.matching(k) else -1
                val inner = read.skip(k + 1, true)
                val opens = close > 0 && isStringStart(src, inner)
                val group = if (opens) readKotlinStringAt(src, inner)?.takeIf { !it.unterminated } else null
                if (group != null) {
                    // Brackets around a chain that starts with a literal join nothing differently.
                    parts(group) { true }
                    if (read.skip(end, true) != close) unread = true
                    end = close + 1
                    contentEnd = end
                    i = read.postfixEnd(end, true)
                    if (i != end) called = true
                    continue
                }
                val term = read.termEnd(k, false)
                if (term < 0) {
                    // An `if` goes on to the end of the expression; so does what could not be read, which is warned of whole.
                    val rest = read.expressionEnd(k, newlines())
                    val known = rest <= k || read.word(k) == "if"
                    if (rest > k) value(k, if (known) rest else minOf(rest, read.certainEnd(k)), known)
                    if (!known) {
                        unread = true
                        end = rest
                        contentEnd = rest
                    }
                    return
                }
                value(k, term)
                i = term
            }
        }
    }
    val leading = read.leading(first.start)
    // What could not be read is marked where it is certainly the value's: where it ends.
    val from = leading?.let { if (it.read || it.end <= it.start) it.start else maxOf(it.start, read.certainStart(it.end)) }
    if (leading != null && leading.end > leading.start) value(from!!, leading.end, leading.read)
    if (leading != null && !leading.read) unread = true
    val inBrackets by lazy(LazyThreadSafetyMode.NONE) { read.inBrackets(first.start) }
    parts(first) { inBrackets }
    if (leading == null && end == first.end) return null
    map += contentEnd
    return KotlinString(
        start = if (leading != null && leading.end > leading.start) from!! else first.start,
        end = end,
        raw = first.raw,
        dollars = 1,
        contentStart = first.contentStart,
        contentEnd = contentEnd,
        text = text.toString(),
        map = map.toIntArray(),
        interpolations = interpolations,
        unterminated = false,
        nested = literals.flatMap { it.nested },
        literals = literals,
        called = called,
        unread = unread,
    )
}

/** The parameters of `joinToString` that a literal is read for, in their order: what goes between, before and after. */
private val JOIN_PARAMETERS = listOf("separator", "prefix", "postfix")

/**
 * `listOf(a, b).joinToString(separator, prefix, postfix)` from [from], read as one string: the prefix, each value with
 * the separator between, the postfix, as a `+` chain of them is read ([chainFrom]), each value a placeholder and each
 * literal among them its text. Read only where each value is marked with `+`, a name or a literal, and the separator, the
 * prefix and the postfix are literals or left to their defaults; null for anything else, a transform or a limit among
 * them. [mask] marks the file's code.
 */
internal fun joinedString(
    src: String,
    from: Int,
    mask: BooleanArray,
): KotlinString? {
    val read = Operands(src, mask)
    // A list a `val` holds is read where the val is set to it, `val l = listOf(+name); l.joinToString()`: a list nothing can change.
    val holder = KOTLIN_NAME.matchAt(src, from)?.takeIf { COLLECTION_CALL.matchAt(src, from) == null }
    val held =
        holder?.let { h ->
            declarationOf(src, h.value, from)?.takeUnless { it.mutable }?.setTo?.takeIf { read.word(it.start) == "listOf" } ?: return null
        }
    val open = COLLECTION_CALL.matchAt(src, held?.start ?: from)?.range?.last ?: return null
    val list = parseArgs(src, open, fileFacts(src).code) { fileFacts(src).types } ?: return null
    if (held != null && src.substring(list.closeParen + 1, held.end).isNotBlank()) return null
    val values = list.args.map { uncommented(src, it) }
    if (list.trailingLambda || values.isEmpty()) return null

    // A trim or a comment after a literal leaves it no value of its own.
    fun literalOf(a: Arg) = a.string?.takeIf { it.end == a.end && !it.unterminated }
    if (values.any { marked(it.text) == null && KOTLIN_NAME.matchEntire(it.text) == null && literalOf(it) == null }) return null
    val dot = read.skip(holder?.range?.last?.plus(1) ?: (list.closeParen + 1), true)
    val name = read.skip(dot + 1, true)
    if (src.getOrNull(dot) != '.' || read.word(name) != "joinToString") return null
    val paren = read.skip(name + "joinToString".length, false)
    if (src.getOrNull(paren) != '(') return null
    val args = parseArgs(src, paren, fileFacts(src).code) { fileFacts(src).types } ?: return null
    if (args.trailingLambda || args.args.size > JOIN_PARAMETERS.size) return null
    val given = HashMap<String, KotlinString>()
    for ((k, a) in args.args.withIndex()) {
        val parameter = a.named ?: JOIN_PARAMETERS[k]
        if (parameter !in JOIN_PARAMETERS || parameter in given) return null
        given[parameter] = literalOf(a) ?: return null
    }
    // The separator is written once for each value after the first: a template in it would be filled in each time.
    val separator = given["separator"]
    if (separator != null && separator.interpolations.isNotEmpty() && values.size > 1) return null
    val text = StringBuilder()
    val map = ArrayList<Int>()
    val interpolations = ArrayList<Interpolation>()

    fun literal(l: KotlinString) {
        for (ip in l.interpolations) interpolations += ip.copy(decodedStart = ip.decodedStart + text.length)
        for (c in l.text.indices) map += l.map[c]
        text.append(l.text)
    }
    given["prefix"]?.let { literal(it) }
    for ((k, v) in values.withIndex()) {
        if (k > 0) {
            if (separator != null) {
                literal(separator)
            } else {
                repeat(DEFAULT_SEPARATOR.length) { map += name }
                text.append(DEFAULT_SEPARATOR)
            }
        }
        val element = literalOf(v)
        if (element != null) {
            literal(element)
        } else {
            interpolations += Interpolation(v.start, v.end, InterpolationKind.OPERAND, v.text, text.length)
            repeat(PLACEHOLDER.length) { map += v.start }
            text.append(PLACEHOLDER)
        }
    }
    given["postfix"]?.let { literal(it) }
    map += args.closeParen
    val literals = values.mapNotNull { literalOf(it) } + args.args.mapNotNull { it.string }
    return KotlinString(
        start = from,
        end = args.closeParen + 1,
        raw = false,
        dollars = 1,
        contentStart = from,
        contentEnd = args.closeParen,
        text = text.toString(),
        map = map.toIntArray(),
        interpolations = interpolations,
        unterminated = false,
        nested = literals.flatMap { it.nested },
        literals = literals,
    )
}

/** A name `joinToString` is called on, `l.joinToString(`, where it starts. */
private val JOINED_NAME = regex("""(?<![\p{L}\p{Nd}_.])[\p{L}_][\p{L}\p{Nd}_]*(?=\s*\.\s*joinToString\s*\()""")

/** Every [joinedString] of [src], where its collection's call stands in the code [mask] marks. */
internal fun joinedStrings(
    src: String,
    mask: BooleanArray,
): List<KotlinString> =
    (COLLECTION_CALL.findAll(src) + JOINED_NAME.findAll(src))
        .mapNotNull { m ->
            m.range.first
                .takeIf { mask[it] }
                ?.let { joinedString(src, it, mask) }
        }.toList()

/**
 * [s] with each template or value of it that is a [joinedString] written out in place: its text, and its values where
 * they land in it. The literals of those are among [KotlinString.literals]. [mask] marks the file's code.
 */
internal fun withJoined(
    src: String,
    s: KotlinString,
    mask: BooleanArray,
): KotlinString {
    val joined =
        s.interpolations.associateWith { ip ->
            if (ip.kind == InterpolationKind.SIMPLE || ip.unread) return@associateWith null
            codeSpan(src, ip, ip.text.trim())?.let { c -> joinedString(src, c.first, mask)?.takeIf { it.end == c.last + 1 } }
        }
    if (joined.values.all { it == null }) return s
    val text = StringBuilder()
    val map = ArrayList<Int>()
    val interpolations = ArrayList<Interpolation>()
    var cut = 0
    for (ip in s.interpolations) {
        val j = joined[ip]
        for (c in cut until ip.decodedStart) map += s.map[c]
        text.append(s.text, cut, ip.decodedStart)
        if (j == null) {
            interpolations += ip.copy(decodedStart = text.length)
            for (c in ip.decodedStart until ip.decodedStart + PLACEHOLDER.length) map += s.map[c]
            text.append(PLACEHOLDER)
        } else {
            for (inner in j.interpolations) interpolations += inner.copy(decodedStart = inner.decodedStart + text.length)
            for (c in j.text.indices) map += j.map[c]
            text.append(j.text)
        }
        cut = ip.decodedStart + PLACEHOLDER.length
    }
    for (c in cut..s.text.length) map += s.map[c]
    text.append(s.text, cut, s.text.length)
    val inner = joined.values.filterNotNull()
    return s.copy(
        text = text.toString(),
        map = map.toIntArray(),
        interpolations = interpolations,
        nested = s.nested.filter { n -> inner.none { n.start in it.start until it.end } } + inner.flatMap { it.nested },
        literals = (s.literals.ifEmpty { listOf(s) }) + inner.flatMap { it.literals },
    )
}

/** What `joinToString` writes between two values where no separator is given. */
private const val DEFAULT_SEPARATOR = ", "

/** What a value handed to `interpolate` is, as far as the text shows: what core's `admits` decides by. */
internal enum class ArgKind { STRING, NUMBER, UNSIGNED, BOOLEAN, NULL, CHAR, TRUSTED, MARKUP }

internal val KOTLIN_NUMBER = regex("""-?(?:0[xX][0-9A-Fa-f_]+|0[bB][01_]+|\d[\d_]*(?:\.\d[\d_]*)?(?:[eE][+-]?\d+)?)[LlFfDdUu]*""")
internal val CHAR_LITERAL = regex("""'(?:[^'\\]|\\.[^']*)'""")

/** Whether [text] is one call to [name] whose argument list closes at its end: `Trusted(x)`, not `Trusted(x).html`. */
internal fun wholeCall(
    text: String,
    name: String,
): Boolean {
    if (!regex("""^$name\s*\(""").containsMatchIn(text) || !text.endsWith(")")) return false
    val mask = lexKotlin(text).mask
    var depth = 0
    for (i in text.indexOf('(') until text.length) {
        if (!mask[i]) continue
        if (text[i] == '(') {
            depth++
        } else if (text[i] == ')') {
            depth--
            if (depth == 0) return i == text.length - 1
        }
    }
    return false
}

/**
 * A literal formatted by Java's Formatter, `"<b>%s</b>".format(name)` or `String.format("<b>%s</b>", name)`: the literal, without a
 * template, and each argument after it with where it starts in the text read.
 */
internal class Formatted(
    val literal: KotlinString,
    val args: List<Pair<String, Int>>,
) {
    /** The argument each `%s` writes as text, with where the specifier stands in [literal]'s text; `%<s` writes the one before. */
    fun texts(): List<Pair<Int, Pair<String, Int>>> {
        var next = 0
        var last = -1
        return JAVA_FORMAT_SPECIFIER
            .findAll(literal.text)
            .mapNotNull { m ->
                val conversion = m.groupValues[3]
                if (conversion == "%" || conversion == "n") return@mapNotNull null
                last = if ('<' in m.groupValues[2]) last else m.groupValues[1].toIntOrNull()?.minus(1) ?: next++
                if (conversion == "s" || conversion == "S") args.getOrNull(last)?.let { m.range.first to it } else null
            }.toList()
    }
}

/** [text] read as a [Formatted] literal, or null where it is no such call. */
internal fun formatted(text: String): Formatted? {
    val call = lastCall(text)?.takeIf { it.name == "format" && it.lambda == null && it.receiver != null } ?: return null
    val open = text.length - 1 - call.args.length
    if (text.getOrNull(open - 1) != '(' || text.substring(open, text.length - 1) != call.args) return null
    var at = open
    val args =
        splitTop(call.args, ",").map { piece ->
            val value = piece.trim() to at + piece.length - piece.trimStart().length
            at += piece.length + 1
            value
        }
    val static = call.receiver!!.trim() == "String"
    val literal = stringLiteral(if (static) args.firstOrNull()?.first.orEmpty() else call.receiver.trim()) ?: return null
    if (literal.interpolations.isNotEmpty()) return null
    return Formatted(literal, if (static) args.drop(1) else args)
}

/** A specifier of Java's Formatter: its position where it names one, its flags, and its conversion. */
private val JAVA_FORMAT_SPECIFIER = regex("""%(?:(\d+)\$)?([-#+ 0,(<]*)\d*(?:\.\d+)?([a-zA-Z%])""")
