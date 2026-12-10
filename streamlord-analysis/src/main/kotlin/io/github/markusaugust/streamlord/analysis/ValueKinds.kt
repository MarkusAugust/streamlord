package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.regex

/*
 * What the text shows a Kotlin value written into HTML to be: the author's own, a String, a number,
 * markup or Trusted, by its literal, its call, its shape or its declaration.
 */

// The callee is Trusted or an alias of it, which the caller has read.
private val TRUSTED_LITERAL =
    regex(
        "(`?)[\\p{L}_][\\p{L}\\p{Nd}_]*\\1\\s*\\(\\s*(?:html\\s*=\\s*)?(?:\"((?:[^\"\\\\$\\n]|\\\\.)*)\"|\"\"\"((?:[^\"$]|\"(?!\"\"))*)\"\"\")\\s*\\)",
    )
private val MARKUP_CALL_START = regex("""^(?:interpolate|Trusted)\s*\(""")

// `List<out Html>` reads its elements as `List<Html>` does.
private val OUT_VARIANCE = regex("""^\s*out\s+""")

private val KOTLIN_ESCAPE = regex("""\\(u[0-9A-Fa-f]{4}|.)""")

/**
 * The text of `Trusted("...")` at [at], or of `Trusted("""...""")` or `Trusted(html = ...)`, with
 * a literal that holds no template, as the Kotlin compiler reads it; null for anything else.
 */
internal fun literalTrusted(
    src: String,
    at: Int,
    whole: Boolean = false,
): String? {
    if (at < 0) return null
    val m = TRUSTED_LITERAL.matchAt(src, at) ?: return null
    if (whole && m.range.last + 1 != src.length) return null
    // A raw string has no escapes.
    m.groups[3]?.let { return it.value }
    return KOTLIN_ESCAPE.replace(m.groupValues[2]) {
        val e = it.groupValues[1]
        when {
            e.length == 5 -> {
                e
                    .substring(1)
                    .toInt(16)
                    .toChar()
                    .toString()
            }

            e == "t" -> {
                "\t"
            }

            e == "b" -> {
                "\b"
            }

            e == "n" -> {
                "\n"
            }

            e == "r" -> {
                "\r"
            }

            else -> {
                e
            }
        }
    }
}

/**
 * The text a Trusted value writes, when the source shows it: `Trusted("...")` with a literal that
 * holds no template, or a `val` set to one. Null for any other value, `Trusted(name)` among them,
 * since the value of a `const val` is not followed.
 */
internal fun trustedLiteral(
    src: String,
    value: String,
    at: Int,
): String? {
    val t = value.trim()
    if (KOTLIN_NAME.matchEntire(t) != null) return declarationOf(src, t, at)?.takeIf { setToCore(src, it) }?.trustedText
    return literalTrusted(asCoreCall(src, t, "Trusted") ?: return null, 0, whole = true)
}

/** Whether [name] at [at] is declared a `Trusted`, or set to `Trusted(...)` and nothing more: what interpolate lets in anywhere. */
internal fun trustedName(
    src: String,
    name: String,
    at: Int,
): Boolean {
    val d = declarationOf(src, name, at) ?: return false
    return d.type?.let { typeFact(src, it) } == ValueFact.TRUSTED || (d.trusted && setToCore(src, d))
}

/**
 * Whether a value may be null as far as the text shows: whether a value it may result in, one left
 * of `?:` aside, is `null` itself, a name declared with a `?` type, or one its chain shows to be null
 * ([chainShowsNull]) or a safe call in its code may make null ([safeCallGivesOn]), its comments aside. A
 * template writes null as `null`, and `interpolate` writes nothing.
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
            .filter { it.isNotEmpty() }
            // `postExpr(...)`: the same call with its first argument an expression.
            .flatMap { listOf(it, "${it}Expr") } + "statements" + "js"

/**
 * What an editor that resolves answers of a part of the value being read, by the part as it is written: the fact of its
 * type, and all it answered, the declaration the part names in it. Null of a part it was not asked about or could not find.
 */
internal class Editor(
    val fact: (part: String) -> ValueFact?,
    val answer: (part: String) -> ValueAnswer?,
    /** The same editor for what is written elsewhere in the file, a `val`'s value or a function's result. */
    val elsewhere: (from: Int, to: Int) -> Editor,
    /** Whether a host with types answers: what the text alone reads must then never stand in for it. */
    val typed: Boolean = false,
) {
    /**
     * The same editor, of which no more is taken than the language a value is marked with, and that of an Html or a Trusted
     * not either, which is no text: the rest is read from the text.
     */
    fun marksOnly(): Editor =
        Editor(
            { null },
            { part ->
                answer(part)?.let {
                    val language = if (it.fact().isMarkup()) null else it.language
                    it.copy(constant = false, declaration = null, declaredAt = null, language = language)
                }
            },
            { from, to -> elsewhere(from, to).marksOnly() },
            typed,
        )
}

private val HTML_DSL_PACKAGE = regex("""(?:^|\n)[ \t]*package[ \t]+io\.github\.markusaugust\.streamlord\.html(?![\p{L}\p{Nd}_.])""")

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
    val m = CALL_START.find(t) ?: return null
    val name = m.groupValues[1]
    val facts = fileFacts(src)
    if (!(sdk.htmlDsl ?: facts.usesDsl)) return null
    val helpers = facts.helpers ?: unshadowed(src, VALUE_HELPERS).also { facts.helpers = it }
    if (name !in helpers) return null
    // What the editor found the call to mean is taken over what the file declares by that name.
    val found = editor?.answer(t)
    val foreign =
        found?.declaration?.let { !HTML_DSL_PACKAGE.containsMatchIn(it) } ?: (found?.declaredAt != null || callsFileFunction(src, name, at))
    if (foreign) return null
    // `post("/save") { openWhenHidden = true }`: each option the lambda sets is given as an argument is.
    val options = lastCall(t)?.takeIf { it.receiver == null && it.name == name }?.lambda
    val call = if (options == null) t else t.substring(0, t.lastIndexOf(options) - 1).trimEnd()
    if (!wholeCall(call, name)) return null
    val args = call.substring(m.value.length, call.length - 1)
    val set = options?.let(::statements).orEmpty()
    // A statement that sets nothing may do anything, and is no argument the author's own could be.
    if (set.any { ARGUMENT_NAME.find(it) == null }) return listOf("*")
    return (if (args.isBlank()) emptyList() else splitTop(args, ",")) + set
}

/** A name given to an argument, `value = `, which says nothing of the value. */
private val ARGUMENT_NAME = regex("""^\s*[\p{L}_][\p{L}\p{Nd}_]*\s*=(?!=)""")

/**
 * Whether a helper's argument is the author's own: a literal, a constant, a number or a boolean
 * the file declares or the [editor] types, or a helper call whose arguments are. `signal("x;alert(1)")` returns code, so
 * a helper is only as much the author's own as what it is given.
 */
private fun ownArgument(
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
 * Not `argKind` in KotlinValuesInHtml.kt, which asks the type interpolate's `admits` sees: this
 * asks whose text a value is, so the two read literals apart and stay two.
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
    if (KOTLIN_NAME.matchEntire(t) == null) return null
    if (constantAt(src, t, at, constants)) return ValueFact.CONSTANT
    return declaredKind(src, t, at, nonNull, sdk.core)
}

/**
 * Whether [name] is a `val` of the file that is always the author's own words, `if (late) "row late" else "row"`, or words and what
 * writes itself, `"row-${row.id}"` of a number the file shows: no literal of it holds markup, a quote or a per cent sign, which the
 * placeholder form reads, and each template writes itself as [valueKind] reads a template. Where the [editor] typed it, it is the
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
    val set = declarationOf(src, name, at)?.takeUnless { it.mutable }?.setTo ?: return false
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
        LITERAL.matchEntire(v.text) != null ||
            stringLiteral(v.text)?.let { literal ->
                ownText(literal) &&
                    (
                        literal.interpolations.isEmpty() ||
                            (
                                depth < VALUE_DEPTH &&
                                    valueKind(src, v.text, value.start + offset, constants, sdk = sdk, editor = editor, depth = depth + 1)
                                        .writesItself()
                            )
                    )
            } == true
    }
}

/** Whether no text of [literal], nor of a literal or a character written in one of its templates, is markup, a quote or a per cent sign. */
private fun ownText(literal: KotlinString): Boolean =
    (listOf(literal) + literal.nested).all { s -> s.text.replace(PLACEHOLDER, "").none { it in OWN_TEXT_REFUSED } } &&
        literal.interpolations.none { CHAR_LITERAL.matchEntire(it.text.trim()) != null && it.text.any { c -> c in OWN_TEXT_REFUSED } }

private const val OWN_TEXT_REFUSED = "<&\"%"

/** A name and what stands between it and the value it is set to. */
private val SET_TO = regex("""[^\s=:]+\s*(?::[^=]*)?=\s*""")

/** The conversions whose result is a `kotlin.Number` whatever they are called on. */
private val NUMBER_CONVERSIONS = setOf("toLong", "toInt", "toDouble", "toFloat", "toShort", "toByte")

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

// Lines as `USES_HTML_DSL` reads them: they start after `\n` alone and are indented with spaces and tabs.
private val USES_ELEMENTS =
    regex(
        """(?:^|(?<=\n))[ \t]*(?:import[ \t]+io\.github\.markusaugust\.streamlord\.html\.(?:elements|\*)[ \t\r]*(?=\n|(?![\s\S]))|""" +
            """package[ \t]+io\.github\.markusaugust\.streamlord\.html(?![\p{L}\p{Nd}_]))""",
    )
internal val TEXT_OF_VALUE = regex("""^([\s\S]*?)\s*\.\s*(?:text|html)$""")
private val CREATE_HTML = regex("""^createHTML\s*\(""")
private val RETURN_TO_LABEL = regex("""\breturn@""")
private val NEW_BUILDER = regex("""\s*StringBuilder\s*\(\s*\)\s*""")
private val WRITES_HTML = regex("""^\s*appendHTML\s*\(""")
private val NAME_AT_END = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\s*$""")
private val SAFE_CALL_DOT = regex("""\??\.$""")
private val LAMBDA_HEAD =
    regex(
        """^\s*(?:(?:\([^()]*\)|[\p{L}_][\p{L}\p{Nd}_]*)(?:\s*:\s*[\p{L}\p{Nd}_.<>?`]+)?(?:\s*,\s*(?:\([^()]*\)|[\p{L}_][\p{L}\p{Nd}_]*)(?:\s*:\s*[\p{L}\p{Nd}_.<>?`]+)?)*)?\s*->""",
    )
private val ENDS_IN_OPERATOR = regex("""[-+*/%=<>&|?:.,(]$""")
private val STARTS_WITH_OPERATOR = regex("""^(?:[*/%&|?:.]|else\b(?!\s*->))""")
internal val PROPERTY_CHAIN = regex("""^[\p{L}_][\p{L}\p{Nd}_]*(?:\s*\??\.\s*[\p{L}_][\p{L}\p{Nd}_]*)*(?:!!)?$""")
private val MARKUP_CHARS = regex("""[<&]""")

/** Whether [t] is one string literal of HTML, or one with a trim call after it, by its text as Kotlin reads it. */
internal fun htmlLiteral(t: String): Boolean {
    val s = (if (QUOTE_OPENING.containsMatchIn(t)) readKotlinStringAt(t, 0) else null)?.takeUnless { it.unterminated } ?: return false
    val rest = t.substring(s.end)
    if (rest.isNotBlank() && TRIM_CALL.matchEntire(rest.trim()) == null) return false
    return textOpensWithTag(markupView(t, s))
}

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
private fun statements(body: String): List<String> {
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

/** Where the last statement of a lambda's or a block's [body] is written in it, what the body gives; null where none is read. */
internal fun resultIn(body: String): IntRange? {
    val last = lambdaResult(body).ifEmpty { return null }
    val (text, at) = uncommentedAt(body)
    val p = text.lastIndexOf(last).takeIf { it >= 0 } ?: return null
    return at[p]..at[p + last.length - 1]
}

/** The argument given as `name = { ... }`, as its lambda's body. */
private fun namedLambda(
    args: String,
    name: String,
): String? {
    val re = regex("""^\s*$name\s*=\s*\{([\s\S]*)\}\s*$""")
    for (a in splitTop(args, ",")) re.find(a)?.let { return it.groupValues[1] }
    return null
}

/**
 * Whether a placeholder's whole result is markup the author built, which escaping would print as tags:
 * an HTML literal, trimmed or not; a sum that holds markup, beside an HTML literal or with plain literals around it; a
 * call to `interpolate` or `Trusted`, or the text of an `Html`; a name declared `Html`; what the [editor] finds marked
 * `@Language("HTML")`, or the text where it finds nothing;
 * kotlinx.html's `createHTML()`, `appendHTML()` and nothing else in `buildString`, or Streamlord's `elements { }`;
 * `joinToString` of markup or of a collection declared one of Html; a `val` set to markup, or a function every result of
 * which is; or an `if`, a `when` or an `?:` every one of whose results is markup.
 * Of each part the [editor] types, its type is taken over what a declaration reads as.
 */
internal fun markupValue(
    src: String,
    value: String,
    at: Int,
    depth: Int = 0,
    sdk: FileModules = FileModules.DEFAULT,
    editor: Editor? = null,
): Boolean {
    val values = templateValues(value)
    // `if (admin) "<b>admin</b>" else ""`: every result is markup or a literal the author wrote.
    if (values.size > 1) {
        val markup = values.map { markupValue(src, it.text, at, depth, sdk, editor) }
        return markup.any { it } &&
            values.indices.all { k ->
                val v = values[k].text
                markup[k] || LITERAL.matchEntire(v) != null || plainString(v) || CHAR_LITERAL.matchEntire(v) != null
            }
    }
    val t = values[0].text
    if (htmlLiteral(t)) return true
    val sum = splitTop(t, "+")
    // Markup with text around it, `"<p>" + body` or `"by " + author`.
    if (sum.size > 1) {
        val markup = sum.map { markupValue(src, it, at, depth, sdk, editor) }
        // Where the first literal of a sum is HTML each part is judged where it stands; anywhere else the rest must be plain literals.
        val judged = sum.firstOrNull { QUOTE_OPENING.containsMatchIn(it.trimStart()) }?.let { htmlLiteral(it.trim()) } == true
        return markup.any { it } && (judged || sum.indices.all { markup[it] || plainString(sum[it].trim()) })
    }
    // `"${ rows.joinToString("") }"`: a literal is markup where each of its templates is, as a sum of them is.
    stringLiteral(t)?.interpolations?.takeIf { it.isNotEmpty() }?.let { ips ->
        return ips.map { markupValue(src, it.text, at, depth, sdk, editor) }.all { it }
    }
    // A literal is what it says, and an editor is asked nothing of it.
    val asked = editor.takeUnless { stringLiteral(t) != null }
    val told = asked?.fact(t)
    val answer = asked?.answer(t)
    if (told.isMarkup() || answer.markedHtml()) return true
    // A type that is no String is no markup, whatever the text reads the value as.
    if (told != null && told != ValueFact.STRING && told != ValueFact.NULLABLE_STRING) return false
    if (sdk.core && (coreCall(src, t, "interpolate") || coreCall(src, t, "Trusted"))) return true
    val textOf = TEXT_OF_VALUE.find(t)?.groupValues?.get(1)
    // The text of an Html or the html of a Trusted, the markup each holds; neither has the other.
    if (textOf != null) {
        val on = editor?.fact(textOf)
        // The editor's answer that it is core's Html does not say what the block gives.
        if (on.isMarkup() && !rawBlock(src, textOf, at)) return true
        if (on == null && sdk.core &&
            (
                interpolateCall(src, textOf, at) || coreCall(src, textOf, "Trusted") ||
                    (KOTLIN_NAME.matchEntire(textOf) != null && declaredKind(src, textOf, at).isMarkup())
            )
        ) {
            return true
        }
    }
    // A mark the text shows counts only where the editor found nothing: it resolves what the text has to guess.
    val unresolved = answer?.type == null
    // What the editor found the value to name is read where it is declared, and the file's own of that name is not.
    val found = answer?.takeIf { it.declaredAt != null || it.declaration != null }
    if (found != null && depth < CALL_DEPTH && declaresMarkup(src, found, sdk, depth, editor)) return true
    if (KOTLIN_NAME.matchEntire(t) != null) {
        if (found != null) return false
        val declared = declaredKind(src, t, at, core = sdk.core)
        if (told == null && declared.isMarkup()) return true
        // `val e = elements { }`: the name stands for what it is set to.
        val d = declarationOf(src, t, at) ?: return false
        // Marked as HTML, as an editor finds the mark: a number or a boolean is no markup, and may be null (#438).
        val marked = d.type?.let { typeFact(src, it.trim().removeSuffix("?"), core = sdk.core) } ?: declared
        if (unresolved && d.html && !marked.noMarkup()) return true
        val init = d.setTo?.let { valueText(src, it) } ?: return false
        return depth < VALUE_DEPTH && markupValue(src, init.text, d.at, depth + 1, sdk, editor?.elsewhere(init.start, init.end))
    }
    if (CREATE_HTML.containsMatchIn(t)) return true
    val call = lastCall(t) ?: return false
    val lambda = call.lambda
    if (call.receiver != null && lambda == null && (call.name == "trimIndent" || call.name == "trimMargin")) {
        val trimmed = unparen(call.receiver)
        // The margin is passed over only where the literal itself is trimmed of it. One the text cannot read, a name, an
        // escape or a template, is read as `|`, the default, so the value is not taken for text.
        val written = ".${call.name}(${call.args})"
        val margin = TRIM_CALL.matchEntire(written)?.groupValues?.get(1)
        val read = trimmed + if (margin != null && !TEMPLATE_START.containsMatchIn(margin)) written else ".${call.name}()"
        return htmlLiteral(read) || markupValue(src, trimmed, at, depth, sdk, editor)
    }
    // `StringBuilder().appendHTML().div { }.toString()`: what kotlinx.html wrote into the builder.
    if (call.name == "toString" && call.receiver != null && lambda == null && call.args.isBlank()) {
        val chain = splitTop(call.receiver, ".")
        return chain.size == 3 && NEW_BUILDER.matchEntire(chain[0]) != null && WRITES_HTML.containsMatchIn(chain[1])
    }
    if (call.name == "buildString" && call.receiver == null && lambda != null) {
        val written = statements(lambda)
        // `appendHTML().div { }` and no more: what is called on the tag's result may write anything.
        return written.isNotEmpty() && written.all { WRITES_HTML.containsMatchIn(it) && splitTop(it, ".").size == 2 }
    }
    if (found == null && call.receiver == null && lambda == null && depth < CALL_DEPTH) {
        val declared = functionsNamed(src, call.name, at) ?: return false
        if (declared.isNotEmpty()) return declared.all { (unresolved && it.marked) || functionMarkup(src, it, depth, sdk, editor) }
    }
    val elements = call.name == "elements" && call.receiver == null && lambda != null
    if (elements) return sdk.htmlDsl != false && USES_ELEMENTS.containsMatchIn(src)
    if (call.name != "joinToString") return false
    val transform = lambda ?: namedLambda(call.args, "transform")
    if (transform != null) return !hidesAlias(src, transform) && markupValue(src, lambdaResult(transform), at, depth, sdk, editor)
    return call.receiver != null && markupElements(src, call.receiver, at, depth, sdk, editor)
}

/** How many calls deep a function is followed to what it returns. */
private const val CALL_DEPTH = 3

/** Whether a function is declared to return core's `Html`, or gives markup whatever it returns. */
private fun functionMarkup(
    src: String,
    f: FunctionDeclaration,
    depth: Int,
    sdk: FileModules,
    editor: Editor?,
): Boolean {
    if (f.type?.let { typeFact(src, it, core = sdk.core) }.isMarkup()) return true
    // A `return` of nothing is no markup, and then no other is asked about.
    val values = f.values.map { valueText(src, it) ?: return false }
    return values.isNotEmpty() &&
        values.map { markupValue(src, it.text, it.start, depth + 1, sdk, editor?.elsewhere(it.start, it.end)) }.all { it }
}

/**
 * Whether [value] is a name for a collection of Html or Trusted, `rows: List<Html>`: markup the
 * author built, which a template writes in brackets and interpolate would escape.
 */
internal fun markupCollection(
    src: String,
    value: String,
    at: Int,
    sdk: FileModules,
): Boolean = KOTLIN_NAME.matchEntire(value.trim()) != null && markupElements(src, value.trim(), at, 0, sdk, null)

private val COLLECTION_BUILDERS = setOf("listOf", "listOfNotNull", "arrayOf", "setOf", "sequenceOf")

/** How many names deep a value is followed to what it is set to. */
internal const val VALUE_DEPTH = 4

/**
 * Whether every element of a collection is markup: one the [editor] types as a collection of markup, `listOf(a, b)` of
 * markup, a `map { }` to markup, a name declared a `List<Html>`, or one set to such a collection.
 */
private fun markupElements(
    src: String,
    receiver: String,
    at: Int,
    depth: Int,
    sdk: FileModules,
    editor: Editor?,
): Boolean {
    val t = receiver.trim()
    val told = editor?.fact(t)
    if (told == ValueFact.MARKUP) return true
    if (KOTLIN_NAME.matchEntire(t) != null) {
        val d = declarationOf(src, t, at) ?: return false
        val type = d.type
        if (type != null) {
            // The type the editor resolved is taken over the one the declaration writes.
            return told == null && sdk.core &&
                d.typeArguments?.replace(OUT_VARIANCE, "")?.let {
                    typeFact(src, it).isMarkup() && isMarkupCollection("${type.removeSuffix("?")}<Html>")
                } == true
        }
        val init = d.setTo?.let { valueText(src, it) } ?: return false
        return depth < VALUE_DEPTH && markupElements(src, init.text, d.at, depth + 1, sdk, editor?.elsewhere(init.start, init.end))
    }
    val r = lastCall(t) ?: return false
    val lambda = r.lambda
    if (r.name in COLLECTION_BUILDERS && r.receiver == null && lambda == null) {
        return r.args.isNotBlank() && splitTop(r.args, ",").map { markupValue(src, it, at, depth, sdk, editor) }.all { it }
    }
    if ((r.name == "map" || r.name == "mapIndexed" || r.name == "mapNotNull") &&
        lambda != null
    ) {
        return !hidesAlias(src, lambda) && markupValue(src, lambdaResult(lambda), at, depth, sdk, editor)
    }
    return false
}

/**
 * Whether [lambda] declares a name an alias of core's interpolate goes by, a parameter or a `val`, which hides the alias in
 * it: its result is read at a place outside it, where [coreCallAt] cannot see that.
 */
private fun hidesAlias(
    src: String,
    lambda: String,
): Boolean {
    val aliases = coreNames(src, "interpolate") - "interpolate"
    if (aliases.isEmpty()) return false
    val head = LAMBDA_HEAD.find(lambda)?.value.orEmpty()
    val declared = KOTLIN_NAME.findAll(head).map { it.value } + LOCAL_NAME.findAll(lambda).map { it.groupValues[1] }
    return declared.any { it in aliases }
}

/** A `val` or a `var` declared in a lambda, by its name. */
private val LOCAL_NAME = regex("""\bva[lr]\s+([\p{L}_][\p{L}\p{Nd}_]*)""")

/** Where a function or a `val` is declared. A package may have such a name, in backticks or by Java's rules without them. */
private val KEYWORD = regex("""(?<![`.]|package )\b(?:fun|va[lr])\b""")
private val DECLARED =
    regex(
        """(fun|va[lr])\s+(?:<(?:[^<>]|<[^<>]*>)*>\s*)?(?:$RECEIVER)?([\p{L}_][\p{L}\p{Nd}_]*)(?![\p{L}\p{Nd}_]|\s*[.<])""",
    )

/**
 * Whether the property or the function an editor [found] a value to name gives markup. One of [src] is read where its
 * name stands there. One of another file is read as a file of its own, so of what it names only what it declares or
 * imports itself is known: the first `val` or function of it, and none where the text cannot read that one's name.
 */
internal fun declaresMarkup(
    src: String,
    found: ValueAnswer,
    sdk: FileModules,
    depth: Int,
    editor: Editor?,
): Boolean {
    val at = found.declaredAt
    if (at != null) return at in src.indices && namedMarkup(src, at, fileFacts(src), sdk, depth, editor)
    val text = found.declaration ?: return false
    return besideFile(text) { facts ->
        val keyword =
            KEYWORD
                .findAll(text)
                .firstOrNull { facts.code[it.range.first] }
                ?.range
                ?.first
        val m = keyword?.let { DECLARED.matchAt(text, it) } ?: return@besideFile false
        // The name ends the match.
        namedMarkup(text, m.range.last + 1 - m.groupValues[2].length, facts, sdk, depth, null)
    }
}

/** Whether the function or the `val` whose name is written at [at] of [text] gives markup, its mark apart, which the editor told of. */
private fun namedMarkup(
    text: String,
    at: Int,
    facts: FileFacts,
    sdk: FileModules,
    depth: Int,
    editor: Editor?,
): Boolean {
    val name = KOTLIN_NAME.matchAt(text, at)?.value ?: return false
    facts.functions[name].orEmpty().firstOrNull { it.open >= at && text.substring(at + name.length, it.open).isBlank() }?.let {
        return functionMarkup(text, it, depth, sdk, editor)
    }
    val d = declarationOf(text, name, at) ?: return false
    val init = d.setTo?.let { valueText(text, it) } ?: return false
    return markupValue(text, init.text, d.at, depth + 1, sdk, editor?.elsewhere(init.start, init.end))
}

/** The calls whose result is the text they were given, changed but no more markup than it was. */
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

/** Whether a string literal in [e] holds `<` or `&`, which markup is made of. */
private fun markupInLiteral(e: String): Boolean {
    var k = 0
    while (k < e.length) {
        if (e[k] != '"') {
            k++
            continue
        }
        val end = literalEnd(e, k)
        if (MARKUP_CHARS.containsMatchIn(e.substring(k, end))) return true
        k = end
    }
    return false
}

/** The calls whose result is a number or a boolean, whatever they are called on. */
private val NUMBER_CALLS =
    NUMBER_CONVERSIONS +
        "dec inc count sum compareTo hashCode indexOf lastIndexOf isEmpty isNotEmpty isBlank isNotBlank contains startsWith endsWith equals any all none"
            .split(" ")
private val NUMBER_PROPERTY = regex("""[\p{L}\p{Nd}_)\]]\s*\??\.\s*(?:size|length|lastIndex)$""")

/** [e] with what stands in brackets or in a literal blanked out: its operators of its own. */
private fun outsideBrackets(e: String): String {
    val d = depths(e)
    return CharArray(e.length) { if (d[it] == 0) e[it] else ' ' }.concatToString()
}

/** Outside brackets: an operator whose result is a Boolean, which binds looser than any that may give a String. */
private val BOOLEAN_OPERATOR = regex("""&&|\|\||[=!]==?|\s(?:<=|>=|<|>|!?in|!?is)\s""")

/** Outside brackets: an operator that may give anything, or a String: a cast, an elvis, a range or an infix call. */
private val OTHER_OPERATOR = regex("""\?:|\.\.|\s[\p{L}_][\p{L}\p{Nd}_]*\??\s""")

/** Outside brackets: `*`, `/`, `%` or a `-` between operands, which Kotlin defines for numbers. */
private val ARITHMETIC = regex("""[*/%]|[\p{L}\p{Nd}_)\]]\s*-(?![-=>])""")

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
    val fact = property.type?.let { typeFact(src, it, core = sdk.core) } ?: return null
    // A String set to a literal without a template is read by that literal, as the other readers read it: the author's own words.
    val set =
        property.setTo
            ?.let { valueText(src, it) }
            ?.text
            ?.trim()
    return fact.takeUnless { it.isString() && set != null && plainString(set) }
}

private val MEMBER_READ = regex("""([\p{L}_][\p{L}\p{Nd}_]*)\s*\.\s*([\p{L}_][\p{L}\p{Nd}_]*)""")
private val SIZES = setOf("size", "length", "lastIndex")

/** A collection, an array or a String of Kotlin's or Java's, bare or by its package: what `size` and `length` are numbers of. */
private val SIZED_NAME =
    regex(
        """(?:kotlin\.(?:collections\.)?|java\.util\.|java\.lang\.)?(?:List|MutableList|ArrayList|Set|MutableSet|HashSet|Map|MutableMap|HashMap|Collection|Array|String|CharSequence)""",
    )

/**
 * Whether the shape of [value] says it is a number or a boolean, whatever its type: arithmetic, a
 * comparison, a negation, or a call or a property such as `.dec()`, `.count()` or `.size`. A sum
 * may be a String, and a call of the author's anything.
 */
internal fun numberShaped(value: String): Boolean {
    val e = unparen(value)
    if (e.isEmpty()) return false
    if (KOTLIN_NUMBER.matchEntire(e) != null) return true
    val top = outsideBrackets(e)
    if (BOOLEAN_OPERATOR.containsMatchIn(top)) return true
    if (OTHER_OPERATOR.containsMatchIn(top) || splitTop(e, "+").size > 1) return false
    if (ARITHMETIC.containsMatchIn(top)) return true
    // One operand from here on, spaces before a lambda aside.
    if (top.trimStart('!', '-').any { !it.isWhitespace() && OPERAND_CHAR.matchEntire(it.toString()) == null }) return false
    if ((e.startsWith("!") && !e.startsWith("!!")) || (e.startsWith("-") && !e.startsWith("--"))) return true
    if (NUMBER_PROPERTY.containsMatchIn(e)) return true
    val call = lastCall(e) ?: return false
    return call.receiver != null && call.name in NUMBER_CALLS
}

/**
 * Whether a value in element text may hold markup that `interpolate` would escape: a constant
 * whose value this file does not show or shows with a tag, a literal with one, or the result of a
 * call that is not a plain change to text (`items(xs)`, a `joinToString` with tags in it). A
 * rewrite to `interpolate` would then print the tags.
 */
internal fun mayHoldMarkup(
    src: String,
    value: String,
    at: Int,
    constants: Set<String>,
): Boolean =
    templateValues(value).any { v ->
        val t = v.text
        when {
            LITERAL.matchEntire(t) != null || CHAR_LITERAL.matchEntire(t) != null || numberShaped(t) -> {
                false
            }

            KOTLIN_NAME.matchEntire(t) != null && markupText(src, t, at) -> {
                true
            }

            KOTLIN_NAME.matchEntire(t) != null -> {
                if (!constantAt(src, t, at, constants)) {
                    false
                } else {
                    val text = declarationOf(src, t, at)?.text
                    text == null || MARKUP_CHARS.containsMatchIn(text)
                }
            }

            markupInLiteral(t) -> {
                true
            }

            t.startsWith("\"") || PROPERTY_CHAIN.matchEntire(t) != null -> {
                false
            }

            else -> {
                val sum = splitTop(t, "+")
                if (sum.size > 1) {
                    sum.any { mayHoldMarkup(src, it, at, constants) }
                } else {
                    val call = lastCall(t)
                    if (call == null) {
                        true
                    } else {
                        val plain =
                            call.name in TEXT_TRANSFORMS ||
                                (call.name == "joinToString" && call.lambda == null && namedLambda(call.args, "transform") == null)
                        !plain || call.receiver == null || mayHoldMarkup(src, call.receiver, at, constants)
                    }
                }
            }
        }
    }

/**
 * Whether markup in a placeholder is a value `interpolate` writes as it stands in element text, an
 * `Html` or a `Trusted`, rather than a String it would escape.
 */
internal fun markupValued(
    src: String,
    s: KotlinString,
    ip: Interpolation,
): Boolean = heldAsMarkup(src, ip.text, s.start)

private fun heldAsMarkup(
    src: String,
    value: String,
    at: Int,
): Boolean =
    templateValues(value).all { v ->
        val t = v.text
        if (KOTLIN_NAME.matchEntire(t) != null) {
            declaredKind(src, t, at, v.nonNull).isMarkup()
        } else {
            val call = MARKUP_CALL_START.find(t)
            call != null && closing(t, depths(t), call.value.length - 1) == t.length
        }
    }

/**
 * Whether a value handed to `interpolate` is markup held as a String: `h.text`, an HTML literal,
 * `elements { }`, a `joinToString` of markup, what the [editor] finds marked as HTML. In element text `interpolate` escapes it, so the
 * tags are printed; an `Html` or a `Trusted` it writes as it stands.
 */
internal fun markupHeldAsString(
    src: String,
    value: String,
    at: Int,
    editor: Editor,
): Boolean {
    // A literal is text the author chose to have escaped, `"<the oath>"`, whatever it looks like.
    if (templateValues(value).all {
            htmlLiteral(it.text) || stringLiteral(it.text) != null || LITERAL.matchEntire(it.text) != null ||
                CHAR_LITERAL.matchEntire(it.text) != null
        }
    ) {
        return false
    }
    return (markupValue(src, value, at, editor = editor.marksOnly()) && !heldAsMarkup(src, value, at)) || markupTextValue(src, value, at)
}

/**
 * Whether [value], or the `val` it names, is one call to core's interpolate whose `.text` is escaped markup: the
 * placeholder form, or a block that gives a string literal. Written bare, the block's name is core's only where the file imports it and declares
 * no interpolate of its own anywhere.
 */
internal fun interpolateCall(
    src: String,
    value: String,
    at: Int,
): Boolean {
    val (text, where) = blockText(src, value, at)
    if (coreCall(src, text, "interpolate")) return true
    val m = wholeBlockCall(src, text, where) ?: return false
    if (m.groupValues[1] == "interpolate" && !text.startsWith(DOMAIN) &&
        (!imports(src, DOMAIN, "interpolate") || declaredInFile(src, "interpolate"))
    ) {
        return false
    }
    return blockGives(src, text, m, -1) == true
}

/** The call of [text], written at [at], when all of it is one block of core's `interpolate { }`, by any name it goes by. */
private fun wholeBlockCall(
    src: String,
    text: String,
    at: Int,
): MatchResult? {
    val m = blockCalls(src).find(text)?.takeIf { it.range.first == 0 } ?: return null
    if (!coreCallAt(src, "interpolate", m.groupValues[1], at, text.startsWith("$DOMAIN."))) return null
    return m.takeIf { closing(text, depths(text), m.range.last) == text.length }
}

/** Whether [value], or the `val` it names, is one `interpolate { }` block that gives a value of its own, which core takes as the markup itself. */
private fun rawBlock(
    src: String,
    value: String,
    at: Int,
): Boolean {
    val (text, where) = blockText(src, value, at)
    return wholeBlockCall(src, text, where)?.let { blockGives(src, text, it, where) } == false
}

/**
 * [value] without brackets, and [at], where it is written; where it names a `val`, what that is set to and where:
 * `interpolate { name }` of `val h = interpolate { name }`.
 */
private fun blockText(
    src: String,
    value: String,
    at: Int,
): Pair<String, Int> {
    val text = unparen(value)
    if (KOTLIN_NAME.matchEntire(text) == null) return text to at
    val set = declarationOf(src, text, at)?.setTo?.let { valueText(src, it) } ?: return text to at
    return unparen(set.text) to set.start
}

/** What the block [m] opens in [text] gives, as [authored] reads it, its names as they are declared at [at]. */
private fun blockGives(
    src: String,
    text: String,
    m: MatchResult,
    at: Int,
): Boolean? = authored(src, lambdaResult(text.substring(m.range.last + 1, text.length - 1)), at)

/**
 * Whether [value] is markup the author wrote: true for a string literal, trimmed or not, and for an `if`, a `when`, a
 * `run { }` or a sum of only such; false where it gives a name declared a String at [at], which may come from outside,
 * `interpolate { name }`; null where the text cannot tell.
 */
private fun authored(
    src: String,
    value: String,
    at: Int,
): Boolean? {
    val t = unparen(value)
    if (t.isEmpty()) return null
    if (stringLiteral(t) != null) return true

    fun all(values: List<String>): Boolean? {
        val read = values.map { authored(src, it, at) }
        return when {
            false in read -> false
            null in read -> null
            else -> true
        }
    }
    statements(t).takeIf { it.size > 1 }?.let { return authored(src, it.last(), at) }
    branches(t)?.let { return all(it) }
    splitTop(t, "+").takeIf { it.size > 1 }?.let { return all(it) }
    TRIM_CALL.findAll(t).lastOrNull()?.takeIf { it.range.last == t.length - 1 }?.let {
        return authored(src, t.substring(0, it.range.first), at)
    }
    lastCall(t)?.takeIf { it.name == "run" && it.receiver == null && it.lambda != null }?.let {
        return authored(src, lambdaResult(it.lambda!!), at)
    }
    val kind = if (KOTLIN_NAME.matchEntire(t) != null && at >= 0) declaredKind(src, t, at) else null
    return if (kind == ValueFact.STRING || kind == ValueFact.NULLABLE_STRING) false else null
}

/** Whether [name] means, at [at], a value set to the `.text` of an Html: `val row = interpolate(...).text`. */
private fun markupText(
    src: String,
    name: String,
    at: Int,
): Boolean {
    val d = declarationOf(src, name, at) ?: return false
    val of = d.textOf ?: return false
    return interpolateCall(src, of, d.at) || (KOTLIN_NAME.matchEntire(of) != null && declaredKind(src, of, d.at).isMarkup())
}

/** Whether every value a placeholder can give is a name set to the `.text` of an Html: markup held as a String. */
internal fun markupTextValue(
    src: String,
    value: String,
    at: Int,
): Boolean = templateValues(value).all { KOTLIN_NAME.matchEntire(it.text) != null && markupText(src, it.text, at) }

/**
 * Where the unquoted attribute value that runs up to [end] starts, after its `=` and any white space,
 * or null when [end] is not in one: read back from [end], so that each value costs its own length.
 */
private fun unquotedValueStart(
    view: String,
    end: Int,
): Int? {
    var k = end
    while (k > 0 && view[k - 1] !in " \t\n\u000C\r\"'=<>`") k--
    val start = k
    while (k > 0 && view[k - 1] in " \t\n\u000C\r") k--
    return if (k > 0 && view[k - 1] == '=') start else null
}

/**
 * The fix for a value written into an attribute value without quotes: quotes around the whole
 * value, which the browser reads the same, so a space in the value no longer starts an attribute.
 * Null when the value holds a quote of its own, or spans literals joined with `+`, which [operands]
 * says of the string, asked once for all its values.
 */
internal fun quoteFix(
    s: KotlinString,
    view: String,
    ip: Interpolation,
    operands: Boolean,
): Fix? {
    if (operands) return null
    val from = unquotedValueStart(view, ip.decodedStart) ?: return null
    var to = ip.decodedStart
    while (to < view.length && view[to] !in " \t\n\u000C\r>") {
        if (view[to] in "\"'=<`") return null
        to++
    }
    val quote = if (s.rawAt(ip)) "\"" else "\\\""
    val start = s.map[from]
    val end = s.map[to]
    return Fix("Quote the value", start, start, quote, listOf(Edit(end, end, quote)))
}
