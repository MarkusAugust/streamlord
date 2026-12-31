package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * What `@DatastarExpression` marks: a function that returns an expression, a property that holds one, a parameter that is given
 * one. Where it is used it is an expression of the author's own; what makes it is judged as any expression is.
 */

/** The annotation's name, as the DSL declares it. */
internal const val EXPRESSION_MARK = "DatastarExpression"

/**
 * A marked parameter: its name, its place among the parameters, and whether it is a `vararg`, which takes every argument from
 * there on. Of its function, how many arguments a call gives it at least and at most, no most where one of them is a `vararg`,
 * and whether it is `infix`.
 */
@InternalStreamlordApi
public data class MarkedParameter(
    val name: String,
    val index: Int,
    val vararg: Boolean = false,
    val required: Int = 0,
    val most: Int? = null,
    val infix: Boolean = false,
    /** Whether it is written as a function type, `() -> String`, so a lambda may be given to it. */
    val function: Boolean = false,
)

/**
 * A function or a property [name] that overrides one, in a class of [supertypes]: marked where one of them marks it. One the
 * constructor of [constructs] declares is given its value there, by [parameter].
 */
@InternalStreamlordApi
public data class MarkedOverride(
    val name: String,
    val supertypes: Set<String>,
    val constructs: String? = null,
    val parameter: MarkedParameter? = null,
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
    val parameters: Map<String, Set<MarkedParameter>> = emptyMap(),
    /** The classes that mark each name, or a parameter of the function of that name. */
    val owners: Map<String, Set<String>> = emptyMap(),
    /** What overrides one without a mark of its own. */
    val overrides: Set<MarkedOverride> = emptySet(),
    /** The supertypes of each class, by its name. */
    val supertypes: Map<String, Set<String>> = emptyMap(),
    /** Each `fun interface` whose function is marked, and the function: a lambda after its name gives what that returns. */
    val lambdas: Map<String, String> = emptyMap(),
    /** The class each type alias names. */
    val aliases: Map<String, String> = emptyMap(),
    /** The functions whose receiver is marked. */
    val receivers: Set<String> = emptySet(),
) {
    /** The overrides by name of which no supertype is seen to mark one: something else's. */
    private val unrelated: Set<String> by lazy { overrides.filterNot(::overridesMarked).mapTo(HashSet()) { it.name } }

    /** The marked parameters by what is called, those of a constructor that declares a property over a marked one among them. */
    internal val taking: Map<String, Set<MarkedParameter>> by lazy {
        val out = HashMap(parameters)
        for (o in overrides) {
            if (o.parameter == null || o.constructs == null || !overridesMarked(o)) continue
            out[o.constructs] = out[o.constructs].orEmpty() + o.parameter
        }
        for ((alias, of) in aliases) out[of]?.let { out[alias] = it }
        out
    }

    /** For each name something overrides, the classes that mark it and every one below them. */
    private val marking: Map<String, Set<String>> by lazy {
        val subtypes = HashMap<String, ArrayList<String>>()
        for ((cls, above) in supertypes) {
            for (one in above) subtypes.getOrPut(one) { ArrayList() }.add(cls)
        }
        overrides.mapTo(HashSet()) { it.name }.associateWith { name ->
            val seen = HashSet(owners[name].orEmpty())
            val left = ArrayDeque(seen)
            while (left.isNotEmpty()) subtypes[left.removeFirst()]?.forEach { if (seen.add(it)) left += it }
            seen
        }
    }

    /** Whether a class above the one of [one] marks what it overrides. */
    internal fun overridesMarked(one: MarkedOverride): Boolean = marking[one.name]?.let { by -> one.supertypes.any { it in by } } == true

    /** These and [more], as one project has them. */
    internal operator fun plus(more: MarkedNames): MarkedNames = of(listOf(this, more))

    /** Whether each function and property named [name] is marked, and one is. */
    internal fun has(name: String): Boolean = name in values && name !in others && name !in unrelated && name != TO_TEXT

    /** Whether a change from these to [now] can change what [project], which has either, says of a name. */
    internal fun matters(
        now: MarkedNames,
        project: MarkedNames,
    ): Boolean {
        if (this == now) return false
        if (values != now.values || parameters != now.parameters || owners != now.owners || lambdas != now.lambdas) return true
        if (receivers != now.receivers) return true
        val names = project.values + project.parameters.keys
        if (names.isEmpty()) return false
        return supertypes != now.supertypes || aliases != now.aliases || others.filter {
            it in names
        } != now.others.filter { it in names } ||
            overrides.filter { it.name in names } != now.overrides.filter { it.name in names }
    }

    internal companion object {
        val NONE = MarkedNames()

        /** What everything has, so a mark on one of the author's own says nothing of another's. */
        private const val TO_TEXT = "toString"

        /** What [files] mark together, with no more of the names that are not marked than those that stand in the way. */
        fun of(files: Iterable<MarkedNames>): MarkedNames {
            val values = files.flatMapTo(HashSet()) { it.values }
            val parameters = joined(files) { it.parameters }
            if (values.isEmpty() && parameters.isEmpty()) return NONE
            val others = HashSet<String>()
            val overrides = HashSet<MarkedOverride>()
            val lambdas = HashMap<String, String>()
            val aliases = HashMap<String, String>()
            for (f in files) {
                f.others.filterTo(others) { it in values }
                f.overrides.filterTo(overrides) { it.name in values || it.name in parameters }
                lambdas += f.lambdas
                aliases += f.aliases
            }
            val supertypes = joined(files) { it.supertypes }
            val receivers = files.flatMapTo(HashSet()) { it.receivers }
            return MarkedNames(values, others, parameters, joined(files) { it.owners }, overrides, supertypes, lambdas, aliases, receivers)
        }

        private fun <T> joined(
            files: Iterable<MarkedNames>,
            each: (MarkedNames) -> Map<String, Set<T>>,
        ): Map<String, Set<T>> {
            val out = HashMap<String, MutableSet<T>>()
            for (f in files) {
                for ((name, all) in each(f)) out.getOrPut(name) { LinkedHashSet() }.addAll(all)
            }
            return out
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

/**
 * What the file read marks, [file], as [all] that is marked settles it: the overrides of its own that are of marked ones, whose
 * values are judged and whose parameters hold expressions.
 */
internal class MarksInSight(
    val all: MarkedNames,
    private val file: FileMarks,
) {
    private val overriding = file.overriding.filter { all.overridesMarked(it.overrides) }

    /** What makes what the file marks. */
    val places: List<ExpressionPlace> = file.places + overriding.filter { it.overrides.name in all.values }.flatMap { it.places() }

    /** The functions of the file that are marked, by where their brackets open. */
    val functions: Set<Int> = file.functions + overriding.filter { it.function && it.overrides.name in all.values }.map { it.at }

    /** The functions of the file whose receiver is. */
    val receivers: Set<Int> = file.receivers

    /** The properties and parameters of the file that are, by where they are declared. */
    val declared: Set<Int> =
        file.declared + overriding.filter { !it.function }.map { it.at } +
            overriding.filter { it.function }.flatMap { o ->
                val starts = file.parameters(o.at)
                all.parameters[o.overrides.name].orEmpty().filter { it.most == null || it.most == starts.size }.mapNotNull {
                    starts
                        .getOrNull(
                            it.index,
                        )
                }
            }
}

/** An `import` under another name. */
private val RENAMED = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\s+as\s+([\p{L}_][\p{L}\p{Nd}_]*)""")

/** What an infix call stands after on its line: a value's end. */
private val VALUE_BEFORE = regex("""[\p{L}\p{Nd}_)\]}"`]$""")

/** The places of [src] where a value is given to a marked one: an argument, an assignment, and the lambda of a `fun interface`. */
internal fun givenToMarked(
    src: String,
    lex: KotlinLex,
    marks: MarksInSight,
): List<ExpressionPlace> {
    val marked = marks.all
    val taking = marked.taking
    if (taking.isEmpty() && marked.values.isEmpty()) return emptyList()
    val facts = fileFacts(src)
    val reader = facts.reader
    val code = facts.code
    val aliases =
        facts.importLines
            .mapNotNull { RENAMED.find(src.substring(it.start, it.codeEnd)) }
            .associate { it.groupValues[2] to it.groupValues[1] }
    val out = ArrayList<ExpressionPlace>()

    /** The arguments of the call of [name] whose brackets open at [open]. */
    fun call(
        name: String,
        open: Int,
    ) {
        val parameters = taking[name] ?: return
        val site = parseArgs(src, open, lex.mask) { facts.types } ?: return
        val count = site.args.size + if (site.trailingLambda) 1 else 0
        for (p in parameters) {
            // Another function of the name.
            if (count < p.required || (p.most != null && count > p.most)) continue
            val byName = site.args.firstOrNull { it.named == p.name }
            val given =
                when {
                    byName != null -> listOf(byName)
                    p.vararg -> site.args.drop(p.index).filter { it.named == null }
                    else -> listOfNotNull(site.args.getOrNull(p.index)?.takeIf { it.named == null })
                }
            // A spread hands on what it names, `*updates`.
            for (a in given) {
                // A marked `() -> String` gives what its lambda does.
                if (src[a.start] == '{') {
                    out += reader.lambdaGives(a.start, name, name)
                } else {
                    out += ExpressionPlace(if (src[a.start] == '*') a.start + 1 else a.start, a.end, name)
                }
            }
            if (given.isEmpty() && site.trailingLambda && p.function && p.index + 1 == p.most) {
                src.indexOf('{', site.closeParen + 1).takeIf { it >= 0 }?.let { out += reader.lambdaGives(it, name, name) }
            }
        }
    }
    val operands = Operands(src, code, facts.types)
    var i = 0
    while (i < src.length) {
        if (!code[i] || !(src[i].isLetter() || src[i] == '_') || isWordPart(src.getOrNull(i - 1)) || src.getOrNull(i - 1) == '@') {
            i++
            continue
        }
        val from = i
        while (isWordPart(src.getOrNull(i))) i++
        val written = src.substring(from, i)
        val name = aliases[written] ?: written
        val takes = name in taking
        val constructs = written == "this" || written == "super"
        val held = !takes && name in marked.values
        val enumEntry =
            !takes && !held && !constructs &&
                reader.holder(from)?.let { it.kind == "enum" && it.name in taking && src[reader.openAround(from)] == '{' } == true
        if (!takes && !held && !constructs && !enumEntry && name !in marked.lambdas) continue
        var next = pastWhiteSpace(src, i)
        if (facts.types.getOrElse(next) { -1 } > next) next = pastWhiteSpace(src, facts.types[next] + 1)
        val before = codeBefore(src, code, from)
        val opens = src.getOrNull(next) == '(' && code[next]
        if (constructs) {
            // `: this(q)` and `: super(q)` of a constructor, after its brackets.
            if (opens && src.getOrNull(before) == ':') {
                val cls = reader.classAround(from) ?: continue
                for (c in if (written == "this") listOfNotNull(cls.name) else cls.supertypes.toList()) call(c, next)
            }
            continue
        }
        if (enumEntry) {
            if (opens && (src[before] == ',' || before == reader.openAround(from))) call(reader.holder(from)!!.name!!, next)
            continue
        }
        if (name in marked.lambdas && src.getOrNull(next) == '{') {
            if (!reader.declares(next) &&
                reader.holder(next + 1) == null
            ) {
                out += reader.lambdaGives(next, written, marked.lambdas.getValue(name))
            }
        }
        if (takes) {
            if (src.startsWith("::", from - 2)) {
                // What the function is given by whoever holds the reference is not seen here.
                out += ExpressionPlace(chainStart(src, code, from - 2), i, name)
            } else if (opens) {
                if (!reader.declares(next)) call(name, next)
            } else if (src.getOrNull(next) == '{' &&
                taking.getValue(name).any { it.function && it.required <= 1 && it.index + 1 == it.most }
            ) {
                // `button { load() }`, whose only argument is the lambda.
                if (reader.holder(next + 1) == null) out += reader.lambdaGives(next, name, name)
            } else if (taking.getValue(name).any { it.infix } && '\n' !in src.substring(before + 1, from) &&
                VALUE_BEFORE.containsMatchIn(src.substring(before, before + 1)) &&
                src.getOrNull(next).let { it != null && it !in "=.,;:)]}?<>&|*/%+!" }
            ) {
                // As far as the next call of an infix function that is marked, which is on this one's result.
                val end = operands.expressionEnd(next, false)
                val then =
                    KOTLIN_NAME.findAll(src.substring(next, end)).firstOrNull {
                        code[next + it.range.first] && reader.openAround(next + it.range.first) == reader.openAround(from) &&
                            taking[it.value]?.any { p -> p.infix } == true
                    }
                out += ExpressionPlace(next, then?.let { next + src.substring(next, next + it.range.first).trimEnd().length } ?: end, name)
            }
        }
        if (name in marked.values && marked.has(name)) assigned(src, marks, reader, name, from, next, before)?.let { out += it }
    }
    return out
}

/** The value the marked property [name], written at [from], is assigned where `=` or `+=` stands at [next]; null for any other use. */
private fun assigned(
    src: String,
    marks: MarksInSight,
    reader: MarkReader,
    name: String,
    from: Int,
    next: Int,
    before: Int,
): ExpressionPlace? {
    val at =
        when {
            src.startsWith("+=", next) -> next + 2
            src.getOrNull(next) == '=' && src.getOrNull(next + 1) != '=' -> next + 1
            else -> return null
        }
    // In brackets it is an argument's name, and after a word a declaration's.
    if (reader.openAround(from).let { it >= 0 && src[it] != '{' }) return null
    if (isWordPart(src.getOrNull(before)) && '\n' !in src.substring(before, from)) {
        val word = src.substring(0, before + 1).takeLastWhile { isWordPart(it) }
        if (word != "else") return null
    }
    if (src.getOrNull(before) != '.' && declarationOf(src, name, from)?.let { it.at !in marks.declared } == true) return null
    return reader.value(at, name).firstOrNull()
}

/** Where the value that ends just before [end] starts, with all it is read from: `a.b(c)?.d` whole. */
private fun chainStart(
    src: String,
    code: BooleanArray,
    end: Int,
): Int {
    var start = end
    var k = end - 1
    while (true) {
        while (k >= 0 && src[k].isWhitespace()) k--
        while (k >= 1 && src[k] == '!' && src[k - 1] == '!') k -= 2
        // The lambda and the brackets of a call, then its name.
        while (k >= 0 && code[k] && src[k] in ")]}") {
            k = matching(src, code, k).also { if (it < 0) return start } - 1
            start = k + 1
            while (k >= 0 && (src[k] == ' ' || src[k] == '\t')) k--
        }
        if (k < 0 || !code[k] || !isWordPart(src[k])) return start
        while (k >= 0 && isWordPart(src[k])) k--
        start = k + 1
        while (k >= 0 && src[k].isWhitespace()) k--
        if (k < 0 || src[k] != '.') return start
        k--
        if (k >= 0 && src[k] == '?') k--
    }
}

/** Kotlin's functions that give what they are called on, or nothing, or it without the blanks around it. */
internal val GIVE_RECEIVER = setOf("also", "apply", "takeIf", "takeUnless", "orEmpty", "trim", "trimIndent", "trimMargin")

/** Kotlin's functions that give an element of what they are called on, where a list is marked. */
@InternalStreamlordApi
public val GIVE_ELEMENT: Set<String> =
    setOf(
        "first",
        "firstOrNull",
        "last",
        "lastOrNull",
        "single",
        "singleOrNull",
        "random",
        "elementAt",
        "get",
        "getOrNull",
        "getValue",
    )

/** Those that give the elements they are called on, or some of them. */
@InternalStreamlordApi
public val KEEP_ELEMENTS: Set<String> =
    setOf(
        "filterNotNull",
        "toTypedArray",
        "toList",
        "toSet",
        "asList",
        "asSequence",
        "filter",
        "filterNot",
        "distinct",
        "reversed",
        "take",
        "drop",
    )

/** A name read on this class, or on one around it. */
private val ON_THIS = regex("""^this(?:@[\p{L}_][\p{L}\p{Nd}_]*)?\s*\.\s*""")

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
    val marks = opts.marks
    if (marks.all.values.isEmpty() && marks.declared.isEmpty()) return false
    val name = t.removeSuffix("!!")
    if (KOTLIN_NAME.matchEntire(name) != null) {
        if (name == "this") return fileFacts(src).reader.receiverAt(at).let { it != null && it in marks.receivers }
        lent(src, name, at)?.let { return markedValue(src, opts, it.text, it.start, editor) }
        declarationOf(src, name, at)?.let { d ->
            // An element of a marked list, `updates.forEach { dataShow(it) }`.
            return d.at in marks.declared || d.elementOf?.let { it != name && markedValue(src, opts, it, d.start - 1, editor) } == true
        }
        return marks.all.has(name)
    }
    if (PROPERTY_CHAIN.matchEntire(name) != null) return marks.all.has(KOTLIN_NAME.findAll(name.replaceFirst(ON_THIS, "")).last().value)
    // `button(::load)` hands on what the function gives. What one that takes an expression is given later is not seen.
    if (name.startsWith("::") && KOTLIN_NAME.matchEntire(name.drop(2)) != null) {
        val of = name.drop(2)
        return marks.all.has(of) && of !in marks.all.taking && of !in marks.all.receivers
    }
    val on = name.replaceFirst(ON_THIS, "")
    if (KOTLIN_NAME.matchEntire(on) != null) return marks.all.has(on)
    MAP_LOOKUP.matchEntire(on)?.let { return markedValue(src, opts, it.groupValues[1], at, editor) }
    val call = lastCall(on) ?: return false
    if (call.receiver != null && (call.name in GIVE_RECEIVER || call.name in GIVE_ELEMENT || call.name == "invoke")) {
        return markedValue(src, opts, call.receiver, at, editor)
    }
    // `onClick()` of a marked `() -> String`, by its own name or the one a lambda is lent it by.
    if (call.receiver == null && (lent(src, call.name, at) != null || declarationOf(src, call.name, at) != null)) {
        if (markedValue(src, opts, call.name, at, editor)) return true
    }
    // What a function with a marked receiver gives is as much the author's own as what it is called on.
    if (call.name in marks.all.receivers) {
        val given =
            if (call.receiver != null) ownText(src, opts, call.receiver, at, editor, 1) else markedValue(src, opts, "this", at, editor)
        if (!given) return false
    }
    // A function of the file that the name can only mean, one of the block around it before any other.
    if (call.receiver == null) {
        val own =
            fileFacts(src).functions[call.name].orEmpty().filter { f ->
                val sight = f.owner ?: f.seen
                if (sight == null) !f.receiver else at in sight
            }
        (own.filter { it.local }.ifEmpty { own }).takeIf { it.isNotEmpty() }?.let { all -> return all.all { it.open in marks.functions } }
    }
    return marks.all.has(call.name)
}

/** The end of the text before a lambda that is lent what it is called on. */
private val LENDS = regex("""\s*\??\.\s*(?:let|also|takeIf|takeUnless)\s*$""")

/** What a block stands after that gives it no `it`: a branch, a loop, a function of Kotlin's whose lambda has a receiver, or an element. */
private val NO_IT =
    regex(
        """(?:(?<![\p{L}\p{Nd}_])(?:else|try|finally|do|run|apply|with|buildString|unsafe|""" +
            "a|abbr|address|article|aside|audio|b|blockQuote|body|button|canvas|caption|cite|code|col|colGroup|dataList|dd|del|details|" +
            "dfn|dialog|div|dl|dt|em|embed|fieldSet|figcaption|figure|footer|form|h1|h2|h3|h4|h5|h6|head|header|hr|html|i|iframe|" +
            "img|input|ins|kbd|label|" +
            "legend|li|link|main|map|mark|menu|meta|meter|nav|noScript|object|ol|optGroup|option|output|p|param|pre|progress|q|" +
            "samp|script|section|select|small|source|span|strong|style|sub|summary|sup|svg|table|tbody|td|textArea|tfoot|th|thead|time|" +
            """title|tr|ul|video)\s*(?:\([^{}]*\))?|(?<![\p{L}\p{Nd}_])(?:if|while|for|when|catch)\s*\([^{}]*\)|->)\s*$""",
    )

/** What the lambda's parameter [name] stands for at [at]: `click` of `click?.let { dataOnClick(it) }`. Null for any other name. */
private fun lent(
    src: String,
    name: String,
    at: Int,
): ValueText? {
    val facts = fileFacts(src)
    val declared = declarationOf(src, name, at)
    var block = facts.blockAround(at)
    while (block != null) {
        val from = maxOf(0, block.first - LENT_REACH)
        val before = src.substring(from, block.first)
        val head = LAMBDA_HEAD.find(src.substring(block.first + 1, minOf(src.length, block.first + LENT_REACH)))
        val own =
            head
                ?.value
                ?.removeSuffix("->")
                ?.substringBefore(':')
                ?.trim()
        // Declared again inside.
        if (declared != null && declared.start > block.first + 1) return null
        if ((own ?: "it") == name) {
            val on = LENDS.find(before)
            if (on != null) {
                val end = from + on.range.first
                val start = chainStart(src, facts.code, end)
                return if (start < end) ValueText(src.substring(start, end), start, end) else null
            }
            // A lambda of another function's may have an `it` of its own, which the text does not say.
            if (own != null || !NO_IT.containsMatchIn(before)) return null
        }
        block = facts.blockAround(block.first - 1)
    }
    return null
}

/** How far around a lambda its call and its parameters are read. */
private const val LENT_REACH = 400

/** A line that declares a function or a property, from its first word: an annotation goes on a line of its own above it. */
private val DECLARING_LINE = regex("""(?:$DECLARATION_MODIFIER\s+)*(?:fun|val|var)(?![\p{L}\p{Nd}_])""")

private val DECLARING_WORD = regex("""(?<![\p{L}\p{Nd}_.`])(?:fun|val|var|class|object|interface)(?![\p{L}\p{Nd}_])""")

/** The types an expression is written as; one the text does not tell may be any. */
private val TEXT_TYPES = setOf(null, "String", "String?", "kotlin.String", "kotlin.String?")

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
        // The declaration, and not one before it on the line.
        if (head.range.last >= k || !facts.code[first] || DECLARING_WORD.containsMatchIn(src.substring(head.range.last + 1, k))) return null
        return Edit(first, first, "@$EXPRESSION_MARK\n" + src.substring(line, first))
    }
    val mark =
        if (call != null) {
            facts.functions[name]
                ?.singleOrNull()
                ?.takeIf { f -> (f.owner == null || at in f.owner) && f.type in TEXT_TYPES && f.open !in facts.marks.functions }
                ?.let { above(it.open) }
        } else {
            val d = declarationOf(src, name, at)?.takeIf { it.type in TEXT_TYPES && it.at !in facts.marks.declared } ?: return null
            val parameter = facts.reader.declares(facts.reader.openAround(d.at))
            when {
                // Kotlin warns of an annotation on a constructor's property that does not say it is the parameter's.
                parameter -> pastWhiteSpace(src, d.at).let { Edit(it, it, "@${if (d.property) "param:" else ""}$EXPRESSION_MARK ") }

                d.shared -> above(d.at)

                else -> null
            }
        } ?: return null
    val edits = importEdits(src, HTML_PACKAGE, EXPRESSION_MARK)
    return Fix("Mark $name with @$EXPRESSION_MARK", mark.start, mark.end, mark.text, edits, preferred = false)
}
