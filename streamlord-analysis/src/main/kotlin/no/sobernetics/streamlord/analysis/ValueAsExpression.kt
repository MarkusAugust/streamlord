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
                    positional.size >= 2 && positional[0].string != null -> positional[1]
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
private const val THROUGH_HELPER = "Text from outside goes into an expression through a helper, such as get(url) or js(text)."

/** What is said to whoever hands over an expression their own code makes. */
internal const val MARK_YOUR_OWN = "If it is an expression your own code makes, mark what gives it with @$EXPRESSION_MARK."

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
    val text = uncommented(ip.text).trim()
    val editor = opts.parts(ip.start, ip.end)
    if (TAKES_EXPRESSION.containsMatchIn(text)) return givenOwn(src, opts, text, at, editor)
    if ('{' in text && !setsOptions(helperCall(src, text, at, opts.modules, editor))) return false
    return ownText(src, opts, text, at, editor, 0)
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

private fun ownText(
    src: String,
    opts: Reading,
    text: String,
    at: Int,
    editor: Editor,
    depth: Int,
): Boolean =
    templateValues(text).all { v ->
        // Text joined with `+` is as much the author's own as each of its parts, whichever comes first: `signal("n") + " > 0"`.
        val parts = splitTop(v.text, "+").map { it.trim() }
        if (parts.size > 1 && parts.none { it.isEmpty() }) {
            depth < HELPER_DEPTH && parts.all { ownText(src, opts, it, at, editor, depth + 1) }
        } else {
            val name = v.text.trim().takeIf { depth < HELPER_DEPTH && KOTLIN_NAME.matchEntire(it) != null }
            val held = name?.let { heldExpression(src, opts, it, at) }
            if (held != null) return@all ownText(src, opts, held.text, held.start, opts.parts(held.start, held.end), depth + 1)
            // `names.joinToString("; ") { set(it, "") }`: what the lambda gives for each.
            val each = if (depth < HELPER_DEPTH) joined(v.text) else null
            if (each != null) return@all ownText(src, opts, each, at, editor, depth + 1)
            if (markedValue(src, opts, v.text.trim(), at, editor)) return@all true
            // A helper is read by what it does with its arguments, so the host is asked of no more of them than that needs.
            ownHelper(src, opts, v.text.trim(), at, editor, depth)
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
): Boolean? {
    val call = helperCall(src, t, at, opts.modules, editor) ?: return null
    return when (call.name) {
        STATEMENTS -> {
            depth < HELPER_DEPTH &&
                call.arguments.all { a ->
                    val e = a.replaceFirst(ARGUMENT_NAME, "").trim()
                    // `*updates` of a marked `vararg`, whose arguments are each judged where it is called.
                    if (e.startsWith("*")) {
                        markedValue(src, opts, e.drop(1).trim(), at, editor)
                    } else {
                        ownText(src, opts, e, at, editor, depth + 1)
                    }
                }
        }

        else -> {
            true
        }
    }
}

/** What `xs.joinToString("; ") { ... }` gives of each element, where the text between them is written out; null for any other. */
private fun joined(t: String): String? {
    val call = lastCall(t)?.takeIf { it.name == "joinToString" } ?: return null
    if (splitTop(call.args, ",").any { it.isNotBlank() && stringLiteral(it.trim())?.interpolations?.isEmpty() != true }) return null
    return call.lambda
        ?.replaceFirst(LAMBDA_HEAD, "")
        ?.let(::lambdaResult)
        ?.takeIf { it.isNotBlank() }
}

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
    val span = declarationOf(src, name, at)?.takeUnless { it.mutable }?.setTo ?: return null
    val held = valueText(src, span) ?: return null

    /** Whether [t] is what a marked one gives, or a `val` that holds that. A host with types answers it of the name itself. */
    fun holds(
        t: String,
        held: ValueText,
    ): Boolean =
        opts.source.expressions == null && links < HELPER_DEPTH &&
            (
                markedValue(src, opts, t, held.start, opts.parts(held.start, held.end)) ||
                    (KOTLIN_NAME.matchEntire(t) != null && heldExpression(src, opts, t, held.start, links + 1) != null)
            )
    val expression =
        templateValues(held.text).all { v ->
            val s = stringLiteral(v.text.trim())
            if (s !=
                null
            ) {
                s.writesSignals
            } else {
                helperCall(src, v.text.trim(), held.start, opts.modules, null) != null ||
                    holds(v.text.trim(), held)
            }
        }
    return held.takeIf { expression }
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
