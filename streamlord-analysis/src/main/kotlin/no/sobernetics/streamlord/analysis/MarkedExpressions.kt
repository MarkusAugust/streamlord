package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * What `@DatastarExpression` marks: a function that returns an expression, a property that holds one, a parameter that is given
 * one. Where it is used it is an expression of the author's own; what makes it is judged as any expression is.
 */

/** The annotation's name, as the DSL declares it. */
internal const val EXPRESSION_MARK = "DatastarExpression"

/** A marked parameter: its name, its place among the parameters, and whether it is a `vararg`, which takes every argument from there on. */
@InternalStreamlordApi
public data class MarkedParameter(
    val name: String,
    val index: Int,
    val vararg: Boolean = false,
)

/**
 * The names Kotlin files mark: the functions and properties of [values], and the [parameters] by the function they are of, or the
 * class whose constructor takes them. The text of a call does not say whose function it means, so a name that something else
 * bears too, which is not marked, is in [others] and says nothing.
 */
@InternalStreamlordApi
public data class MarkedNames(
    val values: Set<String> = emptySet(),
    val others: Set<String> = emptySet(),
    val parameters: Map<String, List<MarkedParameter>> = emptyMap(),
) {
    /** These and [more], as one project has them. */
    internal operator fun plus(more: MarkedNames): MarkedNames =
        if (more == NONE) {
            this
        } else if (this == NONE) {
            more
        } else {
            MarkedNames(values + more.values, others + more.others, parameters + more.parameters)
        }

    /** Whether each function and property named [name] is marked, and one is. */
    internal fun has(name: String): Boolean = name in values && name !in others

    internal companion object {
        val NONE = MarkedNames()

        /** What [files] mark together, with no more of the names that are not marked than those that stand in the way. */
        fun of(files: Iterable<MarkedNames>): MarkedNames {
            val values = files.flatMapTo(HashSet()) { it.values }
            if (values.isEmpty() && files.all { it.parameters.isEmpty() }) return NONE
            val others = HashSet<String>()
            val parameters = HashMap<String, List<MarkedParameter>>()
            for (f in files) {
                f.others.filterTo(others) { it in values }
                parameters += f.parameters
            }
            return MarkedNames(values, others, parameters)
        }
    }
}

/**
 * A place of a Kotlin file that is an expression by a mark, from [start] to [end]: what a marked function returns or a marked
 * property is set to, or what a marked parameter is given; and the name of the one that is marked, [of].
 */
@InternalStreamlordApi
public data class ExpressionPlace(
    val start: Int,
    val end: Int,
    val of: String,
)

/** What a file marks: its [names], where each marked property and parameter is written, and what the marked ones are made of. */
internal class FileMarks(
    val names: MarkedNames,
    val declared: Set<Int>,
    val places: List<ExpressionPlace>,
)

private val MARK_WRITTEN = regex("""@(?:([a-z]+)\s*:\s*)?(?:[\p{L}_][\p{L}\p{Nd}_]*\.)*$EXPRESSION_MARK(?![\p{L}\p{Nd}_])(?:\s*\(\s*\))?""")

private val MODIFIER =
    regex(
        """(?:public|private|protected|internal|open|final|abstract|override|inline|infix|operator|tailrec|suspend|external|""" +
            """expect|actual|lateinit|vararg|noinline|crossinline)(?![\p{L}\p{Nd}_])""",
    )

private val DECLARES = regex("""(fun|val|var)(?![\p{L}\p{Nd}_])""")

private val KOTLIN_NAME_AT = regex("""[\p{L}_][\p{L}\p{Nd}_]*""")

/** What may stand between a property's name and what its getter gives, up to the `=` or the brace before it. */
private val GETTER =
    regex("""\s*(?::[\p{L}\p{Nd}_.<>?,* \t]+)?\s*(?:@[\p{L}_][\p{L}\p{Nd}_.]*\s*)*get\s*\(\s*\)\s*(?::[\p{L}\p{Nd}_.<>?,* \t]+)?\s*[={]""")

/** How far before a name its modifiers are read. */
private const val OVERRIDE_REACH = 200

private val GIVES_BACK = regex("""\breturn\s+""")

/** Whether the function or property written before the place it is matched to end at overrides one: it has that one's mark. */
private val OVERRIDES_ONE = regex("""\boverride\s+(?:[a-z]+\s+)*(?:fun|va[lr])\s[^\n;={}]*$""")

/** What [src] marks, by the names and functions its walker read, [names] and [functions]. */
internal fun fileMarks(
    src: String,
    code: BooleanArray,
    types: IntArray,
    names: Map<String, List<Declaration>>,
    functions: Map<String, List<FunctionDeclaration>>,
    classes: Map<String, ClassOpens>,
): FileMarks {
    val markedFunctions = HashSet<Int>()
    val declared = HashSet<Int>()
    val parameters = HashMap<String, List<MarkedParameter>>()
    val places = ArrayList<ExpressionPlace>()
    val byOpen = functions.flatMap { (name, list) -> list.map { it.open to (name to it) } }.sortedBy { it.first }

    fun parameter(
        at: Int,
        name: String,
    ) {
        val open = enclosing(src, code, at)
        if (open < 0) return
        val before = splitTopLevel(src.substring(open + 1, at), types, open + 1)
        val of =
            byOpen.firstOrNull { it.first == open }?.second?.first
                ?: classes.entries.firstOrNull { it.value.ctor == open }?.key ?: return
        val vararg = regex("""\bvararg\b""").containsMatchIn(before.last())
        parameters[of] = parameters[of].orEmpty() + MarkedParameter(name, before.size - 1, vararg)
    }

    val operands = Operands(src, code, types)

    /** The value written at [from], of the one named [name]; nothing where the next line goes on with it, which is not read. */
    fun place(
        from: Int,
        newlines: Boolean,
        name: String,
    ) {
        val start = pastWhiteSpace(src, from)
        val end = operands.expressionEnd(start, newlines)
        if (end > start &&
            src.getOrNull(pastWhiteSpace(src, end)).let { it == null || it !in ".?" }
        ) {
            places += ExpressionPlace(start, end, name)
        }
    }

    /** What the getter read from [from] gives, of the property [name]. */
    fun getter(
        from: Int,
        name: String,
    ) {
        val opens = GETTER.matchAt(src, from)?.range?.last ?: return
        if (src[opens] == '=') return place(opens + 1, false, name)
        val end = operands.expressionEnd(opens + 1, true)
        for (r in GIVES_BACK.findAll(src.substring(opens + 1, end))) {
            if (code[opens + 1 + r.range.first]) place(opens + 2 + r.range.last, false, name)
        }
    }

    for (m in MARK_WRITTEN.findAll(src)) {
        if (!code[m.range.first]) continue
        var k = m.range.last + 1
        while (k < src.length) {
            val next =
                when {
                    src[k].isWhitespace() || !code[k] -> k + 1
                    src[k] == '@' -> annotationEnd(src, code, types, k)
                    else -> MODIFIER.matchAt(src, k)?.let { it.range.last + 1 } ?: k
                }
            if (next == k) break
            k = next
        }
        val word = DECLARES.matchAt(src, k)?.groupValues?.get(1)
        if (word == "fun") {
            val (open, found) = byOpen.firstOrNull { it.first > k } ?: continue
            markedFunctions += open
            for (v in found.second.written) if (v.end > v.start) places += ExpressionPlace(v.start, v.end, found.first)
        } else {
            if (word != null) k += word.length
            while (k < src.length && (src[k].isWhitespace() || !code[k])) k++
            // A mark on something else, a type or an enum's entry, is of nothing declared here.
            val name = KOTLIN_NAME_AT.matchAt(src, k)?.value ?: continue
            if (word == null && name == "get" && GETTER.matchAt(src, k) != null) {
                val (of, d) =
                    names.flatMap { (n, all) -> all.map { n to it } }.filter { it.second.at < k }.maxByOrNull { it.second.at }
                        ?: continue
                declared += d.at
                getter(k, of)
                continue
            }
            // A parameter is kept from where the whole of it starts, its annotations among it.
            val d = names[name]?.filter { it.at <= k }?.maxByOrNull { it.at } ?: continue
            declared += d.at
            if (word == null || d.property) {
                parameter(k, name)
                val rest = src.substring(k, operands.expressionEnd(k, true))
                rest.indexOf('=').takeIf { it > 0 && code[k + it] }?.let { place(k + it + 1, true, name) }
            } else {
                d.value?.takeIf { it.end > it.start && !it.getter }?.let { places += ExpressionPlace(it.start, it.end, name) }
                getter(k + name.length, name)
            }
        }
    }
    val values = HashSet<String>()
    val others = HashSet<String>()

    fun overrides(at: Int) = OVERRIDES_ONE.containsMatchIn(src.substring(maxOf(0, at - OVERRIDE_REACH), at))
    for ((name, list) in functions) {
        for (f in list) {
            if (!f.local &&
                (f.open in markedFunctions || !overrides(f.open))
            ) {
                (if (f.open in markedFunctions) values else others) += name
            }
        }
    }
    for ((name, list) in names) {
        for (d in list) {
            if ((d.shared || d.property) &&
                (d.at in declared || !overrides(d.at))
            ) {
                (if (d.at in declared) values else others) += name
            }
        }
    }
    // A local function is marked for the file alone, where nothing else has its name.
    for ((name, list) in functions) if (list.all { it.open in markedFunctions }) values += name
    return FileMarks(MarkedNames(values, others, parameters), declared, places)
}

/** What stands before a class's name where it is declared, whose brackets are no call's. */
private val DECLARED_CLASS = regex("""\bclass\s+$""")

/** The arguments of [src] that marked parameters are given, by the names of [marked]. */
internal fun markedArguments(
    src: String,
    lex: KotlinLex,
    marked: MarkedNames,
): List<ExpressionPlace> =
    findCallSites(src, marked.parameters.keys, lex)
        .filterNot {
            DECLARED_CLASS.containsMatchIn(src.substring(0, it.nameStart).takeLast(40))
        }.flatMap { site ->
            marked.parameters.getValue(site.name).flatMap { p ->
                val byName = site.named(p.name)
                val given =
                    when {
                        byName != null -> listOf(byName)
                        p.vararg -> site.args.drop(p.index).filter { it.named == null }
                        else -> listOfNotNull(site.args.getOrNull(p.index)?.takeIf { it.named == null })
                    }
                // A spread hands on what it names, `*updates`.
                given.map { ExpressionPlace(if (src[it.start] == '*') it.start + 1 else it.start, it.end, site.name) }
            }
        }

/**
 * Whether the value [t], written at [at], is a marked one's: by the host's answer where it has types, else by the name, which
 * the file or the project's others mark.
 */
internal fun markedValue(
    src: String,
    opts: Reading,
    t: String,
    at: Int,
    editor: Editor,
): Boolean {
    val answer = editor.answer(t)
    if (answer != null) return answer.expression
    val file = fileFacts(src).marks
    val name = t.removeSuffix("!!")
    if (KOTLIN_NAME.matchEntire(name) != null) {
        lent(src, name, at)?.let { return markedValue(src, opts, it.text, it.start, editor) }
        declarationOf(src, name, at)?.let { return it.at in file.declared }
        return opts.marked.has(name)
    }
    if (PROPERTY_CHAIN.matchEntire(t) != null) return opts.marked.has(KOTLIN_NAME.findAll(t.removeSuffix("!!")).last().value)
    return lastCall(t)?.let { opts.marked.has(it.name) } == true
}

/** What `let` or `also` is called on, a name or a chain of properties, at the end of the text before its lambda. */
private val LENDS = regex("""([\p{L}_][\p{L}\p{Nd}_]*(?:\s*\??\.\s*[\p{L}_][\p{L}\p{Nd}_]*)*?)\s*\??\.\s*(?:let|also)\s*$""")

/** A call on a value at the end of the text before its lambda, whose `it` is its own. */
private val CALLED_ON = regex("""\.\s*[\p{L}_][\p{L}\p{Nd}_]*(?:\s*\([^()]*\))?\s*$""")

/** What the lambda's parameter [name] stands for at [at]: `click` of `click?.let { dataOnClick(it) }`. Null for any other name. */
private fun lent(
    src: String,
    name: String,
    at: Int,
): ValueText? {
    val facts = fileFacts(src)
    var block = facts.blockAround(at)
    while (block != null) {
        val from = maxOf(0, block.first - OVERRIDE_REACH)
        val before = src.substring(from, block.first)
        val head = LAMBDA_HEAD.find(src.substring(block.first + 1, minOf(src.length, block.first + OVERRIDE_REACH)))
        val own =
            head
                ?.value
                ?.removeSuffix("->")
                ?.substringBefore(':')
                ?.trim()
        val on = LENDS.find(before)
        if (on != null && (own ?: "it") == name) {
            val chain = on.groups[1]!!
            // A longer chain, `load(x).name.let {`, is no name.
            if (before.substring(0, on.range.first).trimEnd().endsWith(".")) return null
            return ValueText(chain.value, from + on.range.first, from + on.range.first + chain.value.length)
        }
        if (own == name || (name == "it" && own == null && CALLED_ON.containsMatchIn(before))) return null
        block = facts.blockAround(block.first - 1)
    }
    return null
}

/** A line that declares a function or a property, from its first word: an annotation goes on a line of its own above it. */
private val DECLARING_LINE = regex("""(?:$MODIFIER\s+)*(?:fun|val|var)(?![\p{L}\p{Nd}_])""")

/**
 * The fix that marks what gives the value [t], written at [at]: the function, the property or the parameter, where this file
 * declares it alone. The author's to choose, as it says that Datastar runs the text; what makes it is then judged there.
 */
internal fun markFix(
    src: String,
    t: String,
    at: Int,
): Fix? {
    val facts = fileFacts(src)
    val call = if (PROPERTY_CHAIN.matchEntire(t) == null) lastCall(t)?.takeIf { it.lambda == null } ?: return null else null
    if (call?.receiver != null || (call == null && KOTLIN_NAME.matchEntire(t) == null)) return null
    val name = call?.name ?: t

    /** Above the line [k] is on, where the declaration starts that line. */
    fun above(k: Int): Edit? {
        val line = src.lastIndexOf('\n', k - 1) + 1
        val first = (line..k).first { it == k || !src[it].isWhitespace() }
        val head = DECLARING_LINE.matchAt(src, first) ?: return null
        if (head.range.last >= k) return null
        return Edit(first, first, "@$EXPRESSION_MARK\n" + src.substring(line, first))
    }
    val mark =
        if (call != null) {
            facts.functions[name]?.singleOrNull()?.let { above(it.open) }
        } else {
            val d = declarationOf(src, name, at) ?: return null
            val open = enclosing(src, facts.code, d.at)
            val parameter =
                open >= 0 &&
                    (facts.classes.values.any { it.ctor == open } || facts.functions.values.any { all -> all.any { it.open == open } })
            when {
                // Kotlin warns of an annotation on a constructor's property that does not say it is the parameter's.
                parameter -> pastWhiteSpace(src, d.at).let { Edit(it, it, "@${if (d.property) "param:" else ""}$EXPRESSION_MARK ") }

                d.shared -> above(d.at)

                else -> null
            }
        } ?: return null
    val html =
        facts.importLines
            .map { src.substring(it.start, it.end).trim() to it }
            .filter { "no.sobernetics.streamlord.html." in it.first }
    val seen = html.any { (line, _) -> line.endsWith(".*") || line.endsWith(".$EXPRESSION_MARK") }
    val import = html.lastOrNull()?.second?.takeIf { !seen }
    val edits = listOfNotNull(import?.let { Edit(it.end, it.end, "\nimport no.sobernetics.streamlord.html.$EXPRESSION_MARK") })
    return Fix("Mark $name with @$EXPRESSION_MARK", mark.start, mark.end, mark.text, edits, preferred = false)
}

/** Where the bracket that holds [at] opens, or -1. */
private fun enclosing(
    src: String,
    code: BooleanArray,
    at: Int,
): Int {
    var depth = 0
    var k = at - 1
    while (k >= 0) {
        if (code[k]) {
            if (src[k] in ")]}") depth++
            if (src[k] in "([{" && depth-- == 0) return k
        }
        k--
    }
    return -1
}
