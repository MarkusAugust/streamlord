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

    private val ids by lazy(LazyThreadSafetyMode.NONE) { collectSelectors(src).ids }

    private val scripted by lazy(LazyThreadSafetyMode.NONE) {
        // A `var` in a Kotlin file is Kotlin's.
        (if (kotlin) KOTLIN_FILE_DECLARATION else SCRIPT_DECLARATION).findAll(src).mapTo(HashSet()) { m ->
            m.groupValues.drop(1).first { it.isNotEmpty() }
        }
    }

    /** Whether the file defines the signal [name], or one under it. */
    internal fun defines(name: String): Boolean = name in heads

    /** Whether an element of the file has the id [name], which a browser gives a page's code as a variable. */
    internal fun isId(name: String): Boolean = name in ids

    internal fun declaredByScript(name: String): Boolean = name in scripted

    @InternalStreamlordApi
    public companion object {
        public val NONE: PageNames = PageNames(emptySet(), "", false)
    }
}

private val SCRIPT_DECLARATION =
    regex("""\b(?:function\s*\*?|const|let|var|class)\s+([\w$]+)|\b(?:window|globalThis)\.([\w$]+)\s*=(?!=)""")

private val KOTLIN_FILE_DECLARATION = regex("""\b(?:function\s*\*?|const|let)\s+([\w$]+)|\b(?:window|globalThis)\.([\w$]+)\s*=(?!=)""")

/** The browser's globals an expression reads as such whatever the page names its signals. */
private val READ_AS_SUCH =
    setOf("window", "document", "location", "history", "navigator", "screen", "event", "self", "performance", "console", "undefined", "NaN")

/** Words the parser reads as names where they are no keyword. */
private val KEYWORDS_BY_PLACE = setOf("async", "await", "yield")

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
    if (parsed.error != null || spec?.pro == true) return emptyList()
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
    val actions = catalog.actions.filter { !it.pro }.mapTo(HashSet()) { it.name }
    for (node in names) {
        val name = node.name
        val start = at(node.start)
        // A name the client wrote in stands where the text has an `@` or a `$`.
        if (!text.startsWith(name, start) || name.startsWith("$") || PLACEHOLDER in name) continue
        if (name in KEYWORDS_BY_PLACE || text.startsWith("$PLACEHOLDER-", start - PLACEHOLDER.length - 1)) continue
        if (name in parsed.declared || name in handed || node in asked || page.declaredByScript(name)) continue
        // `x = el.value; $a = x`: a variable the expression makes for itself.
        if (name in parsed.assigned && names.count { it.name == name } > 1) continue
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
        if (page.defines(name)) {
            if (name in READ_AS_SUCH || (node in readOf && (global || page.isId(name)))) continue
            val reads = if (global) "window.$name, which every page has" else "a JavaScript variable named $name"
            issue("Without its \$ this is $reads, and not the signal. Write \$$name.", dollar(preferred = true))
            continue
        }
        if (global || node in readOf || node in handedOn || page.isId(name)) continue
        val signal = if (asSignal) " For a signal, write \$$name" else ""
        if (node in changed && name in parsed.assigned) {
            issue(
                "This sets a JavaScript variable named $name, and no signal.$signal${if (asSignal) "; for" else " For"} the variable, window.$name.",
                dollar(false),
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
        at(root.end - 1) + 1,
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
): Issue? {
    val root = parsed.nodes.lastOrNull()?.takeIf { parsed.error == null } ?: return null
    if (root.type != JsKind.ARROW && root.type != JsKind.FUNCTION) return null
    val start = text.indexOfFirst { !isJsSpace(it) }
    // One that changes a signal is a side effect, which the key form refuses as well.
    val head = ARROW_HEAD.matchAt(text, start).takeIf { parsed.nodes.none { it.type == JsKind.ASSIGN || it.type == JsKind.UPDATE } }
    return Issue(
        start,
        text.trimEnd(::isJsSpace).length,
        "With a key, ${prefix}computed takes the value itself. This stores the function in the signal, and nothing calls it." +
            if (head != null) " Write the expression without () =>." else "",
        Severity.WARNING,
        IssueCode.COMPUTED_VALUE,
        listOfNotNull(head?.let { Fix("Remove () =>", start, it.range.last + 1, "", certain = true) }),
    )
}

/** An arrow without parameters up to its value, not one with a body in braces. */
private val ARROW_HEAD = regex("""\(\s*\)\s*=>\s*(?=[^\s{])""")
