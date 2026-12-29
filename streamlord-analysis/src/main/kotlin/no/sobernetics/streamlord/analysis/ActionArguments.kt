package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.ClientRewrite
import no.sobernetics.streamlord.core.client.clientRewrite
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.ElementsGuard

/*
 * The arguments of each action call, and the options and filters written in them, held to the
 * kinds the catalog takes from the client: one table, read for every action alike. Only a literal
 * is judged; a value computed by an expression is the author's.
 */

/** What a literal written as an argument or a value is; [EXPRESSION] is anything else, and never judged. */
internal enum class Written(
    val phrase: String,
) {
    STRING("a string"),
    NUMBER("a number"),
    BOOLEAN("a boolean"),
    NULL("not one"),
    UNDEFINED(""),
    OBJECT("an object"),
    ARRAY("an array"),
    REGEX("a regular expression"),
    FUNCTION("a function"),
    THROWS("a BigInt under a unary plus, which throws a TypeError before the action is called"),
    EXPRESSION(""),
}

/** A value from [start] to [end] of the script: what it is, and a string's text where it has no escape. */
internal class Value(
    val start: Int,
    val end: Int,
    val written: Written,
    val text: String?,
)

/** The longest value and the longest key a message shows as written. */
private const val SHORT = 40

// What JavaScript's Number reads as a number: white space alone is 0, and a sign is no part of a hexadecimal, octal or binary one.
private val NUMERIC_STRING =
    regex("""\s*(?:[+-]?(?:Infinity|(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)|0[xX][0-9a-fA-F]+|0[oO][0-7]+|0[bB][01]+)?\s*""")

internal fun ArgumentKind.phrase(): String =
    when (this) {
        ArgumentKind.STRING -> "a string"
        ArgumentKind.NUMBER -> "a number"
        ArgumentKind.BOOLEAN -> "true or false"
        ArgumentKind.OBJECT -> "an object"
        ArgumentKind.OPTIONS -> "an object of options"
        ArgumentKind.FILTER -> "an object of include and exclude"
        ArgumentKind.FUNCTION -> "a function"
        ArgumentKind.PATTERN -> "a regular expression or a string"
        ArgumentKind.ANY -> "anything"
    }

/** The words that are a value as written; `this` and any other name compute. */
private val WORDS = mapOf("true" to Written.BOOLEAN, "false" to Written.BOOLEAN, "null" to Written.NULL, "undefined" to Written.UNDEFINED)

/** The kinds a literal written so is one of, besides [ArgumentKind.ANY]. */
private val TAKEN =
    mapOf(
        Written.STRING to setOf(ArgumentKind.STRING, ArgumentKind.PATTERN),
        Written.NUMBER to setOf(ArgumentKind.NUMBER, ArgumentKind.BOOLEAN),
        Written.BOOLEAN to setOf(ArgumentKind.BOOLEAN),
        Written.OBJECT to setOf(ArgumentKind.OBJECT, ArgumentKind.OPTIONS, ArgumentKind.FILTER),
        Written.REGEX to setOf(ArgumentKind.PATTERN),
        Written.FUNCTION to setOf(ArgumentKind.FUNCTION),
        Written.THROWS to emptySet(),
    )

/**
 * Whether a value written so is one of [kind]; an expression always is, and a string Number reads
 * as a number is one, as the client counts with it. Null is judged apart, where the client throws on it.
 */
private fun ArgumentKind.takes(value: Value): Boolean {
    if (value.written == Written.NULL) return true
    val taken = TAKEN[value.written] ?: return value.written != Written.ARRAY || this == ArgumentKind.ANY
    return this == ArgumentKind.ANY || this in taken ||
        (
            this == ArgumentKind.NUMBER && value.written == Written.STRING &&
                (value.text == null || NUMERIC_STRING.matchEntire(value.text) != null)
        )
}

/**
 * The judging of the literals of one script, [js], by the tree of what was parsed of it; [at] says where in [js] an
 * offset of the parsed text stands, and [span] maps a stretch of [js] back to the text.
 */
private class Judge(
    val catalog: Catalog,
    val js: String,
    val at: (Int) -> Int,
    val span: (Int, Int) -> Pair<Int, Int>,
) {
    /** What [node] is: a literal, a function, or an expression, which only running it tells. */
    fun value(node: JsNode): Value {
        val s = at(node.start)
        val e = at(node.end)
        val written =
            when (node.type) {
                JsKind.STRING -> Written.STRING
                JsKind.TEMPLATE -> if (node.items.isEmpty()) Written.STRING else Written.EXPRESSION
                JsKind.REGEX -> Written.REGEX
                JsKind.NUMBER, JsKind.UNARY -> signed(node)
                JsKind.WORD, JsKind.IDENT -> WORDS[node.name] ?: Written.EXPRESSION
                JsKind.OBJECT -> Written.OBJECT
                JsKind.ARRAY -> Written.ARRAY
                JsKind.FUNCTION, JsKind.ARROW -> Written.FUNCTION
                else -> Written.EXPRESSION
            }
        // A value a Kotlin template was read in is the code's, not written; an object or an array literal is written
        // whatever a template inside it computes, and each of its values is judged on its own.
        val literal = written != Written.EXPRESSION && written != Written.OBJECT && written != Written.ARRAY
        if (literal && PLACEHOLDER in js.substring(s, e)) return Value(s, e, Written.EXPRESSION, null)
        val content = if (written == Written.STRING) js.substring(s + 1, e - 1).takeIf { '\\' !in it } else null
        return Value(s, e, written, content)
    }

    /** A number under any signs: a BigInt under a `+` throws, and a sign before anything else computes. */
    private fun signed(node: JsNode): Written {
        var operand = node
        var plus = false
        while (operand.type == JsKind.UNARY && (operand.name == "+" || operand.name == "-")) {
            plus = plus || operand.name == "+"
            operand = operand.inner!!
        }
        if (operand.type != JsKind.NUMBER) return Written.EXPRESSION
        return if (plus && js[at(operand.end) - 1] == 'n') Written.THROWS else Written.NUMBER
    }

    /**
     * Where the key of [property] stands in [js], and the name it is; null for a spread, a computed key, a number, a key
     * written with an escape and a key the code writes.
     */
    fun keyOf(property: JsNode): Pair<IntRange, String>? {
        val named = property.key
        if (named?.name == null) return null
        val keyRange = at(named.start) until at(named.end)
        val keyText = js.substring(keyRange.first, keyRange.last + 1)
        val key = if (named.isIdent) keyText else keyText.substring(1, keyText.length - 1)
        return (keyRange to key).takeIf { '\\' !in keyText && PLACEHOLDER !in key }
    }

    val out = ArrayList<Issue>()
    val filterKey = { key: String ->
        "A signal filter has only ${catalog.filterFields.joinToString(" and ") { it.name }}, so Datastar ignores $key."
    }

    fun issue(
        from: Int,
        to: Int,
        message: String,
        code: IssueCode,
        fixes: List<Fix> = emptyList(),
    ) {
        val (start, end) = span(from, to)
        val mapped =
            fixes.map {
                val (a, b) = span(it.start, it.end)
                it.copy(start = a, end = b)
            }
        out += Issue(start, end, message, Severity.WARNING, code, mapped)
    }

    fun shown(v: Value): String = js.substring(v.start, v.end).takeIf { it.length <= SHORT && '\n' !in it } ?: "this value"

    /**
     * What a value of [kind] written as [v] is, where it is not one, and what the client then does:
     * [otherwise] for a number that is NaN, [url] for the address of a backend action.
     */
    fun wrong(
        kind: ArgumentKind,
        v: Value,
        otherwise: String,
        filterChanges: Boolean,
        url: Boolean,
        known: Boolean = true,
    ): String? {
        val nan = kind == ArgumentKind.NUMBER && v.written in setOf(Written.STRING, Written.OBJECT, Written.REGEX, Written.FUNCTION)
        val what =
            when {
                v.written == Written.NULL -> v.written.phrase
                url && v.text == "" -> "empty"
                url && v.written == Written.ARRAY -> "an empty array"
                nan -> v.written.phrase + " Datastar reads as NaN"
                else -> v.written.phrase
            }
        val reads = if (kind == ArgumentKind.OPTIONS) "them" else "it"
        val then =
            when {
                url && (
                    v.text == "" || v.written in
                        setOf(
                            Written.NULL,
                            Written.NUMBER,
                            Written.BOOLEAN,
                            Written.OBJECT,
                            Written.REGEX,
                            Written.ARRAY,
                        )
                ) -> {
                    ", so Datastar throws FetchNoUrlProvided and sends nothing"
                }

                v.written == Written.NULL && kind in setOf(ArgumentKind.OPTIONS, ArgumentKind.FILTER) -> {
                    ", so Datastar throws a TypeError as it reads $reads"
                }

                v.written == Written.NULL && kind !in setOf(ArgumentKind.PATTERN, ArgumentKind.FUNCTION) -> {
                    return null
                }

                nan && otherwise.isNotEmpty() -> {
                    ", so $otherwise"
                }

                // A Pro action's code is not read here, so what it does with the value is not said; a value that throws never reaches it.
                !known || v.written == Written.THROWS -> {
                    ""
                }

                // The client counts with it, and JavaScript counts true as 1.
                kind == ArgumentKind.NUMBER && v.written == Written.BOOLEAN -> {
                    ", which Datastar counts as ${if (js.substring(v.start, v.end) == "true") 1 else 0}"
                }

                // Object.assign copies a string's characters and an array's items under their places, and nothing of the rest.
                kind == ArgumentKind.OBJECT && v.written == Written.STRING -> {
                    if (v.text ==
                        ""
                    ) {
                        ", from which Datastar reads no key"
                    } else {
                        ", whose characters Datastar reads as keys named by their places, 0, 1 and on"
                    }
                }

                kind == ArgumentKind.OBJECT && v.written == Written.ARRAY -> {
                    ", whose items Datastar reads as keys named by their places, 0, 1 and on"
                }

                kind == ArgumentKind.OBJECT && v.written != Written.NULL -> {
                    ", from which Datastar reads no key"
                }

                kind == ArgumentKind.BOOLEAN -> {
                    ", which Datastar reads as ${v.text != ""}"
                }

                kind == ArgumentKind.OPTIONS -> {
                    ", so Datastar reads every option at its default"
                }

                kind == ArgumentKind.FILTER -> {
                    ", so Datastar reads no filter from it" + if (filterChanges) " and changes every signal" else ""
                }

                kind == ArgumentKind.FUNCTION -> {
                    ", so Datastar throws a TypeError as it calls it"
                }

                kind == ArgumentKind.PATTERN -> {
                    ", so Datastar throws a TypeError as it matches a signal"
                }

                else -> {
                    ""
                }
            }
        return "${shown(v)} is $what$then."
    }

    /** The keys of the object literal [node], held to [fields]; [unknown] says what Datastar does with a key that is none. */
    fun judgeObject(
        node: JsNode,
        fields: List<ValueField>,
        unknown: (String) -> String,
    ) {
        val byName = fields.associateBy { it.name }
        for (property in node.items) {
            // A method and an accessor are not judged.
            if (property == null || (!property.plain && property.inner?.type != JsKind.IDENT)) continue
            val (keyRange, key) = keyOf(property) ?: continue
            if (keyRange.last - keyRange.first >= SHORT) continue
            val field = byName[key]
            if (field == null) {
                val near =
                    fields.map { it.name }.singleOrNull {
                        ElementsGuard.oneEditAway(key, it, swaps = true) ||
                            it.equals(key, ignoreCase = true)
                    }
                val inner = if (property.key!!.isIdent) keyRange.first else keyRange.first + 1
                issue(
                    keyRange.first,
                    keyRange.last + 1,
                    unknown(key) + (near?.let { " Did you mean $it?" } ?: ""),
                    IssueCode.UNKNOWN_OPTION,
                    // {retyr} is retyr: retyr, and its value keeps the name.
                    listOfNotNull(near?.let { Fix("Change to $it", inner, inner + key.length, if (property.plain) it else "$it: $key") }),
                )
                continue
            }
            if (!property.plain) continue
            val v = value(property.inner!!)
            val enum = field.values.isNotEmpty()
            when {
                // The client compares the option with each of its strings, so any other literal takes the branch of a string it never compares with.
                enum && v.written !in setOf(Written.EXPRESSION, Written.UNDEFINED) &&
                    (v.written != Written.STRING || (v.text != null && v.text !in field.values)) -> {
                    issue(
                        v.start,
                        v.end,
                        "${field.name} takes ${field.type}, and with ${shown(v)} ${field.otherwise}.",
                        IssueCode.OPTION_VALUE,
                    )
                }

                field.name == "selector" && v.text != null && '-' !in v.text && namesNoElement(v.text) -> {
                    issue(
                        v.start,
                        v.end,
                        "The selector ${v.text} matches elements named <${v.text}>, and HTML has none. For an id, write #${v.text}.",
                        IssueCode.SELECTOR_ELEMENT,
                        listOf(Fix("Change to #${v.text}", v.start + 1, v.start + 1, "#")),
                    )
                }

                !field.kind.takes(v) || v.written == Written.NULL -> {
                    wrong(field.kind, v, field.otherwise, filterChanges = false, url = false)?.let {
                        issue(v.start, v.end, "${field.name} takes ${field.kind.phrase()}, and $it", IssueCode.OPTION_VALUE)
                    }
                }

                field.kind == ArgumentKind.FILTER && v.written == Written.OBJECT -> {
                    judgeObject(property.inner!!, catalog.filterFields, filterKey)
                }
            }
        }
    }
}

/** A call of the action [name] the client makes, the [node] of it, and the arguments the author wrote in it. */
internal data class WrittenCall(
    val name: String,
    val node: JsNode,
    val pieces: List<JsNode>,
)

/**
 * The calls in [parsed], the tree of [rewritten]'s script, of each action [takes] says yes to, as the text has them.
 * A call in a comment, a string or a regular expression is no node, and a call of what the action gives,
 * `@get('/x').then(f)`, starts where the action does and calls no name.
 */
@OptIn(InternalStreamlordApi::class)
internal fun actionCalls(
    rewritten: ClientRewrite,
    parsed: Parsed,
    takes: (String) -> Boolean,
): List<WrittenCall> {
    val written = HashMap<Int, String>()
    val at = rewritten.writtenAt()
    for ((n, r) in rewritten.rewrites.withIndex()) {
        if (!r.signal && takes(r.name)) written[at[n]] = r.name
    }
    if (written.isEmpty()) return emptyList()
    // The client hands the dispatcher the action's name and the event before what the author wrote.
    return parsed.nodes
        .filter { it.type == JsKind.CALL && it.inner?.type == JsKind.IDENT && it.start in written }
        .sortedBy { it.start }
        .map { WrittenCall(written.getValue(it.start), it, it.items.drop(2).filterNotNull()) }
}

/**
 * The options each call of an action [takes] says yes to gives in [js], an attribute's value, by name: what the
 * object literal after the address writes, a key after a spread or a computed key alone, as either may write any
 * before it. None where it gives none, and null for a call whose options are no object literal.
 */
@OptIn(InternalStreamlordApi::class)
internal fun actionOptions(
    catalog: Catalog,
    js: String,
    takes: (String) -> Boolean,
): List<Map<String, Value>?> {
    val rewritten = clientRewrite(js)
    val parsed = scriptOrLiteral(rewritten.js)
    if (parsed.error != null) return emptyList()
    val judge = Judge(catalog, js, rewritten::toExpression) { a, b -> a to b }
    return actionCalls(rewritten, parsed, takes).map { call ->
        val options = call.pieces.getOrNull(1) ?: return@map emptyMap()
        if (options.type != JsKind.OBJECT) return@map null
        val out = LinkedHashMap<String, Value>()
        for (property in options.items) {
            val key = property?.let(judge::keyOf)
            if (key == null || !property.plain) {
                out.clear()
                continue
            }
            out[key.second] = judge.value(property.inner!!)
        }
        out
    }
}

/**
 * The warnings for the arguments of every action called in [js], which the client rewrites to [rewritten] and
 * [parsed] is the tree of; [span] maps a stretch of [js] back to the text.
 */
@OptIn(InternalStreamlordApi::class)
internal fun actionArgumentIssues(
    catalog: Catalog,
    js: String,
    rewritten: ClientRewrite,
    parsed: Parsed,
    span: (Int, Int) -> Pair<Int, Int>,
): List<Issue> {
    val calls = actionCalls(rewritten, parsed) { catalog.actionKinds[it]?.isNotEmpty() == true }
    if (calls.isEmpty()) return emptyList()
    val judge = Judge(catalog, js, rewritten::toExpression, span)
    with(judge) {
        for ((name, call, pieces) in calls) {
            val spec = catalog.actionsByName.getValue(name)
            val kinds = catalog.actionKinds.getValue(name)
            val values = catalog.actionValues[name].orEmpty()
            val parameters = spec.parameters
            if (pieces.any { it.type == JsKind.SPREAD }) continue
            val required = parameters.count { !it.endsWith("?") }
            if (pieces.size < required) {
                issue(
                    at(call.start),
                    at(call.end),
                    "@${spec.name} needs ${count(required)}, as in ${spec.signature}, and is given ${pieces.size}.",
                    IssueCode.ACTION_ARITY,
                )
            } else if (pieces.size > parameters.size) {
                issue(
                    at(pieces[parameters.size].outerStart),
                    at(pieces.last().outerEnd),
                    "@${spec.name} takes at most ${count(parameters.size)}, as in ${spec.signature}, and Datastar ignores the rest.",
                    IssueCode.ACTION_ARITY,
                )
            }
            for ((n, piece) in pieces.withIndex()) {
                val kind = kinds.getOrNull(n) ?: break
                if (kind == ArgumentKind.ANY) continue
                val v = value(piece)
                // A Pro action's string is what the browser makes of a number, which it takes whole.
                if (spec.pro && kind == ArgumentKind.STRING && v.written == Written.NUMBER) continue
                val parameter = parameters[n].removeSuffix("?")
                // A parameter the signature names is named; one it writes out, as @peek(() => expr), is shown in it.
                val takes =
                    "@${spec.name} takes ${kind.phrase()}" +
                        (if (JS_NAME.matchEntire(parameter) != null) " as $parameter" else ", as in ${spec.signature}") + ", and "
                val url = spec.kind == "backend" && n == 0
                // new URL() writes an array as its items joined by commas, and only an empty one has no length.
                if (url && v.written == Written.ARRAY && js.substring(v.start + 1, v.end - 1).isNotBlank()) continue
                when {
                    !kind.takes(v) || v.written == Written.NULL || (url && v.text == "") -> {
                        wrong(
                            kind,
                            v,
                            "",
                            filterChanges = true,
                            url = url,
                            known = !spec.pro,
                        )?.let { issue(v.start, v.end, takes + it, IssueCode.ACTION_ARGUMENT) }
                    }

                    v.written == Written.STRING && v.text != null && values.getOrNull(n).let { !it.isNullOrEmpty() && v.text !in it } -> {
                        val named = values[n]
                        val near =
                            named.singleOrNull {
                                it.equals(v.text, ignoreCase = true) ||
                                    ElementsGuard.oneEditAway(v.text, it, swaps = true)
                            }
                        // A Pro action's values come from its reference page alone, which is all the message can claim.
                        val source = if (spec.pro) ", as the reference names them" else ""
                        issue(
                            v.start,
                            v.end,
                            "@${spec.name} takes one of ${named.joinToString(
                                ", ",
                            ) { "'$it'" }} as $parameter$source, and ${shown(v)} is none of them." +
                                (near?.let { " Did you mean '$it'?" } ?: ""),
                            IssueCode.ACTION_ARGUMENT,
                            listOfNotNull(near?.let { Fix("Change to '$it'", v.start, v.end, js[v.start] + it + js[v.start]) }),
                        )
                    }

                    // `@peek($count)`: no signal comes from the server as a function.
                    kind == ArgumentKind.FUNCTION && v.written == Written.EXPRESSION && piece.readsSignal() -> {
                        issue(
                            v.start,
                            v.end,
                            takes +
                                "${shown(
                                    v,
                                )} is a value, so Datastar throws a TypeError as it calls it, unless the signal holds a function.",
                            IssueCode.ACTION_ARGUMENT,
                            listOf(Fix("Add () =>", v.start, v.start, "() => ")),
                        )
                    }

                    kind == ArgumentKind.OPTIONS && v.written == Written.OBJECT -> {
                        judgeObject(
                            piece,
                            catalog.optionFields,
                            { "@${spec.name} has no option $it, so Datastar ignores it." },
                        )
                    }

                    kind == ArgumentKind.FILTER && v.written == Written.OBJECT -> {
                        judgeObject(piece, catalog.filterFields, filterKey)
                    }
                }
            }
        }
    }
    return judge.out
}

/**
 * The warnings for [js], the value of the attribute [name] that the client hands to `filtered`, judged as a signal filter is
 * in `filterSignals`; [parsed] is what [JsParser.expression] read of it.
 */
internal fun filterValueIssues(
    catalog: Catalog,
    js: String,
    parsed: Parsed,
    span: (Int, Int) -> Pair<Int, Int>,
    name: String,
): List<Issue> {
    val root = parsed.nodes.lastOrNull() ?: return emptyList()
    val judge = Judge(catalog, js, { it }, span)
    with(judge) {
        val v = value(root)
        if (!ArgumentKind.FILTER.takes(v) || v.written == Written.NULL) {
            wrong(ArgumentKind.FILTER, v, "", filterChanges = false, url = false)?.let {
                issue(v.start, v.end, "$name takes ${ArgumentKind.FILTER.phrase()}, and $it", IssueCode.OPTION_VALUE)
            }
        } else if (v.written == Written.OBJECT) {
            judgeObject(root, catalog.filterFields, filterKey)
        }
    }
    return judge.out
}

/** Whether a value is a signal's as the client writes one, `$['count']`, or is worked out with an operator, neither a function. */
private fun JsNode.readsSignal(): Boolean =
    when (type) {
        JsKind.MEMBER -> {
            generateSequence(inner) { it.takeIf { n -> n.type == JsKind.MEMBER }?.inner }.last().let {
                it.type == JsKind.IDENT &&
                    it.name == "$"
            }
        }

        JsKind.BINARY -> {
            name !in setOf("&&", "||", "??")
        }

        else -> {
            false
        }
    }

private fun count(n: Int): String = if (n == 1) "1 argument" else "$n arguments"
