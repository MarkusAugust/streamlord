package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * A signal read without its `$` and an action called without its `@`: names Datastar leaves to JavaScript, which has no such
 * name, or has one of its own, `open` and `name` of the window.
 */

/** What a file says of the page its expressions run on: the signals it defines, the ids it gives, and the names its scripts declare. */
@InternalStreamlordApi
public class PageNames internal constructor(
    private val signals: Set<String>,
    private val src: String,
    private val kotlin: Boolean,
) {
    /** The signals with a hyphen, as the client stores them, so `$my-value` is no slip there. */
    internal val hyphenated: Set<String> = signals.filter { '-' in it }.mapTo(HashSet()) { it.removePrefix(REFUSED) }

    private val heads by lazy(LazyThreadSafetyMode.NONE) { signals.mapTo(HashSet()) { it.substringBefore('.') } }

    private val selectors by lazy(LazyThreadSafetyMode.NONE) { collectSelectors(src) }

    private val elements by lazy(LazyThreadSafetyMode.NONE) {
        selectors.ids + NAMED_ELEMENT.findAll(src).map { it.groupValues[1] }
    }

    /** Every word of the file's scripts, as a script may declare a name in more ways than one reading would know. */
    private val scripted by lazy(LazyThreadSafetyMode.NONE) {
        val words = HashSet<String>()
        if (kotlin) {
            var from = 0
            while (true) {
                val opening = KOTLIN_SCRIPT.find(src, from) ?: break
                from = blockEnd(opening.range.last)
                WORD.findAll(src.substring(opening.range.last, from)).forEach { words += it.value }
            }
        } else {
            var from = 0
            while (true) {
                val start = src.indexOf("<script", from, ignoreCase = true).takeIf { it >= 0 } ?: break
                from = src.indexOf("</script", start, ignoreCase = true).takeIf { it >= 0 } ?: src.length
                WORD.findAll(src.substring(start, from)).forEach { words += it.value }
            }
        }
        words
    }

    private val set by lazy(LazyThreadSafetyMode.NONE) { SET_IN_AN_EXPRESSION.findAll(src).mapTo(HashSet()) { it.groupValues[1] } }

    /** Whether an expression of the file calls a signal, `$format(3)`, which then holds a function. */
    internal val callsSignal: Boolean by lazy(LazyThreadSafetyMode.NONE) { SIGNAL_CALLED.containsMatchIn(src) }

    /** The end of the block that opens at [open], or of the file where it does not close. */
    private fun blockEnd(open: Int): Int {
        val closes = if (src[open] == '(') ')' else '}'
        var depth = 0
        for (at in open until src.length) {
            if (src[at] == src[open]) depth++
            if (src[at] == closes && --depth == 0) return at + 1
        }
        return src.length
    }

    /** Whether the file defines the signal [name], or one under it. */
    internal fun defines(name: String): Boolean = name in heads

    /** Whether an element of the file has the id [name], or a form or an image the name, which a browser gives a page's code as a variable. */
    internal fun isElement(name: String): Boolean = name in elements

    /** Whether a script of the file writes the word [name]. */
    internal fun inScript(name: String): Boolean = name in scripted

    /** Whether an expression of the file sets a variable [name], which every other then reads. */
    internal fun sets(name: String): Boolean = name in set

    private val tags by lazy(LazyThreadSafetyMode.NONE) { TAG_NAME.findAll(src).mapTo(HashSet()) { it.groupValues[1].lowercase() } }

    private val words by lazy(LazyThreadSafetyMode.NONE) { wordsOf(src) }

    /** Whether the file writes the word [name] more often than an [expression] does, where a `$` added in one place would part the two. */
    internal fun writesElsewhere(
        name: String,
        expression: Map<String, Int>,
    ): Boolean = (words[name] ?: 0) > (expression[name] ?: 0)

    /** Whether the file writes an element named [name]. */
    internal fun hasElement(name: String): Boolean = name.lowercase() in tags

    internal fun hasId(name: String): Boolean = name in selectors.ids

    internal fun hasClass(name: String): Boolean = name in selectors.classes

    @InternalStreamlordApi
    public companion object {
        public val NONE: PageNames = PageNames(emptySet(), "", false)
    }
}

private fun wordsOf(text: String): Map<String, Int> = WORD.findAll(text).groupingBy { it.value }.eachCount()

private val TAG_NAME = regex("""<([A-Za-z][\w-]*)""")

private val WORD = regex("""[\w$]+""")

/** What holds a script in the DSL, up to the bracket it opens. */
private val KOTLIN_SCRIPT = regex("""\b(?:script|unsafe|executeScript)\s*[({]""")

private val NAMED_ELEMENT = regex("""(?i)\b(?:form|img|iframe|embed|object|object_)\b[^>{}]{0,300}?\bname\s*=\s*["']?(\w+)""")

/** `timer = 5` where a value or a statement starts. */
private val SET_IN_AN_EXPRESSION = regex("""["';]\s*([\w$]+)\s*=(?!=)""")

private val SIGNAL_CALLED = regex("""\$[A-Za-z_][\w.]*\(""")

private val WITH_STATEMENT = regex("""\bwith\s*\(""")

/** The browser's globals an expression reads as such whatever the page names its signals. */
private val READ_AS_SUCH =
    setOf("window", "document", "location", "history", "navigator", "screen", "event", "self", "performance", "console", "undefined", "NaN")

/** Words the parser reads as names, which the language gives a meaning where they stand. */
private val KEYWORDS_BY_PLACE = setOf("async", "await", "yield", "arguments")

/** The attributes whose value may be a text, so that a word alone may be one without its quotes. */
private val TAKES_TEXT = setOf("text", "signals", "attr", "style")

/**
 * The issues of the names in an expression [text] that Datastar leaves to JavaScript though a signal or an action was meant.
 *
 * A name the [page] defines a signal of is one: `count++`, and `open` in data-show, which reads `window.open` and always shows.
 * Of any other only a name no browser has is told, and only where it is a value of its own: what is called, `openModal()`, what
 * is read of, `chart.reset()`, and what is handed to a function are the page's scripts', whose files are not read here.
 * [handed] are the names some attribute's expression is handed, judged by [scopeNameIssues]; [at] says where in [text] an
 * offset of a node of [parsed] stands.
 */
internal fun bareNameIssues(
    text: String,
    spec: AttributeSpec?,
    keyed: Boolean,
    catalog: Catalog,
    handed: Set<String>,
    page: PageNames,
    parsed: Parsed,
    at: (Int) -> Int,
): List<Issue> {
    if (parsed.error != null || spec?.pro == true || WITH_STATEMENT.containsMatchIn(text)) return emptyList()
    val out = ArrayList<Issue>()
    val called = HashSet<JsNode>()
    val readOf = HashSet<JsNode>()
    val handedOn = HashSet<JsNode>()
    val asked = HashSet<JsNode>()
    val changed = HashSet<JsNode>()
    val shorthand = HashSet<JsNode>()
    for (node in parsed.nodes) {
        val inner = node.inner
        when (node.type) {
            JsKind.CALL, JsKind.NEW -> {
                if (inner != null) called += inner
                handedOn += node.items.filterNotNull()
            }

            JsKind.MEMBER -> {
                if (inner != null) readOf += inner
            }

            JsKind.UPDATE, JsKind.ASSIGN -> {
                if (inner != null) changed += inner
            }

            JsKind.PROPERTY -> {
                if (inner?.type == JsKind.IDENT && !node.plain) shorthand += inner
            }

            JsKind.BINARY -> {
                if (node.name == "instanceof") node.items.lastOrNull()?.let { asked += it }
            }

            JsKind.UNARY -> {
                if (node.name == "typeof" && inner != null) asked += inner
                if (node.name == "delete") deletedAddress(text, node, at)?.let { out += it }
            }

            // html`...`: the tag of a template is called with it.
            JsKind.OTHER -> {
                if (inner != null && node.items.singleOrNull()?.type == JsKind.TEMPLATE) called += inner
            }

            else -> {}
        }
    }
    val whole = parsed.nodes.lastOrNull()
    val names = parsed.nodes.filter { it.type == JsKind.IDENT }
    val words by lazy(LazyThreadSafetyMode.NONE) { wordsOf(text) }
    val times = names.groupingBy { it.name }.eachCount()
    val actions = catalog.actions.filter { !it.pro }.mapTo(HashSet()) { it.name }
    for (node in names) {
        val name = node.name
        val start = at(node.start)
        // A name the client wrote in stands where the text has an `@` or a `$`.
        if (!text.startsWith(name, start) || name.startsWith("$") || PLACEHOLDER in name) continue
        // data-show="expression" as the editors' snippets write it, before the author has written over it.
        if (node === whole && name == "expression") continue
        if (name in KEYWORDS_BY_PLACE || text.startsWith("$PLACEHOLDER-", start - PLACEHOLDER.length - 1)) continue
        if (name in parsed.declared || name in handed || node in asked || page.inScript(name)) continue
        // `x = el.value; $a = x`: a variable the expression makes for itself, as `for (x of list)` does.
        if (name in parsed.assigned && (times.getValue(name) > 1 || node !in changed)) continue
        // data-computed must not change a signal either, so a $ is no way out there.
        if (node in changed && spec?.name == "computed") continue
        val end = start + name.length
        val asSignal = name.all { it == '_' || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

        fun issue(
            message: String,
            vararg fixes: Fix?,
        ) {
            out += Issue(start, end, message, Severity.WARNING, IssueCode.BARE_NAME, fixes.filterNotNull())
        }

        fun dollar(preferred: Boolean) =
            Fix(
                "Change to \$$name",
                start,
                end,
                if (node in
                    shorthand
                ) {
                    "$name: \$$name"
                } else {
                    "\$$name"
                },
                preferred = preferred,
            ).takeIf { asSignal }
        if (node in called) {
            if (name !in actions) continue
            // The client reads an action only with nothing before the parenthesis.
            val fixes = if (text.getOrNull(end) == '(') arrayOf(Fix("Change to @$name", start, start, "@")) else emptyArray()
            issue("JavaScript has no function $name, unless a script on the page declares one. Datastar's action is @$name(...).", *fixes)
            continue
        }
        val global = name in catalog.browserGlobals
        // data-signals:items="items" fills the signal from a script's variable, as {items} does.
        if (spec?.name == "signals" && (page.defines(name) || node in shorthand)) continue
        if (page.defines(name)) {
            if (name in READ_AS_SUCH || (node in readOf && global) || page.isElement(name)) continue
            val reads = if (global) "the browser's own window.$name" else "a JavaScript variable named $name"
            issue("Without its \$ this is $reads, and not the signal. Write \$$name.", dollar(preferred = true))
            continue
        }
        if (global || node in readOf || node in handedOn || page.isElement(name) || (node !in changed && page.sets(name))) continue
        val signal = if (asSignal) " For a signal, write \$$name" else ""
        if (node in changed && name in parsed.assigned) {
            issue(
                "This sets a JavaScript variable named $name, and no signal.$signal${if (asSignal) "; for" else " For"} the variable, window.$name.",
                dollar(false).takeIf { !page.writesElsewhere(name, words) },
            )
        } else if (node === whole && spec?.name in TAKES_TEXT && (keyed || spec?.name == "text")) {
            val quoted = Fix("Change to '$name'", start, end, "'$name'", preferred = false)
            issue(
                "Datastar runs the value as code, and JavaScript has no variable $name, unless a script on the page declares it. " +
                    "For the text, write '$name'" + (if (asSignal) "; for a signal, \$$name." else "."),
                quoted,
                dollar(false),
            )
        } else {
            issue(
                "JavaScript has no variable $name, unless a script on the page declares it.$signal${if (asSignal) "." else ""}",
                dollar(false),
            )
        }
    }
    return out
}

/** Whether the issue is of a name [text] reads that is the key of its own data-computed, `total="total + 1"`: with a `$` it would read itself. */
internal fun Issue.readsItself(
    text: String,
    key: String?,
): Boolean = code == IssueCode.BARE_NAME && key != null && text.substring(start, end).equals(key, ignoreCase = true)

/** `delete('/x')`: JavaScript's own operator before an address in parentheses, which gives true and sends nothing. */
private fun deletedAddress(
    text: String,
    node: JsNode,
    at: (Int) -> Int,
): Issue? {
    val operand = node.inner?.let { if (it.type == JsKind.SEQUENCE) it.items.firstOrNull() else it } ?: return null
    if (operand.type != JsKind.STRING && operand.type != JsKind.TEMPLATE) return null
    val start = at(node.start)
    val end = start + node.name.length
    if (!text.startsWith(node.name, start)) return null
    return Issue(
        start,
        end,
        "This is JavaScript's delete operator, which sends nothing. Datastar's action is @delete(...).",
        Severity.WARNING,
        IssueCode.BARE_NAME,
        if (text.getOrNull(end) == '(') listOf(Fix("Change to @delete", start, start, "@")) else emptyList(),
    )
}

/**
 * A string as the value of `data-class`, `data-attr` or `data-style` without a key: the client reads an object there, and of a
 * string each character under its place, so `data-class="$open ? 'on' : 'off'"` gives the classes 0, 1 and 2.
 */
internal fun objectExpectedIssue(
    spec: AttributeSpec,
    prefix: String,
    parsed: Parsed,
    at: (Int) -> Int,
): Issue? {
    val named = prefix + spec.name
    val (example, comes) =
        when (spec.name) {
            "class" -> "says when each class is on, such as {active: \$open}" to "classes named 0, 1, 2 and on"
            "attr" -> "gives each attribute its value, such as {title: \$text}" to "attributes named 0, 1, 2 and on"
            "style" -> "gives each CSS property its value, such as {color: \$shade}" to "no style"
            else -> return null
        }
    val root = parsed.nodes.lastOrNull()?.takeIf { parsed.error == null && mayBeString(it, 0) } ?: return null
    return Issue(
        at(root.start),
        at(root.end),
        "$named without a key takes an object that $example. From a string Datastar makes $comes.",
        Severity.WARNING,
        IssueCode.OBJECT_EXPECTED,
    )
}

/** Whether [node] is a string, or chooses between values one of which is. */
private fun mayBeString(
    node: JsNode?,
    depth: Int,
): Boolean =
    when {
        node == null || depth > DEEPEST_CHOICE -> {
            false
        }

        node.type == JsKind.STRING -> {
            node.end - node.start > 2
        }

        node.type == JsKind.TEMPLATE -> {
            true
        }

        node.type == JsKind.CONDITIONAL -> {
            node.items.drop(1).any { mayBeString(it, depth + 1) }
        }

        node.type == JsKind.BINARY && (node.name == "&&" || node.name == "||" || node.name == "??") -> {
            mayBeString(
                node.items.last(),
                depth + 1,
            )
        }

        node.type == JsKind.BINARY && node.name == "+" -> {
            node.items.any { mayBeString(it, depth + 1) }
        }

        else -> {
            false
        }
    }

private const val DEEPEST_CHOICE = 20

/** `data-computed:total="() => $a + 1"`: the function that only the form without a key takes, which the signal then holds as it is. */
internal fun computedFunctionIssue(
    text: String,
    prefix: String,
    parsed: Parsed,
    page: PageNames,
): Issue? {
    val root = parsed.nodes.lastOrNull()?.takeIf { parsed.error == null } ?: return null
    // One with a parameter, or a signal the page calls, is meant to be a function.
    if (root.type != JsKind.ARROW || page.callsSignal) return null
    val start = text.indexOfFirst { !isJsSpace(it) }
    if (NO_PARAMETERS.matchAt(text, start) == null) return null
    // One that changes a signal is a side effect, which the key form refuses as well.
    val head = ARROW_HEAD.matchAt(text, start).takeIf { parsed.nodes.none { it.type == JsKind.ASSIGN || it.type == JsKind.UPDATE } }
    return Issue(
        start,
        text.trimEnd(::isJsSpace).length,
        "With a key, ${prefix}computed takes the value itself. Here the signal holds the function, and not what it gives." +
            if (head != null) " Write the expression without () =>." else "",
        Severity.WARNING,
        IssueCode.COMPUTED_VALUE,
        listOfNotNull(head?.let { Fix("Remove () =>", start, it.range.last + 1, "") }),
    )
}

private val NO_PARAMETERS = regex("""\(\s*\)\s*=>""")

/** An arrow without parameters up to its value, not one with a body in braces. */
private val ARROW_HEAD = regex("""\(\s*\)\s*=>\s*(?=[^\s{])""")
