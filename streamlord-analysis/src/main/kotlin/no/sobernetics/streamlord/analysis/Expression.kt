package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.client.CLIENT_SIGNAL
import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.client.ClientRewrite
import no.sobernetics.streamlord.core.client.ClientScript
import no.sobernetics.streamlord.core.client.Rewrite
import no.sobernetics.streamlord.core.client.Run
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.clientRewrite
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.ElementsGuard

/*
 * Validation of Datastar expressions. A Datastar expression is JavaScript in which `$name` is a
 * signal and `@name(` is an action. The client rewrites both with one pattern before it compiles
 * the text (see [clientRewrite]), so the syntax is judged on the rewritten text, and what the
 * pattern does differently from JavaScript, it is told about.
 */

private val SPACED_ACTION = regex("""@([A-Za-z_$][A-Za-z0-9_$]*)(\s+)\(""")
private val SIGNAL_PREFIX = regex("""\$([A-Za-z_][A-Za-z0-9_.]*)?$""")
private val ACTION_PREFIX = regex("""@([A-Za-z_][A-Za-z0-9_]*)?$""")

/** A `${` with a brace inside before it closes: what keeps the client's pattern from taking a template literal whole. */
private val BRACED_INTERPOLATION = regex("""\$\{[^{}]*\{""")

/**
 * Reads which single-, double- or backtick-quoted JavaScript string literal an offset is inside:
 * [at] gives its quote, or null. The code of a template literal's `${ }` is outside the quotes, as
 * Datastar reads it (engine.ts:545-556 in 1.0.5 rewrites the signals there), with strings, braces and
 * template literals of its own; the literal's text resumes at the brace that closes it. Offsets
 * asked in order are each read on from where the one before left off.
 */
internal class QuoteScan(
    private val text: String,
) {
    private var i = 0
    private var asked = 0
    private var quote: Char? = null

    // One entry per open `${` of a template literal, counting the braces opened in its code.
    private val braces = ArrayList<Int>()

    fun at(offset: Int): Char? {
        if (offset < asked) {
            i = 0
            quote = null
            braces.clear()
        }
        asked = offset
        while (i < offset) {
            val c = text[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (quote == '`' && c == '$' && text.getOrNull(i + 1) == '{') {
                braces += 0
                quote = null
                i += 2
                continue
            }
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '\'' || c == '"' || c == '`') {
                quote = c
            } else if (braces.isNotEmpty() && c == '{') {
                braces[braces.size - 1]++
            } else if (braces.isNotEmpty() && c == '}') {
                if (braces.last() == 0) {
                    braces.removeAt(braces.size - 1)
                    quote = '`'
                } else {
                    braces[braces.size - 1]--
                }
            }
            i++
        }
        return quote
    }
}

/** What an empty expression comes to in [attribute]. */
internal fun emptyExpression(attribute: AttributeSpec?): String {
    val gives =
        when (attribute?.name) {
            "text" -> "the text becomes undefined"
            "show" -> "the element is hidden"
            "computed" -> "the signal is undefined"
            else -> "it does nothing"
        }
    return "This expression is empty, so $gives. Write one, or remove the attribute."
}

/** What a character of an expression is to JavaScript; see [jsRegions]. */
internal object Region {
    const val CODE: Byte = 0
    const val STRING: Byte = 1
    const val TEMPLATE: Byte = 2
    const val REGEX: Byte = 3
    const val COMMENT: Byte = 4
}

/** A character JavaScript continues a name with: ASCII, `_`, `$`, or a letter or decimal digit beyond ASCII. */
internal fun Char?.isJsNamePart(): Boolean =
    this != null &&
        (
            this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this == '_' || this == '$' ||
                (this >= '\u0080' && (isLetter() || category == CharCategory.DECIMAL_DIGIT_NUMBER))
        )

/** The words after which a `/` opens a regular expression rather than dividing. */
private val REGEX_AFTER_WORD =
    setOf("return", "typeof", "instanceof", "in", "of", "new", "delete", "void", "throw", "case", "do", "else", "yield", "await")

/** The words whose parenthesised head may be followed by a statement that opens with a regular expression. */
private val HEAD_WORDS = setOf("if", "while", "for", "with")

/**
 * Where a regular expression literal ends when its scan reaches each offset, outside a class and
 * inside one (`2 * offset` and `2 * offset + 1`), or -1 when it does not close on its line: past
 * the closing `/` and its flags. Filled from the end in one pass, so that a text full of `/` that
 * never close is read in linear time rather than scanned to the end of the line once for each.
 */
private fun regexEnds(text: String): IntArray {
    val n = text.length
    val out = IntArray(2 * (n + 2)) { -1 }
    for (j in n - 1 downTo 0) {
        val c = text[j]
        for (inClass in 0..1) {
            out[2 * j + inClass] =
                when {
                    c == '\n' -> {
                        -1
                    }

                    c == '\\' -> {
                        out[2 * (j + 2) + inClass]
                    }

                    c == '[' -> {
                        out[2 * (j + 1) + 1]
                    }

                    c == ']' -> {
                        out[2 * (j + 1)]
                    }

                    c == '/' && inClass == 0 -> {
                        var end = j + 1
                        while (end < n && text[end].isJsNamePart()) end++
                        end
                    }

                    else -> {
                        out[2 * (j + 1) + inClass]
                    }
                }
        }
    }
    return out
}

private const val AWAIT = "await"

/**
 * For each name a free attribute's expression is handed and the others are not, the attributes
 * that hand it over: `patch` in `data-on-signal-patch`.
 */
private class HandedIn(
    catalog: Catalog,
) {
    val attributes: Map<String, List<String>> = handing(catalog) { it !in catalog.compiledParameters }

    /**
     * The same for a name every expression is compiled with and only some plugins hand a value:
     * `evt`, which genRx passes as undefined (engine.ts:567) unless the plugin hands the event.
     */
    val undefinedElsewhere: Map<String, List<String>> = handing(catalog) { it in catalog.compiledParameters }

    /** Every name some attribute's expression is handed. */
    val names: Set<String> = attributes.keys + undefinedElsewhere.keys + catalog.compiledParameters

    private fun handing(
        catalog: Catalog,
        which: (String) -> Boolean,
    ) = catalog.attributes
        .filter { !it.pro }
        .flatMap { a -> a.argNames.filter(which).map { it to a.name } }
        .groupBy({ it.first }, { it.second })
}

/**
 * `patch` in the expression of an attribute [spec] whose plugin does not hand it over: Datastar
 * compiles each expression with the names its plugin declares, so `patch` in `data-text` throws a
 * ReferenceError, and `evt.type` there a TypeError, `evt` being undefined. [handed] names the
 * attributes that hand each such name over. Which names are read is the tree's, [parsed], to say: a
 * member's name and a key are none, and a text that does not parse never runs. A name the expression
 * binds or asks the `typeof` is left alone, and so is `evt` mentioned anywhere but where a property is
 * read of it, which may be the test that guards the read; a Pro attribute's plugin is not read here.
 * [at] says where in [text] an offset of a node stands.
 */
private fun scopeNameIssues(
    text: String,
    spec: AttributeSpec,
    handed: HandedIn,
    prefix: String,
    parsed: Parsed,
    at: (Int) -> Int,
): List<Issue> {
    if (spec.pro || spec.valueKind != ValueKind.EXPRESSION) return emptyList()
    val typeofs = parsed.nodes.filter { it.type == JsKind.UNARY && it.name == "typeof" && it.inner!!.type == JsKind.IDENT }
    val guarded = typeofs.mapTo(HashSet()) { it.inner!!.name } + parsed.bound + spec.argNames
    // A name the client wrote in, the `evt` of an action's call, stands where the text has an `@`.
    val reads = parsed.nodes.filter { it.type == JsKind.IDENT && it.name !in guarded && text.startsWith(it.name, at(it.start)) }
    val readOf = parsed.nodes.filter { it.type == JsKind.MEMBER && !it.optional }.mapTo(HashSet()) { it.inner }
    val tested = reads.filterNot { it in readOf }.mapTo(HashSet()) { it.name }
    return reads.mapNotNull { node ->
        val name = node.name
        val start = at(node.start)
        val message =
            if (name in handed.attributes) {
                val where = handed.attributes.getValue(name).joinToString(" and ") { "$prefix$it" }
                "$name is not defined in $prefix${spec.name}: Datastar hands an expression $name only in $where, " +
                    "so here it throws a ReferenceError."
            } else if (name in handed.undefinedElsewhere && name !in tested) {
                val where = handed.undefinedElsewhere.getValue(name).joinToString(" and ") { "$prefix$it" }
                "$name is undefined in $prefix${spec.name}: Datastar hands an expression the event only in $where, " +
                    "so reading from it throws a TypeError."
            } else {
                return@mapNotNull null
            }
        Issue(start, start + name.length, message, Severity.WARNING, IssueCode.SCOPE_NAME)
    }
}

/**
 * What each character of an expression is to JavaScript: code, a string, the text of a template
 * literal, a regular expression or a comment. The code of a `${ }` is code. Whether a `/` divides
 * or opens a regular expression is told by what precedes it, as a tokenizer tells it.
 */
internal fun jsRegions(text: String): ByteArray {
    val kind = ByteArray(text.length)
    // One entry per open `${`, counting the braces opened inside it.
    val braces = ArrayList<Int>()
    // One entry per open parenthesis: whether it is the head of an `if`, `while`, `for` or `with`.
    val parens = ArrayList<Boolean>()
    var regexAllowed = true
    var lastWord = ""
    var ends: IntArray? = null

    /** The end of the regular expression literal that opens at [from], or null when none closes on its line. */
    fun regexEnd(from: Int): Int? {
        val all = ends ?: regexEnds(text).also { ends = it }
        return all[2 * (from + 1)].takeIf { it >= 0 }
    }

    fun mark(
        from: Int,
        to: Int,
        k: Byte,
    ): Int {
        val end = minOf(to, text.length)
        for (x in from until end) kind[x] = k
        return end
    }

    /** From just inside a template literal to just past its closing backtick, or past the `${` that opens code. */
    fun template(from: Int): Int {
        var j = from
        while (j < text.length) {
            when {
                text[j] == '\\' -> {
                    j = mark(j, j + 2, Region.TEMPLATE)
                }

                text[j] == '`' -> {
                    regexAllowed = false
                    return mark(j, j + 1, Region.TEMPLATE)
                }

                text.startsWith("\${", j) -> {
                    braces += 0
                    regexAllowed = true
                    return mark(j, j + 2, Region.TEMPLATE)
                }

                else -> {
                    j = mark(j, j + 1, Region.TEMPLATE)
                }
            }
        }
        return j
    }
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val word = lastWord
        lastWord = ""
        when {
            c == '\'' || c == '"' -> {
                var j = i + 1
                while (j < text.length && text[j] != c) j += if (text[j] == '\\') 2 else 1
                i = mark(i, j + 1, Region.STRING)
                regexAllowed = false
            }

            c == '`' -> {
                kind[i] = Region.TEMPLATE
                i = template(i + 1)
            }

            c == '/' && text.getOrNull(i + 1) == '/' -> {
                val nl = text.indexOf('\n', i)
                i = mark(i, if (nl < 0) text.length else nl, Region.COMMENT)
                lastWord = word
            }

            c == '/' && text.getOrNull(i + 1) == '*' -> {
                val close = text.indexOf("*/", i + 2)
                i = mark(i, if (close < 0) text.length else close + 2, Region.COMMENT)
                lastWord = word
            }

            c == '/' && regexAllowed && regexEnd(i) != null -> {
                i = mark(i, regexEnd(i)!!, Region.REGEX)
                regexAllowed = false
            }

            c == '{' -> {
                if (braces.isNotEmpty()) braces[braces.size - 1]++
                i++
                regexAllowed = true
            }

            c == '}' -> {
                if (braces.isNotEmpty() && braces.last() == 0) {
                    braces.removeAt(braces.size - 1)
                    kind[i] = Region.TEMPLATE
                    i = template(i + 1)
                } else {
                    if (braces.isNotEmpty()) braces[braces.size - 1]--
                    i++
                    regexAllowed = false
                }
            }

            c == '(' -> {
                parens += word in HEAD_WORDS
                i++
                regexAllowed = true
            }

            c == ')' -> {
                regexAllowed = parens.removeLastOrNull() ?: false
                i++
            }

            c == ']' -> {
                i++
                regexAllowed = false
            }

            (c == '+' || c == '-') && text.getOrNull(i + 1) == c -> {
                // A postfix `++` leaves a value, a prefix one expects one: what came before still decides.
                i += 2
            }

            c in '0'..'9' -> {
                var j = i + 1
                while (j < text.length &&
                    (text[j].let { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' })
                ) {
                    j++
                }
                i = j
                regexAllowed = false
            }

            c.isJsNamePart() -> {
                var j = i + 1
                while (j < text.length && text[j].isJsNamePart()) j++
                lastWord = text.substring(i, j)
                regexAllowed = lastWord in REGEX_AFTER_WORD
                i = j
            }

            isJsSpace(c) -> {
                lastWord = word
                i++
            }

            else -> {
                i++
                regexAllowed = true
            }
        }
    }
    return kind
}

private const val JS_SPACE = """[\t\n\u000B\u000C\r \u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]"""

/** The one IIFE shape `genRx` steps over whole: `(function() {...})()` or `(() => ...)()`, no arguments, no nesting. */
private val IIFE =
    regex(
        """\($JS_SPACE*(?:(?:function)$JS_SPACE*\($JS_SPACE*\)|(?:\($JS_SPACE*\))$JS_SPACE*=>)$JS_SPACE*(?:\{[\s\S]*?\}|[^;){]*)$JS_SPACE*\)$JS_SPACE*\($JS_SPACE*\)""",
    )

/**
 * The end of the quoted run `X(?:\\X|[^X])*X` that opens at [from], or null when none closes. The
 * client's regex consumes an escaped delimiter as a pair, and when it runs out of text it gives the
 * last pair back and ends the run on that delimiter; that is reproduced here, so a run that is not
 * closed still ends where the browser's regex ends it.
 */
private fun delimitedEnd(
    text: String,
    from: Int,
    delimiter: Char,
): Int? {
    var j = from + 1
    var lastPair = -1
    while (j < text.length) {
        val c = text[j]
        if (c == '\\' && j + 1 < text.length && text[j + 1] == delimiter) {
            j += 2
            lastPair = j
        } else if (c != delimiter) {
            j++
        } else {
            return j + 1
        }
    }
    return if (lastPair >= 0) lastPair else null
}

/**
 * The statements of a value-returning expression, as `statementRe` of Datastar's `genRx` matches
 * them (engine.ts in 1.0.5): runs of anything but `;`, where a quoted string, a regex
 * literal and a no-argument IIFE are stepped over whole, `;` and all. Written as a scan rather than
 * the client's one regular expression, which Java's engine recurses on and overflows for a few
 * kilobytes of text; the two agree token for token, since each alternative is tried in the client's
 * order at every offset, and `ClientRewriteTest` holds the scan to the client's expression as written.
 */
internal fun clientStatements(text: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    var start = -1
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == ';') {
            if (start >= 0) out += start until i
            start = -1
            i++
            continue
        }
        if (start < 0) start = i
        val tokenEnd =
            when (c) {
                '/', '"', '\'', '`' -> delimitedEnd(text, i, c)
                '(' -> IIFE.matchAt(text, i)?.range?.let { it.last + 1 }
                else -> null
            }
        i = tokenEnd ?: (i + 1)
    }
    if (start >= 0) out += start until text.length
    return out
}

/**
 * The signals the client reads in [text]: the references it rewrites where JavaScript runs them,
 * not in a string, a template's text, a regular expression or a comment, and not the tail of a
 * longer name such as `foo$bar`.
 */
internal fun clientSignalReads(text: String): List<Rewrite> {
    val regions = jsRegions(text)
    return clientRewrite(text).rewrites.filter {
        it.signal && regions[it.start] == Region.CODE && !text.getOrNull(it.start - 1).isJsNamePart()
    }
}

/**
 * Whether [trimmed] opens with `return` and white space, the client's `/^return\s/`: a function
 * body the author wrote, which `genRx` compiles as it stands and does not split into statements.
 */
internal fun opensWithReturn(trimmed: String): Boolean = trimmed.startsWith("return") && trimmed.getOrNull(6)?.let(::isJsSpace) == true

/**
 * The function body Datastar compiles from [text] (engine.ts, `genRx`, in 1.0.5). The text is
 * trimmed as JavaScript trims. With [returnsValue], unless it opens with `return`, it is split
 * into statements, the last of them wrapped in `return (...);` unless it starts with `return`, and
 * the statements joined with `;\n`; the separators and the wrapping map to where the statement
 * started or ended. A text with no statement in it, only `;`, is compiled as it stands.
 */
internal fun clientScript(
    text: String,
    returnsValue: Boolean,
): ClientScript {
    val js = StringBuilder()
    val origin = ArrayList<Int>(text.length + 16)

    fun append(
        piece: String,
        from: Int,
    ) {
        for (k in piece.indices) origin += from + k
        js.append(piece)
    }

    fun synthetic(
        piece: String,
        at: Int,
    ) {
        repeat(piece.length) { origin += at }
        js.append(piece)
    }

    fun jsTrim(s: String): String = s.trim(::isJsSpace)
    val start = text.indexOfFirst { !isJsSpace(it) }
    if (start < 0) return ClientScript("", intArrayOf(text.length))
    val end = text.indexOfLast { !isJsSpace(it) } + 1
    val trimmed = text.substring(start, end)
    val statements = if (returnsValue && !opensWithReturn(trimmed)) clientStatements(trimmed) else emptyList()
    if (statements.isEmpty()) {
        append(trimmed, start)
    } else {
        statements.forEachIndexed { i, r ->
            val statement = trimmed.substring(r)
            if (i > 0) synthetic(";\n", start + r.first - 1)
            val last = jsTrim(statement)
            if (i == statements.lastIndex && !last.startsWith("return")) {
                val lastStart = start + r.first + statement.indexOf(last)
                synthetic("return (", lastStart)
                append(last, lastStart)
                synthetic(");", lastStart + last.length)
            } else {
                append(statement, start + r.first)
            }
        }
    }
    origin += end
    return ClientScript(js.toString(), origin.toIntArray())
}

/** The offsets of the `;` at which the client splits a value-returning [text] into statements. */
private fun statementSplits(text: String): Set<Int> {
    val start = text.indexOfFirst { !isJsSpace(it) }
    if (start < 0) return emptySet()
    val trimmed = text.substring(start, text.indexOfLast { !isJsSpace(it) } + 1)
    val covered = BooleanArray(trimmed.length)
    for (r in clientStatements(trimmed)) for (k in r) covered[k] = true
    return trimmed.indices
        .filter { !covered[it] }
        .map { start + it }
        .toSet()
}

/**
 * What to write for a `$name` in the text of a template literal that the client rewrites: `${$name}`
 * for the signal's value, `${'$'}name` to keep the text. A name that opens with a digit, `$5`, is
 * text: nobody names a signal that.
 */
private fun templateAdvice(written: String): String {
    val keep = " To keep the text, write \${'$'}${written.drop(1)}."
    val digit = written.getOrNull(1)?.isDigit() == true
    return if (digit) keep else " Write \${$written} for the signal's value.$keep"
}

/** The words that open a statement, which gives no value, where a value is wanted. */
private val STATEMENT = regex("""(?:if|for|while|do|switch|try|throw|var|let|const|break|continue)(?![\w$])""")

/**
 * Where the client splits a value-returning text: where the statement whose value it returns starts, and the first `;` in
 * that statement at which it splits all the same, inside brackets or in a comment.
 */
private class ValueSplit(
    val start: Int,
    val inside: Int?,
)

private fun valueSplit(
    text: String,
    regions: ByteArray,
): ValueSplit {
    val splits = statementSplits(text)
    val last = text.indexOfLast { !isJsSpace(it) }
    var start = 0
    var inside: Int? = null
    var depth = 0
    for (k in text.indices) {
        if (k in splits) {
            if (depth > 0 || regions[k] != Region.CODE) {
                inside = inside ?: k
            } else if (k < last) {
                start = k + 1
                inside = null
            }
        }
        if (regions[k] != Region.CODE) continue
        when (text[k]) {
            '(', '[', '{' -> depth++
            ')', ']', '}' -> if (depth > 0) depth--
        }
    }
    return ValueSplit(start + text.substring(start).indexOfFirst { !isJsSpace(it) }.coerceAtLeast(0), inside)
}

/** Whether what the client makes of [text] parses. */
private fun parses(text: String): Boolean = scriptOrLiteral(clientRewrite(text).js).error == null

/**
 * The quotes the client's pattern pairs wrongly: for each of [runs], the quote that first threw the pairing off, an
 * apostrophe in a comment for one, where the run does not open at a quote JavaScript opens a string with.
 */
private class StrayQuotes(
    private val js: String,
    private val regions: ByteArray,
    starts: IntArray,
    private val runs: List<Run>,
) {
    private val origin = IntArray(runs.size) { -1 }

    init {
        for ((n, run) in runs.withIndex()) {
            val q = run.quote
            val opens = if (js[q] == '`') regions[q] == Region.TEMPLATE else regions[q] == Region.STRING && starts[q] == q
            if (!opens) origin[n] = if (n > 0 && origin[n - 1] >= 0) origin[n - 1] else q
        }
    }

    /** Why the pairing is off at [at], and what mends it; null where nothing before it threw it off. */
    fun before(at: Int): Pair<String, String>? {
        val n = runs.binarySearch { if (it.quote <= at) -1 else 1 }.let { -it - 2 }
        val quote = origin.getOrNull(n)?.takeIf { it >= 0 } ?: return null
        val q = js[quote]
        val mend =
            when (regions[quote]) {
                Region.COMMENT -> " Take the $q out of the comment."
                Region.REGEX -> " Write it as \\x${q.code.toString(16)} in the regular expression."
                else -> ""
            }
        return "its pattern takes the $q${placeOf(regions[quote])} before it for the start of a string" to mend
    }
}

/**
 * For each offset, where the run of string characters it is in starts: the quote that opens the
 * string. One pass, so that a string full of rewrites is not walked back once for each.
 */
private fun stringStarts(regions: ByteArray): IntArray {
    val out = IntArray(regions.size)
    for (k in regions.indices) out[k] = if (k > 0 && regions[k - 1] == Region.STRING) out[k - 1] else k
    return out
}

/**
 * Why the client rewrote a reference that JavaScript reads as the text of a template literal. Asked
 * once for each such reference, so each answer is looked up rather than read from the text again.
 */
private class TemplateReasons(
    private val js: String,
    runs: List<Run>,
) {
    // Between two runs of one literal lies a ${...} of a literal the client took whole: the gaps
    // sorted by start, each with the furthest end of any gap that starts no later.
    private val gaps =
        runs
            .zipWithNext()
            .filter { (a, b) -> a.quote == b.quote }
            .map { (a, b) -> a.range.last to b.range.first }
            .sortedBy { it.first }
    private val furthest = gaps.map { it.second }.runningReduce(::maxOf)

    // Where the template literal around each position opens, and whether a ${...} in it holds a brace.
    private val lastTick = IntArray(js.length).also { for (k in js.indices) it[k] = if (js[k] == '`') k else it.getOrElse(k - 1) { -1 } }
    private val braced = HashMap<Int, Boolean>()

    /** Whether [at] stands inside a `${...}` of a literal the client took whole, where it rewrites strings too. */
    fun inside(at: Int): Boolean {
        val before = gaps.binarySearch { if (it.first < at) -1 else 1 }.let { -it - 2 }
        return before >= 0 && furthest[before] > at
    }

    fun why(at: Int): String {
        if (inside(at)) {
            return ", because it stands inside a \${...}, where Datastar rewrites the text of an inner template literal too, " +
                "so the text holds that"
        }
        val open = lastTick.getOrElse(at) { -1 }
        val held =
            open >= 0 &&
                braced.getOrPut(open) {
                    val close = js.indexOf('`', at).let { if (it < 0) js.length else it }
                    BRACED_INTERPOLATION.containsMatchIn(js.substring(open, close))
                }
        return if (held) {
            ", because a \${...} in the literal holds a brace and Datastar then reads the whole literal as code, so the text holds that"
        } else {
            ", because Datastar does not take this template literal whole and reads its text as code, so the text holds that"
        }
    }
}

/** Where a character the client paired as a quote sits, for the message that names it. */
private fun placeOf(region: Byte): String =
    when (region) {
        Region.COMMENT -> " in a comment"
        Region.REGEX -> " in a regular expression"
        Region.TEMPLATE -> " in a template literal"
        Region.STRING -> " in a string"
        else -> ""
    }

/**
 * The flags a filter's pattern may end with. `d` is left out: it changes nothing a filter does, so
 * nobody writes it there, and the tail of a path such as `'/users/id'` is then not read as flags.
 */
private val REGEX_FLAGS = regex("""[gimsuyv]+""")

/** Flags a regular expression literal takes: each once, and `u` and `v` not together. */
private fun validFlags(flags: String): Boolean = flags.toSet().size == flags.length && !('u' in flags && 'v' in flags)

/** [pattern] as the body of a literal: a `/` escaped, as `SignalFilter.regexLiteral` in streamlord-kotlinx-html writes it. */
private fun literalBody(pattern: String): String {
    if (pattern.isEmpty()) return "(?:)"
    return buildString {
        var i = 0
        while (i < pattern.length) {
            if (pattern[i] == '\\') {
                append(pattern, i, minOf(i + 2, pattern.length))
                i += 2
                continue
            }
            append(if (pattern[i] == '/') "\\/" else pattern[i].toString())
            i++
        }
    }
}

/** A character that would not stand in a literal as it stands in the string: an escape, a quote, a reference. */
private val UNFIXABLE_IN_PATTERN = regex("""[\\'"`&]""")

private val FILTER_KEYS = setOf("include", "exclude")

/**
 * What stands between the quotes of the string from [start] to [end] of [text]; null where the author wrote no such
 * string: an unclosed quote before a `$signal` is no string to the client, which rewrites the signal, and the parser
 * then reads a string out of what the client wrote.
 */
internal fun writtenString(
    text: String,
    start: Int,
    end: Int,
): String? = if (end - start >= 2 && text[start] in "'\"`" && text[end - 1] == text[start]) text.substring(start + 1, end - 1) else null

/**
 * The `filter-pattern` warnings for the patterns among [properties], those of a filter, that are written as a string
 * with a slash before them and flags after the last one: `include: '/^foo/i'`. The client's `toRegExp` (signals.ts:804
 * in 1.0.5) cuts one `/` from each end and nothing else, so `'/^foo/'` works and `'/^foo/i'` looks for `/i`. A template
 * literal counts when it holds no `${`. [at] says where in [text] an offset of a node stands; [json] when the filter
 * is JSON.
 */
internal fun filterPatternIssues(
    text: String,
    properties: List<JsNode?>,
    at: (Int) -> Int,
    json: Boolean,
): List<Issue> =
    properties.filterNotNull().sortedBy { it.start }.mapNotNull { property ->
        val key = property.key?.name?.takeIf { it in FILTER_KEYS && property.plain } ?: return@mapNotNull null
        val value = property.inner!!
        if (value.type != JsKind.STRING && !(value.type == JsKind.TEMPLATE && value.items.isEmpty())) return@mapNotNull null
        val start = at(value.start)
        val end = at(value.end)
        val content = writtenString(text, start, end) ?: return@mapNotNull null
        // An escaped slash is a slash all the same once the string is read: '\/' is '/'.
        val slash = content.lastIndexOf('/')
        val flags = content.substring(slash + 1)
        if (!content.startsWith("/") || slash <= 0 || REGEX_FLAGS.matchEntire(flags) == null) return@mapNotNull null
        val pattern = content.substring(1, slash)
        // With g or y a regular expression starts where its last match ended, so the client's test skips signals.
        val literal = "/${literalBody(pattern)}/${flags.filter { it !in "gy" }}"
        val valid = validFlags(flags)
        val advice =
            when {
                !valid -> {
                    "As flags $flags would not do either: each is given once, and u and v not together. " +
                        "Write a regular expression literal${if (json) ", in JavaScript rather than JSON," else ""} with the flags meant."
                }

                json -> {
                    "JSON holds no regular expression: write the value as JavaScript, with the literal $literal."
                }

                else -> {
                    "Write the regular expression literal $literal."
                }
            }
        // The string's escapes would mean something else in a literal, and a quote or a reference in an attribute would need its own,
        // so the fix is offered only without them; nor where the client, which leaves a string as written, would rewrite a
        // $name or an @name( of the literal.
        val fixable = valid && !json && !UNFIXABLE_IN_PATTERN.containsMatchIn(pattern) && clientRewrite(literal).rewrites.isEmpty()
        Issue(
            start,
            end,
            "Datastar cuts one / from each end of a string $key and takes the rest as the pattern, " +
                "so /$flags stays in it and is matched as text, not read as flags. $advice",
            Severity.WARNING,
            IssueCode.FILTER_PATTERN,
            if (fixable) listOf(Fix("Change to $literal", start, end, literal, certain = true)) else emptyList(),
        )
    }

private val ADDRESS = regex("""\s*((?:https?://|/)[^\s'"`(){};$\\]+)\s*""")

/** `data-on:click="/todos"`: an address where an action that sends a request to it is meant. */
private fun addressIssue(text: String): Issue? {
    val address =
        ADDRESS
            .matchEntire(text)
            ?.groups
            ?.get(1)
            ?.value ?: return null
    val start = text.indexOf(address)
    val end = start + address.length
    return Issue(
        start,
        end,
        "Datastar runs the expression as code, and $address is an address. An action sends a request to it: " +
            "@get('$address'), or @post('$address') where it changes something.",
        Severity.ERROR,
        IssueCode.EXPRESSION_SYNTAX,
        listOf(Fix("Change to @get('$address')", start, end, "@get('$address')")),
    )
}

/** The checks of one Datastar expression: syntax, kebab-case signals, unknown and Pro actions. */
@InternalStreamlordApi
public class ExpressionValidator(
    private val catalog: Catalog = Catalog.default,
) {
    private val handed = HandedIn(catalog)

    /**
     * The issues of [text]. With [returnsValue] known, the syntax is judged on the script Datastar
     * compiles, see [clientScript]; without it, on the text as a script, with an object literal
     * allowed to open it. The [page] says which signals the file
     * defines: a `$my-value` among them is no kebab-case slip, and a `count` there lacks its dollar ([bareNameIssues]). With the [attribute] it is the value of, whose [AttributeSpec.returnsValue]
     * stands in for [returnsValue], a name only another attribute's expression is handed is flagged
     * too ([scopeNameIssues]). With the [event] a data-on listens for, a type compared with
     * `evt.detail.type` that datastar-fetch never comes with is flagged too ([fetchTypeIssues]).
     * Messages name attributes with the [prefix] the page is written with. [objectForm] says it is the value of an attribute
     * that takes a key and is written without one, so it has to be an object.
     */
    public fun validate(
        text: String,
        returnsValue: Boolean? = null,
        page: PageNames = PageNames.NONE,
        attribute: AttributeSpec? = null,
        event: String? = null,
        prefix: String = CatalogNames.PREFIX,
        objectForm: Boolean = false,
    ): List<Issue> =
        validateText(text, returnsValue ?: attribute?.returnsValue, page, event, attribute, prefix, objectForm) +
            (attribute?.let { computedSideEffects(text, it, prefix) } ?: emptyList())

    /**
     * A signal changed or an action with a side effect called in `data-computed`, which the
     * reference says must do neither: the client runs the expression again each time a signal it
     * reads changes. `@peek` and the Pro formatters only compute a value.
     */
    private fun computedSideEffects(
        text: String,
        spec: AttributeSpec,
        prefix: String,
    ): List<Issue> {
        if (spec.name != "computed") return emptyList()
        val regions = jsRegions(text)
        val rewritten = clientRewrite(text)
        // Which function a change stands in is the tree's to say: a value that does not parse is not judged.
        val inFunctions = rewriteDepths(rewritten) ?: return emptyList()
        // The keyed form stores what the expression gives, a function too, which nothing calls; the
        // object form calls each function it holds, and a function those return is never called.
        val runs = if (text.trimStart().startsWith("{")) 1 else 0
        val out = ArrayList<Issue>()
        for ((n, r) in rewritten.rewrites.withIndex()) {
            if (regions[r.start] != Region.CODE || inFunctions[n] > runs) continue
            val written = if (r.signal) text.substring(r.start, r.end) else "@${r.name}"
            val message =
                when {
                    r.signal && (ASSIGNS_AFTER.matchAt(text, r.end) != null || updatedBefore(text, r.start)) -> {
                        "${prefix}computed must not change signals, and this changes $written"
                    }

                    !r.signal && catalog.actionsByName[r.name]?.let { it.kind == "backend" || it.name in SIDE_EFFECT_ACTIONS } == true -> {
                        "${prefix}computed must not call actions, and this calls $written"
                    }

                    else -> {
                        continue
                    }
                }
            out +=
                Issue(
                    r.start,
                    r.start + written.length,
                    "$message. Datastar runs it only when something reads the signal, and again after each change to a signal " +
                        "it reads. Use ${prefix}effect for a side effect.",
                    Severity.WARNING,
                    IssueCode.COMPUTED_VALUE,
                )
        }
        return out
    }

    private fun validateText(
        text: String,
        returnsValue: Boolean?,
        page: PageNames,
        event: String?,
        attribute: AttributeSpec?,
        prefix: String,
        objectForm: Boolean,
    ): List<Issue> {
        val issues = ArrayList<Issue>()
        if (text.isBlank()) {
            return listOf(Issue(0, maxOf(text.length, 1), emptyExpression(attribute), Severity.WARNING, IssueCode.EMPTY_EXPRESSION))
        }
        // As the client does it: the statements split and wrapped first, the signals and actions rewritten after.
        val script = returnsValue?.let { clientScript(text, it) } ?: ClientScript(text, IntArray(text.length + 1) { it })
        val js = script.js
        val rewritten = clientRewrite(js)
        val regions = jsRegions(js)

        fun fromScript(offset: Int): Int = script.toExpression(offset)

        fun toText(offset: Int): Int = script.toExpression(rewritten.toExpression(offset))

        fun span(
            start: Int,
            end: Int,
        ): Pair<Int, Int> = fromScript(start) to fromScript(end - 1) + 1

        // The client leaves `@get (` as written, which the browser cannot parse; this says why.
        val spaced = HashSet<Int>()
        for (m in SPACED_ACTION.findAll(js)) {
            if (regions[m.range.first] != Region.CODE) continue
            val name = m.groupValues[1]
            val start = fromScript(m.range.first)
            val end = start + 1 + name.length
            val paren = start + m.value.length - 1
            spaced += start
            issues +=
                Issue(
                    start = start,
                    end = paren,
                    message =
                        "Datastar reads an action only as @$name( with nothing before the parenthesis. " +
                            "With a space the @ reaches the browser, which cannot parse it.",
                    severity = Severity.ERROR,
                    code = IssueCode.ACTION_SPACE,
                    fixes = listOf(Fix("Remove the space", end, paren, "", certain = true)),
                )
        }

        // Without a known attribute an expression may also be an object literal, which a script reads as a block.
        val parsed = if (returnsValue == null) scriptOrLiteral(rewritten.js) else JsParser.parse(rewritten.js)
        val bound by lazy(LazyThreadSafetyMode.NONE) { parsed.bound + SCOPE_NAMES + attribute?.argNames.orEmpty() }
        val err = parsed.error
        if (err != null) {
            val pos = minOf(toText(err.pos), text.length)
            val end = maxOf(pos + 1, minOf(toText(err.raisedAt), text.length))
            // The `);` the client closes a value with stands at one place of the text and is no token of
            // it: met there, the parser is asked what it says of the value without it.
            val closed = js.endsWith(");") && fromScript(js.length - 1) == fromScript(js.length - 2)
            val atClosing = closed && rewritten.toExpression(err.pos) >= js.length - 2
            val said = if (atClosing) JsParser.error(rewritten.js.dropLast(2))?.message ?: err.message else err.message
            // `await @post(...)`: the parser stops after a name await, which the browser refuses as such.
            // After a line break the name ends its statement, and as a property it is no name of its own.
            val awaitEnd = err.after + AWAIT.length
            val awaited =
                awaitEnd <= err.pos && rewritten.js.startsWith(AWAIT, err.after) && !rewritten.js.getOrNull(awaitEnd).isJsNamePart() &&
                    (awaitEnd until err.pos).none { rewritten.js[it] == '\n' || rewritten.js[it] == '\r' } &&
                    rewritten.js
                        .substring(0, err.after)
                        .trimEnd(::isJsSpace)
                        .lastOrNull() != '.' &&
                    parsed.finished.none { it.type == JsKind.MEMBER && it.end == awaitEnd }
            val awaitAt = if (awaited) toText(err.after) else null
            val meant = if (returnsValue == true && awaitAt == null) attribute?.let { meantValue(text, it, objectForm, prefix) } else null
            val split = if (returnsValue == true) statementSplitIssue(text, attribute, parses = false) else null
            if (meant != null) {
                issues += meant
            } else if (awaitAt != null) {
                val instead =
                    when {
                        rewritten.js
                            .substring(awaitEnd)
                            .trimStart(::isJsSpace)
                            .startsWith("__action(") -> {
                            "An action sends its request without it."
                        }

                        returnsValue == true -> {
                            "A value cannot wait: set a signal in ${prefix}init, (async () => { \$name = await ... })(), and read it here."
                        }

                        else -> {
                            "Wrap the code in an async function: (async () => { ... })()."
                        }
                    }
                val message = "await is only valid in an async function, and Datastar compiles an expression as a plain one. $instead"
                issues += Issue(awaitAt, awaitAt + AWAIT.length, message, Severity.ERROR, IssueCode.EXPRESSION_SYNTAX)
            } else if (split != null) {
                issues += split
            } else if (pos !in spaced) {
                issues +=
                    addressIssue(text).takeIf { returnsValue != true }
                        ?: syntaxCause(text, returnsValue == true, js, script, rewritten, err, regions, closed, ::toText)
                        ?: Issue(pos, end, "Datastar expression: $said", Severity.ERROR, IssueCode.EXPRESSION_SYNTAX)
            }
        }

        if (err == null) issues += actionArgumentIssues(catalog, js, rewritten, parsed, ::span)

        val starts by lazy { stringStarts(regions) }
        val templates by lazy { TemplateReasons(js, rewritten.runs) }
        val strays by lazy { StrayQuotes(js, regions, starts, rewritten.runs) }
        for (r in rewritten.rewrites) {
            val region = regions[r.start]
            if (region == Region.COMMENT) continue
            val written = js.substring(r.start, if (r.signal) r.end else r.end - 1)
            val (start, end) = span(r.start, r.start + written.length)
            if (region != Region.CODE) {
                issues +=
                    literalRewritten(
                        r,
                        written,
                        region,
                        js.getOrNull(starts[r.start]),
                        start,
                        end,
                        if (region == Region.TEMPLATE) templates.why(r.start) else "",
                        templates.inside(r.start),
                        if (region == Region.STRING) strays.before(r.start) else null,
                    )
                continue
            }
            if (r.signal) {
                val before = js.getOrNull(r.start - 1)
                if (before.isJsNamePart() && before != '$') {
                    var from = r.start
                    while (js.getOrNull(from - 1).isJsNamePart()) from--
                    val head = js.substring(from, r.start)
                    // $a$b is two signals with nothing between them, which the parser tells of.
                    if ('$' !in head && !page.inScript("$head$")) {
                        issues +=
                            Issue(
                                fromScript(from),
                                end,
                                "Datastar rewrites $written where it stands, so the browser reads $head$ and then a property of it. " +
                                    "Put an operator between $head and $written.",
                                Severity.WARNING,
                                IssueCode.BARE_NAME,
                            )
                    }
                }
                if ('-' in r.name) {
                    val changed = ASSIGNS_AFTER.matchAt(js, r.end) != null || updatedBefore(js, r.start)
                    val called = js.getOrNull(r.end) == '('
                    kebabIssue(r, written, start, end, page.hyphenated, bound, changed, called)?.let { issues += it }
                }
                continue
            }
            issues += actionIssues(r.name, start)
        }

        // A `$name` in code the client did not rewrite reaches the browser as a JavaScript variable.
        val rewrittenAt = rewritten.rewrites.mapTo(HashSet()) { it.start }
        for (p in js.indices) {
            if (js[p] != '$' || regions[p] != Region.CODE || p in rewrittenAt || js.getOrNull(p - 1).isJsNamePart()) continue
            val next = js.getOrNull(p + 1) ?: continue
            if (next == '$') {
                // $$count: the client rewrites the last $count, and the dollars before it make a name the browser does not know.
                var last = p + 1
                while (js.getOrNull(last + 1) == '$') last++
                if (last !in rewrittenAt) continue
                // A Kotlin template there is the interpolation check's to speak for.
                val signal = CLIENT_SIGNAL.matchAt(js, last)?.value?.takeUnless { PLACEHOLDER in it } ?: continue
                val extra = js.substring(p, last)
                val (start, end) = span(p, last)
                issues +=
                    Issue(
                        start,
                        end,
                        "Datastar rewrites $signal and leaves the $extra before it, so the browser reads $extra$ " +
                            "as a JavaScript variable and throws a ReferenceError.",
                        Severity.WARNING,
                        IssueCode.SIGNAL_NOT_READ,
                        fixes = listOf(Fix("Remove the extra $extra", start, end, "", certain = true)),
                    )
                continue
            }
            if (WORD_CHAR_CLASS.matchEntire(next.toString()) != null) {
                val written = CLIENT_SIGNAL.matchAt(js, p)?.value ?: "$"
                val run = rewritten.runs.firstOrNull { p in it.range }
                var advice = ""
                val why =
                    run?.let {
                        // A later stretch of a literal the client took whole: JavaScript is still in the ${...} the client ended.
                        if (it.range.first !=
                            it.quote
                        ) {
                            return@let ": a } before it ends the \${...} for Datastar's pattern, which leaves what follows as written"
                        }
                        val (cause, mend) =
                            strays.before(p) ?: ("its pattern takes the ${js[it.quote]} before it for the start of a string" to "")
                        advice = mend
                        ": $cause and leaves what follows up to a closing quote as written"
                    } ?: ""
                val (start, end) = span(p, p + written.length)
                issues +=
                    Issue(
                        start,
                        end,
                        "Datastar does not rewrite $written$why. The browser reads $written as a JavaScript variable, " +
                            "not as the signal.$advice",
                        Severity.WARNING,
                        IssueCode.SIGNAL_NOT_READ,
                    )
            } else if (next.isJsNamePart()) {
                var q = p + 1
                while (q < js.length && js[q].isJsNamePart()) q++
                val written = js.substring(p, q)
                val (start, end) = span(p, q)
                issues +=
                    Issue(
                        start,
                        end,
                        "Datastar reads only ASCII letters, digits and _ after a \$, so $written is no signal: " +
                            "the browser looks for a JavaScript variable named $written and fails.",
                        Severity.WARNING,
                        IssueCode.SIGNAL_NOT_READ,
                    )
            }
        }

        // A `;` inside brackets splits the expression all the same, and what it computed is lost.
        if (returnsValue == true && err == null) statementSplitIssue(text, attribute, parses = true)?.let { issues += it }
        // The filter of `@setAll` and `@toggleAll`, and an object under `filterSignals`, which the client reads with the
        // same `toRegExp`: its properties are known for its own once it is closed.
        val given = actionCalls(rewritten, parsed) { ArgumentKind.FILTER in catalog.actionKinds[it].orEmpty() }
        val filters =
            parsed.finished.filter { it.key?.name == "filterSignals" }.map { it.inner } +
                given.map { it.pieces.getOrNull(catalog.actionKinds.getValue(it.name).indexOf(ArgumentKind.FILTER)) }
        val objects = filters.filterNotNull().filter { it.type == JsKind.OBJECT }
        issues += filterPatternIssues(text, objects.flatMap { it.items }, ::toText, false)
        if (event == DATASTAR_FETCH) issues += fetchTypeIssues(catalog, text, parsed, ::toText)
        if (attribute != null) issues += scopeNameIssues(text, attribute, handed, prefix, parsed, ::toText)
        issues += bareNameIssues(text, attribute, !objectForm, catalog, handed.names, page, parsed, ::toText)
        if (objectForm && attribute != null) objectExpectedIssue(attribute, prefix, parsed, ::toText)?.let { issues += it }
        if (!objectForm && attribute?.name == "computed") computedFunctionIssue(text, prefix, parsed, page)?.let { issues += it }
        return issues
    }

    private fun literalRewritten(
        r: Rewrite,
        written: String,
        region: Byte,
        quote: Char?,
        start: Int,
        end: Int,
        template: String,
        inside: Boolean,
        stray: Pair<String, String>?,
    ): Issue {
        val becomes = if (r.signal) r.written else "${r.written}...)"
        val escaped = "\\x" + written[0].code.toString(16) + written.drop(1) + if (r.signal) "" else "(...)"
        val advice =
            when {
                region == Region.TEMPLATE && r.signal -> {
                    templateAdvice(written)
                }

                region == Region.TEMPLATE -> {
                    " To keep the text, write $escaped."
                }

                region == Region.REGEX && inside -> {
                    " Build the pattern before the template literal: inside a \${...} Datastar rewrites a quoted string too."
                }

                region == Region.REGEX -> {
                    " Build the pattern with new RegExp('...'): Datastar leaves a quoted string as written."
                }

                inside -> {
                    " Write $escaped, which is the same text."
                }

                else -> {
                    stray?.second.orEmpty()
                }
            }
        // The rewrite writes a quote of its own, which ends a string opened with the same one.
        val inserted = if (r.signal) '\'' else '"'
        val why =
            when {
                region == Region.TEMPLATE -> {
                    template
                }

                region == Region.REGEX -> {
                    ", which changes the pattern"
                }

                else -> {
                    val cause =
                        when {
                            inside -> "the string stands inside a \${...} of a template literal, where Datastar rewrites strings too"
                            stray != null -> stray.first
                            else -> "its pattern pairs the quotes before it differently"
                        }
                    ", because $cause" +
                        if (quote == inserted) {
                            ". The $inserted it writes ends the string, so the browser cannot parse the expression"
                        } else {
                            ", so the string holds that"
                        }
                }
            }
        return Issue(
            start,
            end,
            "Datastar rewrites $written${placeOf(region)} into $becomes$why.$advice",
            Severity.WARNING,
            IssueCode.LITERAL_REWRITTEN,
        )
    }

    private fun kebabIssue(
        r: Rewrite,
        written: String,
        start: Int,
        end: Int,
        hyphenatedSignals: Set<String>,
        names: Set<String>,
        changed: Boolean,
        called: Boolean,
    ): Issue? {
        // data-signals:my-value__case.kebab, data-bind="my-value" or {'my-value': 1} declares $my-value as written, and the expression reaches it.
        if (hyphenatedSignals.any { r.name == it || r.name.startsWith("$it.") }) return null
        val head = written.substringBefore('-')
        val rest = written.substringAfter('-')
        // `-1`: nobody names a signal that; the author subtracts, as with a name the expression binds or calls. `-bar`: a
        // kebab-case key, or a subtraction of another signal.
        val parts = rest.split('-')
        val taken =
            parts.withIndex().map { (n, part) ->
                when {
                    part.first().isDigit() -> JsParser.error(part) == null
                    else -> part.substringBefore('.') in names || (called && n == parts.lastIndex)
                }
            }
        val numbered = parts.indices.any { parts[it].first().isDigit() && !taken[it] }
        val subtraction = !changed && taken.all { it }
        // The browser lowercases the key, dots and all, and the client raises only a lowercase letter
        // after a hyphen (caseFns.camel in text.ts): a key a-b-1 is the signal aB-1, a-b.c-d is aB.cD,
        // and foo-_bar keeps its name.
        val key = written.substring(1).asciiLowercase()
        val signal = ClientCasing.camel(key)
        val camel = "$" + signal
        val spaced = parts.withIndex().fold(head) { left, (n, part) -> left + " - " + (if (taken[n]) "" else "$") + part }
        // Neither the target of an assignment nor `2px` is anything to subtract.
        val subtract = Fix("Write $spaced", start, end, spaced).takeUnless { changed || numbered }
        // A key a-b-1 is the signal aB-1, which only a declaration makes a name of its own: undeclared, it is reported again.
        val rename = Fix("Change to $camel", start, end, camel).takeIf { signal != key && ('-' !in signal || signal in hyphenatedSignals) }
        val fixes = if (subtraction) listOfNotNull(subtract, rename) else listOfNotNull(rename, subtract)
        val reads = "Datastar reads $written as one signal named ${r.name}"
        val orRename = if (rename != null) ": write $camel" else ""
        val orSubtract = if (subtract != null) " To subtract, write $spaced." else ""
        return Issue(
            start = start,
            end = end,
            message =
                when {
                    subtraction -> {
                        "$reads, not as $head minus $rest. For a subtraction write $spaced, with spaces."
                    }

                    signal == key -> {
                        "$reads, and nothing here declares it: a key $key keeps that name, " +
                            "since Datastar camel-cases only a lowercase letter after a hyphen.$orSubtract"
                    }

                    else -> {
                        "$reads, and nothing here declares it. A key $key is the signal $camel$orRename.$orSubtract"
                    }
                },
            severity = Severity.WARNING,
            code = IssueCode.SIGNAL_KEBAB,
            fixes = fixes,
        )
    }

    private fun actionIssues(
        name: String,
        start: Int,
    ): List<Issue> {
        // A name with a Kotlin template in it is one the code writes.
        if (PLACEHOLDER in name) return emptyList()
        val spec = catalog.actionsByName[name]
        val end = start + 1 + name.length
        if (spec == null) {
            val names = catalog.actions.map { it.name }
            val near =
                names.firstOrNull { it.equals(name, ignoreCase = true) }
                    ?: names.singleOrNull { likelySlip(name, it, replaced = 4) }
            val free = catalog.actions.filter { !it.pro }.map { "@" + it.name }
            val known = free.dropLast(1).joinToString(", ") + " and " + free.last()
            return listOf(
                Issue(
                    start = start,
                    end = end,
                    message =
                        when {
                            near != null -> {
                                "Unknown action @$name. Did you mean @$near?"
                            }

                            name == "set" -> {
                                "Datastar has no action @set. To set a signal write \$foo = 1; @setAll sets every signal a filter matches."
                            }

                            else -> {
                                "Datastar has no action @$name, so the expression throws UndefinedAction, unless the page registers " +
                                    "one by that name. It has $known."
                            }
                        },
                    severity = Severity.WARNING,
                    code = IssueCode.UNKNOWN_ACTION,
                    fixes = if (near != null) listOf(Fix("Change to @$near", start, end, "@$near")) else emptyList(),
                ),
            )
        }
        if (spec.pro) {
            return listOf(
                Issue(
                    start,
                    end,
                    "@$name is a Datastar Pro action; it needs the Pro bundle.",
                    Severity.HINT,
                    IssueCode.PRO_ACTION,
                ),
            )
        }
        return emptyList()
    }

    /**
     * A `;` in the statement whose value [text] gives, inside brackets or in a comment, at which the client splits all the
     * same. Where what it makes of the text no longer [parses], this is said only if the value kept whole does.
     */
    private fun statementSplitIssue(
        text: String,
        attribute: AttributeSpec?,
        parses: Boolean,
    ): Issue? {
        if (opensWithReturn(text.trim(::isJsSpace))) return null
        val regions = jsRegions(text)
        val split = valueSplit(text, regions)
        val at = split.inside ?: return null
        val whole = JsParser.error(clientRewrite("return " + text.substring(split.start)).js) == null
        if (!parses && !whole) return null
        val alone = whole && split.start == text.indexOfFirst { !isJsSpace(it) }
        val place = placeOf(regions[at]).ifEmpty { " inside brackets" }
        val advice =
            if (alone) {
                "Start the expression with return, and Datastar leaves it whole."
            } else {
                "Put it all in a function without parameters, called at once, (() => { ... })(), which Datastar keeps whole, " +
                    "and return the value there."
            }
        // A return ends at a line break, which a comment may hold; and the analysis reads the signals an object declares only
        // where the object opens the value.
        val declares = text[split.start] == '{' && attribute?.name in catalog.signalKeyAttributes
        val fixable = alone && regions[split.start] != Region.COMMENT && !declares
        return Issue(
            at,
            at + 1,
            "Datastar splits this value at every ; outside quotes, also this one$place, so the value is lost. $advice",
            if (parses) Severity.WARNING else Severity.ERROR,
            IssueCode.STATEMENT_SPLIT,
            if (fixable) listOf(Fix("Start with return", split.start, split.start, "return ")) else emptyList(),
        )
    }
}

/**
 * What the author wrote that the parser stopped at with [err], where the text says it better than the parser, which read what
 * the client made of the text; null where the parser's own words are the best there are. [regions] are those of [js], which
 * is [closed] where the client wrote `);` after a value.
 */
@OptIn(InternalStreamlordApi::class)
private fun syntaxCause(
    text: String,
    returnsValue: Boolean,
    js: String,
    script: ClientScript,
    rewritten: ClientRewrite,
    err: JsSyntaxError,
    regions: ByteArray,
    closed: Boolean,
    toText: (Int) -> Int,
): Issue? {
    fun said(
        start: Int,
        end: Int,
        message: String,
    ) = Issue(start, end, message, Severity.ERROR, IssueCode.EXPRESSION_SYNTAX)

    if (closed && regions[js.length - 2] == Region.COMMENT) {
        var open = js.length - 2
        while (open > 0 && regions[open - 1] == Region.COMMENT) open--
        if (js.startsWith("//", open)) {
            val message = "A // comment at the end hides the ) Datastar adds after the value. Use /* */ or remove it."
            return said(script.toExpression(open), text.trimEnd(::isJsSpace).length, message)
        }
    }
    val value = if (returnsValue) valueSplit(text, jsRegions(text)).start else 0
    val word = if (returnsValue) STATEMENT.matchAt(text, value)?.value else null
    if (word != null) {
        val instead = if (word == "if") " Write condition ? a : b." else ""
        return said(value, value + word.length, "This attribute needs a value, and $word is a statement.$instead")
    }

    val at = rewritten.toExpression(err.pos)
    val n = rewritten.rewrites.indexOfFirst { it.start == at }
    val r = rewritten.rewrites.getOrNull(n)?.takeIf { regions[it.start] == Region.CODE }
    if (r != null) {
        val start = script.toExpression(r.start)
        val written = js.substring(r.start, if (r.signal) r.end else r.end - 1)
        val opens = rewritten.writtenAt()[n] == err.pos
        // Only where a name is bound is the $ the client writes read alone, and what follows it refused.
        if (r.signal && (!opens || err.message == NOT_A_PARAMETER)) return said(start, start + written.length, nameWithout(written))
        if (opens && err.message?.startsWith("Unexpected") == true) {
            val apart =
                if (parses(text.substring(value, start))) " Separate two statements with ;, or put an operator between two values." else ""
            return said(start, start + written.length, "Unexpected $written.$apart")
        }
    }
    val before = js.substring(0, at).trimEnd(::isJsSpace).length
    val ended = rewritten.rewrites.lastOrNull { it.signal && it.end <= at }
    if (ended != null) {
        val start = script.toExpression(ended.start)
        val written = js.substring(ended.start, ended.end)
        if (ended.end == before && js.startsWith("=>", at)) return said(start, start + written.length, nameWithout(written))
        if (ended.end == at && js.getOrNull(at).isJsNamePart()) {
            var end = at
            while (js.getOrNull(end).isJsNamePart()) end++
            val message = "Datastar reads only ASCII letters, digits and _ in a signal's name, so it stops at $written."
            return said(start, start + end - ended.start, message)
        }
    }
    if (js.getOrNull(at) == '@' && regions[at] == Region.CODE) {
        val name = ACTION_NAME.matchAt(js, at)?.value ?: return null
        val start = script.toExpression(at)
        return said(start, start + name.length, "An action is called with parentheses: $name(...).")
    }
    val start = toText(err.pos)
    val end = minOf(toText(err.raisedAt), text.length)
    return when (err.message) {
        ASSIGNED_THROUGH_CHAIN -> {
            val target = text.substring(start, end).replace(ASSIGNMENT_END, "")
            val plain = target.replace("?.[", "[").replace("?.(", "(").replace("?.", ".")
            said(start, start + target.length, "?. cannot be assigned through. Write $plain instead.")
        }

        NOT_ASSIGNABLE -> {
            said(start, end, "$NOT_ASSIGNABLE.")
        }

        else -> {
            null
        }
    }
}

private fun nameWithout(written: String) = "$written is a signal here. Name the variable without the \$."

private val ACTION_NAME = regex("""@[A-Za-z_]\w*""")

/** The operator after the target of an assignment, or the word after that of a loop. */
private val ASSIGNMENT_END = regex("""(?:\s+(?:of|in)|\s*(?:[-+*/%&|^?<>]*=|\+\+|--))$""")

/** The names an expression subtracts from a signal without binding them: what Datastar hands it, and the browser's most read. */
private val SCOPE_NAMES = setOf("el", "evt", "window", "document", "Math")

/** Where the client wrote each of its rewrites in the text it gives, in their order. */
internal fun ClientRewrite.writtenAt(): IntArray {
    var grown = 0
    return IntArray(rewrites.size) { n ->
        val r = rewrites[n]
        (r.start + grown).also { grown += r.written.length - (r.end - r.start) }
    }
}

/**
 * How many functions each of the client's rewrites in [rewritten] stands in, in their order, by the tree of the text
 * ([scriptOrLiteral]); null where it does not parse, and no depth is known.
 */
internal fun rewriteDepths(rewritten: ClientRewrite): IntArray? {
    val parsed = scriptOrLiteral(rewritten.js)
    if (parsed.error != null) return null
    val depth = IntArray(rewritten.js.length + 2)
    for (node in parsed.nodes) {
        if (node.type != JsKind.FUNCTION && node.type != JsKind.ARROW) continue
        depth[node.start]++
        depth[node.end]--
    }
    for (i in 1 until depth.size) depth[i] += depth[i - 1]
    val at = rewritten.writtenAt()
    return IntArray(at.size) { depth[at[it]] }
}

/** An assignment after a signal, `= 1`, `+= 1`, or its update, `++`: not `==` or `=>`. */
private val ASSIGNS_AFTER = regex("""\s*(?:(?:[-+*/%&|^]|\*\*|<<|>>>?|&&|\|\||\?\?)?=(?![=>])|\+\+|--)""")

/** The actions besides the backend ones that change something: signals, the clipboard. */
private val SIDE_EFFECT_ACTIONS = setOf("setAll", "toggleAll", "clipboard")

/** Whether `++` or `--` stands before [at] in [text] as a prefix update, not as the postfix one of what precedes it. */
private fun updatedBefore(
    text: String,
    at: Int,
): Boolean {
    var k = at
    while (k > 0 && isJsSpace(text[k - 1])) k--
    if (k < 2 || !(text.startsWith("++", k - 2) || text.startsWith("--", k - 2))) return false
    var b = k - 2
    while (b > 0 && isJsSpace(text[b - 1])) b--
    val before = text.getOrNull(b - 1)
    return !(before.isJsNamePart() || before == ')' || before == ']')
}

/**
 * [js] read as a script. An expression that opens with `{` may be an object literal Datastar wraps
 * in `return (...)`, which a script reads as a block: when the script does not parse, such a text
 * is read once more as the one expression it then is.
 */
internal fun scriptOrLiteral(js: String): Parsed {
    val script = JsParser.parse(js)
    if (script.error == null || !js.trimStart().startsWith("{")) return script
    return JsParser.expression(js).takeIf { it.error == null } ?: script
}

/** The signal name typed so far just before [offset] (`$cou|` gives `cou`, `$|` gives ""), or null when not in a signal. */
internal fun signalPrefixAt(
    text: String,
    offset: Int,
): String? = SIGNAL_PREFIX.find(text.substring(0, offset.coerceIn(0, text.length)))?.let { it.groupValues[1] }

/** The action name typed so far just before [offset], or null when not in an action. */
internal fun actionPrefixAt(
    text: String,
    offset: Int,
): String? = ACTION_PREFIX.find(text.substring(0, offset.coerceIn(0, text.length)))?.let { it.groupValues[1] }
