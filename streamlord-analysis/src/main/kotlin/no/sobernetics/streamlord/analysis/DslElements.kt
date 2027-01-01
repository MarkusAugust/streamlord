package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.clientRewrite
import no.sobernetics.streamlord.core.client.regex

/*
 * The elements the kotlinx.html DSL writes, read from the source, for the checks markup gets of an element as a whole:
 * an indicator on an element that sends nothing, two elements sharing one, an indicator whose request sends a form
 * from a click, data-show beside hidden, and an attribute on an element it does not work on.
 *
 * A block opened right after the name of an HTML element, `button { ... }` or `form(action = "/x") { ... }`, is that
 * element, and a DSL call that stands in it, not in a block within, is one of its attributes: the DSL writes the
 * attributes of the element whose lambda it is called in. Where the text cannot tell, a check says nothing: a value it
 * cannot read may send, and an element in a branch of an `if` or in a loop may be the only one written, as a template's
 * may be in markup.
 */

/** The names of HTML's elements, as kotlinx.html names its builders after them. */
internal val HTML_ELEMENTS: Set<String> =
    (
        "a abbr address area article aside audio b base bdi bdo blockquote body br button canvas caption cite code col colgroup " +
            "data datalist dd del details dfn dialog div dl dt em embed fieldset figcaption figure footer form h1 h2 h3 h4 h5 h6 " +
            "head header hgroup hr html i iframe img input ins kbd label legend li link main map mark menu meta meter nav " +
            "noscript ol optgroup option output p picture pre progress q rp rt ruby s samp script search section select slot small " +
            "source span strong style sub summary sup table tbody td template textarea tfoot th thead time title tr track u ul video wbr"
    ).split(' ').toSet()

/** What stands before an element in its statement that may leave it unwritten: a branch, a loop, an operator that chooses. */
private val CONDITIONAL = regex("""\b(?:if|else|when|for|while)\b|->|\?:|&&|\|\|""")

private val HIDDEN_TRUE = regex("""\bhidden\s*=\s*true\b""")

private val DISPLAY_STYLE = regex("""\bstyle\s*=\s*"(?:[^"]*;)?\s*display\s*:""")

private val NOVALIDATE = regex("""\bnovalidate\s*=\s*true\b|\battributes\s*\[\s*"novalidate"""")

/** Functions of kotlinx.html that write text or a comment into an element, and so none of its attributes. */
private val TEXT_BUILDERS = setOf("text", "comment", "unsafe")

/** A name with what it is read of, `this.wire`, up to a parenthesis or a brace that calls it. */
private val CALLED = regex("""([\p{L}_][\p{L}\p{Nd}_]*(?:\??\.[\p{L}_][\p{L}\p{Nd}_]*)*)[ \t]*[({]""")

private val FORM_CONTENT = regex("""ContentType\.FORM\b|contentType\s*:\s*['"]form['"]""")

/** One element the DSL writes: its name, where the name stands, and its block. */
private class DslElement(
    val name: String,
    val nameStart: Int,
    val block: IntRange,
)

/** The issues of the elements of the DSL in [src]; [foreign] says which calls are somebody else's. */
internal fun Analyzer.dslElementIssues(
    src: String,
    lex: KotlinLex,
    foreign: (name: String, nameStart: Int) -> Boolean,
): List<SiteIssues> {
    val blocks = lex.blocks(src)
    if (blocks.isEmpty()) return emptyList()
    val innermost = Innermost(blocks) { it }
    val elements = HashMap<IntRange, DslElement>()
    for (b in blocks) elementBefore(src, lex, b)?.let { elements[b] = it }
    if (elements.isEmpty()) return emptyList()

    val names = catalog.attributesByKotlin.keys
    val sites = findCallSites(src, names, lex).filter { !foreign(it.name, it.nameStart) }
    if (sites.isEmpty()) return emptyList()

    fun elementOf(at: Int): DslElement? = innermost.around(at)?.let { elements[it] }

    fun parentOf(e: DslElement): DslElement? {
        var b = innermost.around(e.block.first - 1)
        while (b != null) {
            elements[b]?.let { return it }
            b = innermost.around(b.first - 1)
        }
        return null
    }
    val byElement = sites.groupBy { elementOf(it.nameStart) }.filterKeys { it != null }.mapKeys { it.key!! }

    // The blocks that hold [what] outside their children's: where `hidden = true` or `attributes[...]` stand.
    fun holding(what: Regex): Set<IntRange> =
        generateSequence(what.find(src)) { what.find(src, it.range.first + 1) }
            .map { it.range.first }
            .filter { lex.mask[it] }
            .mapNotNullTo(HashSet()) { innermost.around(it) }

    val hidden by lazy(LazyThreadSafetyMode.NONE) { holding(HIDDEN_TRUE) }
    val writesAttr by lazy(LazyThreadSafetyMode.NONE) { imports(src, "dataAttr") }
    val displayed by lazy(LazyThreadSafetyMode.NONE) { holding(DISPLAY_STYLE) }
    val unvalidated by lazy(LazyThreadSafetyMode.NONE) { holding(NOVALIDATE) }

    val siteStarts = sites.mapTo(HashSet()) { it.nameStart }
    val indicatorNames =
        catalog.attributesByName["indicator"]
            ?.kotlin
            .orEmpty()
            .toSet()
    val showNames =
        catalog.attributesByName["show"]
            ?.kotlin
            .orEmpty()
            .toSet()
    val attrNames =
        catalog.attributesByName["attr"]
            ?.kotlin
            .orEmpty()
            .toSet()
    val backendActions = catalog.actions.filter { it.kind == "backend" }
    val sendsInText = regex("""@(?:${backendActions.joinToString("|") { Regex.escape(it.name) }})\s*\(""")
    val sendsByHelper =
        regex("""\s*(?:${backendActions.filter { it.kotlin.isNotEmpty() }.joinToString("|") { Regex.escape(it.kotlin) }})(?:Expr)?\s*\(""")

    // Whether the expression sends a backend action: true, false, or null where the text cannot tell.
    fun sends(site: CallSite): Boolean? {
        val spec = catalog.expressionCallSites[site.name] ?: return null
        // The value of a pair is data, no expression.
        if (pairKeys(site, src, lex).isNotEmpty()) return false
        val arg = site.selectArg(spec.arg, spec.named) ?: return null
        val s = arg.string ?: joinedArg(src, arg, lex)
        if (s != null) {
            if (s.interpolations.isNotEmpty() || s.unterminated) return null
            return sendsInText.containsMatchIn(s.text)
        }
        if (sendsByHelper.matchAt(arg.text, 0) != null) return true
        return null
    }

    fun submits(site: CallSite): Boolean =
        site.name == "dataOnSubmit" || (
            site.name == "dataOn" && site.positional
                .firstOrNull()
                ?.string
                ?.text == "submit"
        )

    // Whether [e] is written whatever the code around it does, up to [common], the block both it and the other stand in:
    // each block on the way is an element's, and no statement on the way chooses or repeats it.
    fun alwaysWritten(
        e: DslElement,
        common: IntRange?,
    ): Boolean {
        var block: IntRange? = e.block
        while (block != null && block != common) {
            val element = elements[block] ?: return false
            if (CONDITIONAL.containsMatchIn(src.substring(statementStart(src, element.nameStart), element.nameStart))) return false
            block = innermost.around(block.first - 1)
        }
        return true
    }

    fun issue(
        site: CallSite,
        message: String,
        code: IssueCode,
        fix: Fix? = null,
    ) = SiteIssues(
        site,
        null,
        listOf(Issue(site.nameStart, site.nameStart + site.name.length, message, Severity.WARNING, code, listOfNotNull(fix))),
    )

    val out = ArrayList<SiteIssues>()
    val firstIndicator = HashMap<String, Pair<DslElement, CallSite>>()
    for (site in sites.sortedBy { it.nameStart }) {
        val e = elementOf(site.nameStart) ?: continue
        val own = byElement[e].orEmpty()
        val spec = catalog.attributesByKotlin[site.name]
        spec?.onlyOn?.takeIf { e.name !in it }?.let { only ->
            out +=
                issue(
                    site,
                    "${site.name} writes an attribute that only works on <${only.joinToString(">, <")}>.",
                    IssueCode.WRONG_ELEMENT,
                )
        }
        val event = dslEvent(site)?.takeIf { !site.trailingLambda && site.args.size == if (site.name == "dataOn") 2 else 1 }
        neverReaches(event.orEmpty(), e.name)?.let { (why, init) ->
            val instead = if (init) "Write dataInit for what runs as the element appears." else "Put ${site.name} on the form."
            out += issue(site, "$why $instead", IssueCode.UNKNOWN_EVENT)
        }
        if (site.name in showNames && own.none { it.name in attrNames } && e.block in hidden && e.block !in displayed) {
            val arg = catalog.expressionCallSites[site.name]?.let { site.selectArg(it.arg, it.named) }?.string
            val whole = arg?.takeIf { it.interpolations.isEmpty() && JsParser.expression(clientRewrite(it.text).js).error == null }
            val negated =
                arg?.takeIf { !it.unterminated }?.let { s ->
                    src.substring(s.start, s.contentStart) + "!(" + src.substring(s.contentStart, s.contentEnd) + ")" +
                        src.substring(s.contentEnd, s.end)
                } ?: "\"!(...)\""
            out +=
                issue(
                    site,
                    "${site.name} sets only style.display, so the hidden attribute keeps this element hidden when it is shown. " +
                        "Write dataAttr(\"hidden\", $negated) instead of ${site.name}.",
                    IssueCode.SHOW_WITH_HIDDEN,
                    if (whole != null && !endsInLineComment(whole.text) && site.args.size == 1 && writesAttr) {
                        Fix("Change to dataAttr", site.nameStart, site.closeParen + 1, "dataAttr(\"hidden\", $negated)")
                    } else {
                        null
                    },
                )
        }
        if (site.name !in indicatorNames) continue
        val expressions = own.filter { it.name in catalog.expressionCallSites }
        if (expressions.all { sends(it) == false } && !mayWriteMore(src, lex, e.block, siteStarts)) {
            out +=
                issue(
                    site,
                    "${site.name} tracks the requests this element sends, and nothing on it sends one. " +
                        "Put it on the element whose attribute calls " + backendActions.joinToString(", ") { "@${it.name}" } + ".",
                    IssueCode.INDICATOR_WITHOUT_ACTION,
                )
        }
        val signal =
            site.positional.firstOrNull()?.let { a ->
                a.string?.takeIf { it.interpolations.isEmpty() && !it.unterminated }?.text
                    ?: uncommented(src, a).text.takeIf { isPropertyPath(it) }?.let { propertyPathName(it) }
            }
        if (signal != null) {
            val first = firstIndicator[signal]
            if (first == null) {
                firstIndicator[signal] = e to site
            } else if (first.first != e) {
                val common = commonBlock(innermost, innermost.around(first.first.nameStart), first.first, e)
                if (alwaysWritten(first.first, common) && alwaysWritten(e, common)) {
                    out +=
                        issue(
                            site,
                            "Another dataIndicator writes the signal $signal too. Each counts only its own element's requests, " +
                                "so the first to end sets $signal false while the other still runs. Give each its own signal.",
                            IssueCode.INDICATOR_SHARED,
                        )
                }
            }
        }
        // A request that sends a form, from an event the browser fires for an invalid form too, inside a form.
        var ancestor: DslElement? = e
        while (ancestor != null && ancestor.name != "form") ancestor = parentOf(ancestor)
        if (ancestor != null && ancestor.block !in unvalidated) {
            for (event in expressions) {
                if (submits(event)) continue
                val text = event.args.joinToString(" ") { it.text }
                if (!FORM_CONTENT.containsMatchIn(text) || "selector" in text) continue
                out +=
                    issue(
                        event,
                        "Datastar never ends this request while the form is invalid, so the indicator stays on. " +
                            "Move both the action and dataIndicator to the form, with dataOnSubmit, " +
                            "which the browser fires only for a valid form.",
                        IssueCode.INDICATOR_INVALID_FORM,
                    )
            }
        }
    }
    return out
}

/**
 * Whether a statement of [block], an element's, may write an attribute the text does not show: a call of a function that is
 * neither one of the DSL calls at [known] nor an element, `saveOnClick()` or `attributes.put(...)`, an `if` or an `apply`
 * whose block may hold one, or `attributes[...]`. A call whose value is assigned or written as text, `id = make()` or
 * `+label()`, is none.
 */
private fun mayWriteMore(
    src: String,
    lex: KotlinLex,
    block: IntRange,
    known: Set<Int>,
): Boolean {
    var depth = 0
    var i = block.first + 1
    while (i < block.last) {
        val c = src[i]
        if (!lex.mask[i]) {
            i++
            continue
        }
        if (c in "([{") depth++
        if (c in ")]}") depth--
        if (depth > 0 || !(c.isLetter() || c == '_')) {
            i++
            continue
        }
        val call = CALLED.matchAt(src, i)
        val name = call?.groupValues?.get(1)
        val last = i + (name?.lastIndexOf('.') ?: 0) + 1
        val value = src.lastNonSpaceBefore(i).let { it == '=' || it == '+' }
        if (src.startsWith("attributes[", i)) return true
        if (name != null && !value && last !in known && name !in HTML_ELEMENTS && name !in TEXT_BUILDERS) return true
        // To the end of the name called, whose parenthesis is read next, or of the word.
        i += name?.length ?: 1
        while (i < block.last && (src[i].isLetterOrDigit() || src[i] == '_')) i++
    }
    return false
}

/** The innermost block that holds both [a] and [b], from [start], the block around the first of them. */
private fun commonBlock(
    innermost: Innermost<IntRange>,
    start: IntRange?,
    a: DslElement,
    b: DslElement,
): IntRange? {
    var block = start
    while (block != null && !(a.nameStart in block && b.nameStart in block)) block = innermost.around(block.first - 1)
    return block
}

/** Where the statement that holds [at] starts: after the line break, `;` or `{` before it. */
private fun statementStart(
    src: String,
    at: Int,
): Int {
    var i = at - 1
    while (i >= 0 && src[i] != '\n' && src[i] != ';' && src[i] != '{') i--
    return i + 1
}

/** Whether [src] may call the DSL's [helper]: it imports the package whole, or the helper by name. */
private fun imports(
    src: String,
    helper: String,
): Boolean = DSL_IMPORT.findAll(src).any { it.groupValues[1] == "*" || it.groupValues[1] == helper }

private val DSL_IMPORT = regex("""(?:^|(?<=\n))[ \t]*import[ \t]+no\.sobernetics\.streamlord\.html\.(\w+|\*)(?![ \t]+as\b)(?![\w.])""")

/** The element whose block is [block], where the name of an HTML element stands before its `{`, its arguments between. */
private fun elementBefore(
    src: String,
    lex: KotlinLex,
    block: IntRange,
): DslElement? {
    var i = block.first - 1
    while (i >= 0 && src[i].isWhitespace()) i--
    if (i >= 0 && src[i] == ')') {
        var depth = 0
        while (i >= 0) {
            if (lex.mask[i]) {
                if (src[i] == ')') depth++
                if (src[i] == '(') {
                    depth--
                    if (depth == 0) break
                }
            }
            i--
        }
        // Arguments that never open are no element's.
        if (i < 0) return null
        i--
        while (i >= 0 && src[i].isWhitespace()) i--
    }
    val end = i + 1
    while (i >= 0 && (src[i].isLetterOrDigit() || src[i] == '_')) i--
    val name = src.substring(i + 1, end)
    if (name !in HTML_ELEMENTS || !lex.mask.getOrElse(i + 1) { false }) return null
    // `fun div() { ... }` declares a function of that name; it writes no element.
    if (src.substring(maxOf(0, i - 4), i + 1).trimEnd().endsWith("fun")) return null
    return DslElement(name, i + 1, block)
}
