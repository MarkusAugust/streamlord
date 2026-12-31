package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.ElementsGuard

/*
 * A DSL call handed a whole expression that is no literal, `dataText(userName)`: the value is written into code the browser
 * runs, and only what shows it to be the author's own keeps it quiet. A literal is judged by its templates instead
 * ([expressionTemplates]), so this reads only the arguments that are no literal.
 */

/** The helper whose arguments are each an expression it joins with `;`, as they are. */
private const val STATEMENTS = "statements"

/** The attributes the fix reads the value from a `data-*` attribute for: those that show it or set it as text. */
internal val TEXT_ATTRIBUTES = setOf("text")

/** Those the fix serves only in the form with a key, `dataAttr("title", value)`: without one the expression is an object. */
internal val KEYED_TEXT_ATTRIBUTES = setOf("attr", "style", "computed")

/** The attribute whose key is the HTML attribute it sets, `dataAttr("title", value)`. */
private const val ATTR = "attr"

/** The attributes of `data-attr` that take a link, a script or a style, where a value read with `el.dataset` is as unsafe. */
private val LINK_OR_CODE = setOf("href", "src", "srcdoc", "style", "action", "formaction", "xlink:href")

/** The parameters a keyed helper takes its key by, when it is given by name. */
private val KEY_PARAMETERS = setOf("name", "property", "attribute")

/**
 * Whether `dataAttr` at [site], whose expression is [expression], sets an attribute the fix may fill from `el.dataset`: one named
 * with a literal, and no link, script or style, `href` or `onclick`, where text from outside is as unsafe read from there.
 */
private fun setsText(
    site: CallSite,
    expression: Arg,
): Boolean {
    val key = site.args.firstOrNull { it !== expression && (it.named == null || it.named in KEY_PARAMETERS) } ?: return false
    val name =
        key.string
            ?.takeIf { it.interpolations.isEmpty() }
            ?.text
            ?.trim()
            ?.lowercase() ?: return false
    return name !in LINK_OR_CODE && !name.startsWith("on")
}

/** What writes what it is given as code: `setExpr`, `payloadExpr`, `headerExprs`, and the value of `fit` and `intl`. */
private val TAKES_EXPRESSION = regex("""Exprs?\b|\b(?:fit|intl)\s*\(""")

/** The lambda of a helper given in its brackets, `options = { ... }`. */
private val LAMBDA_ARGUMENT = regex("""^\s*(?:\w+\s*=\s*)?\{""")

/** What writes a value as text, whatever it is. */
private const val TO_STRING = ".toString()"

/** How deep [ownExpression] reads helpers given to helpers: `statements(statements(...))`. */
private const val HELPER_DEPTH = 4

/** A name as a fix can make an attribute of: ASCII letters, digits and hyphens. */
private val ATTRIBUTE_PART = regex("""[a-z][a-z0-9-]*""")

/** The first line of a statement that holds another, which a statement put before the call would leave. */
private val HOLDS_NEXT = regex("""^\s*(?:}\s*)?(?:if|else|for|while|when|do)\b""")

/**
 * The arguments of [site] that are the expression it writes, the main one and those [CallSiteSpec.more] names, where they
 * are no literal. `dataSignals`, which a JSON value or pairs may stand for, only where its overload shows the expression:
 * after a name written as a literal, or where the host types the one argument a String.
 */
private fun expressionArguments(
    site: CallSite,
    spec: CallSiteSpec,
    opts: Reading,
): List<Arg> {
    val positional = site.positional
    val main =
        spec.named?.let { site.named(it) } ?: when {
            spec.onlyIfStringArgs -> {
                when {
                    positional.size >= 2 && site.givesExpression(spec) -> positional[1]
                    positional.size == 1 && positional[0].string == null -> positional[0].takeIf { typedString(opts, it) }
                    else -> null
                }
            }

            // `dataClass("hidden", expression, case)` and `dataClass(expression)`: the expression after the key, or alone.
            spec.last -> {
                positional.getOrNull(1) ?: positional.singleOrNull()
            }

            else -> {
                positional.getOrNull(spec.arg!!)
            }
        }
    val more = spec.more.mapIndexedNotNull { i, name -> site.named(name) ?: spec.arg?.let { positional.getOrNull(it + 1 + i) } }
    return listOfNotNull(main) + more
}

/** Whether the host types [arg] a String: what tells `dataSignals(expression)` from its other overloads. */
private fun typedString(
    opts: Reading,
    arg: Arg,
): Boolean = opts.answer(arg.start, arg.end)?.type == "kotlin.String"

/**
 * The `value-as-expression` warnings of [site], an expression call of the DSL, by [spec]: each argument that is the
 * expression and no literal, nor a `+` chain that starts with one, which nothing shows to be the author's own
 * ([ownExpression]). The message names what Datastar runs as the expression issues do, `data-text`.
 */
internal fun Analyzer.valueAsExpressionIssues(
    site: CallSite,
    spec: CallSiteSpec,
    src: String,
    lex: KotlinLex,
    opts: Reading,
): List<Issue> {
    val attribute = catalog.attributesByKotlin[site.name]
    val named = attribute?.let { opts.prefix + it.name } ?: "the expression of ${site.name}"
    val out = ArrayList<Issue>()
    for ((n, whole) in expressionArguments(site, spec, opts).withIndex()) {
        val arg = uncommented(src, whole)
        if (arg.end <= arg.start || arg.string != null || src.getOrNull(arg.start) == '{') continue
        if (isStringStart(src, arg.start) && joinedArg(src, arg, lex) != null) continue
        if (ownExpression(src, opts, arg)) continue
        val text = uncommented(arg.text).trim()
        val name = attributeName(text, opts.prefix)
        val read = "el.dataset.${ClientCasing.camel(name)}"
        // The value is moved only where the attribute shows it or sets it as text, and the call stands as a statement of its own.
        // A helper's call is code, `signal(q)`, which an attribute would turn into text.
        val keyed = attribute?.name in KEYED_TEXT_ATTRIBUTES && site.positional.firstOrNull() !== whole
        val fits =
            n == 0 &&
                attribute != null &&
                helperCall(src, text, arg.start, opts.modules, null) == null &&
                (attribute.name in TEXT_ATTRIBUTES || keyed) &&
                (attribute.name != ATTR || setsText(site, whole))
        val shows = attribute?.name in TEXT_ATTRIBUTES || attribute?.name in KEYED_TEXT_ATTRIBUTES
        val advice =
            if (shows) {
                "Put the value in an attribute of its own, such as data-$name, and read it with $read."
            } else {
                THROUGH_HELPER
            }
        val fix = if (fits) statementStart(src, lex, site)?.let { moveFix(src, arg, it, name, read) } else null
        out +=
            Issue(
                arg.start,
                arg.end,
                "Datastar runs $named as code, and nothing shows that `${shortened(text)}` is your own: text from outside in it " +
                    "would run. $advice $MARK_YOUR_OWN",
                Severity.WARNING,
                IssueCode.VALUE_AS_EXPRESSION,
                listOfNotNull(fix, markFix(src, text, arg.start)),
            )
    }
    return out
}

/** The `value-as-expression` warning of [arg], which is [named] by a `@DatastarExpression`; null where it is the author's own. */
internal fun Analyzer.valueAsExpressionIssue(
    arg: Arg,
    named: String,
    src: String,
    opts: Reading,
): Issue? {
    if (arg.end <= arg.start || ownExpression(src, opts, arg)) return null
    // A list that is marked holds expressions.
    if (ownElements(src, opts, uncommented(arg.text).trim(), arg.start, opts.parts(arg.start, arg.end), 0)) return null
    return Issue(
        arg.start,
        arg.end,
        "Datastar runs $named as code, and nothing shows that `${shortened(uncommented(arg.text).trim())}` is your own: text from " +
            "outside in it would run. $THROUGH_HELPER $MARK_YOUR_OWN",
        Severity.WARNING,
        IssueCode.VALUE_AS_EXPRESSION,
        listOfNotNull(markFix(src, uncommented(arg.text).trim(), arg.start)),
    )
}

/** The advice where the value cannot be shown from an attribute of its own. */
private const val THROUGH_HELPER =
    "Text from outside goes into an expression through a helper, such as js(text) or set(\"name\", text)."

/** What is said to whoever hands over an expression their own code makes. */
internal const val MARK_YOUR_OWN =
    "If it is an expression your own code makes, mark the function, property or parameter that gives it with @$EXPRESSION_MARK."

/** The same said of `this`, which only the function's receiver gives. */
internal const val MARK_RECEIVER =
    "If it is an expression your own code makes, mark the receiver, fun @receiver:$EXPRESSION_MARK String.name()."

/**
 * Whether the expression [arg] is the author's own, as far as the host or the text shows: what the host answers a constant,
 * or each value it can result in ([templateValues]) the author's own words or digits ([valueKind]) or a helper of
 * Streamlord's that writes nothing from outside as code ([ownHelper]). A value is asked about whatever the text shows.
 */
private fun Analyzer.ownExpression(
    src: String,
    opts: Reading,
    arg: Arg,
): Boolean {
    if (opts.fact(arg.start, arg.end).writesItself()) return true
    val editor = opts.parts(arg.start, arg.end)
    return ownText(src, opts, uncommented(arg.text).trim(), arg.start, editor, 0)
}

/**
 * Whether the value of [ip] in the string that starts at [at] is the author's own where it stands as code, outside any quotes
 * of JavaScript's: `js(name)`, `set("q", name)` or `get("/x/$name")`, each of which writes text as a string of its own.
 * What takes an expression, `setExpr("q", name)` or a `payloadExpr = name`, is no call the checks visit in a string, so its
 * value is judged here ([givenOwn]).
 */
internal fun ownTemplate(
    src: String,
    opts: Reading,
    ip: Interpolation,
    at: Int,
): Boolean {
    if (ip.unread) return false
    return ownInString(src, opts, uncommented(ip.text).trim(), at, opts.parts(ip.start, ip.end), 0, emptyMap())
}

/** [ownText] of a template's value [text]: what is set in a string no check visits, so a helper that takes an expression is read here. */
private fun ownInString(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    editor: Editor,
    depth: Int,
    lent: Map<String, Boolean>,
): Boolean {
    if (TAKES_EXPRESSION.containsMatchIn(text)) return givenOwn(src, opts, text, at, editor)
    if ('{' in text && HELPER_CALL.containsMatchIn(text) && !setsOptions(helperCall(src, text, at, opts.modules, editor))) return false
    return ownText(src, opts, text, at, editor, depth, lent)
}

/**
 * Whether [s], one of the values an expression may be, `else "go(); $extra"`, is the author's own: where it stands as code each of its
 * templates is, and in JavaScript's quotes each writes digits or a word of the author's.
 */
private fun ownLiteral(
    src: String,
    opts: Reading,
    s: KotlinString,
    at: Int,
    editor: Editor,
    depth: Int,
    lent: Map<String, Boolean>,
): Boolean {
    if (s.unterminated || depth >= HELPER_DEPTH) return false
    val regions = jsRegions(s.text)
    return s.interpolations.all { ip ->
        val text = uncommented(ip.text).trim()
        !ip.unread &&
            if (regions.getOrElse(ip.decodedStart) { Region.CODE } == Region.CODE) {
                ownInString(src, opts, text, at, editor, depth + 1, lent)
            } else {
                valueKind(src, text, at, opts.constants, false, opts.modules, editor).writesItself()
            }
    }
}

/** What makes a list of what it is given, and what makes an array, which may be given another element later. */
private val COLLECTS = setOf("listOf", "listOfNotNull", "setOf", "sequenceOf", "emptyList", "emptySet", "arrayOf", "emptyArray")
private val MAKES_ARRAY = regex("""\b(?:arrayOf|emptyArray|toTypedArray)\b""")

/** Whether each element of the collection [text] is the author's own: one marked, or one made of such, `listOfNotNull(set("a", 1), extra)`. */
private fun ownElements(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    editor: Editor,
    depth: Int,
): Boolean =
    depth < HELPER_DEPTH &&
        templateValues(text).all { v ->
            val t = v.text.trim()
            val call = lastCall(t)
            // `listOf(get("/b")) + extra`: each side a list of them, or one.
            val parts = splitTop(t, "+").map { it.trim() }.takeIf { it.size > 1 && it.none { p -> p.isEmpty() } }
            val held =
                if (KOTLIN_NAME.matchEntire(t) != null) {
                    declarationOf(
                        src,
                        t,
                        at,
                    )?.takeUnless { it.mutable }?.setTo?.let { valueText(src, it) }?.takeUnless { MAKES_ARRAY.containsMatchIn(it.text) }
                } else {
                    null
                }
            when {
                leaves(src, t, at) || markedValue(src, opts, t, at, editor) -> {
                    true
                }

                parts != null -> {
                    ownElements(src, opts, parts[0], at, editor, depth + 1) &&
                        parts.drop(1).all {
                            ownElements(src, opts, it, at, editor, depth + 1) || ownText(src, opts, it, at, editor, depth + 1)
                        }
                }

                held != null -> {
                    ownElements(src, opts, held.text, held.start, opts.parts(held.start, held.end), depth + 1)
                }

                call == null -> {
                    false
                }

                // `ids.map { get("/rows/$it") }`: what the lambda gives for each.
                call.name == "map" && call.receiver != null && call.lambda != null && call.args.isBlank() -> {
                    val each = lambdaResult(call.lambda.replaceFirst(LAMBDA_HEAD, ""))
                    each.isNotBlank() && ownJoined(src, opts, t, call, each, at, editor, depth, emptyMap())
                }

                call.receiver != null -> {
                    call.name in KEEP_ELEMENTS && ownElements(src, opts, call.receiver, at, editor, depth + 1)
                }

                call.name !in COLLECTS || call.lambda != null || callsFileFunction(src, call.name, at) -> {
                    false
                }

                else -> {
                    splitTop(call.args, ",").map { it.trim() }.filter { it.isNotEmpty() }.all { a ->
                        if (a.startsWith("*")) {
                            ownElements(src, opts, a.drop(1), at, editor, depth + 1)
                        } else {
                            ownText(src, opts, a, at, editor, depth + 1)
                        }
                    }
                }
            }
        }

/** What gives no value, `load ?: return`, `throw Gone()` or Kotlin's `error("none")`. */
private val LEAVES = regex("""(?:return|throw|break|continue|error\s*(?=\())\b""")

private fun leaves(
    src: String,
    t: String,
    at: Int,
): Boolean = LEAVES.matchesAt(t, 0) && !(t.startsWith("error") && callsFileFunction(src, "error", at))

/** Kotlin's functions that give what their lambda does, and lend it what they are called on: as `it`, and as `this`. */
private val GIVES_RESULT = setOf("let", "run")

/** Whether [call], `extra.let { "go(); $it" }`, gives the author's own; null where it is no such call. */
private fun ownScope(
    src: String,
    opts: Reading,
    call: Call,
    at: Int,
    editor: Editor,
    depth: Int,
    lent: Map<String, Boolean>,
): Boolean? {
    val lambda = call.lambda?.takeIf { call.name in GIVES_RESULT && call.args.isBlank() } ?: return null
    val on = call.receiver ?: return null
    // A lambda of more than its value may declare a name anew.
    val result = statements(lambda.replaceFirst(LAMBDA_HEAD, "")).singleOrNull() ?: return null
    val inside = lent + scope(src, lambda, call.name, ownText(src, opts, on, at, editor, depth + 1, lent))
    return ownText(src, opts, result, at, editor, depth + 1, inside)
}

/** What each `append` of `buildString { append("go(); "); append(extra) }` is given; null for any other call, and for one that does more. */
private fun appended(call: Call): List<String>? {
    if (call.name != "buildString" || call.receiver != null || call.lambda == null) return null
    return statements(call.lambda).map { s ->
        val add =
            lastCall(s)?.takeIf { it.name == "append" && (it.receiver == null || it.receiver == "this") && it.lambda == null }
                ?: return null
        splitTop(add.args, ",").singleOrNull() ?: return null
    }
}

/** Whether [text] is a helper that takes an expression, `setExpr("q", part)`, and each argument the author's own, none such a helper itself. */
private fun givenOwn(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    editor: Editor,
): Boolean {
    val call = helperCall(src, text, at, opts.modules, editor)?.takeIf { it.name.endsWith("Expr") && it.options.isEmpty() } ?: return false
    return call.arguments.map { it.replaceFirst(ARGUMENT_NAME, "").trim() }.all { a ->
        '{' !in a && !TAKES_EXPRESSION.containsMatchIn(a) && ownText(src, opts, a, at, editor, 1)
    }
}

/** Whether every lambda of [call] is read: its own, whose statements each set an option. A call in it may set any. */
private fun setsOptions(call: HelperCall?): Boolean =
    call != null && call.name != STATEMENTS && call.options.all { ARGUMENT_NAME.find(it) != null } &&
        call.arguments.none { LAMBDA_ARGUMENT.find(it) != null }

/**
 * Whether what the lambda of [call], `names.joinToString("; ") { set(it, "") }`, gives for each, [each], is the author's own. It is read
 * where the lambda stands, whose `it` may be another than the one around the value.
 */
private fun ownJoined(
    src: String,
    opts: Reading,
    t: String,
    call: Call,
    each: String,
    at: Int,
    editor: Editor,
    depth: Int,
    lent: Map<String, Boolean>,
): Boolean {
    val lambda = call.lambda ?: return false
    val whole = src.indexOf(t, at)
    if (whole < 0) return false
    val start = whole + t.lastIndexOf(lambda)
    val own = ownElements(src, opts, call.receiver.orEmpty(), at, editor, depth + 1)
    val element = scope(src, lambda, "let", own)
    // A lambda of more than its value may declare a name anew, so there each name is looked up where the value stands.
    val alone = statements(lambda.replaceFirst(LAMBDA_HEAD, "")).size == 1
    val names = if (alone) lent - element.keys + element.filterValues { it } else emptyMap()
    return ownText(
        src,
        opts,
        each,
        start + maxOf(0, lambda.lastIndexOf(each)),
        opts.parts(start, start + lambda.length),
        depth + 1,
        names,
    )
}

internal fun ownText(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    editor: Editor,
    depth: Int,
    lent: Map<String, Boolean> = emptyMap(),
): Boolean =
    templateValues(text).all { v ->
        val t = v.text.trim()
        lent[t]?.let { return@all it }
        if (leaves(src, t, at)) return@all true
        // Text joined with `+` is as much the author's own as each of its parts, whichever comes first: `signal("n") + " > 0"`.
        val parts = splitTop(v.text, "+").map { it.trim() }
        if (parts.size > 1 && parts.none { it.isEmpty() }) {
            // Of an operator, `table + 1`, only the whole is marked.
            if (editor.typed && markedValue(src, opts, t, at, editor)) return@all true
            depth < HELPER_DEPTH && parts.all { ownText(src, opts, it, at, editor, depth + 1, lent) }
        } else {
            val name = t.takeIf { depth < HELPER_DEPTH && KOTLIN_NAME.matchEntire(it) != null }
            val held = name?.let { heldExpression(src, opts, it, at) }
            if (held != null) return@all ownText(src, opts, held.text, held.start, opts.parts(held.start, held.end), depth + 1)
            name?.let { varOf(src, it, at) }?.let { (declared, values) ->
                // `e = e + " && " + more`: as much the author's own as the rest it is given.
                val self = VAR_READ + declared
                if (self in lent) return@all true
                val reading = lent.filterKeys { it.startsWith(VAR_READ) } + (self to true)
                val own = { v: ValueText -> ownText(src, opts, v.text, v.start, opts.parts(v.start, v.end), depth + 1, reading) }
                if (reading.size <= VAR_DEPTH && values.all(own)) return@all true
            }
            stringLiteral(t)?.takeIf { it.interpolations.isNotEmpty() }?.let {
                if (ownLiteral(src, opts, it, at, editor, depth, lent)) return@all true
            }
            val call = if (depth < HELPER_DEPTH) lastCall(t) else null
            if (call != null) {
                // `names.joinToString("; ") { set(it, "") }`: what the lambda gives for each.
                joined(call)?.let { return@all ownJoined(src, opts, t, call, it, at, editor, depth, lent) }
                if (joins(call)) return@all ownElements(src, opts, call.receiver.orEmpty(), at, editor, depth + 1)
                ownScope(src, opts, call, at, editor, depth, lent)?.let { return@all it }
                notNull(src, call, at)?.let { return@all ownText(src, opts, it, at, editor, depth + 1, lent) }
                // `js(name).takeIf { name.isNotEmpty() }` is what it is called on, or nothing.
                if (call.receiver != null && call.lambda != null && call.name in GIVE_RECEIVER) {
                    return@all ownText(src, opts, call.receiver, at, editor, depth + 1, lent)
                }
                appended(call)?.let { all ->
                    return@all all.all { ownText(src, opts, it, at, editor, depth + 1, lent + ("this" to false)) }
                }
            }
            if (markedValue(src, opts, t, at, editor)) return@all true
            // A helper is read by what it does with its arguments, so the host is asked of no more of them than that needs.
            ownHelper(src, opts, t, at, editor, depth, lent)
                // A number or a boolean is as safe written as text, `count.toString()`.
                ?: valueKind(src, v.text.removeSuffix(TO_STRING), at, opts.constants, v.nonNull, opts.modules, editor)
                    .let { if (v.text.endsWith(TO_STRING)) it.digitsOrBoolean() else it.writesItself() }
        }
    }

/**
 * Whether [t] is a call to one of Streamlord's helpers that writes nothing from outside as code: `statements(...)` given
 * expressions each of the author's own; and any other, which refuses a name that is no signal's, `signal(name)`, writes what it
 * is given as a JavaScript string, `post(url)` or `js(text)`, or is an expression call of its own, `postExpr(...)`, whose
 * expression is judged where it is written. Null where [t] is no such call.
 */
private fun ownHelper(
    src: String,
    opts: Reading,
    t: String,
    at: Int,
    editor: Editor,
    depth: Int,
    lent: Map<String, Boolean>,
): Boolean? {
    val call = helperCall(src, t, at, opts.modules, editor) ?: return null
    return when (call.name) {
        STATEMENTS -> {
            depth < HELPER_DEPTH &&
                call.arguments.all { a ->
                    val e = a.replaceFirst(ARGUMENT_NAME, "").trim()
                    // `*updates` of a marked `vararg`, whose arguments are each judged where it is called.
                    if (e.startsWith("*")) {
                        ownElements(src, opts, e.drop(1).trim(), at, editor, depth + 1)
                    } else {
                        ownText(src, opts, e, at, editor, depth + 1, lent)
                    }
                }
        }

        else -> {
            true
        }
    }
}

/** What `requireNotNull(e) { "none" }` of Kotlin's gives, its first argument; null for any other call. */
private fun notNull(
    src: String,
    call: Call,
    at: Int,
): String? {
    if (call.receiver != null || (call.name != "requireNotNull" && call.name != "checkNotNull")) return null
    if (callsFileFunction(src, call.name, at)) return null
    return splitTop(call.args, ",")
        .firstOrNull()
        ?.replaceFirst(ARGUMENT_NAME, "")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

/** What marks a `var` among the names lent while the values it is given are read: no name of Kotlin's holds a blank. */
private const val VAR_READ = "var "

/** The most values a `var` is read with, and how many of them are read within one another: `e = f` where `f` is a `var` too. */
private const val VAR_VALUES = 20
private const val VAR_DEPTH = 2

private val ELSE = regex("""(?<![\p{L}\p{Nd}_])(?:if|when|else)(?![\p{L}\p{Nd}_])""")

/** [value] up to the `else` of an `if` before it: `not("a")` in `if (c) e = not("a") else e = signal("b")`. */
private fun beforeElse(value: ValueText): ValueText {
    val d = depths(value.text)
    val word = ELSE.findAll(value.text).firstOrNull { d[it.range.first] == 0 }?.takeIf { it.value == "else" } ?: return value
    val text = value.text.substring(0, word.range.first).trimEnd()
    return ValueText(text, value.start, value.start + text.length)
}

/** A `var` whose value is a delegate's, `var e by lazy { }`. */
private val DELEGATED = regex("""[\p{L}_][\p{L}\p{Nd}_]*\s*(?::[^=\n;]*?)?\sby\s""")

/**
 * Where the local `var` [name] is declared and every value it is given, by its declaration and by each `=` and `+=`; null for any
 * other name, and where it may be given one that is not read.
 */
private fun varOf(
    src: String,
    name: String,
    at: Int,
): Pair<Int, List<ValueText>>? {
    val d = declarationOf(src, name, at)?.takeIf { it.mutable && it.start == it.at } ?: return null
    val facts = fileFacts(src)
    if (DELEGATED.matchesAt(facts.withoutComments, d.at)) return null
    val out = ArrayList<ValueText>()
    d.assigned.firstOrNull { it.assignedAt < 0 }?.let { out += valueText(src, it) ?: return null }
    for (w in facts.writes[name].orEmpty()) {
        if (w.at <= d.at || w.at >= d.end || declarationOf(src, name, w.at)?.at != d.at) continue
        if (w.bracketed || w.operator.let { it != "" && it != "+" }) return null
        // `go(e = q)` names an argument.
        if (src.getOrNull(facts.reader.openAround(w.at)) == '(') continue
        val read = d.assigned.firstOrNull { it.assignedAt == w.at }
        val span =
            read ?: facts.reader
                .value(w.from, name)
                .firstOrNull()
                ?.let { Span(it.start, it.end) } ?: return null
        out += beforeElse(valueText(src, span) ?: return null)
        if (out.size > VAR_VALUES) return null
    }
    return (d.at to out).takeIf { out.isNotEmpty() }
}

/** Whether [call] is a `joinToString` whose every argument is text written out. */
private fun joins(call: Call): Boolean =
    call.name == "joinToString" && call.receiver != null &&
        splitTop(call.args, ",").all { a ->
            a.isBlank() || stringLiteral(a.replaceFirst(ARGUMENT_NAME, "").trim())?.interpolations?.isEmpty() == true
        }

/** What `xs.joinToString("; ") { ... }` gives of each element, where the text between them is written out; null for any other. */
private fun joined(call: Call): String? =
    call.lambda
        ?.takeIf { joins(call) }
        ?.replaceFirst(LAMBDA_HEAD, "")
        ?.let(::lambdaResult)
        ?.takeIf { it.isNotBlank() }

/**
 * What the `val` [name] is set to where that is an expression for Datastar: a call of the DSL's helpers, `val query = signal("q")`,
 * text that reads a signal, `val many = "\$n > 3"`, or what a `@DatastarExpression` gives. Null for any other name.
 */
internal fun heldExpression(
    src: String,
    opts: Reading,
    name: String,
    at: Int,
    links: Int = 0,
): ValueText? {
    val declared = declarationOf(src, name, at)?.takeUnless { it.mutable } ?: return null
    val held =
        declared.component?.let { ExpressionMaps(src).component(it.first, it.second) } ?: valueText(src, declared.setTo ?: return null)
            ?: return null

    /** Whether [t] is made of what the helpers give: `signal("n") + " > 0"`, `listOf(signal("a"), signal("b")).joinToString(" && ")`. */
    fun joinsHelp(t: String): Boolean {
        val parts = splitTop(t, "+").map { it.trim() }
        if (parts.size > 1) return parts.any { helperCall(src, it, held.start, opts.modules, null) != null }
        val call = lastCall(t) ?: return false
        return (joins(call) || appended(call) != null) && HELPER_CALL.containsMatchIn(t)
    }

    /** What `name.let { js(it) }` or `requireNotNull(e)` gives; null for any other. */
    fun handedOn(t: String): String? {
        val call = lastCall(t) ?: return null
        notNull(src, call, held.start)?.let { return it }
        return call.lambda?.takeIf { call.receiver != null && call.name in GIVES_RESULT && call.args.isBlank() }?.let(::lambdaResult)
    }

    /** Whether [t] is what a helper or a marked one gives, or a `val` that holds that. A host with types answers the last two of the name. */
    fun helps(t: String): Boolean {
        if (helperCall(src, t, held.start, opts.modules, null) != null || joinsHelp(t)) return true
        handedOn(t)?.let { return it.isNotBlank() && links < HELPER_DEPTH && it != t && helps(it) }
        if (opts.source.expressions != null || links >= HELPER_DEPTH) return false
        return markedValue(src, opts, t, held.start, opts.parts(held.start, held.end)) ||
            (KOTLIN_NAME.matchEntire(t) != null && heldExpression(src, opts, t, held.start, links + 1) != null)
    }
    val values = templateValues(held.text).map { it.text.trim() }.filter { !leaves(src, it, held.start) }
    val literals = values.map { stringLiteral(it) }
    // Beside one that is an expression, `if (all) toggle("x") else "go()"`, a literal is one too.
    val expressions = values.indices.count { literals[it]?.writesSignals ?: helps(values[it]) }
    return held.takeIf { expressions > 0 && values.indices.all { literals[it] != null || helps(values[it]) } }
}

/**
 * The name of the `data-*` attribute the fix writes, by the value: a name, or the last of a chain of properties, in kebab case,
 * `user-name` of `userName` and `display-name` of `hero.displayName`; `value` for anything else. One Datastar reads as its own,
 * `data-text`, gets `-value` after it.
 */
private fun Analyzer.attributeName(
    text: String,
    prefix: String,
): String {
    val last = if (PROPERTY_CHAIN.matchEntire(text) != null) KOTLIN_NAME.findAll(text.removeSuffix("!!")).last().value else null
    return catalog.datasetAttribute(last, prefix)
}

/**
 * The name of the `data-*` attribute a fix moves a value into, by [last], the last name of what the value is read from, in kebab
 * case: `display-name` of `displayName`, and `value` where there is none. One Datastar reads as its own, `data-text`, gets
 * `-value` after it, and one that would read as its syntax before 1.0, `data-on-click`, or as a slip of it gets `value-` before it.
 */
internal fun Catalog.datasetAttribute(
    last: String?,
    prefix: String,
): String {
    val kebab = last?.replaceFirstChar(Char::lowercaseChar)?.let(ClientCasing::kebab)
    val name = kebab?.takeIf { ATTRIBUTE_PART.matchEntire(it) != null } ?: "value"

    val aliased = "$name-".startsWith("star-") || (prefix != CatalogNames.PREFIX && "${CatalogNames.PREFIX}$name".startsWith(prefix))
    val spec = attributesByName[name]
    val misread = attributes.any { it.keyed && "$name-".startsWith("${it.name}-") } || ElementsGuard.nearAttribute(name, "", true) != null
    return when {
        misread || aliased -> "value-$name"
        spec != null -> "$name-value"
        else -> name
    }
}

/**
 * Where the statement [site] is starts, the call's own name, when it stands as a statement of its own, after a brace, a `;`
 * or a line that ends another; null where it has a receiver or stands in an expression or under an `if`.
 */
internal fun statementStart(
    src: String,
    lex: KotlinLex,
    site: CallSite,
): Int? {
    val at = site.nameStart
    val before = codeBefore(src, lex.mask, at)
    if (before < 0) return at
    val c = src[before]
    if (c == '{' || c == ';' || c == '}') return at
    if (src.substring(before, at).none { it == '\n' }) return null
    if (!(c.isLetterOrDigit() || c == '_' || c == ')' || c == ']' || c == '"' || c == '\'')) return null
    val line = src.substring(src.lastIndexOf('\n', before) + 1, before + 1)
    return at.takeIf { HOLDS_NEXT.find(line) == null }
}

/**
 * The fix that writes the value into the attribute [name] before the call, on a line of its own where the call stands on
 * one, and has the call read it with [read]. A choice of the author's, so not preferred.
 */
private fun moveFix(
    src: String,
    arg: Arg,
    at: Int,
    name: String,
    read: String,
): Fix {
    val lineStart = src.lastIndexOf('\n', at - 1) + 1
    val indent = src.substring(lineStart, at)
    val separator = if (indent.isBlank()) "\n" + indent else "; "
    val assignment = "attributes[\"data-$name\"] = ${src.substring(arg.start, arg.end)}$separator"
    return Fix(
        "Move the value into data-$name",
        arg.start,
        arg.end,
        "\"$read\"",
        listOf(Edit(at, at, assignment)),
        preferred = false,
    )
}
