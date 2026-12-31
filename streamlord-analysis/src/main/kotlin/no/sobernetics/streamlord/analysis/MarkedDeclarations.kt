package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/*
 * What one Kotlin file marks with `@DatastarExpression`, read from its text: the names, and each place where a value reaches one
 * of them. A mark whose declaration is not read here marks nothing, so what uses it is told of as before.
 */

/** A class, an interface or an object as its head is written. Its constructor's [brackets] and its [body] are where they open, or -1. */
internal class ClassHead(
    /** Null for an object expression, `object : Loads { }`. */
    val name: String?,
    /** What stands before `class` or `interface`: `data`, `enum`, or the `fun` of a `fun interface`. */
    val kind: String,
    val brackets: Int,
    val body: Int,
    val supertypes: Set<String>,
)

/** A declaration that overrides one: which, where its name or brackets are, and what makes its value. */
internal class OverridingDeclaration(
    val overrides: MarkedOverride,
    val at: Int,
    val function: Boolean,
    val places: () -> List<ExpressionPlace>,
)

/** What a file marks: its [names]; where each marked declaration is, by its name or by a function's brackets; and what makes them. */
internal class FileMarks(
    val names: MarkedNames,
    val declared: Set<Int>,
    val functions: Set<Int>,
    /** The functions whose receiver is marked, by where their brackets open. */
    val receivers: Set<Int>,
    val places: List<ExpressionPlace>,
    val overriding: List<OverridingDeclaration>,
    /** For each function on its own brackets, where each of its parameters starts. */
    val parameters: (Int) -> List<Int>,
)

private val MARK_WRITTEN = regex("""@(?:([a-z]+)\s*:\s*)?(?:[\p{L}_][\p{L}\p{Nd}_]*\.)*$EXPRESSION_MARK(?![\p{L}\p{Nd}_])""")

internal const val DECLARATION_MODIFIER =
    """(?:public|private|protected|internal|open|final|abstract|override|inline|infix|operator|tailrec|suspend|external|""" +
        """expect|actual|lateinit|vararg|noinline|crossinline)(?![\p{L}\p{Nd}_])"""

private val MODIFIER_AT = regex(DECLARATION_MODIFIER)

private val DECLARES = regex("""(fun|val|var)(?![\p{L}\p{Nd}_])""")

private val PROPERTY_WORD = regex("""(?<![\p{L}\p{Nd}_.`])va[lr](?![\p{L}\p{Nd}_])""")

private val CLASS_WORD = regex("""(?<![\p{L}\p{Nd}_.:`])(?:class|interface|object)(?![\p{L}\p{Nd}_`])""")

private val CLASS_KIND = regex("""\b(data|enum|fun)\s+(?:(?:public|private|protected|internal|open|sealed|inner|expect|actual)\s+)*$""")

/** The words before a class's name or its body that are part of its head. */
private val CONSTRUCTOR_WORD = regex("""(?:public|private|protected|internal|constructor)(?![\p{L}\p{Nd}_])""")

/** How far before a declaration its modifiers are read. */
private const val MODIFIERS_REACH = 200

/** Whether the function written before the place it is matched to end at overrides one. */
private val OVERRIDES_ONE = regex("""\boverride\s+(?:[a-z]+\s+)*(?:fun|va[lr])\s[^\n;={}]*$""")

private val OVERRIDING_PARAMETER = regex("""^[^=:]*\boverride\s+(?:[a-z]+\s+)*va[lr]\s""")

private val INFIX_FUNCTION = regex("""\binfix\s+(?:[a-z]+\s+)*fun\s[^\n;={}]*$""")

private val RETURN = regex("""(?<![\p{L}\p{Nd}_.`])return(?![\p{L}\p{Nd}_])(?:@([\p{L}_][\p{L}\p{Nd}_]*))?""")

private val SETS_FIELD = regex("""(?<![\p{L}\p{Nd}_.`])field\s*\+?=(?!=)""")

private val ACCESSOR = regex("""([gs]et)\s*\(\s*([\p{L}_][\p{L}\p{Nd}_]*)?[^()]*\)""")

private val LAZY = regex("""(?:kotlin\s*\.\s*)?lazy\s*(?:\([^(){}]*\)\s*)?\{""")

private val TYPE_ALIAS =
    regex("""\btypealias\s+([\p{L}_][\p{L}\p{Nd}_]*)(?:<[^=\n]*>)?\s*=\s*(?:[\p{L}_][\p{L}\p{Nd}_]*\.)*([\p{L}_][\p{L}\p{Nd}_]*)""")

/** What [src] marks. [functions] are the ones its walker read, by name. */
internal class MarkReader(
    private val src: String,
    private val code: BooleanArray,
    private val comments: BooleanArray,
    private val types: IntArray,
    private val functions: Map<String, List<FunctionDeclaration>>,
) {
    /** For each character the bracket open around it, -1 at the top level, and for each bracket where it closes. */
    private val around = IntArray(src.length + 1) { -1 }
    private val closes = HashMap<Int, Int>()

    /** The functions, by where their brackets open. */
    private val named = HashMap<Int, Pair<String, FunctionDeclaration>>()
    private val opens: List<Int>

    private val heads: List<ClassHead>
    private val byBracket = HashMap<Int, ClassHead>()

    private val parts = HashMap<Int, List<IntRange>>()

    init {
        val open = ArrayList<Int>()
        for (k in src.indices) {
            val closing = code[k] && src[k] in ")]}"
            if (closing && open.isNotEmpty()) closes[open.removeAt(open.lastIndex)] = k
            around[k] = open.lastOrNull() ?: -1
            if (code[k] && src[k] in "([{") open += k
        }
        for ((name, list) in functions) {
            for (f in list) named[f.open] = name to f
        }
        opens = named.keys.sorted()
        heads =
            CLASS_WORD
                .findAll(src)
                .filter { code[it.range.first] }
                .mapNotNull { head(it) }
                .toList()
        for (h in heads) {
            if (h.brackets >= 0) byBracket[h.brackets] = h
            if (h.body >= 0) byBracket[h.body] = h
        }
    }

    /** Where the class or the function around [at] opens its brackets. */
    fun holder(at: Int): ClassHead? = byBracket[around[at]]

    /** The class whose body [at] is in, however deep. */
    fun classAround(at: Int): ClassHead? {
        var k = around[at]
        while (k >= 0) {
            byBracket[k]?.takeIf { it.body == k }?.let { return it }
            k = around[k]
        }
        return null
    }

    fun openAround(at: Int): Int = around[at]

    /** Where the bracket at [open] closes, the end of the file where it is still open. */
    private fun closeOf(open: Int): Int = closes[open] ?: src.length

    private fun past(open: Int): Int = minOf(closeOf(open) + 1, src.length)

    /** Whether the bracket at [at] is of a declaration, a function's or a class's constructor's, and no call's. */
    fun declares(at: Int): Boolean = at in named || byBracket[at]?.brackets == at

    /** Past white space and comments from [from]. */
    private fun skip(from: Int): Int {
        var k = from
        while (k < src.length && (src[k].isWhitespace() || comments[k])) k++
        return k
    }

    /** The name at [from], in backticks or not, and just past it. */
    private fun nameAt(from: Int): Pair<String, Int>? {
        if (src.getOrNull(from) == '`') {
            val end = src.indexOf('`', from + 1)
            return if (end < 0) null else src.substring(from + 1, end) to end + 1
        }
        if (src.getOrNull(from)?.let { it.isLetter() || it == '_' } != true) return null
        var end = from
        while (isWordPart(src.getOrNull(end))) end++
        return src.substring(from, end) to end
    }

    private fun head(m: MatchResult): ClassHead? {
        val word = m.value
        val kind =
            CLASS_KIND
                .find(src.substring(maxOf(0, m.range.first - MODIFIERS_REACH), m.range.first))
                ?.groupValues
                ?.get(1)
                .orEmpty()
        var k = skip(m.range.last + 1)
        val name = nameAt(k)?.also { k = it.second }?.first
        if (name == null && (word != "object" || src.getOrNull(k).let { it != ':' && it != '{' })) return null
        if (types.getOrElse(k) { -1 } > k) k = types[k] + 1
        var brackets = -1
        var body = -1
        val supertypes = LinkedHashSet<String>()
        while (true) {
            k = skip(k)
            when (src.getOrNull(k)) {
                '@' -> {
                    k = annotationEnd(src, code, types, k).takeIf { it > k } ?: break
                }

                '(' -> {
                    if (brackets >= 0) break
                    brackets = k
                    k = past(k)
                }

                ':' -> {
                    k = supertypes(k + 1, supertypes)
                    if (src.getOrNull(k) == '{') body = k
                    break
                }

                '{' -> {
                    body = k
                    break
                }

                else -> {
                    k = CONSTRUCTOR_WORD.matchAt(src, k)?.let { it.range.last + 1 } ?: break
                }
            }
        }
        return ClassHead(name, kind, brackets, body, supertypes)
    }

    /** Reads the supertypes written from [from] into [into], and gives where they end: at the class's body, or its statement's end. */
    private fun supertypes(
        from: Int,
        into: MutableSet<String>,
    ): Int {
        var k = skip(from)
        var starts = true
        while (k < src.length) {
            if (!code[k]) {
                k++
            } else if (starts) {
                // The last of a name with its package.
                val (name, end) = nameAt(k) ?: return k
                k = end
                if (src.getOrNull(k) == '.') {
                    k++
                } else {
                    into += name
                    starts = false
                }
            } else if (types[k] > k) {
                k = types[k] + 1
            } else if (src[k] == '(' || src[k] == '[') {
                k = past(k)
            } else if (src[k] == ',') {
                starts = true
                k = skip(k + 1)
            } else if (src[k] in "{});=") {
                return k
            } else if (src[k] == '\n' && src.getOrNull(skip(k)) != '{' && lineEnds(src, code, comments, types, k)) {
                return k
            } else {
                k++
            }
        }
        return k
    }

    /** Just past the type written from [from]. */
    private fun typeEnd(from: Int): Int {
        var k = from
        var wanted = true
        while (true) {
            val next = skip(k)
            val c = src.getOrNull(next) ?: return k
            when {
                wanted && c == '@' -> {
                    k = annotationEnd(src, code, types, next).takeIf { it > next } ?: return k
                }

                wanted && c == '(' -> {
                    k = past(next)
                    wanted = false
                }

                wanted -> {
                    val (name, end) = nameAt(next) ?: return k
                    k = end
                    wanted = name == "suspend"
                }

                types.getOrElse(next) { -1 } > next -> {
                    k = types[next] + 1
                }

                c == '?' -> {
                    k = next + 1
                }

                c == '.' -> {
                    k = next + 1
                    wanted = true
                }

                src.startsWith("->", next) -> {
                    k = next + 2
                    wanted = true
                }

                else -> {
                    return k
                }
            }
        }
    }

    /** Where the expression that starts at [from] ends: with its line, where nothing carries it on, a comma or the bracket around it. */
    private fun valueEnd(from: Int): Int {
        var k = from
        while (k < src.length) {
            if (code[k]) {
                val c = src[k]
                if (c in "([{") {
                    k = past(k)
                    continue
                }
                // The comma of `mapOf<String, String>(...)` ends nothing.
                if (types[k] > k) {
                    k = types[k] + 1
                    continue
                }
                if (c in ")]},;" || (c == '\n' && lineEnds(src, code, comments, types, k))) break
            }
            k++
        }
        while (k > from && (src[k - 1].isWhitespace() || comments[k - 1])) k--
        return k
    }

    fun value(
        from: Int,
        name: String,
    ): List<ExpressionPlace> {
        val start = skip(from)
        val end = valueEnd(start)
        return if (end > start) listOf(ExpressionPlace(start, end, name)) else emptyList()
    }

    /** Whether the first bracket opened in [place] is closed, as one still being typed is not. */
    fun closes(place: ExpressionPlace): Boolean {
        val open = (place.start until place.end).firstOrNull { code[it] && src[it] in "([{" } ?: return true
        return open in closes
    }

    /** Where the brackets of the function open whose receiver is `this` at [at]; null in a lambda, which may have one of its own. */
    fun receiverAt(at: Int): Int? {
        fun braceAround(k: Int): Int = generateSequence(around[k]) { around[it] }.first { it < 0 || src[it] == '{' }
        val open = opens.lastOrNull { it < at } ?: return null
        val body = bodyOf(open)
        if (body < 0) return null
        val own = if (src[body] == '=') at < valueEnd(skip(body + 1)) && braceAround(at) == braceAround(open) else braceAround(at) == body
        return open.takeIf { own }
    }

    /** What the body from the brace [open] gives each time it returns, from the function itself or to one of [labels]. */
    private fun returned(
        open: Int,
        name: String,
        labels: Set<String>,
        lambda: Boolean = false,
    ): List<ExpressionPlace> {
        val own = if (lambda) emptySet() else nestedBodies(open)
        return RETURN
            .findAll(src.substring(open, closeOf(open)))
            .filter { r ->
                val at = open + r.range.first
                val label = r.groups[1]?.value
                code[at] && (label in labels || (label == null && !lambda && !inside(at, open, own)))
            }.flatMap { value(open + it.range.last + 1, name) }
            .toList()
    }

    /** The bodies of the functions declared in the braces [open] opens. */
    private fun nestedBodies(open: Int): Set<Int> {
        val out = HashSet<Int>()
        var i = opens.binarySearch(open).let { if (it < 0) -it - 1 else it }
        val close = closeOf(open)
        while (i < opens.size && opens[i] < close) bodyOf(opens[i++]).takeIf { src.getOrNull(it) == '{' }?.let { out += it }
        return out
    }

    /** Whether [at] is in one of the braces [bodies], before those of [open]. */
    private fun inside(
        at: Int,
        open: Int,
        bodies: Set<Int>,
    ): Boolean {
        if (bodies.isEmpty()) return false
        var k = around[at]
        while (k > open) {
            if (k in bodies) return true
            k = around[k]
        }
        return false
    }

    /** Where the body of the function whose brackets open at [open] starts: its `=` or its brace, -1 where it has none. */
    private fun bodyOf(open: Int): Int {
        var k = skip(past(open))
        if (src.getOrNull(k) == ':') k = skip(typeEnd(k + 1))
        if (src.startsWith("where", k) && !isWordPart(src.getOrNull(k + 5))) {
            while (k < src.length && !(code[k] && src[k] in "={});")) k = if (types[k] > k) types[k] + 1 else k + 1
        }
        return if (k < src.length && src[k] in "={") k else -1
    }

    /** What the function whose brackets open at [open] returns. */
    fun returned(
        open: Int,
        name: String,
    ): List<ExpressionPlace> {
        val body = bodyOf(open)
        if (body < 0) return emptyList()
        return if (src[body] == '=') value(body + 1, name) else returned(body, name, setOf(name))
    }

    /** What the lambda [open] opens, given to a call of [call], gives: its last statement, and each `return@call`. */
    fun lambdaGives(
        open: Int,
        call: String,
        name: String,
    ): List<ExpressionPlace> {
        val close = closeOf(open)
        var k = open + 1 + (LAMBDA_HEAD.find(src.substring(open + 1, minOf(close, open + 1 + MODIFIERS_REACH)))?.value?.length ?: 0)
        var last = -1
        while (k < close) {
            k = skip(k)
            if (k >= close) break
            last = k
            k = maxOf(valueEnd(k), k + 1)
            while (k < close && src[k] == ';') k++
        }
        val returns = returned(open, name, setOf(call), lambda = true)
        return (if (last < 0 || RETURN.matchAt(src, last) != null) emptyList() else value(last, name)) + returns
    }

    /** What makes the property [name], read from [from] just past it: its value or its delegate, its getter and what its setter keeps. */
    private fun propertyMade(
        from: Int,
        name: String,
    ): List<ExpressionPlace> {
        val out = ArrayList<ExpressionPlace>()
        var k = skip(from)
        if (src.getOrNull(k) == ':') k = skip(typeEnd(k + 1))
        if (src.getOrNull(k) == '=') {
            out += value(k + 1, name)
            k = valueEnd(skip(k + 1))
        } else if (src.startsWith("by", k) && !isWordPart(src.getOrNull(k + 2))) {
            k = skip(k + 2)
            val lazy = LAZY.matchAt(src, k)
            out +=
                if (lazy != null) {
                    lambdaGives(lazy.range.last, "lazy", name)
                } else {
                    // `by ::other` gives what the other one does.
                    val end = valueEnd(k)
                    val other = src.lastIndexOf("::", end).takeIf { it >= k && KOTLIN_NAME.matchEntire(src.substring(it + 2, end)) != null }
                    listOf(ExpressionPlace(other?.plus(2) ?: k, end, name))
                }
            k = valueEnd(k)
        }
        while (true) {
            k = skip(k)
            if (src.getOrNull(k) == ';') k = skip(k + 1)
            if (src.getOrNull(k) == '@') {
                k = annotationEnd(src, code, types, k).takeIf { it > k } ?: break
                continue
            }
            val modifier = MODIFIER_AT.matchAt(src, k)
            if (modifier != null) {
                k = modifier.range.last + 1
                continue
            }
            val accessor = ACCESSOR.matchAt(src, k)?.takeIf { !isWordPart(src.getOrNull(k - 1)) } ?: break
            k = skip(accessor.range.last + 1)
            if (src.getOrNull(k) == ':') k = skip(typeEnd(k + 1))
            val getter = accessor.groupValues[1] == "get"
            when (src.getOrNull(k)) {
                '=' -> {
                    if (getter) out += value(k + 1, name)
                    k = valueEnd(skip(k + 1))
                }

                '{' -> {
                    val close = closeOf(k)
                    if (getter) {
                        out += returned(k, name, setOf("get"))
                    } else {
                        for (s in SETS_FIELD.findAll(src.substring(k, close))) {
                            if (code[k + s.range.first]) out += value(k + s.range.last + 1, name)
                        }
                        // What the setter is given is judged where the property is assigned to.
                        out.removeAll { src.substring(it.start, it.end) == accessor.groupValues[2] }
                    }
                    k = past(k)
                }

                else -> {
                    break
                }
            }
        }
        return out
    }

    /** The name a `val` or `var` whose word ends at [from] declares, where it is and just past it, and whether it is an extension's. */
    private fun propertyName(from: Int): PropertyName? {
        var k = skip(from)
        if (types.getOrElse(k) { -1 } > k) k = skip(types[k] + 1)
        var extends = false
        while (true) {
            val (name, end) = nameAt(k) ?: return null
            var next = end
            if (types.getOrElse(next) { -1 } > next) next = types[next] + 1
            if (src.getOrNull(next) == '?') next++
            next = skip(next)
            if (src.getOrNull(next) != '.') return PropertyName(name, k, end, extends)
            k = skip(next + 1)
            extends = true
        }
    }

    private class PropertyName(
        val name: String,
        val at: Int,
        val end: Int,
        val extends: Boolean,
    )

    /** Each part between the commas of the brackets at [open]. */
    private fun partsOf(open: Int): List<IntRange> =
        parts.getOrPut(open) {
            val out = ArrayList<IntRange>()
            val close = closeOf(open)
            var from = open + 1
            var k = from
            while (k < close) {
                if (types[k] > k) {
                    k = types[k] + 1
                    continue
                }
                if (code[k] && src[k] in "([{") {
                    k = past(k)
                    continue
                }
                if (code[k] && src[k] == ',') {
                    out += from until k
                    from = k + 1
                }
                k++
            }
            if (skip(from) < close) out += from until close
            out
        }

    /** Which of [parts] holds [at], or -1. */
    private fun indexOf(
        parts: List<IntRange>,
        at: Int,
    ): Int {
        val i = parts.binarySearch { if (at in it) 0 else it.first.compareTo(at) }
        return if (i < 0) -1 else i
    }

    /** Past the annotations and modifiers from [from], and past a `val` or `var` where [property]. */
    private fun pastModifiers(
        from: Int,
        property: Boolean = false,
    ): Int {
        var k = skip(from)
        while (true) {
            val next =
                if (src.getOrNull(k) == '@') {
                    annotationEnd(src, code, types, k)
                } else {
                    (MODIFIER_AT.matchAt(src, k) ?: PROPERTY_WORD.takeIf { property }?.matchAt(src, k))?.let { it.range.last + 1 } ?: k
                }
            if (next <= k) return k
            k = skip(next)
        }
    }

    private class Shape(
        val names: List<String>,
        val required: Int,
        val vararg: Int,
    )

    private val shapes = HashMap<Int, Shape>()

    /** Where the default value of the parameter written in [part] starts, or -1. */
    private fun defaultOf(part: IntRange): Int {
        val name = nameAt(pastModifiers(part.first, true)) ?: return -1
        val colon = skip(name.second).takeIf { src.getOrNull(it) == ':' } ?: return -1
        return skip(typeEnd(colon + 1)).takeIf { it <= part.last && src[it] == '=' }?.plus(1) ?: -1
    }

    private fun shape(open: Int): Shape =
        shapes.getOrPut(open) {
            val all = partsOf(open)
            val names = all.map { nameAt(pastModifiers(it.first, true))?.first.orEmpty() }
            val vararg = all.indexOfFirst { VARARG_WORD.containsMatchIn(src.substring(it.first, pastModifiers(it.first))) }
            Shape(names, all.withIndex().count { (n, part) -> n != vararg && defaultOf(part) < 0 }, vararg)
        }

    private fun parameter(
        open: Int,
        index: Int,
    ): MarkedParameter {
        val s = shape(open)
        val infix = INFIX_FUNCTION.containsMatchIn(src.substring(maxOf(0, open - MODIFIERS_REACH), open))
        val part = partsOf(open)[index]
        val type = src.substring(part.first, defaultOf(part).takeIf { it >= 0 } ?: (part.last + 1))
        val most = if (s.vararg < 0) s.names.size else null
        return MarkedParameter(s.names[index], index, index == s.vararg, s.required, most, infix, "->" in type)
    }

    /** Whether the function whose brackets open at [at] is written with `override`. */
    private fun overrides(at: Int) = OVERRIDES_ONE.containsMatchIn(src.substring(maxOf(0, at - MODIFIERS_REACH), minOf(at, src.length)))

    fun read(names: Map<String, List<Declaration>>): FileMarks {
        val values = HashSet<String>()
        val others = HashSet<String>()
        val parameters = HashMap<String, LinkedHashSet<MarkedParameter>>()
        val owners = HashMap<String, MutableSet<String>>()
        val lambdas = HashMap<String, String>()
        val markedFunctions = HashSet<Int>()
        val receivers = HashMap<Int, String>()
        val declared = HashSet<Int>()
        val places = LinkedHashSet<ExpressionPlace>()
        val properties =
            PROPERTY_WORD
                .findAll(src)
                .map { it.range.first }
                .filter { code[it] }
                .toList()

        fun own(
            name: String,
            cls: ClassHead?,
        ) {
            cls?.name?.let { owners.getOrPut(name) { HashSet() } += it }
        }

        /** Marks the property whose `val` or `var` stands at [at]. */
        fun property(at: Int) {
            val p = propertyName(at + 3) ?: return
            declared += p.at
            values += p.name
            own(p.name, holder(at))
            places += propertyMade(p.end, p.name)
        }

        fun parameter(at: Int) {
            val open = around[at]
            val all = if (open >= 0 && src[open] == '(') partsOf(open) else return
            // A parameter is kept from where the whole of it starts, its annotations among it.
            val index = indexOf(all, at).takeIf { it >= 0 } ?: return
            val head = byBracket[open]
            val function = named[open]
            val cls = head ?: holder(open)
            val of = head?.name ?: function?.first?.let { if (it == "constructor") cls?.name else it } ?: return
            val p = parameter(open, index)
            declared += all[index].first
            defaultOf(all[index]).takeIf { it >= 0 }?.let { places += value(it, p.name) }
            if (function?.second?.local != true) parameters.getOrPut(of) { LinkedHashSet() } += p
            if (function != null) own(of, cls)
            if (head != null && PROPERTY_WORD.matchAt(src, pastModifiers(all[index].first)) != null) {
                values += p.name
                own(p.name, head)
                if (head.kind == "data") parameters.getOrPut("copy") { LinkedHashSet() } += p.copy(required = 0)
            }
        }
        // Read from the last, so a mark before others goes on from what was read past them.
        val past = HashMap<Int, Int>()
        if (EXPRESSION_MARK in src && imports(src, code, HTML_PACKAGE, EXPRESSION_MARK)) {
            for (m in MARK_WRITTEN.findAll(src).toList().asReversed()) {
                if (!code[m.range.first]) continue
                var k = m.range.last + 1
                // Only empty brackets, as the annotation takes nothing.
                if (src.getOrNull(skip(k)) == '(' && src.getOrNull(skip(skip(k) + 1)) == ')') k = skip(skip(k) + 1) + 1
                k = skip(k)
                while (k < src.length) {
                    val known = past[k]
                    if (known != null) {
                        k = known
                        break
                    }
                    val next =
                        if (src[k] == '@') {
                            annotationEnd(src, code, types, k)
                        } else {
                            MODIFIER_AT.matchAt(src, k)?.let { it.range.last + 1 } ?: k
                        }
                    if (next <= k) break
                    k = skip(next)
                }
                past[m.range.first] = k
                val word = DECLARES.matchAt(src, k)?.groupValues?.get(1)
                val open = around[m.range.first]
                val inBrackets = open >= 0 && src[open] == '('
                when {
                    word == "fun" -> {
                        val at = opens.getOrNull(opens.binarySearch(k).let { if (it < 0) -it - 1 else it }) ?: continue
                        // The brackets of another, where those of this one are not read.
                        if ((k until at).any { code[it] && src[it] in "{};=" } || !markedFunctions.add(at)) continue
                        val (name, f) = named.getValue(at)
                        places += returned(at, name)
                        if (f.local) continue
                        values += name
                        val cls = holder(k)
                        own(name, cls)
                        if (cls?.kind == "fun") cls.name?.let { lambdas[it] = name }
                    }

                    inBrackets -> {
                        parameter(m.range.first)
                    }

                    word != null -> {
                        property(k)
                    }

                    // Before a function's receiver, `fun @receiver:DatastarExpression String.negated()`.
                    m.groups[1]?.value == "receiver" -> {
                        val at = opens.getOrNull(opens.binarySearch(k).let { if (it < 0) -it - 1 else it }) ?: continue
                        if ((k until at).none { code[it] && src[it] in "{};=" }) receivers[at] = named.getValue(at).first
                    }

                    // On the getter, below its property.
                    m.groups[1] == null && ACCESSOR.matchAt(src, k)?.groupValues?.get(1) == "get" -> {
                        val i = properties.binarySearch(k).let { -it - 2 }
                        properties.getOrNull(i)?.takeIf { around[it] == around[k] }?.let { property(it) }
                    }
                }
            }
        }

        val overriding = ArrayList<OverridingDeclaration>()

        /** Notes that what is at [at] overrides [name], or where its class is not read that something else has the name. */
        fun overriding(
            name: String,
            cls: ClassHead?,
            at: Int,
            function: Boolean,
            parameter: MarkedParameter? = null,
            made: () -> List<ExpressionPlace>,
        ) {
            if (cls == null || cls.supertypes.isEmpty()) {
                others += name
            } else {
                overriding +=
                    OverridingDeclaration(MarkedOverride(name, cls.supertypes, parameter?.let { cls.name }, parameter), at, function, made)
            }
        }
        for ((name, list) in functions) {
            for (f in list) {
                if (f.local || f.open in markedFunctions) continue
                if (overrides(f.open)) {
                    overriding(name, holder(f.open), f.open, true) { returned(f.open, name) }
                } else {
                    others += name
                }
            }
        }
        for ((name, list) in names) {
            for (d in list) {
                if (!(d.shared || d.property) || d.at in declared) continue
                if (!d.property) {
                    if (overrides(d.at + name.length + 1)) {
                        overriding(name, holder(d.at), d.at, false) { propertyMade(d.at + name.length, name) }
                    } else {
                        others += name
                    }
                    continue
                }
                val open = around[d.at]
                val index = if (open < 0) -1 else indexOf(partsOf(open), d.at)
                if (index >= 0 && OVERRIDING_PARAMETER.containsMatchIn(src.substring(d.at, partsOf(open)[index].last + 1))) {
                    overriding(name, byBracket[open], d.at, false, parameter(open, index)) {
                        defaultOf(partsOf(open)[index]).let { if (it < 0) emptyList() else value(it, name) }
                    }
                } else {
                    others += name
                }
            }
        }
        // An extension is no name the walker keeps.
        for (at in properties) propertyName(at + 3)?.takeIf { it.extends && it.at !in declared }?.let { others += it.name }
        val supertypes = HashMap<String, Set<String>>()
        for (h in heads) {
            if (h.name != null && h.supertypes.isNotEmpty()) supertypes[h.name] = supertypes[h.name].orEmpty() + h.supertypes
        }
        return FileMarks(
            MarkedNames(
                values,
                others,
                parameters.mapValues { it.value.toSet() },
                owners,
                overriding.mapTo(HashSet()) { it.overrides },
                supertypes,
                lambdas,
                TYPE_ALIAS.findAll(src).filter { code[it.range.first] }.associate { it.groupValues[1] to it.groupValues[2] },
                receivers.values.toSet(),
            ),
            declared,
            markedFunctions,
            receivers.keys,
            places.toList(),
            overriding,
        ) { open -> partsOf(open).map { it.first } }
    }

    private companion object {
        val VARARG_WORD = regex("""\bvararg\b""")
    }
}
