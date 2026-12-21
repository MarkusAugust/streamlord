package no.sobernetics.streamlord.core.domain

import no.sobernetics.streamlord.core.client.indexOfAsciiIgnoreCase
import no.sobernetics.streamlord.core.client.regex
import kotlin.math.pow

/**
 * The HTML standard's tree construction, as far as it decides which element each element ends up in: the insertion
 * modes, the stack of open elements and its scopes, the list of active formatting elements and the adoption agency,
 * foster parenting, the form pointer and foreign content. It follows the standard as it reads today, step by step as
 * parse5 does, and the standard where parse5 has not caught up with it: a select is read in body since customizable
 * select (2025), and a `<![CDATA[` at an integration point is a section. Text, comments and errors make no elements
 * and are left out, but text still closes and reopens elements as the standard says.
 *
 * Markup is read as Datastar reads a patch ([page]): as a page where it holds `</html>`, `</head>` or `</body>`
 * outside an svg, and otherwise inside `<body><template>`, of which Datastar patches in the template's content. A
 * `</template>` that ends no template the patch opened ends that one: what follows it goes into the body, and
 * Datastar patches in none of it. [walkMarkup] tells it each tag and each run of text, and
 * asks it what the tokenizer reads next: text after a start tag, or a CDATA section. [finish] reports each element
 * the tree holds by the tag it was made for, and the element of a tag it stands in: the tag's own element, each
 * copy the tree builder makes of a formatting element left open, and each copy a `<selectedcontent>` holds of what the
 * selected `<option>` holds. A tag the tree builder drops is reported where it
 * would have stood, and to [dropped] too where no element of the tree takes its attributes, as a `<td>` outside a
 * table: all but a page's second `<html>` or `<body>`, whose attributes go to the page's own. In a patch only the
 * template's content counts as the tree: a tag after the end of the template is reported at the top, and dropped.
 */
internal class TreeBuilder(
    private val report: (start: Int, copy: Int, parent: Int, parentCopy: Int) -> Unit,
    private val page: Boolean,
    private val dropped: (start: Int) -> Unit = {},
    private val patchEnded: (start: Int) -> Unit = {},
) {
    // A place in a list kept in order by a number that grows along it, so that two places are compared without a walk.
    private abstract class Ordered {
        var order = 0L
        abstract val lower: Ordered?
        abstract val higher: Ordered?
    }

    private class Node(
        val name: String,
        val ns: Int,
        val tag: Int,
        val attrs: List<Pair<String, String>>,
    ) : Ordered() {
        var parent: Node? = null
        val children = ArrayList<Node>()

        // Its place on the stack of open elements, ordered up the stack: its link in the stack and in each list of open
        // elements it belongs to, and what a search down the stack from it finds.
        var links: List<Link> = emptyList()
        val onStack: Boolean get() = links.isNotEmpty()
        val below: Node? get() = links.firstOrNull()?.below?.node
        val above: Node? get() = links.firstOrNull()?.above?.node
        override val lower: Ordered? get() = below
        override val higher: Ordered? get() = above
        var item: Node? = null
        var definition: Node? = null
        var decider: Node? = null
        var tableOrTemplate: Node? = null

        // Its entry in the list of active formatting elements.
        var entry: Entry? = null

        // An option's selectedness.
        var selected = false
    }

    // An entry of the list of active formatting elements, linked to the entries before and after it and ordered from
    // the oldest; a marker has no node.
    private class Entry(
        var node: Node?,
        val alike: String?,
    ) : Ordered() {
        var older: Entry? = null
        var newer: Entry? = null
        var linked = false
        override val lower: Ordered? get() = older
        override val higher: Ordered? get() = newer
    }

    // A list of open elements in the order of the stack, linked both ways, so that one is taken out of its middle or put
    // in there without moving the rest: the adoption agency does both, once for each block it carries an element past.
    private class Chain {
        var top: Link? = null
        var bottom: Link? = null
        val last: Node? get() = top?.node
    }

    // An open element's place in a [Chain]; a copy that replaces the element on the stack takes over its places.
    private class Link(
        var node: Node,
        val chain: Chain,
    ) {
        var below: Link? = null
        var above: Link? = null
    }

    private val document = Node("#document", NS_HTML, -1, emptyList())

    // The list of active formatting elements, its markers, and its entries by name and by what Noah's ark compares.
    private var newest: Entry? = null
    private val markers = ArrayList<Entry>()
    private val entriesNamed = HashMap<String, ArrayList<Entry>>()
    private val entriesAlike = HashMap<String, ArrayList<Entry>>()
    private var runSpaces = false
    private var runNul = false
    private val templateModes = ArrayList<Int>() // Nearest last.
    private var mode = INITIAL
    private var original = INITIAL
    private var head: Node? = null
    private var form: Node? = null
    private var quirks = true
    private var framesetOk = true
    private var fostering = false
    private var templates = 0

    // The template a patch is read in, whose content is what Datastar patches in, and where the end tag starts that
    // ends it, or -1.
    private var patchTemplate: Node? = null
    private var patchEnd = -1
    private var started = false
    private var bookmark: Entry? = null

    private val starts = ArrayList<Int>()
    private val fallback = HashMap<Int, Node?>()
    private val first = HashMap<Int, Node>()

    // The tags that make no element and are not dropped: those that give their attributes to the page's own html or
    // body element, and a template engine's own.
    private val merged = HashSet<Int>()

    // The tag being processed, whether the walk reads what follows it as markup whatever this decides, and whether the
    // tokenizer reads what follows it as text.
    private var tagStart = -1
    private var tagAttrs: List<Pair<String, String>> = emptyList()
    private var readsMarkup = false
    private var textFollows = false

    // Whether the tokenizer reads the markup's end as text, in a `<plaintext>` or a CDATA section left open.
    private var endsInText = false

    // Whether a `<selectedcontent>` was made, which a select fills with copies of what its selected option holds; each
    // option's select, each select's selected option, and the selectedcontents each select fills.
    private var selectedcontents = false
    private val selectOfOption = HashMap<Node, Node>()
    private val chosen = HashMap<Node, Node>()
    private val shownIn = HashMap<Node, ArrayList<Node>>()

    /** Whether the start tag just read drops a line feed right after it, as a `<pre>` or a `<listing>` does. */
    var dropsNewline = false
        private set

    private val current: Node? get() = stack.last

    // The element right above the stack's first: the body, where one is open.
    private val second: Node? get() = stack.bottom?.above?.node

    /** A doctype, [declaration] from its `<` to past its `>`: before anything else of a page, it decides quirks mode. */
    fun doctype(declaration: String) {
        if (!started && page) {
            started = true
            quirks = quirksMode(declaration)
            mode = BEFORE_HTML
        }
    }

    /**
     * A run of text; [visible] when it holds a character other than a space or a NUL, [spaces] when it holds a space,
     * and [nul] when it holds a NUL, which ends the head as any other character does and is dropped in body.
     */
    fun text(
        visible: Boolean,
        spaces: Boolean,
        nul: Boolean = false,
    ) {
        if (!started) {
            // Text before anything else of a page opens it, in quirks mode.
            if (!page || !(visible || nul)) return
            begin()
        }
        runSpaces = spaces
        runNul = nul
        if (textInForeign()) {
            if (visible) framesetOk = false
            return
        }
        character(visible)
    }

    /**
     * A start tag. Returns whether the tokenizer reads what follows it as text, as the tree builder decides it: the body
     * of a `<title>`, `<script>` or `<plaintext>` it inserts as an HTML element, and not of one it ignores or inserts as
     * an svg or math element. With [markup], what follows is read as markup all the same, as where the tag stands in a
     * template's comment.
     */
    fun startTag(
        name: String,
        start: Int,
        selfClosing: Boolean,
        attrs: List<Pair<String, String>>,
        markup: Boolean = false,
    ): Boolean {
        if (!started) begin()
        tagStart = start
        tagAttrs = attrs
        starts += start
        // On a page, a second `<html>` or `<body>` gives its attributes to the page's own, which nothing but the page holds.
        fallback[start] = if (page && (name == "html" || name == "head" || name == "body")) null else insertionParent()
        readsMarkup = markup
        textFollows = false
        dropsNewline = false
        processStartTag(name, selfClosing)
        return textFollows
    }

    /**
     * Whether a `<![CDATA[` here is a section: where the current node is an svg or math element, an integration point
     * included ("If there is an adjusted current node and its parser namespace is not the HTML namespace", the markup
     * declaration open state).
     */
    fun inForeignNode(): Boolean = current.let { it != null && it.ns != NS_HTML }

    /** A CDATA section the markup ends in, whose text runs to the end. */
    fun cdataOpenAtEnd() {
        endsInText = true
    }

    /** An end tag, [start] where its `<` stands: the one that ends the template a patch is read in is reported as such. */
    fun endTag(
        name: String,
        start: Int,
    ) {
        if (!started) begin()
        tagStart = -1
        tagAttrs = emptyList()
        val open = patchTemplate?.onStack == true
        if (inForeignNode()) endTagInForeign(name) else endTagOutsideForeign(name)
        if (open && patchTemplate?.onStack == false) patchEnd = start
    }

    /**
     * A `</` the markup ends in. On a page it is text. In a patch the `</template>` Datastar closes the template with
     * follows it, and the tokenizer reads the two as one bogus comment.
     */
    fun endTagOpenAtEnd() {
        if (page) text(visible = true, spaces = false)
    }

    /**
     * A start tag of a template engine's own, `<th:block>` or `<c:forEach>`, which the engine takes out before the
     * browser sees the page. It makes no element and changes nothing of the tree, so a `<tr>` it wraps is read where
     * the wrapper stands; it is reported where it stands, and not as dropped, as its attributes are the engine's.
     */
    fun engineTag(start: Int) {
        dropsNewline = false
        starts += start
        fallback[start] = insertionParent()
        merged += start
    }

    /**
     * A start tag the markup ends inside, its name read from [from] in [html]. On a page the tokenizer meets the end of
     * the file in it and drops it. In a patch it reads on into the `</template></body>` Datastar closes the patch with:
     * a tag cut in its name takes the `<` into it, `<td` is a `td<`; one cut in a quoted value never ends and is
     * dropped; any other ends with `</template` as an attribute.
     */
    fun startTagAtEnd(
        name: String,
        start: Int,
        attrs: List<Pair<String, String>>,
        html: String,
        from: Int,
    ) {
        val cut = cutIn(html, from)
        if (page || cut == CUT_QUOTED) {
            if (!started) begin()
            starts += start
            fallback[start] = insertionParent()
            return
        }
        startTag(if (cut == CUT_NAME) "$name<" else name, start, false, attrs, markup = true)
    }

    /** An end tag the markup ends inside, as [startTagAtEnd] reads it: in a patch, one cut after its name is an end tag. */
    fun endTagAtEnd(
        name: String,
        start: Int,
        html: String,
        from: Int,
    ) {
        // One cut in its name is a `</td<>`, which closes nothing.
        if (!page && cutIn(html, from) == CUT_OTHER) endTag(name, start)
    }

    /**
     * Reports each element the tree holds that a tag made: its tag, which of the tag's elements it is (0 for the
     * tag's own, 1 and on for its copies), and the same of the nearest such element it stands in, or -1 for none.
     * Where the tree no longer holds a tag's own element, as when a frameset took the body out, its first copy is 0.
     */
    fun finish() {
        // In a patch, the `</template></body>` Datastar closes it with is text there.
        if (!page && endsInText) text(visible = true, spaces = false)
        // The parser pops what is still open once the markup ends.
        var open = current
        while (open != null) {
            if (open.isHtml("option")) optionParsed(open)
            open = open.below
        }
        if (!page && selectedcontents) importPatch()
        // The nodes the tree holds, in a patch those of the template's content, each before those it holds, and the
        // nearest element a tag made at or above each, which is also where a tag the tree builder drops is reported.
        val held = ArrayList<Node>()
        val inside = HashMap<Node, Node?>()
        val nodes = ArrayList((patchTemplate ?: document).children)
        while (nodes.isNotEmpty()) {
            val node = nodes.removeAt(nodes.size - 1)
            held += node
            inside[node] = if (node.tag >= 0) node else node.parent?.let { inside[it] }
            nodes += node.children
        }
        val number = HashMap<Node, Int>()
        val next = HashMap<Int, Int>()
        for (node in held) {
            if (node.tag >= 0 && first[node.tag] === node) {
                number[node] = 0
                next[node.tag] = 1
            }
        }
        for (node in held) {
            if (node.tag < 0) continue
            val n = number.getOrPut(node) { next.getOrElse(node.tag) { 0 }.also { next[node.tag] = it + 1 } }
            val parent = node.parent?.let { inside[it] }
            report(node.tag, n, parent?.tag ?: -1, parent?.let { number.getValue(it) } ?: 0)
        }
        for (start in starts) {
            if (start in next) continue
            val at = fallback[start]?.let { inside[it] }
            report(start, 0, at?.tag ?: -1, at?.let { number.getValue(it) } ?: 0)
            if (start !in merged) dropped(start)
        }
        if (patchEnd >= 0) patchEnded(patchEnd)
    }

    /*
     * Customizable select (2025): a `<selectedcontent>` in a select holds a copy of what the select's selected option
     * holds, in place of what it held ("update a select's descendant selectedcontent elements", the select element).
     * A copy carries the attributes of the element it copies, so it is reported as one of its tag's copies. The parser
     * updates it as Chromium does: when an option is inserted that is selected or becomes so, when a selectedcontent is
     * inserted, both only in the document and not in a template's content, and when a selected option is popped. What
     * a selectedcontent holds of its own after that stays. Where the standard and Chromium 161 differ, this follows
     * Chromium: a select with `multiple` copies nothing (the standard copies each option), and a `size` of 0 shows one
     * row (the standard shows none, and selects no option for it).
     */

    // An option inserted: it joins its select's options, and the selectedcontents show it if it is selected.
    private fun optionInserted(option: Node) {
        val select = nearestSelect(option) ?: return
        selectOfOption[option] = select
        if (select.has("multiple")) return
        val before = chosen[select]
        // An option inserted selected deselects the one before it; else the first that is not disabled is selected,
        // where the select shows one row ("the selectedness setting algorithm").
        if (option.selected) {
            if (before != null && before !== option) before.selected = false
            chosen[select] = option
        } else if (before == null && displaySize(select) <= 1 && !disabledOption(option)) {
            option.selected = true
            chosen[select] = option
        } else {
            return
        }
        if (templates == 0) show(select)
    }

    // An option whose content is parsed: a selected one is copied into its select's selectedcontents.
    private fun optionParsed(option: Node) {
        val select = selectOfOption[option] ?: return
        if (option.selected && !select.has("multiple")) show(select)
    }

    private fun selectedcontentInserted(selectedcontent: Node) {
        val select = selectOf(selectedcontent) ?: return
        shownIn.getOrPut(select) { ArrayList() } += selectedcontent
        if (templates == 0 && !select.has("multiple")) show(select)
    }

    // Copies what the selected option of [select] holds into each of its selectedcontents, or empties them for none.
    private fun show(
        select: Node,
        option: Node? = chosen[select],
    ) {
        for (target in shownIn[select].orEmpty()) {
            if (selectOf(target) !== select) continue
            for (child in ArrayList(target.children)) detach(child)
            if (option != null) copyChildren(option, target)
        }
    }

    // A patch, which Datastar puts into the page once it is parsed: each select in it, not in a template it holds,
    // shows its selected option as the tree has them then. What follows the end of the template is not put in.
    private fun importPatch() {
        val todo = ArrayList<Node>(patchTemplate?.children.orEmpty())
        while (todo.isNotEmpty()) {
            val node = todo.removeAt(todo.size - 1)
            if (node.isHtml("select") && !node.has("multiple") && shownIn[node] != null) {
                val options = optionsOf(node)
                val option =
                    options.lastOrNull { it.selected } ?: options.firstOrNull { !disabledOption(it) }.takeIf { displaySize(node) <= 1 }
                show(node, option)
            }
            if (node.isHtml("template")) continue
            todo += node.children
        }
    }

    // The select an option is one of ("get the nearest ancestor select"): not in a datalist, an hr, an option, a
    // selectedcontent, or an optgroup in an optgroup.
    private fun nearestSelect(option: Node): Node? {
        var optgroup = false
        var node = option.parent
        while (node != null && node !== document && !node.isHtml("template")) {
            if (node.ns == NS_HTML) {
                when (node.name) {
                    "datalist", "hr", "option", "selectedcontent" -> return null
                    "optgroup" -> if (optgroup) return null else optgroup = true
                    "select" -> return node
                }
            }
            node = node.parent
        }
        return null
    }

    private fun Node.isHtml(name: String): Boolean = ns == NS_HTML && this.name == name

    private fun Node.has(attribute: String): Boolean = attrs.any { it.first == attribute }

    // The select a `<selectedcontent>` shows, or null for one that is disabled: in an option or a selectedcontent, or
    // in two selects ("recalculate a selectedcontent element's disabledness").
    private fun selectOf(selectedcontent: Node): Node? {
        var nearest: Node? = null
        var node = selectedcontent.parent
        while (node != null && node !== document && !node.isHtml("template")) {
            if (node.isHtml("select")) {
                if (nearest != null) return null
                nearest = node
            } else if (node.isHtml("option") || node.isHtml("selectedcontent")) {
                return null
            }
            node = node.parent
        }
        return nearest
    }

    // The select's list of options: those under it, but not in an option, a select, an hr, a datalist, a
    // selectedcontent, or an optgroup in an optgroup ("get the list of options").
    private fun optionsOf(select: Node): List<Node> {
        val out = ArrayList<Node>()
        val todo = ArrayList<Pair<Node, Boolean>>()
        for (i in select.children.indices.reversed()) todo += select.children[i] to false
        while (todo.isNotEmpty()) {
            val (node, inOptgroup) = todo.removeAt(todo.size - 1)
            if (node.isHtml("option")) out += node
            val skip =
                node.ns == NS_HTML &&
                    (node.name in OPTIONS_SKIP || node.name == "template" || (node.name == "optgroup" && inOptgroup))
            if (skip) continue
            val inside = inOptgroup || node.isHtml("optgroup")
            for (i in node.children.indices.reversed()) todo += node.children[i] to inside
        }
        return out
    }

    private fun disabledOption(option: Node): Boolean =
        option.has("disabled") || option.parent.let { it != null && it.isHtml("optgroup") && it.has("disabled") }

    // The rows a select shows: its `size` read as a non-negative integer, or 4 with `multiple` and 1 without.
    private fun displaySize(select: Node): Int {
        val size = select.attrs.firstOrNull { it.first == "size" }?.second
        val digits = size?.trimStart(' ', '\t', '\n', '\u000c', '\r')?.removePrefix("+")?.takeWhile { it in '0'..'9' }
        if (!digits.isNullOrEmpty()) {
            return digits
                .take(10)
                .toLongOrNull()
                ?.coerceAtMost(Int.MAX_VALUE.toLong())
                ?.toInt() ?: Int.MAX_VALUE
        }
        return if (select.has("multiple")) 4 else 1
    }

    // Puts a copy of what [source] holds into [target], but no script, frame, iframe, embed or object, nor what one
    // holds ("clone an option's children").
    private fun copyChildren(
        source: Node,
        target: Node,
    ) {
        val todo = ArrayList<Pair<Node, Node>>()
        for (i in source.children.indices.reversed()) todo += source.children[i] to target
        while (todo.isNotEmpty()) {
            val (node, into) = todo.removeAt(todo.size - 1)
            if ((node.ns == NS_HTML && node.name in NOT_COPIED) || (node.ns == NS_SVG && node.name == "script")) continue
            val copy = Node(node.name, node.ns, node.tag, node.attrs)
            append(into, copy)
            for (i in node.children.indices.reversed()) todo += node.children[i] to copy
        }
    }

    private fun begin() {
        started = true
        if (page) {
            mode = BEFORE_HTML
            return
        }
        val html = fake("html", document)
        push(html)
        head = fake("head", html)
        val body = fake("body", html)
        push(body)
        val template = fake("template", body)
        push(template)
        patchTemplate = template
        addMarker()
        templateModes += IN_TEMPLATE
        mode = IN_TEMPLATE
        framesetOk = false
    }

    private fun fake(
        name: String,
        parent: Node,
    ): Node = Node(name, NS_HTML, -1, emptyList()).also { append(parent, it) }

    // Tree operations. The order of children does not decide a parent, so inserting before a node is appending.

    private fun append(
        parent: Node,
        node: Node,
    ) {
        node.parent?.children?.remove(node)
        node.parent = parent
        parent.children += node
    }

    private fun detach(node: Node) {
        node.parent?.children?.remove(node)
        node.parent = null
    }

    private fun create(
        name: String,
        ns: Int,
    ): Node {
        val node = Node(name, ns, tagStart, tagAttrs)
        if (tagStart >= 0) first.getOrPut(tagStart) { node }
        if (ns == NS_HTML && name == "selectedcontent") selectedcontents = true
        if (ns == NS_HTML && name == "option") node.selected = node.has("selected")
        return node
    }

    private fun insertionParent(): Node? = if (shouldFoster()) fosterParent() else current ?: document

    private fun attach(node: Node) {
        append(insertionParent() ?: document, node)
        if (node.isHtml("option")) {
            optionInserted(node)
        } else if (node.isHtml("selectedcontent")) {
            selectedcontentInserted(node)
        }
    }

    private fun insertElement(
        name: String,
        ns: Int = NS_HTML,
    ) {
        val node = create(name, ns)
        attach(node)
        push(node)
    }

    private fun appendElement(
        name: String,
        ns: Int = NS_HTML,
    ) {
        attach(create(name, ns))
    }

    // Inserts an element whose body the tokenizer reads as text to its end tag, as the generic raw text and RCDATA
    // element parsing algorithms do.
    private fun insertText(name: String) {
        insertElement(name)
        if (readsMarkup) return
        textFollows = true
        original = mode
        mode = TEXT
    }

    private fun insertFake(name: String) {
        val node = Node(name, NS_HTML, -1, emptyList())
        attach(node)
        push(node)
    }

    // The stack of open elements. Each open element has a key that grows up the stack, and keeps what a search down
    // the stack from it finds; the open elements of each name, the HTML ones, the special ones and those that bound
    // each scope are linked in order besides, so that no search goes through the stack.

    private val stack = Chain()
    private val namedAny = HashMap<String, Chain>()
    private val htmlNodes = Chain()
    private val namedHtml = HashMap<String, Chain>()
    private val specials = Chain()
    private val bounds = Array(SCOPES) { Chain() }

    private fun isSpecial(node: Node): Boolean =
        when (node.ns) {
            NS_HTML -> node.name in SPECIAL_HTML
            NS_SVG -> node.name in SCOPING_SVG
            else -> node.name in SCOPING_MATH
        }

    private fun bounds(
        node: Node,
        scope: Int,
    ): Boolean =
        when (node.ns) {
            NS_HTML -> {
                when (scope) {
                    TABLE_SCOPE -> node.name == "table" || node.name == "html"
                    BUTTON_SCOPE -> node.name in SCOPING || node.name == "button"
                    LIST_SCOPE -> node.name in SCOPING || node.name == "ol" || node.name == "ul"
                    else -> node.name in SCOPING
                }
            }

            NS_SVG -> {
                scope != TABLE_SCOPE && node.name in SCOPING_SVG
            }

            else -> {
                scope != TABLE_SCOPE && node.name in SCOPING_MATH
            }
        }

    // Whether [node] changes what a search down the stack finds: the list item loop, a reset of the insertion mode,
    // the search for a table or a template.
    private fun decides(node: Node): Boolean =
        node.name == "li" || node.name == "dd" || node.name == "dt" || isSpecial(node) || (node.ns == NS_HTML && node.name in DECIDERS)

    private fun settle(
        node: Node,
        below: Node?,
    ) {
        val stops = isSpecial(node) && node.name != "address" && node.name != "div" && node.name != "p"
        node.item =
            if (node.name == "li") {
                node
            } else if (stops) {
                null
            } else {
                below?.item
            }
        node.definition =
            if (node.name == "dd" || node.name == "dt") {
                node
            } else if (stops) {
                null
            } else {
                below?.definition
            }
        // A reset of the insertion mode and the search for a table or a template stop at HTML elements alone: a MathML
        // <th> is no cell.
        val html = node.ns == NS_HTML
        node.decider = if (html && node.name in DECIDERS) node else below?.decider
        node.tableOrTemplate = if (html && (node.name == "table" || node.name == "template")) node else below?.tableOrTemplate
    }

    // The lists [node] belongs to, the stack first.
    private fun lists(node: Node): List<Chain> {
        val out = ArrayList<Chain>(8)
        out += stack
        out += namedAny.getOrPut(node.name) { Chain() }
        if (node.ns == NS_HTML) {
            out += namedHtml.getOrPut(node.name) { Chain() }
            out += htmlNodes
        }
        if (isSpecial(node)) out += specials
        for (scope in 0 until SCOPES) if (bounds(node, scope)) out += bounds[scope]
        return out
    }

    // Links [link] into its list right above [below], or at the bottom.
    private fun place(
        link: Link,
        below: Link?,
    ): Link {
        val above = if (below == null) link.chain.bottom else below.above
        link.below = below
        link.above = above
        if (below == null) link.chain.bottom = link else below.above = link
        if (above == null) link.chain.top = link else above.below = link
        return link
    }

    private fun push(node: Node) {
        settle(node, current)
        node.links = lists(node).map { place(Link(node, it), it.top) }
        number(node)
        if (node.name == "template" && node.ns == NS_HTML) templates++
    }

    private fun pop() = removeFromStack(current!!)

    // Pops the open elements above [node], or all of them for none.
    private fun popTo(node: Node?) {
        while (current.let { it != null && it !== node }) pop()
    }

    // What a search down from [from] and each element above it finds, after an element below that decides one came or
    // went.
    private fun resettle(from: Node?) {
        var node = from
        while (node != null) {
            settle(node, node.below)
            node = node.above
        }
    }

    private fun removeFromStack(node: Node) {
        if (!node.onStack) return
        val next = node.above
        for (link in node.links) {
            val below = link.below
            val above = link.above
            if (below == null) link.chain.bottom = above else below.above = above
            if (above == null) link.chain.top = below else above.below = below
        }
        node.links = emptyList()
        if (node.name == "template" && node.ns == NS_HTML) templates--
        if (next != null && decides(node)) resettle(next)
        if (node.isHtml("option")) optionParsed(node)
    }

    // Takes the formatting [element] off the stack and puts its [copy] in right after [furthest], as the adoption agency
    // does. The copy is in the lists the element is in, and goes into each above the last of its elements up to
    // [furthest]: going up from the element, that passes only the few the adoption agency left between the two. A
    // formatting element is no template and decides no search down the stack, so nothing above it is settled again.
    private fun carryPast(
        element: Node,
        furthest: Node,
        copy: Node,
    ) {
        settle(copy, furthest)
        val onStack = place(Link(copy, stack), furthest.links.first())
        copy.links = listOf(onStack)
        number(copy)
        copy.links =
            element.links.map { link ->
                if (link.chain === stack) return@map onStack
                var below = link
                while (below.above.let { it != null && it.node.order < copy.order }) below = below.above!!
                place(Link(copy, link.chain), below)
            }
        removeFromStack(element)
    }

    // Numbers [item], just linked in between its neighbours. Where they leave no room, the fewest places around it whose
    // numbers fill an aligned range sparsely enough are numbered again evenly across it, as Bender et al. do ("Two
    // simplified algorithms for maintaining order in a list", 2002), so that a place is numbered again O(log n) times
    // on average however often new places go in at the same point.
    private fun number(item: Ordered) {
        val low = item.lower?.order ?: -1L
        val high = item.higher?.order ?: ORDER_END
        if (high - low > 1) {
            item.order = if (item.higher == null && low + ORDER_STEP < ORDER_END) low + ORDER_STEP else low + (high - low) / 2
            return
        }
        var first: Ordered = item.lower ?: item
        var last: Ordered = item
        var count = if (item.lower == null) 1 else 2
        val at = maxOf(low, 0L)
        var bits = 0
        while (true) {
            bits++
            val size = 1L shl bits
            val start = at and (size - 1).inv()
            while (first.lower.let { it != null && it.order >= start }) {
                first = first.lower!!
                count++
            }
            while (last.higher.let { it != null && it.order < start + size }) {
                last = last.higher!!
                count++
            }
            if (bits < ORDER_BITS && count > SPARSE.pow(bits)) continue
            val step = size / count
            var place: Ordered? = first
            for (k in 0 until count) {
                place!!.order = start + k * step
                place = place.higher
            }
            return
        }
    }

    // Puts [copy] where [node] stands on the stack, and in each list [node] is in, which are the copy's.
    private fun replaceOnStack(
        node: Node,
        copy: Node,
    ) {
        copy.order = node.order
        copy.links = node.links
        node.links = emptyList()
        for (link in copy.links) link.node = copy
        settle(copy, copy.below)
    }

    // Pops down to the nearest HTML element of [name], or one of any namespace at the bottom, and pops it too; with
    // none, pops everything.
    private fun popUntilNamePopped(name: String) {
        var node = current
        while (node != null && (node.name != name || (node.ns != NS_HTML && node.below != null))) node = node.below
        popTo(node?.below)
    }

    private fun nearestHtml(names: Set<String>): Node? {
        var node = current
        while (node != null && !(node.name in names && node.ns == NS_HTML)) node = node.below
        return node
    }

    private fun popUntilPopped(names: Set<String>) = popTo(nearestHtml(names)?.below)

    private fun clearBackTo(names: Set<String>) = popTo(nearestHtml(names))

    // The current node's name where it is an HTML element: the rules that ask for one, an implied end tag among them,
    // pass an svg or math element of the same name by.
    private fun currentName(): String? = current?.takeIf { it.ns == NS_HTML }?.name

    // Whether an open HTML element of one of [names] stands above every element that bounds [scope]. With none open
    // and nothing that bounds it, the standard's search runs off the stack and says yes.
    private fun inScope(
        scope: Int,
        vararg names: String,
    ): Boolean {
        val bound = bounds[scope].last
        var nearest: Node? = null
        for (name in names) {
            val node = namedHtml[name]?.last ?: continue
            if (nearest == null || node.order > nearest.order) nearest = node
        }
        if (nearest == null) return bound == null
        return bound == null || nearest.order >= bound.order
    }

    private fun hasInScope(name: String) = inScope(DEFAULT_SCOPE, name)

    private fun hasInButtonScope(name: String) = inScope(BUTTON_SCOPE, name)

    private fun hasInListItemScope(name: String) = inScope(LIST_SCOPE, name)

    private fun hasHeadingInScope() = inScope(DEFAULT_SCOPE, "h1", "h2", "h3", "h4", "h5", "h6")

    private fun hasInTableScope(name: String) = inScope(TABLE_SCOPE, name)

    private fun hasTableBodyContextInTableScope() = inScope(TABLE_SCOPE, "tbody", "thead", "tfoot")

    private fun generateImpliedEndTags() {
        while (currentName() in IMPLIED_END) pop()
    }

    private fun generateImpliedEndTagsThoroughly() {
        while (currentName() in IMPLIED_END_THOROUGHLY) pop()
    }

    private fun generateImpliedEndTagsExcept(name: String) {
        while (currentName().let { it != null && it != name && it in IMPLIED_END_THOROUGHLY }) pop()
    }

    // Foreign content.

    private fun isHtmlIntegrationPoint(node: Node): Boolean =
        if (node.ns == NS_MATH && node.name == "annotation-xml") {
            node.attrs
                .firstOrNull { it.first == "encoding" }
                ?.second
                ?.lowercase() in HTML_ANNOTATION_ENCODINGS
        } else {
            node.ns == NS_SVG && node.name in SCOPING_SVG
        }

    private fun isMathTextIntegrationPoint(node: Node): Boolean = node.ns == NS_MATH && node.name in MATH_TEXT_POINTS

    private fun isIntegrationPoint(node: Node): Boolean = isHtmlIntegrationPoint(node) || isMathTextIntegrationPoint(node)

    // Whether text and most start tags are read by the rules for foreign content: the current node is an svg or math
    // element and no integration point.
    private fun textInForeign(): Boolean = current.let { it != null && it.ns != NS_HTML && !isIntegrationPoint(it) }

    private fun shouldProcessInForeign(name: String): Boolean {
        val node = current ?: return false
        if (node.ns == NS_HTML) return false
        if (name == "svg" && node.name == "annotation-xml" && node.ns == NS_MATH) return false
        return textInForeign() || ((name == "mglyph" || name == "malignmark") && !isHtmlIntegrationPoint(node))
    }

    private fun popUntilHtmlOrIntegrationPoint() {
        while (textInForeign()) pop()
    }

    private fun causesExit(name: String): Boolean =
        name in EXITS_FOREIGN_CONTENT ||
            (name == "font" && tagAttrs.any { it.first == "color" || it.first == "size" || it.first == "face" })

    // Active formatting elements.

    private fun reconstructFormatting() {
        val last = newest ?: return
        if (last.node.let { it == null || it.onStack }) return
        var entry: Entry = last
        while (true) {
            val older = entry.older ?: break
            if (older.node.let { it == null || it.onStack }) break
            entry = older
        }
        var at: Entry? = entry
        while (at != null) {
            val old = at.node!!
            val node = Node(old.name, old.ns, old.tag, old.attrs)
            attach(node)
            push(node)
            old.entry = null
            node.entry = at
            at.node = node
            at = at.newer
        }
    }

    private fun lastMarkerOrder(): Long = markers.lastOrNull()?.order ?: Long.MIN_VALUE

    private fun addMarker() {
        val marker = Entry(null, null)
        link(newest, marker)
        markers += marker
    }

    // Links [entry] in after [after], or at the oldest end, and numbers it between its neighbours.
    private fun link(
        after: Entry?,
        entry: Entry,
    ) {
        val next = if (after == null) null else after.newer
        entry.linked = true
        entry.older = after
        entry.newer = next
        after?.newer = entry
        next?.older = entry
        if (after === newest) newest = entry
        number(entry)
        val node = entry.node ?: return
        node.entry = entry
        insertByOrder(entriesNamed.getOrPut(node.name) { ArrayList() }, entry)
        insertByOrder(entriesAlike.getOrPut(entry.alike!!) { ArrayList() }, entry)
    }

    private fun insertByOrder(
        list: ArrayList<Entry>,
        entry: Entry,
    ) {
        var i = list.size
        while (i > 0 && list[i - 1].order > entry.order) i--
        list.add(i, entry)
    }

    // Takes [entry] out of the list; one already out stays out, as parse5's removeEntry does.
    private fun unlink(entry: Entry) {
        if (!entry.linked) return
        entry.linked = false
        entry.older?.newer = entry.newer
        entry.newer?.older = entry.older
        if (newest === entry) newest = entry.older
        entry.older = null
        entry.newer = null
        val node = entry.node ?: return
        if (node.entry === entry) node.entry = null
        entriesNamed.getValue(node.name).let { it.removeAt(it.lastIndexOf(entry)) }
        entriesAlike.getValue(entry.alike!!).let { it.removeAt(it.lastIndexOf(entry)) }
    }

    private fun clearFormattingToMarker() {
        while (true) {
            val entry = newest ?: return
            unlink(entry)
            if (entry.node == null) {
                markers.removeAt(markers.size - 1)
                return
            }
        }
    }

    private fun alikeKey(node: Node): String =
        node.name + "\u0000" + node.ns + "\u0000" + node.attrs.sortedBy { it.first }.joinToString("\u0000") { it.first + "=" + it.second }

    private fun pushFormatting(node: Node) {
        // Noah's ark: of the like elements since the last marker, the two newest are kept.
        val key = alikeKey(node)
        val alike = entriesAlike[key]
        if (alike != null) {
            val after = lastMarkerOrder()
            while (alike.size >= 3 && alike[alike.size - 3].order > after) unlink(alike[alike.size - 3])
        }
        link(newest, Entry(node, key))
    }

    private fun formattingInScopeNamed(name: String): Entry? = entriesNamed[name]?.lastOrNull()?.takeIf { it.order > lastMarkerOrder() }

    private fun entryOf(node: Node): Entry? = node.entry

    // The adoption agency.

    private fun adoptionAgency(name: String) {
        // A current node of the name that is off the list, as Noah's ark leaves one, is popped and nothing more.
        current?.let { if (it.ns == NS_HTML && it.name == name && it.entry == null) return pop() }
        repeat(8) {
            val entry = formattingInScopeNamed(name)
            if (entry == null) {
                genericEndTagInBody(name)
                return
            }
            val element = entry.node!!
            if (!element.onStack) {
                unlink(entry)
                return
            }
            if (!hasInScope(element.name)) return
            // The lowest special element above the formatting element. Of the elements this passes, those below it are
            // each copied or taken off the stack next, and those above are popped where there is none.
            var furthest = element.above
            while (furthest != null && !isSpecial(furthest)) furthest = furthest.above
            if (furthest == null) {
                popTo(element.below)
                unlink(entry)
                return
            }
            bookmark = entry
            var last: Node = furthest
            var next = furthest.below
            var i = 0
            var node = next
            while (node !== element) {
                next = node!!.below
                val nodeEntry = entryOf(node)
                val overflow = nodeEntry != null && i >= 3
                if (nodeEntry == null || overflow) {
                    if (overflow) unlink(nodeEntry)
                    removeFromStack(node)
                } else {
                    val copy = Node(node.name, node.ns, node.tag, node.attrs)
                    replaceOnStack(node, copy)
                    node.entry = null
                    copy.entry = nodeEntry
                    nodeEntry.node = copy
                    if (last === furthest) bookmark = nodeEntry
                    detach(last)
                    append(copy, last)
                    last = copy
                }
                i++
                node = next
            }
            val ancestor = element.below
            detach(last)
            if (ancestor != null) {
                if (ancestor.name in TABLE_STRUCTURE && ancestor.ns == NS_HTML) append(fosterParent(), last) else append(ancestor, last)
            }
            val copy = Node(element.name, element.ns, element.tag, element.attrs)
            for (child in furthest.children) child.parent = copy
            copy.children += furthest.children
            furthest.children.clear()
            append(furthest, copy)
            link(bookmark, Entry(copy, entry.alike))
            unlink(entry)
            carryPast(element, furthest, copy)
        }
    }

    // Foster parenting.

    private fun shouldFoster(): Boolean = fostering && current.let { it != null && it.name in TABLE_STRUCTURE }

    private fun fosterParent(): Node {
        var node = current
        while (node != null) {
            if (node.name == "template" && node.ns == NS_HTML) return node
            if (node.name == "table") return node.parent ?: node.below!!
            node = node.below
        }
        return stack.bottom?.node ?: document
    }

    // Insertion modes.

    private fun resetInsertionMode() {
        var node = current?.decider
        while (node != null) {
            when (node.name) {
                "tr" -> return run { mode = IN_ROW }
                "tbody", "thead", "tfoot" -> return run { mode = IN_TABLE_BODY }
                "caption" -> return run { mode = IN_CAPTION }
                "colgroup" -> return run { mode = IN_COLUMN_GROUP }
                "table" -> return run { mode = IN_TABLE }
                "body" -> return run { mode = IN_BODY }
                "frameset" -> return run { mode = IN_FRAMESET }
                "template" -> return run { mode = templateModes.last() }
                "html" -> return run { mode = if (head != null) AFTER_HEAD else BEFORE_HEAD }
                "td", "th" -> if (node.below != null) return run { mode = IN_CELL }
                "head" -> if (node.below != null) return run { mode = IN_HEAD }
            }
            node = node.below?.decider
        }
        mode = IN_BODY
    }

    private fun closeTableCell() {
        generateImpliedEndTags()
        popUntilPopped(CELLS)
        clearFormattingToMarker()
        mode = IN_ROW
    }

    private fun closeP() {
        generateImpliedEndTagsExcept("p")
        popUntilNamePopped("p")
    }

    private fun closePInButtonScope() {
        if (hasInButtonScope("p")) closeP()
    }

    // Text.

    private fun character(visible: Boolean) {
        when (mode) {
            INITIAL, BEFORE_HTML, BEFORE_HEAD, IN_HEAD, IN_HEAD_NO_SCRIPT, AFTER_HEAD -> {
                if (visible || runNul) reprocessText(visible)
            }

            IN_BODY, IN_CAPTION, IN_CELL, IN_TEMPLATE -> {
                if (visible || runSpaces) reconstructFormatting()
                if (visible) framesetOk = false
            }

            IN_TABLE, IN_TABLE_BODY, IN_ROW -> {
                if (current?.name in TABLE_STRUCTURE && visible) {
                    withFostering { character(visible, IN_BODY) }
                } else if (current?.name !in TABLE_STRUCTURE) {
                    withFostering { character(visible, IN_BODY) }
                }
            }

            IN_COLUMN_GROUP -> {
                if ((visible || runNul) && currentName() == "colgroup") {
                    pop()
                    mode = IN_TABLE
                    character(visible)
                }
            }

            AFTER_BODY, AFTER_AFTER_BODY -> {
                if (visible || runNul) {
                    mode = IN_BODY
                    character(visible)
                } else {
                    reconstructFormatting()
                }
            }

            AFTER_AFTER_FRAMESET -> {
                if (runSpaces) reconstructFormatting()
            }
        }
    }

    private fun character(
        visible: Boolean,
        inMode: Int,
    ) {
        val saved = mode
        mode = inMode
        character(visible)
        if (mode == inMode) mode = saved
    }

    // The text before html, in or after the head, ends that part as any token there does.
    private fun reprocessText(visible: Boolean) {
        when (mode) {
            INITIAL -> {
                mode = BEFORE_HTML
                character(visible)
            }

            BEFORE_HTML -> {
                fakeRoot()
                character(visible)
            }

            BEFORE_HEAD -> {
                insertFake("head")
                head = current
                mode = IN_HEAD
                character(visible)
            }

            IN_HEAD -> {
                pop()
                mode = AFTER_HEAD
                character(visible)
            }

            IN_HEAD_NO_SCRIPT -> {
                pop()
                mode = IN_HEAD
                character(visible)
            }

            AFTER_HEAD -> {
                insertFake("body")
                mode = IN_BODY
                character(visible)
            }
        }
    }

    private fun fakeRoot() {
        val html = Node("html", NS_HTML, -1, emptyList())
        append(document, html)
        push(html)
        mode = BEFORE_HEAD
    }

    private inline fun withFostering(block: () -> Unit) {
        val saved = fostering
        fostering = true
        block()
        fostering = saved
    }

    // Start tags.

    private fun processStartTag(
        name: String,
        selfClosing: Boolean,
    ) {
        if (shouldProcessInForeign(name)) startTagInForeign(name, selfClosing) else startTagOutsideForeign(name, selfClosing)
    }

    private fun startTagOutsideForeign(
        name: String,
        selfClosing: Boolean,
    ) {
        when (mode) {
            INITIAL -> {
                mode = BEFORE_HTML
                startTagOutsideForeign(name, selfClosing)
            }

            BEFORE_HTML -> {
                if (name == "html") {
                    insertElement(name)
                    mode = BEFORE_HEAD
                } else {
                    fakeRoot()
                    startTagOutsideForeign(name, selfClosing)
                }
            }

            BEFORE_HEAD -> {
                when (name) {
                    "html" -> {
                        startTagInBody(name, selfClosing)
                    }

                    "head" -> {
                        insertElement(name)
                        head = current
                        mode = IN_HEAD
                    }

                    else -> {
                        insertFake("head")
                        head = current
                        mode = IN_HEAD
                        startTagOutsideForeign(name, selfClosing)
                    }
                }
            }

            IN_HEAD -> {
                startTagInHead(name, selfClosing)
            }

            IN_HEAD_NO_SCRIPT -> {
                startTagInHeadNoScript(name, selfClosing)
            }

            AFTER_HEAD -> {
                startTagAfterHead(name, selfClosing)
            }

            IN_BODY -> {
                startTagInBody(name, selfClosing)
            }

            IN_TABLE -> {
                startTagInTable(name, selfClosing)
            }

            IN_CAPTION -> {
                startTagInCaption(name, selfClosing)
            }

            IN_COLUMN_GROUP -> {
                startTagInColumnGroup(name, selfClosing)
            }

            IN_TABLE_BODY -> {
                startTagInTableBody(name, selfClosing)
            }

            IN_ROW -> {
                startTagInRow(name, selfClosing)
            }

            IN_CELL -> {
                startTagInCell(name, selfClosing)
            }

            IN_TEMPLATE -> {
                startTagInTemplate(name, selfClosing)
            }

            AFTER_BODY, AFTER_AFTER_BODY -> {
                if (name == "html") {
                    startTagInBody(name, selfClosing)
                } else {
                    mode = IN_BODY
                    startTagInBody(name, selfClosing)
                }
            }

            IN_FRAMESET -> {
                when (name) {
                    "html" -> startTagInBody(name, selfClosing)
                    "frameset" -> insertElement(name)
                    "frame" -> appendElement(name)
                    "noframes" -> startTagInHead(name, selfClosing)
                }
            }

            AFTER_FRAMESET, AFTER_AFTER_FRAMESET -> {
                when (name) {
                    "html" -> startTagInBody(name, selfClosing)
                    "noframes" -> startTagInHead(name, selfClosing)
                }
            }
        }
    }

    private fun startTagInHead(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "html" -> {
                startTagInBody(name, selfClosing)
            }

            "base", "basefont", "bgsound", "link", "meta" -> {
                appendElement(name)
            }

            "title", "noframes", "style", "script" -> {
                insertText(name)
            }

            "noscript" -> {
                insertElement(name)
                mode = IN_HEAD_NO_SCRIPT
            }

            "template" -> {
                insertElement(name)
                addMarker()
                framesetOk = false
                mode = IN_TEMPLATE
                templateModes += IN_TEMPLATE
            }

            "head" -> {}

            else -> {
                pop()
                mode = AFTER_HEAD
                startTagOutsideForeign(name, selfClosing)
            }
        }
    }

    private fun startTagInHeadNoScript(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "html" -> {
                startTagInBody(name, selfClosing)
            }

            "basefont", "bgsound", "head", "link", "meta", "noframes", "style" -> {
                startTagInHead(name, selfClosing)
            }

            "noscript" -> {}

            else -> {
                pop()
                mode = IN_HEAD
                startTagOutsideForeign(name, selfClosing)
            }
        }
    }

    private fun startTagAfterHead(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "html" -> {
                startTagInBody(name, selfClosing)
            }

            "body" -> {
                insertElement(name)
                framesetOk = false
                mode = IN_BODY
            }

            "frameset" -> {
                insertElement(name)
                mode = IN_FRAMESET
            }

            "base", "basefont", "bgsound", "link", "meta", "noframes", "script", "style", "template", "title" -> {
                val h = head!!
                push(h)
                startTagInHead(name, selfClosing)
                removeFromStack(h)
            }

            "head" -> {}

            else -> {
                insertFake("body")
                mode = IN_BODY
                startTagInBody(name, selfClosing)
            }
        }
    }

    private fun startTagInBody(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "i", "s", "b", "u", "em", "tt", "big", "code", "font", "small", "strike", "strong" -> {
                reconstructFormatting()
                insertElement(name)
                pushFormatting(current!!)
            }

            "a" -> {
                val active = formattingInScopeNamed("a")
                if (active != null) {
                    adoptionAgency("a")
                    active.node?.let { removeFromStack(it) }
                    unlink(active)
                }
                reconstructFormatting()
                insertElement(name)
                pushFormatting(current!!)
            }

            in HEADINGS -> {
                closePInButtonScope()
                if (currentName() in HEADINGS) pop()
                insertElement(name)
            }

            in CLOSES_P_BLOCKS -> {
                closePInButtonScope()
                insertElement(name)
            }

            "li", "dd", "dt" -> {
                framesetOk = false
                val item = if (name == "li") current?.item else current?.definition
                if (item != null) {
                    generateImpliedEndTagsExcept(item.name)
                    popUntilNamePopped(item.name)
                }
                closePInButtonScope()
                insertElement(name)
            }

            "br", "img", "wbr", "area", "embed", "keygen" -> {
                reconstructFormatting()
                appendElement(name)
                framesetOk = false
            }

            "hr" -> {
                closePInButtonScope()
                if (hasInScope("select")) generateImpliedEndTags()
                appendElement(name)
                framesetOk = false
            }

            "rb", "rtc" -> {
                if (hasInScope("ruby")) generateImpliedEndTags()
                insertElement(name)
            }

            "rt", "rp" -> {
                if (hasInScope("ruby")) generateImpliedEndTagsExcept("rtc")
                insertElement(name)
            }

            "pre", "listing" -> {
                closePInButtonScope()
                insertElement(name)
                framesetOk = false
                dropsNewline = true
            }

            "xmp" -> {
                closePInButtonScope()
                reconstructFormatting()
                framesetOk = false
                insertText(name)
            }

            "svg", "math" -> {
                reconstructFormatting()
                val ns = if (name == "svg") NS_SVG else NS_MATH
                if (selfClosing) appendElement(name, ns) else insertElement(name, ns)
            }

            // On a page its attributes go to the page's html element; a template on the stack drops it, as Datastar's
            // does in a patch.
            "html" -> {
                if (page && templates == 0) merged += tagStart
            }

            // Its attributes go to the page's html element, which holds everything anyway.
            "base", "link", "meta", "style", "title", "script", "bgsound", "basefont", "template" -> {
                startTagInHead(name, selfClosing)
            }

            "body" -> {
                if (second?.name == "body" && templates == 0) {
                    framesetOk = false
                    if (page) merged += tagStart
                }
            }

            "form" -> {
                val inTemplate = templates > 0
                if (form == null || inTemplate) {
                    closePInButtonScope()
                    insertElement(name)
                    if (!inTemplate) form = current
                }
            }

            "nobr" -> {
                reconstructFormatting()
                if (hasInScope("nobr")) {
                    adoptionAgency("nobr")
                    reconstructFormatting()
                }
                insertElement(name)
                pushFormatting(current!!)
            }

            "table" -> {
                if (!quirks) closePInButtonScope()
                insertElement(name)
                framesetOk = false
                mode = IN_TABLE
            }

            "input" -> {
                if (hasInScope("select")) popUntilNamePopped("select")
                reconstructFormatting()
                appendElement(name)
                if (!hiddenInput()) framesetOk = false
            }

            "param", "track", "source" -> {
                appendElement(name)
            }

            "image" -> {
                reconstructFormatting()
                appendElement("img")
                framesetOk = false
            }

            "button" -> {
                if (hasInScope("button")) {
                    generateImpliedEndTags()
                    popUntilNamePopped("button")
                }
                reconstructFormatting()
                insertElement(name)
                framesetOk = false
            }

            "applet", "object", "marquee" -> {
                reconstructFormatting()
                insertElement(name)
                addMarker()
                framesetOk = false
            }

            "iframe" -> {
                framesetOk = false
                insertText(name)
            }

            // Since customizable select, a select holds what the body holds, and is read in the mode it stands in.
            "select" -> {
                if (hasInScope("select")) {
                    popUntilNamePopped("select")
                } else {
                    reconstructFormatting()
                    insertElement(name)
                    framesetOk = false
                }
            }

            "option" -> {
                if (hasInScope("select")) {
                    generateImpliedEndTagsExcept("optgroup")
                } else if (currentName() == "option") {
                    pop()
                }
                reconstructFormatting()
                insertElement(name)
            }

            "optgroup" -> {
                if (hasInScope("select")) {
                    generateImpliedEndTags()
                } else if (currentName() == "option") {
                    pop()
                }
                reconstructFormatting()
                insertElement(name)
            }

            "noembed", "noframes" -> {
                insertText(name)
            }

            "frameset" -> {
                val body = second
                if (framesetOk && body?.name == "body") {
                    detach(body)
                    popTo(body.below)
                    insertElement(name)
                    mode = IN_FRAMESET
                }
            }

            "textarea" -> {
                insertText(name)
                framesetOk = false
            }

            // The tokenizer reads the rest as text, which the tree builder still reads in body.
            "plaintext" -> {
                closePInButtonScope()
                insertElement(name)
                textFollows = !readsMarkup
                endsInText = textFollows
            }

            "col", "th", "td", "tr", "head", "frame", "tbody", "tfoot", "thead", "caption", "colgroup" -> {}

            else -> {
                reconstructFormatting()
                insertElement(name)
            }
        }
    }

    private fun hiddenInput(): Boolean = tagAttrs.firstOrNull { it.first == "type" }?.second?.lowercase() == "hidden"

    private fun startTagInTable(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "td", "th", "tr" -> {
                clearBackTo(TABLE_CONTEXT)
                insertFake("tbody")
                mode = IN_TABLE_BODY
                startTagInTableBody(name, selfClosing)
            }

            "style", "script", "template" -> {
                startTagInHead(name, selfClosing)
            }

            "col" -> {
                clearBackTo(TABLE_CONTEXT)
                insertFake("colgroup")
                mode = IN_COLUMN_GROUP
                startTagInColumnGroup(name, selfClosing)
            }

            // In a template's content the form pointer counts for nothing, as in body; parse5 8.1.1 drops the form there.
            "form" -> {
                val inTemplate = templates > 0
                if (form == null || inTemplate) {
                    insertElement(name)
                    if (!inTemplate) form = current
                    pop()
                }
            }

            "table" -> {
                if (hasInTableScope("table")) {
                    popUntilNamePopped("table")
                    resetInsertionMode()
                    processStartTag(name, selfClosing)
                }
            }

            "tbody", "tfoot", "thead" -> {
                clearBackTo(TABLE_CONTEXT)
                insertElement(name)
                mode = IN_TABLE_BODY
            }

            "input" -> {
                if (hiddenInput()) appendElement(name) else withFostering { startTagInBody(name, selfClosing) }
            }

            "caption" -> {
                clearBackTo(TABLE_CONTEXT)
                addMarker()
                insertElement(name)
                mode = IN_CAPTION
            }

            "colgroup" -> {
                clearBackTo(TABLE_CONTEXT)
                insertElement(name)
                mode = IN_COLUMN_GROUP
            }

            else -> {
                withFostering { startTagInBody(name, selfClosing) }
            }
        }
    }

    private fun startTagInCaption(
        name: String,
        selfClosing: Boolean,
    ) {
        if (name in TABLE_VOID) {
            if (hasInTableScope("caption")) {
                generateImpliedEndTags()
                popUntilNamePopped("caption")
                clearFormattingToMarker()
                mode = IN_TABLE
                startTagInTable(name, selfClosing)
            }
        } else {
            startTagInBody(name, selfClosing)
        }
    }

    private fun startTagInColumnGroup(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "html" -> {
                startTagInBody(name, selfClosing)
            }

            "col" -> {
                appendElement(name)
            }

            "template" -> {
                startTagInHead(name, selfClosing)
            }

            else -> {
                if (currentName() == "colgroup") {
                    pop()
                    mode = IN_TABLE
                    processStartTag(name, selfClosing)
                }
            }
        }
    }

    private fun startTagInTableBody(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "tr" -> {
                clearBackTo(TABLE_BODY_CONTEXT)
                insertElement(name)
                mode = IN_ROW
            }

            "th", "td" -> {
                clearBackTo(TABLE_BODY_CONTEXT)
                insertFake("tr")
                mode = IN_ROW
                startTagInRow(name, selfClosing)
            }

            "caption", "col", "colgroup", "tbody", "tfoot", "thead" -> {
                if (hasTableBodyContextInTableScope()) {
                    clearBackTo(TABLE_BODY_CONTEXT)
                    pop()
                    mode = IN_TABLE
                    startTagInTable(name, selfClosing)
                }
            }

            else -> {
                startTagInTable(name, selfClosing)
            }
        }
    }

    private fun startTagInRow(
        name: String,
        selfClosing: Boolean,
    ) {
        when (name) {
            "th", "td" -> {
                clearBackTo(TABLE_ROW_CONTEXT)
                insertElement(name)
                mode = IN_CELL
                addMarker()
            }

            "caption", "col", "colgroup", "tbody", "tfoot", "thead", "tr" -> {
                if (hasInTableScope("tr")) {
                    clearBackTo(TABLE_ROW_CONTEXT)
                    pop()
                    mode = IN_TABLE_BODY
                    startTagInTableBody(name, selfClosing)
                }
            }

            else -> {
                startTagInTable(name, selfClosing)
            }
        }
    }

    private fun startTagInCell(
        name: String,
        selfClosing: Boolean,
    ) {
        if (name in TABLE_VOID) {
            if (hasInTableScope("td") || hasInTableScope("th")) {
                closeTableCell()
                startTagInRow(name, selfClosing)
            }
        } else {
            startTagInBody(name, selfClosing)
        }
    }

    private fun startTagInTemplate(
        name: String,
        selfClosing: Boolean,
    ) {
        val next =
            when (name) {
                "base", "basefont", "bgsound", "link", "meta", "noframes", "script", "style", "template", "title" -> {
                    startTagInHead(name, selfClosing)
                    return
                }

                "caption", "colgroup", "tbody", "tfoot", "thead" -> {
                    IN_TABLE
                }

                "col" -> {
                    IN_COLUMN_GROUP
                }

                "tr" -> {
                    IN_TABLE_BODY
                }

                "td", "th" -> {
                    IN_ROW
                }

                else -> {
                    IN_BODY
                }
            }
        templateModes[templateModes.size - 1] = next
        mode = next
        startTagOutsideForeign(name, selfClosing)
    }

    private fun startTagInForeign(
        name: String,
        selfClosing: Boolean,
    ) {
        if (causesExit(name)) {
            popUntilHtmlOrIntegrationPoint()
            startTagOutsideForeign(name, selfClosing)
            return
        }
        val ns = current!!.ns
        if (selfClosing) appendElement(name, ns) else insertElement(name, ns)
    }

    // End tags.

    private fun endTagInForeign(name: String) {
        if (name == "p" || name == "br") {
            popUntilHtmlOrIntegrationPoint()
            endTagOutsideForeign(name)
            return
        }
        // The nearest of an element of the name, of any namespace, and an HTML element, short of the stack's first.
        val match = namedAny[name]?.last?.takeIf { it.below != null }
        val html = htmlNodes.last?.takeIf { it.below != null }
        if (match != null && (html == null || match.order > html.order)) {
            popTo(match.below)
        } else if (html != null) {
            endTagOutsideForeign(name)
        }
    }

    private fun endTagOutsideForeign(name: String) {
        when (mode) {
            INITIAL -> {
                mode = BEFORE_HTML
                endTagOutsideForeign(name)
            }

            BEFORE_HTML -> {
                if (name == "html" || name == "head" || name == "body" || name == "br") {
                    fakeRoot()
                    endTagOutsideForeign(name)
                }
            }

            BEFORE_HEAD -> {
                if (name == "head" || name == "body" || name == "html" || name == "br") {
                    insertFake("head")
                    head = current
                    mode = IN_HEAD
                    endTagOutsideForeign(name)
                }
            }

            IN_HEAD -> {
                when (name) {
                    "head" -> {
                        pop()
                        mode = AFTER_HEAD
                    }

                    "body", "br", "html" -> {
                        pop()
                        mode = AFTER_HEAD
                        endTagOutsideForeign(name)
                    }

                    "template" -> {
                        templateEndTag()
                    }
                }
            }

            IN_HEAD_NO_SCRIPT -> {
                when (name) {
                    "noscript" -> {
                        pop()
                        mode = IN_HEAD
                    }

                    "br" -> {
                        pop()
                        mode = IN_HEAD
                        endTagOutsideForeign(name)
                    }
                }
            }

            AFTER_HEAD -> {
                when (name) {
                    "body", "html", "br" -> {
                        insertFake("body")
                        mode = IN_BODY
                        endTagInBody(name)
                    }

                    "template" -> {
                        templateEndTag()
                    }
                }
            }

            IN_BODY -> {
                endTagInBody(name)
            }

            TEXT -> {
                pop()
                mode = original
            }

            IN_TABLE -> {
                endTagInTable(name)
            }

            IN_CAPTION -> {
                endTagInCaption(name)
            }

            IN_COLUMN_GROUP -> {
                when (name) {
                    "colgroup" -> {
                        if (currentName() == "colgroup") {
                            pop()
                            mode = IN_TABLE
                        }
                    }

                    "template" -> {
                        templateEndTag()
                    }

                    "col" -> {}

                    else -> {
                        if (currentName() == "colgroup") {
                            pop()
                            mode = IN_TABLE
                            endTagOutsideForeign(name)
                        }
                    }
                }
            }

            IN_TABLE_BODY -> {
                endTagInTableBody(name)
            }

            IN_ROW -> {
                endTagInRow(name)
            }

            IN_CELL -> {
                endTagInCell(name)
            }

            IN_TEMPLATE -> {
                if (name == "template") templateEndTag()
            }

            AFTER_BODY -> {
                if (name == "html") {
                    mode = AFTER_AFTER_BODY
                } else {
                    mode = IN_BODY
                    endTagInBody(name)
                }
            }

            IN_FRAMESET -> {
                if (name == "frameset" && !current.let { it != null && it.below == null && it.name == "html" }) {
                    pop()
                    if (currentName() != "frameset") mode = AFTER_FRAMESET
                }
            }

            AFTER_FRAMESET -> {
                if (name == "html") mode = AFTER_AFTER_FRAMESET
            }

            AFTER_AFTER_BODY -> {
                mode = IN_BODY
                endTagInBody(name)
            }
        }
    }

    private fun templateEndTag() {
        // In a patch, one that ends no template the patch opened ends the one Datastar reads it in, as it would any
        // other: what follows goes into the body, outside what Datastar patches in, and Datastar's own `</template>`
        // after it is an end tag the body ignores.
        if (templates > 0) {
            generateImpliedEndTagsThoroughly()
            popUntilNamePopped("template")
            clearFormattingToMarker()
            templateModes.removeAt(templateModes.size - 1)
            resetInsertionMode()
        }
    }

    private fun endTagInBody(name: String) {
        when (name) {
            "a", "b", "i", "s", "u", "em", "tt", "big", "code", "font", "nobr", "small", "strike", "strong" -> {
                adoptionAgency(name)
            }

            "p" -> {
                if (!hasInButtonScope("p")) insertFake("p")
                closeP()
            }

            in CLOSES_BY_SCOPE -> {
                if (hasInScope(name)) {
                    generateImpliedEndTags()
                    popUntilNamePopped(name)
                }
            }

            "li" -> {
                if (hasInListItemScope("li")) {
                    generateImpliedEndTagsExcept("li")
                    popUntilNamePopped("li")
                }
            }

            "dd", "dt" -> {
                if (hasInScope(name)) {
                    generateImpliedEndTagsExcept(name)
                    popUntilNamePopped(name)
                }
            }

            in HEADINGS -> {
                if (hasHeadingInScope()) {
                    generateImpliedEndTags()
                    popUntilPopped(HEADINGS)
                }
            }

            "br" -> {
                reconstructFormatting()
                val node = Node("br", NS_HTML, -1, emptyList())
                attach(node)
                framesetOk = false
            }

            "body" -> {
                if (hasInScope("body")) mode = AFTER_BODY
            }

            "html" -> {
                if (hasInScope("body")) {
                    mode = AFTER_BODY
                    endTagOutsideForeign(name)
                }
            }

            "form" -> {
                val inTemplate = templates > 0
                val element = form
                if (!inTemplate) form = null
                if ((element != null || inTemplate) && hasInScope("form")) {
                    generateImpliedEndTags()
                    if (inTemplate) {
                        popUntilNamePopped("form")
                    } else if (element != null) {
                        removeFromStack(element)
                    }
                }
            }

            "applet", "object", "marquee" -> {
                if (hasInScope(name)) {
                    generateImpliedEndTags()
                    popUntilNamePopped(name)
                    clearFormattingToMarker()
                }
            }

            "template" -> {
                templateEndTag()
            }

            else -> {
                genericEndTagInBody(name)
            }
        }
    }

    private fun genericEndTagInBody(name: String) {
        val node = namedHtml[name]?.last ?: return
        val special = specials.last
        if (special != null && special.order > node.order) return
        if (node.below == null) return
        generateImpliedEndTagsExcept(name)
        if (node.onStack) popTo(node.below)
    }

    private fun endTagInTable(name: String) {
        when (name) {
            "table" -> {
                if (hasInTableScope("table")) {
                    popUntilNamePopped("table")
                    resetInsertionMode()
                }
            }

            "template" -> {
                templateEndTag()
            }

            "body", "caption", "col", "colgroup", "html", "tbody", "td", "tfoot", "th", "thead", "tr" -> {}

            else -> {
                withFostering { endTagInBody(name) }
            }
        }
    }

    private fun endTagInCaption(name: String) {
        when (name) {
            "caption", "table" -> {
                if (hasInTableScope("caption")) {
                    generateImpliedEndTags()
                    popUntilNamePopped("caption")
                    clearFormattingToMarker()
                    mode = IN_TABLE
                    if (name == "table") endTagInTable(name)
                }
            }

            "body", "col", "colgroup", "html", "tbody", "td", "tfoot", "th", "thead", "tr" -> {}

            else -> {
                endTagInBody(name)
            }
        }
    }

    private fun endTagInTableBody(name: String) {
        when (name) {
            "tbody", "tfoot", "thead" -> {
                if (hasInTableScope(name)) {
                    clearBackTo(TABLE_BODY_CONTEXT)
                    pop()
                    mode = IN_TABLE
                }
            }

            "table" -> {
                if (hasTableBodyContextInTableScope()) {
                    clearBackTo(TABLE_BODY_CONTEXT)
                    pop()
                    mode = IN_TABLE
                    endTagInTable(name)
                }
            }

            "body", "caption", "col", "colgroup", "html", "td", "th", "tr" -> {}

            else -> {
                endTagInTable(name)
            }
        }
    }

    private fun endTagInRow(name: String) {
        when (name) {
            "tr" -> {
                if (hasInTableScope("tr")) {
                    clearBackTo(TABLE_ROW_CONTEXT)
                    pop()
                    mode = IN_TABLE_BODY
                }
            }

            "table" -> {
                if (hasInTableScope("tr")) {
                    clearBackTo(TABLE_ROW_CONTEXT)
                    pop()
                    mode = IN_TABLE_BODY
                    endTagInTableBody(name)
                }
            }

            "tbody", "tfoot", "thead" -> {
                // Both, as the standard says; parse5 8.1.1 takes either.
                if (hasInTableScope(name) && hasInTableScope("tr")) {
                    clearBackTo(TABLE_ROW_CONTEXT)
                    pop()
                    mode = IN_TABLE_BODY
                    endTagInTableBody(name)
                }
            }

            "body", "caption", "col", "colgroup", "html", "td", "th" -> {}

            else -> {
                endTagInTable(name)
            }
        }
    }

    private fun endTagInCell(name: String) {
        when (name) {
            "td", "th" -> {
                if (hasInTableScope(name)) {
                    generateImpliedEndTags()
                    popUntilNamePopped(name)
                    clearFormattingToMarker()
                    mode = IN_ROW
                }
            }

            "table", "tbody", "tfoot", "thead", "tr" -> {
                if (hasInTableScope(name)) {
                    closeTableCell()
                    endTagInRow(name)
                }
            }

            "body", "caption", "col", "colgroup", "html" -> {}

            else -> {
                endTagInBody(name)
            }
        }
    }

    companion object {
        // What stops the search for a select's options below it.
        private val OPTIONS_SKIP = setOf("select", "hr", "option", "datalist", "selectedcontent")

        // What a copy of an option's content leaves out ("is excluded from a selectedcontent").
        private val NOT_COPIED = setOf("script", "frame", "iframe", "embed", "object")

        private val DOCUMENT_END = regex("""</html>|</head>|</body>""")

        // Where the markup ends inside a tag, as the tokenizer's tag states read it: in its name, in a quoted value, or
        // anywhere else.
        private const val CUT_NAME = 0
        private const val CUT_QUOTED = 1
        private const val CUT_OTHER = 2

        /** Where in a tag whose name starts at [from] the tokenizer stands at the end of [html], which the tag runs to. */
        private fun cutIn(
            html: String,
            from: Int,
        ): Int {
            val name = 0
            val beforeName = 1 // Also after a quoted value and after a `/`, which read on as before a name does.
            val attribute = 2
            val afterName = 3
            val beforeValue = 4
            val unquoted = 5
            var state = name
            var quote = ' '
            for (i in from until html.length) {
                val c = html[i]
                if (quote != ' ') {
                    if (c == quote) {
                        quote = ' '
                        state = beforeName
                    }
                    continue
                }
                val space = c == ' ' || c == '\t' || c == '\n' || c == '\u000c' || c == '\r'
                state =
                    when {
                        state == name -> if (space || c == '/') beforeName else name

                        state == beforeName -> if (space || c == '/') beforeName else attribute

                        state == beforeValue && (c == '"' || c == '\'') -> beforeValue.also { quote = c }

                        state == beforeValue -> if (space) beforeValue else unquoted

                        state == unquoted -> if (space) beforeName else unquoted

                        // In a name, or after one.
                        space -> afterName

                        c == '/' -> beforeName

                        c == '=' -> beforeValue

                        else -> attribute
                    }
            }
            return when {
                quote != ' ' -> CUT_QUOTED
                state == name -> CUT_NAME
                else -> CUT_OTHER
            }
        }

        /**
         * Whether Datastar reads [html] as a page and not inside a template: whether it holds `</html>`, `</head>` or
         * `</body>` once each match of `/<svg(\s[^>]*>|>)([\s\S]*?)<\/svg>/gi` is taken out, as patchElements.ts tests it.
         * In one pass: where no `>`, or no `</svg>`, follows an `<svg`, none follows a later one either, which the
         * expression searches the rest of the markup again to find out.
         */
        fun readsAsPage(html: String): Boolean {
            val kept = StringBuilder()
            var from = 0
            var at = 0
            while (true) {
                val open = html.indexOfAsciiIgnoreCase("<svg", at)
                if (open < 0) break
                at = open + 1
                val next = html.getOrNull(open + 4) ?: break
                val head =
                    when {
                        next == '>' -> open + 5
                        next.isJsSpace() -> html.indexOf('>', open + 5).takeIf { it >= 0 }?.plus(1) ?: break
                        else -> continue
                    }
                val close = html.indexOfAsciiIgnoreCase("</svg>", head)
                if (close < 0) break
                kept.append(html, from, open)
                from = close + 6
                at = from
            }
            kept.append(html, from, html.length)
            return DOCUMENT_END.containsMatchIn(kept)
        }

        // What `\s` matches in JavaScript.
        private fun Char.isJsSpace(): Boolean =
            this == ' ' || this in '\t'..'\r' || this == '\u00a0' || this == '\u1680' || this in '\u2000'..'\u200a' ||
                this == '\u2028' || this == '\u2029' || this == '\u202f' || this == '\u205f' || this == '\u3000' || this == '\ufeff'

        private val DOCTYPE =
            regex(
                """^<!doctype(?:\s+([^\s>]+))?\s*(?:(?:public\s*(["'])([\s\S]*?)\2\s*(?:(["'])([\s\S]*?)\4)?)|(?:system\s*(["'])([\s\S]*?)\6))?\s*>$""",
                RegexOption.IGNORE_CASE,
            )

        private val QUIRKS_PUBLIC_PREFIXES =
            listOf(
                "+//silmaril//dtd html pro v0r11 19970101//",
                "-//as//dtd html 3.0 aswedit + extensions//",
                "-//advasoft ltd//dtd html 3.0 aswedit + extensions//",
                "-//ietf//dtd html 2.0 level 1//",
                "-//ietf//dtd html 2.0 level 2//",
                "-//ietf//dtd html 2.0 strict level 1//",
                "-//ietf//dtd html 2.0 strict level 2//",
                "-//ietf//dtd html 2.0 strict//",
                "-//ietf//dtd html 2.0//",
                "-//ietf//dtd html 2.1e//",
                "-//ietf//dtd html 3.0//",
                "-//ietf//dtd html 3.2 final//",
                "-//ietf//dtd html 3.2//",
                "-//ietf//dtd html 3//",
                "-//ietf//dtd html level 0//",
                "-//ietf//dtd html level 1//",
                "-//ietf//dtd html level 2//",
                "-//ietf//dtd html level 3//",
                "-//ietf//dtd html strict level 0//",
                "-//ietf//dtd html strict level 1//",
                "-//ietf//dtd html strict level 2//",
                "-//ietf//dtd html strict level 3//",
                "-//ietf//dtd html strict//",
                "-//ietf//dtd html//",
                "-//metrius//dtd metrius presentational//",
                "-//microsoft//dtd internet explorer 2.0 html strict//",
                "-//microsoft//dtd internet explorer 2.0 html//",
                "-//microsoft//dtd internet explorer 2.0 tables//",
                "-//microsoft//dtd internet explorer 3.0 html strict//",
                "-//microsoft//dtd internet explorer 3.0 html//",
                "-//microsoft//dtd internet explorer 3.0 tables//",
                "-//netscape comm. corp.//dtd html//",
                "-//netscape comm. corp.//dtd strict html//",
                "-//o'reilly and associates//dtd html 2.0//",
                "-//o'reilly and associates//dtd html extended 1.0//",
                "-//o'reilly and associates//dtd html extended relaxed 1.0//",
                "-//sq//dtd html 2.0 hotmetal + extensions//",
                "-//softquad software//dtd hotmetal pro 6.0::19990601::extensions to html 4.0//",
                "-//softquad//dtd hotmetal pro 4.0::19971010::extensions to html 4.0//",
                "-//spyglass//dtd html 2.0 extended//",
                "-//sun microsystems corp.//dtd hotjava html//",
                "-//sun microsystems corp.//dtd hotjava strict html//",
                "-//w3c//dtd html 3 1995-03-24//",
                "-//w3c//dtd html 3.2 draft//",
                "-//w3c//dtd html 3.2 final//",
                "-//w3c//dtd html 3.2//",
                "-//w3c//dtd html 3.2s draft//",
                "-//w3c//dtd html 4.0 frameset//",
                "-//w3c//dtd html 4.0 transitional//",
                "-//w3c//dtd html experimental 19960712//",
                "-//w3c//dtd html experimental 970421//",
                "-//w3c//dtd w3 html//",
                "-//w3o//dtd w3 html 3.0//",
                "-//webtechs//dtd mozilla html 2.0//",
                "-//webtechs//dtd mozilla html//",
            )
        private val QUIRKS_PUBLIC_IDS = setOf("-//w3o//dtd w3 html strict 3.0//en//", "-/w3c/dtd html 4.0 transitional/en", "html")
        private val QUIRKS_WITHOUT_SYSTEM = listOf("-//w3c//dtd html 4.01 frameset//", "-//w3c//dtd html 4.01 transitional//")

        /**
         * Whether a page with the doctype [declaration] is read in quirks mode, as parse5's doctype.js says: a doctype
         * whose name is not `html`, or that names an old public identifier, or one the tokenizer cannot read.
         */
        fun quirksMode(declaration: String): Boolean {
            val m = DOCTYPE.find(declaration) ?: return true
            val name = m.groupValues[1].lowercase()
            if (name != "html") return true
            val publicId = m.groups[3]?.value?.lowercase()
            val systemId = (m.groups[5] ?: m.groups[7])?.value
            if (systemId?.lowercase() == "http://www.ibm.com/data/dtd/v11/ibmxhtml1-transitional.dtd") return true
            if (publicId == null) return false
            if (publicId in QUIRKS_PUBLIC_IDS) return true
            if (QUIRKS_PUBLIC_PREFIXES.any { publicId.startsWith(it) }) return true
            return systemId == null && QUIRKS_WITHOUT_SYSTEM.any { publicId.startsWith(it) }
        }

        const val DEFAULT_SCOPE = 0
        const val BUTTON_SCOPE = 1
        const val LIST_SCOPE = 2
        const val TABLE_SCOPE = 3
        const val SCOPES = 4

        // Places are numbered below 2^62, an appended one [ORDER_STEP] above the last, and a range of 2^k numbers is
        // sparse enough while it holds no more than (4/3)^k places, the density Bender et al. take with T = 1.5.
        const val ORDER_BITS = 62
        const val ORDER_END = 1L shl ORDER_BITS
        const val ORDER_STEP = 1L shl 20
        const val SPARSE = 4.0 / 3.0

        // The elements a reset of the insertion mode stops at.
        val DECIDERS =
            setOf(
                "tr",
                "tbody",
                "thead",
                "tfoot",
                "caption",
                "colgroup",
                "table",
                "body",
                "frameset",
                "template",
                "html",
                "td",
                "th",
                "head",
            )

        const val INITIAL = 0
        const val BEFORE_HTML = 1
        const val BEFORE_HEAD = 2
        const val IN_HEAD = 3
        const val IN_HEAD_NO_SCRIPT = 4
        const val AFTER_HEAD = 5
        const val IN_BODY = 6
        const val TEXT = 7
        const val IN_TABLE = 8
        const val IN_CAPTION = 10
        const val IN_COLUMN_GROUP = 11
        const val IN_TABLE_BODY = 12
        const val IN_ROW = 13
        const val IN_CELL = 14
        const val IN_TEMPLATE = 17
        const val AFTER_BODY = 18
        const val IN_FRAMESET = 19
        const val AFTER_FRAMESET = 20
        const val AFTER_AFTER_BODY = 21
        const val AFTER_AFTER_FRAMESET = 22

        val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
        val CELLS = setOf("td", "th")
        val TABLE_SECTIONS = setOf("tbody", "thead", "tfoot")
        val TABLE_STRUCTURE = setOf("table", "tbody", "tfoot", "thead", "tr")
        val TABLE_CONTEXT = setOf("table", "template", "html")
        val TABLE_BODY_CONTEXT = setOf("tbody", "tfoot", "thead", "template", "html")
        val TABLE_ROW_CONTEXT = setOf("tr", "template", "html")
        val TABLE_VOID = setOf("caption", "col", "colgroup", "tbody", "td", "tfoot", "th", "thead", "tr")
        val IMPLIED_END = setOf("dd", "dt", "li", "optgroup", "option", "p", "rb", "rp", "rt", "rtc")
        val IMPLIED_END_THOROUGHLY = IMPLIED_END + setOf("caption", "colgroup", "tbody", "td", "tfoot", "th", "thead", "tr")
        val SCOPING = setOf("applet", "caption", "html", "marquee", "object", "select", "table", "td", "template", "th")
        val SCOPING_LIST = SCOPING + setOf("ol", "ul")
        val SCOPING_BUTTON = SCOPING + "button"
        val SCOPING_MATH = setOf("annotation-xml", "mi", "mn", "mo", "ms", "mtext")
        val SCOPING_SVG = setOf("desc", "foreignobject", "title")
        val MATH_TEXT_POINTS = setOf("mi", "mo", "mn", "ms", "mtext")
        val CLOSES_P_BLOCKS =
            setOf(
                "p",
                "dl",
                "ol",
                "ul",
                "div",
                "dir",
                "nav",
                "main",
                "menu",
                "aside",
                "center",
                "figure",
                "footer",
                "header",
                "hgroup",
                "dialog",
                "details",
                "address",
                "article",
                "search",
                "section",
                "summary",
                "fieldset",
                "blockquote",
                "figcaption",
            )
        val CLOSES_BY_SCOPE =
            setOf(
                "dl",
                "ul",
                "ol",
                "dir",
                "div",
                "nav",
                "pre",
                "main",
                "menu",
                "aside",
                "button",
                "center",
                "figure",
                "footer",
                "header",
                "hgroup",
                "dialog",
                "address",
                "article",
                "details",
                "search",
                "select",
                "section",
                "summary",
                "listing",
                "fieldset",
                "blockquote",
                "figcaption",
            )
        val SPECIAL_HTML =
            setOf(
                "address",
                "applet",
                "area",
                "article",
                "aside",
                "base",
                "basefont",
                "bgsound",
                "blockquote",
                "body",
                "br",
                "button",
                "caption",
                "center",
                "col",
                "colgroup",
                "dd",
                "details",
                "dir",
                "div",
                "dl",
                "dt",
                "embed",
                "fieldset",
                "figcaption",
                "figure",
                "footer",
                "form",
                "frame",
                "frameset",
                "h1",
                "h2",
                "h3",
                "h4",
                "h5",
                "h6",
                "head",
                "header",
                "hgroup",
                "hr",
                "html",
                "iframe",
                "img",
                "input",
                "li",
                "link",
                "listing",
                "main",
                "marquee",
                "menu",
                "meta",
                "nav",
                "noembed",
                "noframes",
                "noscript",
                "object",
                "ol",
                "p",
                "param",
                "plaintext",
                "pre",
                "script",
                "section",
                "select",
                "source",
                "style",
                "summary",
                "table",
                "tbody",
                "td",
                "template",
                "textarea",
                "tfoot",
                "th",
                "thead",
                "title",
                "tr",
                "track",
                "ul",
                "wbr",
                "xmp",
            )
        val EXITS_FOREIGN_CONTENT =
            setOf(
                "b",
                "big",
                "blockquote",
                "body",
                "br",
                "center",
                "code",
                "dd",
                "div",
                "dl",
                "dt",
                "em",
                "embed",
                "h1",
                "h2",
                "h3",
                "h4",
                "h5",
                "h6",
                "head",
                "hr",
                "i",
                "img",
                "li",
                "listing",
                "menu",
                "meta",
                "nobr",
                "ol",
                "p",
                "pre",
                "ruby",
                "s",
                "small",
                "span",
                "strong",
                "strike",
                "sub",
                "sup",
                "table",
                "tt",
                "u",
                "ul",
                "var",
            )
    }
}
