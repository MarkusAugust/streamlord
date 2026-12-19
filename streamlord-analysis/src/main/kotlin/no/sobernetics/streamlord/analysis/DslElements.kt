package no.sobernetics.streamlord.analysis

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
private val HTML_ELEMENTS: Set<String> =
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

    // What the element's own block holds outside its children's: where `hidden = true` or `attributes[...]` stand.
    fun own(
        e: DslElement,
        at: Int,
    ): Boolean = lex.mask[at] && innermost.around(at) == e.block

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

    fun eventSite(site: CallSite): Boolean = site.name.startsWith("dataOn") || site.name == "dataInit"

    // Whether the event's expression sends a backend action: true, false, or null where the text cannot tell.
    fun sends(site: CallSite): Boolean? {
        val spec = catalog.expressionCallSites[site.name] ?: return null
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
    ) = SiteIssues(site, null, listOf(Issue(site.nameStart, site.nameStart + site.name.length, message, Severity.WARNING, code)))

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
                    "${site.name} writes ${spec.name.let { "data-$it" }}, which only works on <${only.joinToString(">, <")}>.",
                    IssueCode.WRONG_ELEMENT,
                )
        }
        if (site.name in showNames && own.none { it.name in attrNames } &&
            HIDDEN_TRUE.findAll(src, e.block.first).any { it.range.first <= e.block.last && own(e, it.range.first) }
        ) {
            out +=
                issue(
                    site,
                    "${site.name} sets only style.display, so the hidden attribute keeps this element hidden when it is shown. " +
                        "Toggle hidden with dataAttr(\"hidden\", ...) instead.",
                    IssueCode.SHOW_WITH_HIDDEN,
                )
        }
        if (site.name !in indicatorNames) continue
        val written = e.block.let { b -> src.substring(b.first, b.last + 1) }
        val raw = "attributes[" in written
        val events = own.filter { eventSite(it) }
        if (!raw && events.all { sends(it) == false }) {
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
        if (ancestor != null) {
            for (event in events) {
                if (submits(event)) continue
                val text = event.args.joinToString(" ") { it.text }
                if (!FORM_CONTENT.containsMatchIn(text) || "selector" in text) continue
                out +=
                    issue(
                        event,
                        "Datastar never ends this request while the form is invalid, so the indicator stays on. " +
                            "Send it from dataOnSubmit on the form, which the browser fires only for a valid form.",
                        IssueCode.INDICATOR_INVALID_FORM,
                    )
            }
        }
    }
    return out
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
