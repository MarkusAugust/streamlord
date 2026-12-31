package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/*
 * What the text shows a Kotlin value written into a Datastar expression or a script to be: the author's own, a String or
 * a number, by its literal, its call, its shape or its declaration.
 */

/**
 * Whether a value may be null as far as the text shows: whether a value it may result in, one left
 * of `?:` aside, is `null` itself, a name declared with a `?` type, or one its chain shows to be null
 * ([chainShowsNull]) or a safe call in its code may make null ([safeCallGivesOn]), its comments aside. A
 * template writes null as `null`.
 */
internal fun mayBeNull(
    src: String,
    value: String,
    at: Int,
): Boolean = mayBeNull(src, value, at, emptyMap(), 0)

/**
 * [mayBeNull] with what each name a lambda around [value] stands for, [bound], and how many links of a chain were read
 * before it, [links].
 */
private fun mayBeNull(
    src: String,
    value: String,
    at: Int,
    bound: Map<String, Boolean>,
    links: Int,
): Boolean =
    templateValues(uncommented(value)).any { v ->
        val t = v.text
        when {
            v.nonNull -> false
            t == "null" -> true
            t in bound -> bound.getValue(t)
            KOTLIN_NAME.matchEntire(t) != null -> declarationOf(src, t, at)?.type?.let { typeMayBeNull(src, it) } == true
            else -> (links == 0 && "?:" !in t && safeCallGivesOn(t)) || chainShowsNull(src, t, at, bound, links)
        }
    }

/**
 * Whether a `?.` stands in the code of [t], where it may make the value null; one in a literal says nothing of it. Where in
 * the value it stands is not read: one in a call's argument may be what the call gives.
 */
private fun safeCallGivesOn(t: String): Boolean {
    val d = depths(t)
    return (0 until t.length - 1).any { d[it] >= 0 && t.startsWith("?.", it) }
}

/** How many links of a chain are read: each reads the rest again, so a chain is read no further, and a long one costs its length. */
private const val CHAIN_LINKS = 8

/**
 * Whether the chain [t] ends in shows it may be null: a safe call, a call named `...OrNull`,
 * `takeIf`, `takeUnless`, `find` or `findLast`, a lookup in a map, an element of a collection
 * declared to hold null or of a `listOf(...)` holding one, the receiver of `also { }` or
 * `apply { }`, what the lambda of `let { }`, `run { }` or `with(x) { }` gives, with its parameter or
 * `this` standing for the receiver, and either side of `ifEmpty { }` or `ifBlank { }`.
 */
private fun chainShowsNull(
    src: String,
    t: String,
    at: Int,
    bound: Map<String, Boolean>,
    links: Int,
): Boolean {
    if (links >= CHAIN_LINKS) return false

    fun of(v: String) = mayBeNull(src, v, at, bound, links + 1)

    fun given(
        lambda: String,
        names: Map<String, Boolean> = emptyMap(),
    ) = lambdaResult(lambda).let { it.isNotEmpty() && mayBeNull(src, it, at, bound + names, links + 1) }

    // A lookup in a map may miss; an element of a collection is null where it is declared to hold null.
    fun elementOf(name: String) =
        name !in bound && declarationOf(src, name, at)?.let { MAP_TYPE.containsMatchIn(it.type.orEmpty()) || nullableElements(it) } == true

    val call = lastCall(t)
    val receiver = call?.receiver
    val lambda = call?.lambda
    val name = call?.name.orEmpty()
    val lookup = MAP_LOOKUP.matchEntire(t)
    return when {
        lookup != null -> elementOf(lookup.groupValues[1])
        SAFE_PROPERTY.containsMatchIn(t) || call?.safe == true -> true
        call == null -> false
        receiver == null && lambda != null && name == "run" -> given(lambda)
        receiver == null && lambda != null && name == "with" -> given(lambda, scope(src, lambda, "with", of(call.args)))
        receiver == null -> false
        name.endsWith("OrNull") || name in MAY_GIVE_NULL -> true
        lambda != null && (name == "also" || name == "apply") -> of(receiver)
        lambda != null && (name == "let" || name == "run") -> given(lambda, scope(src, lambda, name, of(receiver)))
        lambda != null && (name == "ifEmpty" || name == "ifBlank") -> of(receiver) || given(lambda)
        name in ELEMENT_CALLS && KOTLIN_NAME.matchEntire(receiver) != null -> elementOf(receiver)
        name in ELEMENT_CALLS -> collectionElements(receiver)?.any { of(it) } == true
        else -> false
    }
}

/** Whether a value declared [type] may be null: a `?` type, or a type parameter that may stand for one. */
internal fun typeMayBeNull(
    src: String,
    type: String,
): Boolean = type.endsWith("?") || nullableTypeParameter(src, type)

/**
 * The names that stand for what a lambda of the call [name] is called on, each giving [nullable]: `this` and `this@name`, or `let`'s
 * parameter, `it` where none is named. A parameter written with its type gives what the type says; the names of a destructuring show nothing.
 */
internal fun scope(
    src: String,
    lambda: String,
    name: String,
    nullable: Boolean,
): Map<String, Boolean> {
    if (name != "let" && name != "also") return mapOf("this" to nullable, "this@$name" to nullable)
    val head = LAMBDA_HEAD.find(lambda)?.let { it.value.removeSuffix("->").trim() } ?: return mapOf("it" to nullable)
    val parameter = head.substringBefore(':').trim()
    if (KOTLIN_NAME.matchEntire(parameter) == null) return emptyMap()
    return mapOf(parameter to if (':' in head) typeMayBeNull(src, head.substringAfter(':').trim()) else nullable)
}

/** Whether [d] is declared a collection whose elements may be null, `List<String?>`. */
private fun nullableElements(d: Declaration): Boolean {
    val element = d.typeArguments?.trim() ?: return false
    return d.type?.let { COLLECTION_TYPE.matchEntire(it) } != null && ',' !in element && element.endsWith("?")
}

/** A property read by a safe call at the end of a chain, `q?.length`. */
private val SAFE_PROPERTY = regex("""\?\.\s*[\p{L}_][\p{L}\p{Nd}_]*$""")

/** The calls that give null when they find nothing or the test fails, besides those named `...OrNull`. */
private val MAY_GIVE_NULL = setOf("takeIf", "takeUnless", "find", "findLast")

/** The calls that give an element of a collection, or a value of a map. */
private val ELEMENT_CALLS = setOf("first", "last", "single", "random", "elementAt", "get")

/** A name indexed once, `m[key]`, with nothing after it. */
internal val MAP_LOOKUP = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\s*\[[^\[\]]*]""")
internal val MAP_TYPE = regex("""^(?:kotlin\.collections\.)?(?:Mutable|Hash|LinkedHash|Sorted)?Map\b""")

private val TYPE_PARAMETERS = regex("""(?:\bfun\s*|\b(?:class|interface)\s+[\p{L}_][\p{L}\p{Nd}_]*\s*)<""")
private val TYPE_PARAMETER =
    regex("""(?s)^\s*(?:(?:in|out|reified)\s+)*([\p{L}_][\p{L}\p{Nd}_]*)\s*(?::\s*(.+?))?\s*$""")

/**
 * Whether [type] is a type parameter a value of which may be null: `T` of `fun <T> f(q: T)`,
 * whose bound is `Any?`, and one bound by a nullable type. `T : Any` is not.
 */
private fun nullableTypeParameter(
    src: String,
    type: String,
): Boolean {
    val facts = fileFacts(src)
    val known =
        facts.typeParameters ?: HashMap<String, Boolean>().also { out ->
            for (m in TYPE_PARAMETERS.findAll(src)) {
                val open = m.range.last
                if (!facts.code[m.range.first] || facts.types[open] < 0) continue
                for (p in splitTopLevel(src.substring(open + 1, facts.types[open]), facts.types, open + 1)) {
                    val d = TYPE_PARAMETER.find(p) ?: continue
                    val bound = d.groups[2]?.value?.trim()
                    out[d.groupValues[1]] = out[d.groupValues[1]] == true || bound == null || bound.endsWith("?")
                }
            }
            facts.typeParameters = out
        }
    return known[type] == true
}

/** One value a placeholder can result in, and whether it stands left of `?:`, which never gives null. */
internal class TemplateValue(
    val text: String,
    val nonNull: Boolean,
)

/** The values a placeholder can result in: each branch of an `if` or a `when`, each side of `?:`. */
internal fun templateValues(expr: String): List<TemplateValue> {
    val t = unparen(expr)
    branches(t)?.let { b -> return b.flatMap { templateValues(it) } }
    // A comparison, a test, `&&` and `||` bind looser than `?:`: `a == b ?: c` is a Boolean.
    if (BOOLEAN_OPERATOR.containsMatchIn(outsideBrackets(t))) return listOf(TemplateValue(t, false))
    val sides = splitTop(t, "?:")
    if (sides.size > 1) {
        return sides.flatMapIndexed { k, v -> templateValues(v).map { TemplateValue(it.text, it.nonNull || k < sides.size - 1) } }
    }
    return listOf(TemplateValue(t, false))
}

/** The expression without the brackets around all of it. */
internal fun unparen(expr: String): String {
    var t = expr.trim()
    while (t.startsWith("(") && closing(t, depths(t), 0) == t.length) t = t.substring(1, t.length - 1).trim()
    return t
}

private val OPERATOR_BEFORE = regex("""[-+*/%=<>!&|?:(,]$""")

/** [e] cut at each [op] outside brackets and literals; a `+` that is part of `++` or `+=`, or a sign, does not cut. */
internal fun splitTop(
    e: String,
    op: String,
): List<String> {
    val d = depths(e)
    val out = ArrayList<String>()
    var from = 0
    var k = 0
    while (k < e.length) {
        if (d[k] != 0 || !e.startsWith(op, k)) {
            k++
            continue
        }
        if (op == "+") {
            val before = e.substring(from, k).trim()
            if (e.getOrNull(k + 1) == '+' || e.getOrNull(k + 1) == '=' || e.getOrNull(k - 1) == '+' || before.isEmpty() ||
                OPERATOR_BEFORE.containsMatchIn(before)
            ) {
                k++
                continue
            }
        }
        out += e.substring(from, k)
        from = k + op.length
        k += op.length
    }
    out += e.substring(from)
    return out
}

private val CALL_START = regex("""^([\p{L}_][\p{L}\p{Nd}_]*)\s*\(""")

/** The calls of Streamlord's DSL that a placeholder may hold: `signal("count")`, `post("/x")`, each returning an expression the author wrote. */
private val VALUE_HELPERS: Set<String> =
    EXPRESSION_HELPERS +
        Catalog.default.actions
            .map { it.kotlin }
            .filter { it.isNotEmpty() } +
        // `postExpr(...)`, `peekFunction(...)`: the action with its arguments given as expressions.
        Catalog.default.expressionCallSites
            .filterValues { it.action != null }
            .keys + "statements" + "js"

/**
 * What an editor that resolves answers of a part of the value being read, by the part as it is written: the fact of its
 * type, and all it answered, the declaration the part names in it. Null of a part it was not asked about or could not find.
 */
internal class Editor(
    val fact: (part: String) -> ValueFact?,
    val answer: (part: String) -> ValueAnswer?,
    /** Whether a host with types answers: what the text alone reads must then never stand in for it. */
    val typed: Boolean = false,
)

private val HTML_DSL_PACKAGE = regex("""(?:^|\n)[ \t]*package[ \t]+no\.sobernetics\.streamlord\.html(?![\p{L}\p{Nd}_.])""")

/**
 * The arguments of [t] when it is one call to a helper of Streamlord's DSL, in a file that uses
 * the DSL and imports no other function of that name, where the call can mean no function of the file and the [editor]
 * finds it declared nowhere but in the DSL; null when it is not one.
 */
private fun helperArguments(
    src: String,
    t: String,
    at: Int,
    sdk: FileModules,
    editor: Editor?,
): List<String>? {
    val call = helperCall(src, t, at, sdk, editor) ?: return null
    // A statement that sets nothing may do anything, and is no argument the author's own could be.
    if (call.options.any { ARGUMENT_NAME.find(it) == null }) return listOf("*")
    return call.arguments + call.options
}

/** A call to one of Streamlord's helpers, as [helperCall] reads it: its [name], what it is given in brackets, and what its lambda sets. */
internal class HelperCall(
    val name: String,
    val arguments: List<String>,
    val options: List<String>,
)

/** [t] as one call to a helper of Streamlord's DSL, by the rules [helperArguments] gives; null when it is not one. */
internal fun helperCall(
    src: String,
    t: String,
    at: Int,
    sdk: FileModules,
    editor: Editor?,
): HelperCall? {
    val m = CALL_START.find(t) ?: return null
    val name = m.groupValues[1]
    if (name !in VALUE_HELPERS || sdk.htmlDsl == false) return null
    // What the editor found the call to mean is taken over what the file declares or imports by that name: Kotlin passes over
    // an import whose function cannot take the call.
    val found = editor?.answer(t)
    val declared = found?.declaration?.let { HTML_DSL_PACKAGE.containsMatchIn(it) }
    if (declared == false) return null
    if (declared == null) {
        // The text alone: a helper no import from elsewhere and no function of the file takes the place of, as an example
        // written without its imports means it.
        val facts = fileFacts(src)
        val helpers = facts.helpers ?: unshadowed(src, VALUE_HELPERS).also { facts.helpers = it }
        if (name !in helpers || found?.declaredAt != null || callsFileFunction(src, name, at)) return null
    }
    // `post("/save") { openWhenHidden = true }`: each option the lambda sets is given as an argument is.
    val options = lastCall(t)?.takeIf { it.receiver == null && it.name == name }?.lambda
    val call = if (options == null) t else t.substring(0, t.lastIndexOf(options) - 1).trimEnd()
    if (!wholeCall(call, name)) return null
    val args = call.substring(m.value.length, call.length - 1)
    // A comma after the last argument, as a call over several lines is written, ends no argument.
    return HelperCall(name, splitTop(args, ",").filter { it.isNotBlank() }, options?.let(::statements).orEmpty())
}

/** A call of one of the DSL's helpers at the start of a value. */
internal val CALLS_HELPER = regex("""^\s*(?:${VALUE_HELPERS.joinToString("|")})\s*\(""")

/** One anywhere in a value. */
internal val HELPER_CALL = regex("""(?<![\p{L}\p{Nd}_.])(?:${VALUE_HELPERS.joinToString("|")})\s*\(""")

/** A name given to an argument, `value = `, which says nothing of the value. */
internal val ARGUMENT_NAME = regex("""^\s*[\p{L}_][\p{L}\p{Nd}_]*\s*=(?!=)""")

/**
 * Whether a helper's argument is the author's own: a literal, a constant, a number or a boolean
 * the file declares or the [editor] types, or a helper call whose arguments are. `signal("x;alert(1)")` returns code, so
 * a helper is only as much the author's own as what it is given.
 */
internal fun ownArgument(
    src: String,
    arg: String,
    at: Int,
    constants: Set<String>,
    sdk: FileModules,
    editor: Editor?,
    depth: Int = 0,
): Boolean {
    val a = arg.replaceFirst(ARGUMENT_NAME, "").trim()
    if (a.startsWith("*")) return false
    // A property, `QuestForm::title`, is a name Kotlin checks, which the DSL writes as the signal's.
    if (isPropertyPath(a)) return true
    val kind = weakest(templateValues(a).map { valueKind(src, it.text, at, constants, it.nonNull, sdk, editor, depth) })
    return kind.writesItself()
}

private val QUALIFIED = regex("""^((?:[\p{L}_][\p{L}\p{Nd}_]*\s*\.\s*)+)([\p{L}_][\p{L}\p{Nd}_]*)$""")
private val SCREAMING = regex("""[A-Z][A-Z0-9_]*""")

/**
 * A constant reached through what holds it: `Routes.SAVE`, a `const val` of the workspace or of
 * this file in an object or a class, or an enum entry, `Tab.HOME`, whose text is its name. What
 * holds it is a type, whose name starts with a capital, and not a value the file declares.
 */
private fun qualifiedConstant(
    src: String,
    t: String,
    at: Int,
    constants: Set<String>,
): Boolean {
    val m = QUALIFIED.find(t) ?: return false
    val holders =
        m.groupValues[1]
            .split(".")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    if (!holders.last()[0].isUpperCase() || declarationOf(src, holders.first(), at) != null) return false
    val name = m.groupValues[2]
    if (SCREAMING.matchEntire(name) != null) return true
    // The name of an entry, `Tab.HOME.name`, is the name the author gave it: of an enum the file shows, as `.name` of anything
    // else may be any text.
    if (name == "name" && holders.size > 1) return enumLiteral(src, holders[holders.size - 2], at, name, holders.last())
    return name in constants || fileFacts(src).names[name].orEmpty().any { it.constant }
}

/** A property read of a value or of an entry: `c.css`, `Color.RED.css`. */
private val PROPERTY_READ = regex("""([\p{L}_][\p{L}\p{Nd}_]*)(?:\.([\p{L}_][\p{L}\p{Nd}_]*))?\.([\p{L}_][\p{L}\p{Nd}_]*)""")

/** An argument given by name, `css = "#f00"`. */
private val NAMED_ARGUMENT = regex("""^([\p{L}_][\p{L}\p{Nd}_]*)\s*=(?!=)""")

/**
 * Whether [t] reads a property of an entry of an enum the file declares, `c.css` of `c: Color` or `Color.RED.css`, that is
 * a `val` of its primary constructor, which every entry calls with a literal without a template there: the text the author
 * wrote, whichever entry it is. An enum whose name two of the file's share, or an entry that calls another constructor, is
 * read as nothing.
 */
private fun enumPropertyShown(
    src: String,
    t: String,
    at: Int,
): Boolean {
    val m = PROPERTY_READ.matchEntire(t) ?: return false
    val facts = fileFacts(src)
    if (facts.enums.isEmpty()) return false
    val (first, second, property) = m.destructured
    val type =
        if (second.isEmpty()) {
            declarationOf(src, first, at)?.type?.trim()?.takeIf { KOTLIN_NAME.matchEntire(it) != null } ?: return false
        } else {
            first.takeIf { declarationOf(src, it, at) == null } ?: return false
        }
    // The type is named where the value is declared; an entry, where it is read.
    return enumLiteral(src, type, if (second.isEmpty()) declarationOf(src, first, at)?.at ?: at else at, property, second.ifEmpty { null })
}

/**
 * Whether [property] of the enum [type], named at [at], is a `val` of its primary constructor that every entry, and [entry]
 * among them where one is named, calls with a literal without a template there; or `name`, which is the name of an entry.
 */
internal fun enumLiteral(
    src: String,
    type: String,
    at: Int,
    property: String,
    entry: String? = null,
): Boolean {
    val shape = fileFacts(src).enumAt(type, at) ?: return false
    if (property == "name") return entry == null || shape.entries.any { it.name == entry }
    val index = shape.properties.indexOf(property).takeIf { it >= 0 } ?: return false
    if (entry != null && shape.entries.none { it.name == entry }) return false
    return shape.entries.isNotEmpty() && shape.entries.all { e -> e.argument(index, property, shape)?.let(::plainString) == true }
}

/** What [entry] gives the primary constructor's parameter at [index], named [name], of [shape]: null where it calls another. */
private fun EnumEntry.argument(
    index: Int,
    name: String,
    shape: EnumShape,
): String? {
    val given = arguments ?: return null
    if (given.size != shape.properties.size || given.size in shape.secondary) return null
    given.firstOrNull { NAMED_ARGUMENT.find(it)?.groupValues?.get(1) == name }?.let { return it.substringAfter('=').trim() }
    return given.getOrNull(index)?.takeIf { given.take(index + 1).none { a -> NAMED_ARGUMENT.containsMatchIn(a) } }
}

/**
 * What the text shows of one value, a branch of an `if` or a `when` or a whole placeholder: a literal or
 * a constant, the author's own; a string template, as weak as its weakest placeholder; a call to one of
 * Streamlord's expression helpers, the author's code when its arguments are the author's own and
 * a String otherwise; or what the name's declaration says. Null where it shows nothing.
 */
internal fun valueKind(
    src: String,
    value: String,
    at: Int,
    constants: Set<String>,
    nonNull: Boolean = false,
    sdk: FileModules = FileModules.DEFAULT,
    editor: Editor? = null,
    // How many values of the author's own words the reading went through to get here: a val of them may name another.
    depth: Int = 0,
): ValueFact? {
    val t = value.trim()
    if (LITERAL.matchEntire(t) != null || STRING_LITERAL.matchEntire(t) != null ||
        CHAR_LITERAL.matchEntire(t) != null
    ) {
        return ValueFact.CONSTANT
    }
    stringLiteral(t)?.let { literal ->
        return weakest(
            literal.interpolations.flatMap { ip ->
                val values = if (ip.kind == InterpolationKind.SIMPLE) listOf(TemplateValue(ip.text, false)) else templateValues(ip.text)
                values.map { valueKind(src, it.text, at, constants, it.nonNull, sdk, editor, depth) }
            },
        )
    }
    val told = editor?.fact(t)
    // What the text alone reads of a declaration stands in for no host's answer.
    val alone = editor?.typed != true && !sdk.typed
    if (told.isConstant() || oneOfOwnWords(src, t, at, constants, sdk, editor, depth) ||
        (alone && elementOfOwn(src, t, at))
    ) {
        return ValueFact.CONSTANT
    }
    // A name the editor resolved is what it says, whatever the file or the workspace declares by that name.
    // Left of `?:` a number that may be null is one, which the declaration says and the fact alone does not.
    if (told != null && PROPERTY_CHAIN.matchEntire(t) != null && !(nonNull && told == ValueFact.NULLABLE)) {
        return if (nonNull && told == ValueFact.NULLABLE_STRING) ValueFact.STRING else told
    }
    helperArguments(src, t, at, sdk, editor)?.let { args ->
        // Each is read, so an editor is asked of every one whatever it answers of the first.
        return if (args.map { ownArgument(src, it, at, constants, sdk, editor, depth) }.all { it }) ValueFact.CONSTANT else ValueFact.STRING
    }
    // `"ab".repeat(3)`: a plain change to text the author wrote, made with what the author wrote.
    val call = lastCall(t)
    // What it is called on is read once: read again for each question, the time would double with each call of a chain.
    val kinds = HashMap<String, ValueFact?>()

    fun kindOn(receiver: String): ValueFact? {
        if (receiver !in kinds) kinds[receiver] = valueKind(src, receiver, at, constants, sdk = sdk, editor = editor, depth = depth)
        return kinds[receiver]
    }
    if (call?.receiver != null && call.lambda == null && call.name in TEXT_TRANSFORMS && kindOn(call.receiver).isConstant() &&
        (call.args.isBlank() || splitTop(call.args, ",").all { ownArgument(src, it, at, constants, sdk, editor, depth) })
    ) {
        return ValueFact.CONSTANT
    }
    callKind(src, t, at, constants, sdk, editor, ::kindOn, depth)?.let { return it }
    // `Tab.HOME` of a class a host resolved, an enum's entry among them, is what the host says: an entry may write text of its own.
    val ofClass = editor?.answer(t)?.type?.startsWith("kotlin.") == false
    if ((!ofClass && qualifiedConstant(src, t, at, constants)) || enumPropertyShown(src, t, at)) return ValueFact.CONSTANT
    shapeKind(src, t, at, constants, sdk, editor, depth)?.let { return it }
    if (alone) memberKind(src, t, at, sdk)?.let { return it }
    if (alone && DURATION_READ.containsMatchIn(t) && PROPERTY_CHAIN.matchEntire(t) != null && "?." !in t) return ValueFact.NUMBER
    if (KOTLIN_NAME.matchEntire(t) == null) return null
    if (constantAt(src, t, at, constants)) return ValueFact.CONSTANT
    return declaredKind(src, t, at, nonNull)
}

/**
 * Whether [name] is a `val` of the file that is always the author's own words, `if (late) "row late" else "row"`, or words and what
 * writes itself, `"row-${row.id}"` of a number the file shows: no literal of it holds a double quote, and each template writes
 * itself as [valueKind] reads a template. Where the [editor] typed it, it is the
 * one the editor finds declared there.
 */
private fun oneOfOwnWords(
    src: String,
    name: String,
    at: Int,
    constants: Set<String>,
    sdk: FileModules,
    editor: Editor?,
    depth: Int,
): Boolean {
    if (KOTLIN_NAME.matchEntire(name) == null) return false
    val set = declarationOf(src, name, at)?.takeUnless { it.mutable || filledByCodec(src, it) }?.setTo ?: return false
    if (editor?.fact(name) != null) {
        val declared = editor.answer(name)?.declaredAt ?: return false
        if (declared >= set.start || SET_TO.matchEntire(src.substring(declared, set.start)) == null) return false
    }
    val value = valueText(src, set) ?: return false
    var from = 0
    return templateValues(value.text).all { v ->
        // Each branch is read where it stands, after what its `when` or `if` declares.
        val offset =
            value.text
                .indexOf(v.text, from)
                .takeIf { it >= 0 }
                ?.also { from = it + v.text.length } ?: 0

        fun writesItself(text: String) =
            depth < VALUE_DEPTH &&
                valueKind(src, text, value.start + offset, constants, sdk = sdk, editor = editor, depth = depth + 1).writesItself()

        fun own(text: String) =
            stringLiteral(text)?.let { literal -> ownText(literal) && (literal.interpolations.isEmpty() || writesItself(text)) }
        // `"/api" + "/heroes/" + id` is one text, which starts with a literal or a constant.
        val joined = splitTop(v.text, "+").map { it.trim() }
        LITERAL.matchEntire(v.text) != null ||
            own(v.text) == true ||
            (joined.size > 1 && joined.any { stringLiteral(it) != null } && joined.all { own(it) ?: writesItself(it) })
    }
}

/** Whether no text of [literal], nor of a literal or a character written in one of its templates, holds a double quote. */
private fun ownText(literal: KotlinString): Boolean =
    (listOf(literal) + literal.nested).all { s -> s.text.replace(PLACEHOLDER, "").none { it in OWN_TEXT_REFUSED } } &&
        literal.interpolations.none { CHAR_LITERAL.matchEntire(it.text.trim()) != null && it.text.any { c -> c in OWN_TEXT_REFUSED } }

private const val OWN_TEXT_REFUSED = "\""

/** A name and what stands between it and the value it is set to. */
private val SET_TO = regex("""[^\s=:]+\s*(?::[^=]*)?=\s*""")

/** The conversions whose result is a `kotlin.Number` whatever they are called on. */
private val NUMBER_CONVERSIONS =
    setOf(
        "toLong",
        "toInt",
        "toDouble",
        "toFloat",
        "toShort",
        "toByte",
        "toEpochMilli",
        "toEpochMilliseconds",
        "toEpochDay",
        "toEpochSecond",
    )

/** The functions that give one of the numbers they are given. */
private val NUMBER_CHOICES = setOf("maxOf", "minOf")

/** The calls on a String whose result is a String, whatever their arguments. */
internal val STRING_CHANGES =
    setOf(
        "trim",
        "trimStart",
        "trimEnd",
        "lowercase",
        "uppercase",
        "take",
        "drop",
        "takeLast",
        "dropLast",
        "replace",
        "substring",
        "removePrefix",
        "removeSuffix",
        "padStart",
        "padEnd",
        "repeat",
        "orEmpty",
    )
private val NON_NULL_ASSERTION = regex("""\s*!!$""")
private val OPERAND_CHAR = regex("""[\p{L}\p{Nd}_.?!()\[\]{}"']""")

/**
 * What a call shows its result to be, by its name and what it is called on: `u.toLong()` or
 * `(a + b).toInt()` a number, `x.toString()` a String, `query.trim()` or `query.ifBlank { "none" }`
 * a String when `query` is one, `query!!.trim()` too. Null for a safe call, `u?.toLong()`, which may be null, and for a call on only part of
 * the value, `s + u.toInt()`.
 */
internal fun callKind(
    src: String,
    t: String,
    at: Int,
    constants: Set<String>,
    sdk: FileModules = FileModules.DEFAULT,
    editor: Editor? = null,
    kindOn: (receiver: String) -> ValueFact? = { valueKind(src, it, at, constants, sdk = sdk, editor = editor) },
    depth: Int = 0,
): ValueFact? {
    val call = lastCall(t) ?: return null
    // `maxOf(1, page - 1)`: of numbers, a number.
    if (call.receiver == null && call.lambda == null && call.name in NUMBER_CHOICES &&
        splitTop(call.args, ",").all { kindOn(it.trim()) == ValueFact.NUMBER || KOTLIN_NUMBER.matchEntire(it.trim()) != null }
    ) {
        return ValueFact.NUMBER
    }
    val receiver = call.receiver ?: return null
    if (!wholeOperand(receiver) || call.safe) return null
    if (call.name in NUMBER_CONVERSIONS) return if (call.lambda == null && call.args.isBlank()) ValueFact.NUMBER else null
    // Whatever it is called on, and `x!!.toString()` too.
    if (call.name == "toString") return if (call.lambda == null && call.args.isBlank()) ValueFact.STRING else null
    val lambda = call.name == "ifBlank" || call.name == "ifEmpty"
    if (!(call.name in STRING_CHANGES && call.lambda == null) && !(lambda && call.lambda != null && call.args.isBlank())) return null
    // `query!!.trim()`: what `!!` leaves of a `String?` is a String.
    if (!kindOn(receiver.replace(NON_NULL_ASSERTION, "")).isString()) return null
    if (!lambda) return ValueFact.STRING
    val result = valueKind(src, lambdaResult(call.lambda!!), at, constants, sdk = sdk, editor = editor, depth = depth)
    return if (result.isString() || result.isConstant()) ValueFact.STRING else null
}

/**
 * Whether [e] is one operand, a name, a chain of calls or a bracketed expression, with no operator outside its brackets:
 * what a prefix such as `+` takes, since Kotlin reads `+a + 1` and `+a == b` as `(+a) + 1` and `(+a) == b`. A member
 * read, `?.` and `!!` bind tighter.
 */
internal fun wholeOperand(e: String): Boolean {
    val d = depths(e)
    var i = 0
    while (i < e.length) {
        if (d[i] == 0 && (e.startsWith("?.", i) || e.startsWith("!!", i))) {
            i += 2
            continue
        }
        if (d[i] == 0 && (e[i] == '?' || e[i] == '!' || OPERAND_CHAR.matchEntire(e[i].toString()) == null)) return false
        i++
    }
    return true
}

private val RETURN_TO_LABEL = regex("""\breturn@""")
private val NAME_AT_END = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\s*$""")
private val SAFE_CALL_DOT = regex("""\??\.$""")
internal val LAMBDA_HEAD =
    regex(
        """^\s*(?:(?:\([^()]*\)|[\p{L}_][\p{L}\p{Nd}_]*)(?:\s*:\s*[\p{L}\p{Nd}_.<>?`]+)?(?:\s*,\s*(?:\([^()]*\)|[\p{L}_][\p{L}\p{Nd}_]*)(?:\s*:\s*[\p{L}\p{Nd}_.<>?`]+)?)*)?\s*->""",
    )
private val ENDS_IN_OPERATOR = regex("""[-+*/%=<>&|?:.,(]$""")
private val STARTS_WITH_OPERATOR = regex("""^(?:[*/%&|?:.]|else\b(?!\s*->))""")
internal val PROPERTY_CHAIN = regex("""^[\p{L}_][\p{L}\p{Nd}_]*(?:\s*\??\.\s*[\p{L}_][\p{L}\p{Nd}_]*)*(?:!!)?$""")

/** The call that ends [t], `receiver.name(args) { lambda }`. */
internal class Call(
    val name: String,
    val receiver: String?,
    val args: String,
    val lambda: String?,
    /** Whether it is a safe call, `receiver?.name()`. */
    val safe: Boolean = false,
)

/** The call that ends [t], or null when [t] does not end in one. */
internal fun lastCall(t: String): Call? {
    val e = t.trim()
    val d = depths(e)

    fun opening(close: Int): Int {
        for (k in close - 1 downTo 0) if (d[k] == d[close] && e[k] in "([{") return k
        return -1
    }
    var end = e.length
    var lambda: String? = null
    if (e.endsWith("}") && d[end - 1] != -1) {
        val open = opening(end - 1)
        if (open < 0) return null
        lambda = e.substring(open + 1, end - 1)
        end = open
        while (end > 0 && e[end - 1].isWhitespace()) end--
    }
    var args = ""
    if (end > 0 && e[end - 1] == ')' && d[end - 1] != -1) {
        val open = opening(end - 1)
        if (open < 0) return null
        args = e.substring(open + 1, end - 1)
        end = open
    } else if (lambda == null) {
        return null
    }
    val name = NAME_AT_END.find(e.substring(0, end)) ?: return null
    val before = e.substring(0, end - name.value.length).trimEnd()
    if (before.isEmpty()) return Call(name.groupValues[1], null, args, lambda)
    val dot = SAFE_CALL_DOT.find(before) ?: return null
    return Call(name.groupValues[1], before.substring(0, before.length - dot.value.length), args, lambda, dot.value.startsWith("?"))
}

/** [text] with each comment a blank, so its quotes and brackets are none: a literal is passed over whole. */
internal fun uncommented(text: String): String = uncommented(text, null)

/** [uncommented] of [text], with the offset in [text] each of its characters is written at: a comment's blank at the comment. */
internal fun uncommentedAt(text: String): Pair<String, IntArray> {
    val at = IntArray(text.length)
    val out = uncommented(text, at)
    return out to at.copyOf(out.length)
}

private fun uncommented(
    text: String,
    at: IntArray?,
): String {
    val out = StringBuilder()
    var k = 0
    while (k < text.length) {
        val end =
            when {
                text.startsWith("//", k) || text.startsWith("/*", k) -> commentEnd(text, k)
                text[k] == '"' || text[k] == '\'' -> literalEnd(text, k)
                else -> -1
            }
        if (end < 0) {
            at?.set(out.length, k)
            out.append(text[k++])
        } else if (text[k] == '/') {
            at?.set(out.length, k)
            out.append(' ')
            k = end
        } else {
            for (j in k until end) {
                at?.set(out.length, j)
                out.append(text[j])
            }
            k = end
        }
    }
    return out.toString()
}

/** The statements of a lambda's body, without its parameters: a line that ends in an operator, or starts with one, goes on with the next. */
internal fun statements(body: String): List<String> {
    val b = uncommented(body).replaceFirst(LAMBDA_HEAD, "")
    val d = depths(b)
    // A lambda that returns to its label gives more than its last statement: it is not read.
    if (RETURN_TO_LABEL.findAll(b).any { d[it.range.first] != -1 }) return emptyList()
    val out = ArrayList<String>()
    var from = 0
    for (k in b.indices) {
        if (d[k] != 0 || (b[k] != '\n' && b[k] != ';')) continue
        val before = b.substring(from, k).trim()
        if (b[k] == '\n' && goesOn(before, b.substring(k + 1).trimStart())) continue
        if (before.isNotEmpty()) out += before
        from = k + 1
    }
    b
        .substring(from)
        .trim()
        .takeIf { it.isNotEmpty() }
        ?.let { out += it }
    return out
}

private val ELSE_END = regex("""(?:^|[\s}])else$""")
private val IF_OPEN = regex("""\bif\s*\(""")

/**
 * Whether a line break after [before], code without comments, goes on with the expression whose [after] is the code past
 * it: after an operator or the head of an `if`, before an operator or an `else`. The `else ->` of a `when` starts a branch.
 */
internal fun goesOn(
    before: String,
    after: String,
): Boolean =
    before.isEmpty() || ENDS_IN_OPERATOR.containsMatchIn(before) || STARTS_WITH_OPERATOR.containsMatchIn(after) || branchHead(before)

/** Whether [line] ends in the head of an `if` or an `else` whose branch is on the next line: `if (c)`, `} else`, `else if (c)`. */
private fun branchHead(line: String): Boolean {
    if (ELSE_END.containsMatchIn(line)) return true
    val open =
        IF_OPEN
            .findAll(line)
            .lastOrNull()
            ?.range
            ?.last ?: return false
    return closing(line, depths(line), open) == line.length
}

/** What a lambda gives: its last expression. */
internal fun lambdaResult(body: String): String = statements(body).lastOrNull().orEmpty()

/** How many names deep a value is followed to what it is set to. */
internal const val VALUE_DEPTH = 4

/** The calls whose result is the text they were given, changed. */
internal val TEXT_TRANSFORMS =
    setOf(
        "trim",
        "trimStart",
        "trimEnd",
        "lowercase",
        "uppercase",
        "toLowerCase",
        "toUpperCase",
        "capitalize",
        "decapitalize",
        "replaceFirstChar",
        "take",
        "takeLast",
        "drop",
        "dropLast",
        "substring",
        "substringBefore",
        "substringAfter",
        "substringBeforeLast",
        "substringAfterLast",
        "removePrefix",
        "removeSuffix",
        "removeSurrounding",
        "padStart",
        "padEnd",
        "orEmpty",
        "toString",
        "reversed",
        "repeat",
    )

/** [e] with what stands in brackets or in a literal blanked out: its operators of its own. */
private fun outsideBrackets(e: String): String {
    val d = depths(e)
    return CharArray(e.length) { if (d[it] == 0) e[it] else ' ' }.concatToString()
}

/** Outside brackets: an operator whose result is a Boolean, which binds looser than any that may give a String. */
private val BOOLEAN_OPERATOR = regex("""&&|\|\||[=!]==?|\s(?:<=|>=|<|>|!?in|!?is)\s""")

/** Outside brackets: an operator that may give anything, or a String: a cast, an elvis, a range or an infix call. */
private val OTHER_OPERATOR = regex("""\?:|\.\.|\s[\p{L}_][\p{L}\p{Nd}_]*\??\s""")

/**
 * What the operators of [value] show it to be: a comparison or a test is a Boolean, whatever is
 * compared, and arithmetic of numbers alone, each operand a number the text shows or a number
 * literal, is a number. Null where they show nothing: an operand of another kind may have an
 * operator of its own.
 */
private fun shapeKind(
    src: String,
    value: String,
    at: Int,
    constants: Set<String>,
    sdk: FileModules,
    editor: Editor?,
    depth: Int,
): ValueFact? {
    val e = unparen(value)
    val top = outsideBrackets(e)
    if (BOOLEAN_OPERATOR.containsMatchIn(top)) return ValueFact.BOOLEAN
    if (top.startsWith("!") && wholeOperand(e.drop(1).trim())) return ValueFact.BOOLEAN
    if (OTHER_OPERATOR.containsMatchIn(top)) return null
    // Cut at each binary operator: one after an operand, so a sign stays with what it signs.
    val operands = ArrayList<String>()
    var from = 0
    for (k in top.indices) {
        if (top[k] !in "+-*/%" || top.getOrNull(k + 1).let { it == '=' || it == top[k] }) continue
        val before = top.substring(from, k).trimEnd()
        if (before.isEmpty() || (!isWordPart(before.last()) && before.last() != ')' && before.last() != ']')) continue
        operands += e.substring(from, k)
        from = k + 1
    }
    if (operands.isEmpty()) return null
    operands += e.substring(from)
    return ValueFact.NUMBER.takeIf {
        operands.all { o ->
            val operand = o.trim()
            KOTLIN_NUMBER.matchEntire(operand.removePrefix("-")) != null ||
                valueKind(src, operand, at, constants, sdk = sdk, editor = editor, depth = depth) == ValueFact.NUMBER
        }
    }
}

/**
 * `t.id` and `xs.size`, where the file declares what `t` or `xs` is: the type of a property of a class the file declares, or the
 * size of a collection, an array or a String. A String property set to a literal without a template is left to that literal. Null for anything
 * the file does not show.
 */
private fun memberKind(
    src: String,
    t: String,
    at: Int,
    sdk: FileModules,
): ValueFact? {
    val m = MEMBER_READ.matchEntire(t) ?: return null
    val (owner, member) = m.destructured
    val type = declarationOf(src, owner, at)?.type?.filterNot { it.isWhitespace() } ?: return null
    if (type.endsWith("?")) return null
    val bare = type.substringBefore('<')
    val facts = fileFacts(src)
    // A class of the file's own is what the name means, the one Kotlin's library has by that name only where the file has none.
    val own = facts.classes[bare]
    if (own == null && member in SIZES && SIZED_NAME.matchEntire(bare) != null) return ValueFact.NUMBER
    if (own == null || KOTLIN_NAME.matchEntire(bare) == null) return null
    // Only a class at the top level of the file, and one the file imports none of by that name.
    val opens = if (own.ctor >= 0) own.ctor else own.body
    // The block around what opens it, not the class's own body.
    if (opens <= 0 || facts.blockAround(opens - 1) != null || bare in facts.imports) return null
    val property = facts.property(bare, member)?.takeUnless { it.overridable || it.mutable } ?: return null
    val fact = property.type?.let { typeFact(src, it) } ?: return null
    // A String set to a literal without a template is read by that literal, as the other readers read it: the author's own words.
    val set =
        property.setTo
            ?.let { valueText(src, it) }
            ?.text
            ?.trim()
    return fact.takeUnless { it.isString() && set != null && plainString(set) }
}

/** A `kotlin.time.Duration` read as a number, `timeout.inWholeMilliseconds`. */
private val DURATION_READ = regex("""\.\s*inWhole(?:Days|Hours|Minutes|Seconds|Milliseconds|Microseconds|Nanoseconds)$""")

private val MEMBER_READ = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\s*\.\s*([\p{L}_][\p{L}\p{Nd}_]*)""")
private val SIZES = setOf("size", "length", "lastIndex")

/** A collection, an array or a String of Kotlin's or Java's, bare or by its package: what `size` and `length` are numbers of. */
private val SIZED_NAME =
    regex(
        """(?:kotlin\.(?:collections\.)?|java\.util\.|java\.lang\.)?(?:List|MutableList|ArrayList|Set|MutableSet|HashSet|Map|MutableMap|HashMap|Collection|Array|String|CharSequence)""",
    )
