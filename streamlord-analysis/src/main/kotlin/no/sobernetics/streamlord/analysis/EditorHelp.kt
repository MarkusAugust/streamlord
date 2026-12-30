package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.client.CLIENT_SIGNAL
import no.sobernetics.streamlord.core.client.regex

/*
 * Completion, hover and signature help: what an editor shows at a caret. Both editors call these
 * three and translate what comes back; which items, in which order, with which text and
 * documentation, is decided here.
 */

/**
 * A file as an editor or a build hands it to the analysis: its [text], how it is written, and what
 * the host knows of the module and the project. Every entry reads a file through this one
 * description. A Kotlin file holds the kotlinx.html DSL and its `attributes["data-..."]` form, each
 * found by where it stands; markup written in a string is no DSL's, and is not read.
 */
@InternalStreamlordApi
public data class Source(
    val text: String,
    val language: SourceLanguage,
    val prefix: String = CatalogNames.PREFIX,
    /** Which of Streamlord's modules the file's module has, as the host knows it. */
    val modules: Modules = Modules.UNKNOWN,
    /** The `const val` names the workspace declares: a value the author wrote, silent wherever it lands. */
    val constants: Set<String> = emptySet(),
    /** What the project's Kotlin files mark with `@DatastarExpression`: what the text goes by where the host resolves nothing. */
    val marked: MarkedNames = MarkedNames(),
    /**
     * Each place of the file that is an expression by a `@DatastarExpression`, as a host that resolves Kotlin tells; null without
     * one, and then the text finds them by the names of [marked].
     */
    val expressions: List<ExpressionPlace>? = null,
    /**
     * Whose the call named so is, its name starting there, as a host that resolves calls tells: true where it is somebody else's,
     * false where it is Streamlord's, or the official SDK's judged as Streamlord's, and null where the host cannot say. Without a
     * host the text alone decides.
     */
    val foreign: (name: String, nameStart: Int) -> Boolean? = NO_HOST,
    /**
     * Whether the call whose name starts there is the official SDK's `patchElements` or `executeScript`, judged as Streamlord's by
     * [foreign], as a host that resolves calls tells: whatever the file imports, its markup is then not read and a script gets the
     * SDK's advice. False where no host says so.
     */
    val official: (nameStart: Int) -> Boolean = NONE_OFFICIAL,
    /** What the editor knows of a Kotlin value the analysis asks about, which only resolving tells: see [Analyzer.valueQuestions]. */
    val valueAnswer: ((start: Int, end: Int) -> ValueAnswer?)? = null,
    /** How the editor names its attribute prefix setting, where a message sends the reader to it. */
    val prefixSetting: String = PREFIX_SETTING,
    /** The engine that writes into the file before the browser reads it, where its rules are its own, as the editor knows it from the file's type. */
    val engine: TemplateEngine? = null,
    /**
     * Whether a `@Suppress` that names [inspection] stands on what holds the offset [at], or on the file, as a host that reads
     * Kotlin's tree says: false where none does. Null where the host cannot say: then the text decides, as far as it tells.
     * Asked with the name of the inspection IntelliJ shows the issue that starts there with.
     */
    val suppressed: (at: Int, inspection: String) -> Boolean? = NO_SUPPRESSION_TOLD,
)

/**
 * What an editor that resolves types answers of a value the analysis asks about, which the analysis then judges: plain
 * values, so nothing of the editor's own outlives the answer, and two answers that say the same are equal.
 */
@InternalStreamlordApi
public data class ValueAnswer(
    /**
     * The type the value resolves to, or null where it resolves to no class. Written as Kotlin writes it, with every class
     * by its qualified name and no space: its type arguments in `<>` with a comma between them, without `in` or `out`, `*`
     * for one that is no class, and a `?` where it may be null, as a value of a type of Java's may:
     * `kotlin.Int?`, `kotlin.collections.Map<kotlin.String,com.acme.Row>`.
     */
    public val type: String?,
    /**
     * Whether what the value writes is the author's own word: the compiler folds it into a constant, it is a value of a Kotlin
     * enum whose `toString` is Enum's own or the `name` of any, a final `val` that is no property of an instance, what
     * `by lazy { }` gives, or a `var` of a function, given only literals whose templates are numbers,
     * Booleans or such enums, or an element of a `listOf`, `setOf` or `mapOf` of such literals or of a part of one. A value
     * cast unchecked from elsewhere may still hold other text.
     */
    public val constant: Boolean = false,
    /**
     * The declaration the value names, where the whole value is a name or a call and the editor finds what it means in
     * another file: `fun badge(): String = "new"`, after that file's `package` and `import`
     * lines, which say what its names mean, and in the head of the class that holds it, `open class Card { ... }`, which
     * says whether another may stand in for it; a property of a constructor in the class's brackets, `class Row(val label: String)`,
     * without its default. Of a declaration that is compiled or not Kotlin the `package` line, which tells whether a call is
     * Streamlord's. The analysis reads it only of a value whose type is a String or unknown. Null for any other value.
     */
    public val declaration: String? = null,
    /** Where the name of the declaration the value names is written, when that is a property or a function of the file being judged. */
    public val declaredAt: Int? = null,
    /** Whether what the value names is marked with `@DatastarExpression`, in the project or in a library. */
    public val expression: Boolean = false,
)

/** No call is somebody else's: what a host that resolves nothing says. */
internal val NOT_FOREIGN: (name: String, nameStart: Int) -> Boolean = { _, _ -> false }

/** No host that resolves calls: [Source.foreign] of a source read by its text alone, told apart by being this very function. */
internal val NO_HOST: (name: String, nameStart: Int) -> Boolean? = { _, _ -> null }

/** No call is told to be the official SDK's. */
internal val NONE_OFFICIAL: (nameStart: Int) -> Boolean = { false }

/** No `@Suppress` is told of: what a host that reads no tree says. */
internal val NO_SUPPRESSION_TOLD: (at: Int, inspection: String) -> Boolean? = { _, _ -> null }

/** What the rest of the workspace defines: signals, ids and classes, this file's among them or not. */
@InternalStreamlordApi
public class Workspace(
    public val signals: Collection<String>,
    public val ids: Collection<String>,
    public val classes: Collection<String>,
    /** What the editor calls it in an item's detail: `workspace`, `project`. */
    public val called: String,
)

@InternalStreamlordApi
public enum class CompletionKind { SIGNAL, ACTION, OPTION, SCOPE, ATTRIBUTE, EVENT, MODIFIER, VALUE, ID, CLASS }

/** Text to write with places in it to fill, in the order the caret visits them. */
@InternalStreamlordApi
public class Snippet internal constructor(
    public val text: String,
    public val places: List<Place>,
)

/** A place of a [Snippet]: what stands there to begin with, from [start] to [end], and the [choices] it may take, if it has any. */
@InternalStreamlordApi
public class Place internal constructor(
    public val start: Int,
    public val end: Int,
    public val choices: List<String>,
)

/**
 * One item of a completion list, in the order the list shows. It replaces the text from
 * [replaceFrom] up to the caret with [snippet], or else [insert], or else the [label].
 */
@InternalStreamlordApi
public class Completion internal constructor(
    public val label: String,
    public val kind: CompletionKind,
    public val replaceFrom: Int,
    public val insert: String? = null,
    public val snippet: Snippet? = null,
    public val detail: String? = null,
    /** Shown after the label: an option's default. */
    public val tail: String? = null,
    /** Markdown. */
    public val doc: String? = null,
    /** What the typed text is matched against, where it is not the label. */
    public val filter: String? = null,
    /** What the list is ordered by, where it is not the label. */
    internal val key: String? = null,
    /** Where the replaced text ends: the end of the word the caret stands in, which is the caret itself at the end of one. */
    public val replaceTo: Int = replaceFrom,
    /** Whether it leaves the key after an attribute's name, `:name` of `data-bind:name`, as it is. */
    internal val keepsKey: Boolean = false,
) {
    internal fun replacingTo(end: Int): Completion =
        Completion(label, kind, replaceFrom, insert, snippet, detail, tail, doc, filter, key, end, keepsKey)
}

/**
 * The items at a caret, in the order shown, and whether nothing else belongs there: a signal, an
 * action, an option, a selector, a modifier or its value is being named, or an event where the
 * DOM's are offered too.
 */
@InternalStreamlordApi
public class Completions internal constructor(
    public val items: List<Completion>,
    public val alone: Boolean,
)

/** What hover shows: the Markdown for the text from [start] to [end]. */
@InternalStreamlordApi
public class Hover internal constructor(
    public val start: Int,
    public val end: Int,
    public val markdown: String,
)

/**
 * The action a caret stands in the arguments of: its signature, what it does, where each parameter
 * stands in [label] and what each is, in Markdown, and which is at the caret.
 */
@InternalStreamlordApi
public class SignatureHelp internal constructor(
    public val label: String,
    public val doc: String,
    public val parameters: List<IntRange>,
    public val active: Int,
    public val parameterDocs: List<String>,
)

/**
 * The items to offer at [offset] of [source]: signals, actions, options and the names in scope in
 * a Datastar expression; attribute names, events, modifiers and their values in a tag or in the
 * key of the attributes form; ids and classes in a selector. [attributeNames] and [domEvents] are
 * false where the editor offers those already.
 */
@InternalStreamlordApi
public fun Analyzer.complete(
    source: Source,
    offset: Int,
    workspace: Workspace,
    attributeNames: Boolean = true,
    domEvents: Boolean = true,
): Completions = Asked(this, source, offset).complete(workspace, attributeNames, domEvents)

/**
 * Whether [complete] has anything for [offset] of [source], found without making the items: what an
 * editor asks as a character is typed. With [names] false, a name in a tag does not count.
 */
@InternalStreamlordApi
public fun Analyzer.offers(
    source: Source,
    offset: Int,
    names: Boolean,
): Boolean = Asked(this, source, offset).offers(names)

/** The documentation of what stands at [offset] of [source]: an action, an option, an attribute or a helper of the DSL. */
@InternalStreamlordApi
public fun Analyzer.hover(
    source: Source,
    offset: Int,
): Hover? = Asked(this, source, offset).hover()

/** The parameters of the action call [offset] of [source] stands in. */
@InternalStreamlordApi
public fun Analyzer.signatureHelp(
    source: Source,
    offset: Int,
): SignatureHelp? {
    val asked = Asked(this, source, offset)
    val expression = asked.expression(offset)?.takeIf { it.allowActions } ?: return null
    val call = actionCallAt(expression.before, expression.before.length) ?: return null
    val action = catalog.actionsByName[call.action] ?: return null
    // The parameters follow one another in the signature, after its parenthesis, as the catalog writes them.
    var from = action.signature.indexOf('(') + 1
    val parameters =
        action.parameters.map { name ->
            val at = action.signature.indexOf(name, from)
            check(at >= 0) { "The catalog's signature ${action.signature} does not name its parameter $name." }
            from = at + name.length
            at until at + name.length
        }
    val active = minOf(call.argument, maxOf(0, parameters.size - 1))
    return SignatureHelp(action.signature, action.doc, parameters, active, parameterDocs(action, catalog))
}

private val NOTHING = Completions(emptyList(), alone = false)

/** Whether a word of [kind] goes on with this character: an attribute's name up to its modifiers, a signal's path, a name. */
private fun Char.continues(kind: CompletionKind): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
        when (kind) {
            CompletionKind.ATTRIBUTE -> this == '-' || this == ':'
            CompletionKind.EVENT, CompletionKind.ID, CompletionKind.CLASS -> this == '-' || (kind != CompletionKind.EVENT && this == '_')
            CompletionKind.MODIFIER -> false
            CompletionKind.SIGNAL -> this == '_' || this == '.'
            CompletionKind.VALUE -> this == '_' || this == '-'
            CompletionKind.ACTION, CompletionKind.OPTION, CompletionKind.SCOPE -> this == '_' || this == '$'
        }

private val DURATIONS = listOf("500ms", "1s", "300ms", "100ms")
private val BOOLEANS = listOf("true", "false")
private val SIGNAL_NAME_TYPED = regex("""\s*([\w.]*)""")
private val SIGNAL_NAME = regex("""\w+(?:[.-]\w+)*""")
private val SCOPE_WORD = regex("""(?:^|[^A-Za-z0-9_$])([a-z]*)$""")
private val SELECTOR_TOKEN = regex("""[#.]?[\w-]*$""")
private val ACTION_WORD = regex("""@[A-Za-z_][A-Za-z0-9_]*""")
internal val JS_NAME = regex("""[A-Za-z_$][\w$]*""")
private val ATTRIBUTE_WORD = regex("""[A-Za-z][A-Za-z0-9_:.-]*""")
private val KOTLIN_WORD = regex("""[A-Za-z_][A-Za-z0-9_]*""")
private val VALUE_WORD = regex("""[\w-]+""")

private val STRING_OPENED = regex("""['"`]([\w-]*)""")

/** Kotlin's dollar in a string, which writes the `$` a signal is read after. */
private const val KOTLIN_DOLLAR = "\${'$'}"

/** The ways Kotlin's own dollar is written in a template. */
private val KOTLIN_DOLLARS = listOf(KOTLIN_DOLLAR, "\${\"$\"}")

/** A signal written after Kotlin's dollar, either way of writing it: `${'$'}count`, `${"$"}user.name`. */
private val KOTLIN_DOLLAR_SIGNAL = regex("""\$\{(?:'\$'|"\$")\}\w+(?:[.-]\w+)*""")

/** `evt.` at the end of the text, standing on its own, with the start of a member's name typed after it. */
private val EVT_MEMBER = regex("""(?:^|[^\w$.])evt\s*\.\s*([A-Za-z_]\w*)?$""")

/** `evt.detail.type ===` at the end of the text, maybe with a string opened after it: what is written after the operator. */
private val FETCH_TYPE_COMPARED = regex("""(?:^|[^\w$.])evt\s*\.\s*detail\s*\.\s*type\s*(?:===?|!==?)\s*((?:['"`][\w-]*)?)$""")

/** One question at [offset] of [source], with the modules the file can use settled. */
private class Asked(
    val analyzer: Analyzer,
    val source: Source,
    val offset: Int,
) {
    val text = source.text
    val prefix = source.prefix
    val catalog = analyzer.catalog
    val kotlin = source.language == SourceLanguage.KOTLIN
    val modules = analyzer.settle(source)

    fun complete(
        workspace: Workspace,
        attributeNames: Boolean,
        domEvents: Boolean,
    ): Completions {
        if (offset !in 0..text.length) return NOTHING
        val found = items(workspace, attributeNames, domEvents)
        return Completions(found.items.map { it.replacingTo(wordEnd(it.kind, it.keepsKey)) }, found.alone)
    }

    /**
     * The end of the word of [kind] that goes on after the caret: what an item of that kind replaces with what is typed before it,
     * [beforeKey] up to the colon before an attribute's key.
     */
    fun wordEnd(
        kind: CompletionKind,
        beforeKey: Boolean = false,
    ): Int {
        var end = offset
        while (end < text.length && text[end].continues(kind) && !(beforeKey && text[end] == ':')) end++
        return end
    }

    private fun items(
        workspace: Workspace,
        attributeNames: Boolean,
        domEvents: Boolean,
    ): Completions {
        if (kotlin) analyzer.selectorBefore(text, offset, modules)?.let { return selectors(it, workspace) }
        expression(offset)?.let { return expressionItems(it, workspace) }
        val names = Names(attributeNames, domEvents)
        if (kotlin) attributesKey()?.let { return names.at(it, tag = null) }
        if (kotlin) return NOTHING
        return nameAtCaret(text, offset, engine = source.engine)?.let { names.at(it.typed, it.tag) } ?: NOTHING
    }

    fun offers(names: Boolean): Boolean {
        if (offset !in 0..text.length) return false
        if (kotlin && analyzer.selectorBefore(text, offset, modules) != null) return true
        expression(offset)?.let { e ->
            val before = e.before
            if (signalPrefixAt(before, before.length) != null) return e.readsSignal()
            if (!e.allowActions) return false
            if (e.evtInScope && EVT_MEMBER.containsMatchIn(before)) return true
            val call = actionCallAt(before, before.length)
            val field = call?.value?.field
            return call?.option != null || field?.values?.isNotEmpty() == true || field?.kind == ArgumentKind.BOOLEAN ||
                actionPrefixAt(before, before.length) != null || scopeWord(before).isNotEmpty()
        }
        if (!names) return false
        val at = Names(attributeNames = true, domEvents = false)
        if (kotlin) attributesKey()?.let { return at.at(it, tag = null).items.isNotEmpty() }
        if (kotlin) return false
        val name = nameAtCaret(text, offset, engine = source.engine) ?: return false
        return at.at(name.typed, name.tag).items.isNotEmpty()
    }

    /** The Datastar expression at [at]: in a Kotlin file a DSL call's string only where the file can call the DSL. */
    fun expression(at: Int): ExpressionAtCaret? =
        if (kotlin) {
            analyzer.expressionAtCaret(
                text,
                at,
                prefix,
                modules,
            )
        } else {
            analyzer.expressionAtCaret(text, at, false, prefix, source.engine)
        }

    /** The key of `attributes["data-..."]` the caret stands in, as typed up to it. */
    fun attributesKey(): String? {
        val key =
            analyzer.attributesIndexes(text, prefix).firstOrNull { offset in it.nameStart..it.nameStart + it.name.length } ?: return null
        return key.name.substring(0, offset - key.nameStart)
    }

    private fun selectors(
        typed: String,
        workspace: Workspace,
    ): Completions {
        val token = SELECTOR_TOKEN.find(typed)?.value ?: ""
        val own = collectSelectors(text)
        val from = offset - token.length
        val items = ArrayList<Completion>()

        fun add(
            names: Collection<String>,
            ownNames: Set<String>,
            sigil: String,
            kind: CompletionKind,
            rank: Int,
        ) {
            for (name in (names + ownNames).toSet()) {
                val here = name in ownNames
                val detail = "${if (kind == CompletionKind.ID) "id" else "class"} (${if (here) "this file" else workspace.called})"
                items += Completion(sigil + name, kind, from, detail = detail, key = "${if (here) rank else rank + 1}$name")
            }
        }
        if (!token.startsWith(".")) add(workspace.ids, own.ids, "#", CompletionKind.ID, 0)
        if (!token.startsWith("#")) add(workspace.classes, own.classes, ".", CompletionKind.CLASS, 2)
        return ordered(items, alone = true)
    }

    /**
     * Signals after `$`, actions after `@`, the options of a backend action on a key of its options
     * object, the names in scope after a bare lowercase word. What is replaced is measured back from
     * the caret in the source, where the text before it may be written with escapes.
     */
    private fun expressionItems(
        expression: ExpressionAtCaret,
        workspace: Workspace,
    ): Completions {
        val before = expression.before

        /**
         * The signals defined, for the [typed] name before the caret. [dollar] is the dollar before it as the source writes
         * it, which an item replaces with [write]; null where only a name is typed.
         */
        fun signals(
            typed: String,
            dollar: String?,
            write: String = dollar.orEmpty(),
        ): Completions {
            // A name written as a value defines the signal it names, which is what is being typed.
            val own = if (dollar == null) definitions() - typed else definitions()
            // A name is offered only as the client reads one after a `$`, bare or after one: `$$user` or `$@name` reads no signal.
            val names = (workspace.signals + own).filter { ':' !in it && SIGNAL_NAME.matchEntire(it) != null }
            val items =
                names.toSet().map { name ->
                    val here = name in own
                    Completion(
                        if (expression.allowActions) "$$name" else name,
                        CompletionKind.SIGNAL,
                        offset - typed.length - (dollar?.length ?: 0),
                        insert = dollar?.let { write + name },
                        detail = "signal (${if (here) "this file" else workspace.called})",
                        filter = dollar?.let { it + name },
                        key = (if (here) "0" else "1") + name,
                    )
                }
            return ordered(items, alone = true)
        }
        signalPrefixAt(before, before.length)?.let { typed ->
            if (!expression.readsSignal()) return NOTHING
            val at = offset - typed.length
            // A signal's name is written without a dollar: the one typed goes, however the source writes it.
            if (!expression.allowActions) return signals(typed, dollarBefore(at), write = "")
            // A plain dollar is replaced too, and one written \$ or ${'$'} is left as it is.
            return if (text.getOrNull(at - 1) == '$') signals(typed, "$", dollarFor(at - 1)) else signals(typed, "")
        }
        if (expression.evtInScope) {
            EVT_MEMBER.find(before)?.takeIf { jsRegions(before)[it.range.first + it.value.indexOf("evt")] == Region.CODE }?.let { m ->
                return eventMembers(expression.event, m.groupValues[1])
            }
        }
        // A value that is a signal's name, data-bind="query": the name as written, without a dollar.
        if (!expression.allowActions) return SIGNAL_NAME_TYPED.matchEntire(before)?.let { signals(it.groupValues[1], null) } ?: NOTHING
        // A string is quoted with the quote the attribute around it leaves free.
        val q = expression.quote.toString()
        val call = actionCallAt(before, before.length)
        call?.option?.let { option ->
            // The colon is written only where none follows yet, after the rest of the name, which the item replaces.
            val colon = if (text.substring(wordEnd(CompletionKind.OPTION)).trimStart().startsWith(":")) "" else ": "
            val after = keysAfter(expression.after)
            val items =
                option.fields.map { it.option }.filter { it.name !in option.written && it.name !in after }.map {
                    Completion(
                        it.name,
                        CompletionKind.OPTION,
                        offset - option.typed.length,
                        insert = it.name + colon,
                        detail = it.type,
                        tail = it.default.takeIf { d -> d.isNotEmpty() }?.let { d -> " = $d" },
                        doc = if (it.doc.isEmpty()) null else fetchOptionDoc(it),
                    )
                }
            return ordered(items, alone = true)
        }
        call?.value?.takeIf { it.field.kind == ArgumentKind.BOOLEAN && !it.quoted }?.let { value ->
            // A signal or any expression may stand there too, so the two are not offered alone.
            val items = BOOLEANS.mapIndexed { n, v -> Completion(v, CompletionKind.VALUE, offset - value.typed.length, key = "$n") }
            return ordered(items, alone = false)
        }
        // The form a request sends, {selector: '#|'}: the ids and classes of the project, as a selector argument is.
        call?.value?.takeIf { it.quoted && it.field.option.name == "selector" }?.let { return selectors(it.typed, workspace) }
        call?.value?.let { value ->
            // In a string already opened the value is written bare, and quoted otherwise, as an action's path is.
            val items =
                value.field.values.mapIndexed { n, v ->
                    val label = if (value.quoted) v else "${expression.quote}$v${expression.quote}"
                    val insert = if (value.quoted) null else "$q$v$q".takeIf { it != label }
                    Completion(
                        label,
                        CompletionKind.VALUE,
                        offset - value.typed.length,
                        insert,
                        doc = optionValueDoc(value.field.option, v),
                        key = n.toString().padStart(3, '0'),
                    )
                }
            if (items.isNotEmpty() || value.quoted) return ordered(items, alone = items.isNotEmpty())
        }
        // The strings an argument takes, the types of @intl, or those datastar-fetch is dispatched with, after evt.detail.type ===.
        call?.takeIf { it.option == null && it.value == null && it.argumentStart >= 0 }?.let { c ->
            val values = catalog.actionValues[c.action]?.getOrNull(c.argument) ?: return@let
            stringItems(values, before.substring(c.argumentStart), expression.quote, q) { null }?.let { return it }
        }
        if (expression.event == DATASTAR_FETCH) {
            val written = FETCH_TYPE_COMPARED.find(before)?.groupValues?.get(1)
            if (written != null && jsRegions(before)[before.length - written.length - 1] == Region.CODE) {
                stringItems(catalog.fetchEvents, written, expression.quote, q) { fetchTypeDoc(it, catalog) }?.let { return it }
            }
        }
        actionPrefixAt(before, before.length)?.let { typed ->
            // The arguments are written only where none follow yet, after the rest of the name, which the item replaces.
            val called = text.substring(wordEnd(CompletionKind.ACTION)).trimStart().startsWith("(")
            val items =
                catalog.actions.map {
                    val call = Snip().text("@${it.name}")
                    when {
                        called -> {}

                        it.kind == "backend" -> {
                            call.text("($q").place("/path").text("$q)")
                        }

                        it.name == "peek" -> {
                            call.text("(() => ").place().text(")")
                        }

                        else -> {
                            call.text("(").place().text(")")
                        }
                    }
                    val detail = (if (it.pro) "Pro · " else "") + it.signature
                    val key = (if (it.pro) "1" else "0") + it.name
                    Completion(
                        "@${it.name}",
                        CompletionKind.ACTION,
                        offset - typed.length - 1,
                        snippet = call.done(),
                        detail = detail,
                        doc = it.doc,
                        key = key,
                    )
                }
            return ordered(items, alone = true)
        }
        val word = scopeWord(before)
        if (word.isEmpty()) return NOTHING
        // `patch` is a name only in `data-on-signal-patch`, the one attribute the client hands it to.
        val names = catalog.compiledParameters.filter { it.first() in 'a'..'z' } + listOfNotNull("patch".takeIf { expression.patchInScope })
        return ordered(names.map { Completion(it, CompletionKind.SCOPE, offset - word.length, detail = "Datastar scope") }, alone = false)
    }

    /** Whether a `$` before the caret is one Datastar reads: in the code of an expression, not in a string or a regular expression. */
    private fun ExpressionAtCaret.readsSignal(): Boolean =
        !allowActions || jsRegions(before + after)[before.lastIndexOf('$')] == Region.CODE

    /** The dollar the source writes just before [at]: `\$`, `${'$'}` or a plain one. */
    private fun dollarBefore(at: Int): String =
        when {
            text.getOrNull(at - 1) == '$' -> if (kotlin && escaped(at - 1)) "\\$" else "$"
            else -> KOTLIN_DOLLARS.firstOrNull { kotlin && text.startsWith(it, at - it.length) }.orEmpty()
        }

    /** What reaches the browser as the plain dollar at [at]: in Kotlin one that would open a template is written so that it does not. */
    private fun dollarFor(at: Int): String {
        val literal = if (kotlin) analyzer.lex(text).stringAt(at + 1) else null
        return when {
            literal == null || literal.dollars > 1 -> "$"
            literal.raw -> KOTLIN_DOLLAR
            escaped(at) -> "$"
            else -> "\\$"
        }
    }

    /** Whether the character at [at] of an ordinary Kotlin string is escaped: an odd number of backslashes stands before it. */
    private fun escaped(at: Int): Boolean = text.substring(0, at).takeLastWhile { it == '\\' }.length % 2 == 1

    /**
     * The keys of the object the caret names a key of that are written after the key at the caret:
     * the text after the caret read as the rest of that object, split at its commas, each key before
     * its colon.
     */
    private fun keysAfter(after: String): Set<String> {
        val js = "{" + after
        val brackets = Brackets(js, jsRegions(js))
        val colons = brackets.colons(0)
        return brackets
            .pieces(0)
            .drop(1)
            .mapNotNull { piece -> colons.firstOrNull { it in piece }?.let { js.substring(piece.first, it).trim() } }
            .filter { JS_NAME.matchEntire(it) != null }
            .toSet()
    }

    /**
     * [values] for an argument [written] up to the caret: quoted with [quote], and written as [q], where
     * nothing is written yet, and bare in a string just opened with only a name typed in it; null otherwise.
     */
    private fun stringItems(
        values: List<String>,
        written: String,
        quote: Char,
        q: String,
        doc: (String) -> String?,
    ): Completions? {
        val typed = written.trimStart()
        val opened = STRING_OPENED.matchEntire(typed)
        if (typed.isNotEmpty() && opened == null) return null
        val name = opened?.groupValues?.get(1).orEmpty()
        val items =
            values.mapIndexed { n, v ->
                val label = if (opened != null) v else "$quote$v$quote"
                val insert = if (opened != null) null else "$q$v$q".takeIf { it != label }
                Completion(label, CompletionKind.VALUE, offset - name.length, insert, doc = doc(v), key = n.toString().padStart(3, '0'))
            }
        return ordered(items, alone = true)
    }

    /**
     * The members of the event a data-on listens for, after `evt.` with [typed] of a name after it:
     * those of the interface lib.dom.d.ts hands its listener, then those of each it extends. An event
     * the DOM does not dispatch, Datastar's or the page's own, is a CustomEvent; one not known is an Event.
     */
    private fun eventMembers(
        event: String?,
        typed: String,
    ): Completions {
        val interfaces = catalog.eventInterfaces
        var type = interfaces[if (event == null) "Event" else catalog.domEvents.firstOrNull { it.name == event }?.type ?: "CustomEvent"]
        val items = ArrayList<Completion>()
        while (type != null) {
            for (m in type.members) {
                val label = if (m.method) "${m.name}()" else m.name
                val doc = m.mdn?.let { "[MDN]($it)" }
                items +=
                    Completion(
                        label,
                        CompletionKind.OPTION,
                        offset - typed.length,
                        detail = type.name,
                        doc = doc,
                        key = items.size.toString().padStart(3, '0'),
                    )
            }
            type = type.extends?.let { interfaces[it] }
        }
        return ordered(items, alone = true)
    }

    /**
     * The signals this file defines, read with the modules it can use: what makes a signal this
     * file's. The editor is asked about none of its calls, which there may be thousands of.
     */
    private fun definitions(): Set<String> =
        collectSignalDefinitions(
            text,
            source.language,
            foreignHelpers(source),
            if (kotlin) analyzer.lex(text) else null,
            source.prefix,
        )

    /** Attribute names, the events of `data-on:`, modifiers and their values, for a name typed in a tag or the key of the attributes form. */
    private inner class Names(
        val attributeNames: Boolean,
        val domEvents: Boolean,
    ) {
        /** A double quote as the text at the caret writes one: a Kotlin literal that is not raw needs it escaped. */
        private val quote: String by lazy(LazyThreadSafetyMode.NONE) {
            if (kotlin && analyzer.lex(text).stringAt(offset)?.raw == false) "\\\"" else "\""
        }

        /** Whether a value is to be written after the name of [kind] at the caret: neither one nor a modifier follows the rest of it yet. */
        private fun valueMissing(kind: CompletionKind): Boolean {
            val rest = text.substring(wordEnd(kind))
            return !rest.startsWith("_") && !rest.startsWith(".") && !rest.trimStart().startsWith("=")
        }

        /** In a tag named [tag]; with none, in the key of the attributes form, where no value follows the name and no tag is known. */
        fun at(
            typed: String,
            tag: String?,
        ): Completions {
            if (typed.any { it in "\"'<>" }) return NOTHING
            if ("__" in typed) return modifiers(typed)
            val lower = typed.lowercase()
            if (lower.startsWith("${prefix}on:")) return events(typed.substring(prefix.length + 3), value = tag != null)
            if (!typed.startsWith(prefix.substring(0, minOf(prefix.length, maxOf(1, typed.length)))) || !attributeNames) return NOTHING
            val missing = tag != null && valueMissing(CompletionKind.ATTRIBUTE)
            // The key written after the caret, data-bi|nd:name, which an attribute that takes one keeps.
            val hasKey = wordEnd(CompletionKind.ATTRIBUTE, beforeKey = true) < wordEnd(CompletionKind.ATTRIBUTE)
            val items =
                catalog.attributes.filter { it.onlyOn == null || tag in it.onlyOn }.map {
                    val name = prefix + it.name
                    val snippet = Snip().text(name)
                    // Without a key data-computed takes an object of functions, so it is written with one.
                    val keyed = it.keyRequired || it.name == "computed"
                    val keeps = hasKey && it.keyed
                    if (keyed && !keeps) snippet.text(":").place(if (it.keyRequired) "key" else "name")
                    // In the key of the attributes form the name stands alone: the value is Kotlin's.
                    if (missing && it.valueKind != ValueKind.NONE) snippet.text("=$quote").place().text(quote)
                    val written = snippet.done().takeIf { s -> tag != null || s.places.isNotEmpty() }
                    val detail = (if (it.pro) "Datastar Pro · " else "Datastar · ") + it.formAs(keyed).replaceFirst("data-", prefix)
                    val doc = attributeDoc(it, prefix, withKotlin = true)
                    Completion(
                        name,
                        CompletionKind.ATTRIBUTE,
                        offset - typed.length,
                        snippet = written,
                        detail = detail,
                        doc = doc,
                        key =
                            (if (it.pro) "1" else "0") + it.name,
                        keepsKey = keeps,
                    )
                }
            return ordered(items, alone = false)
        }

        /** The form of the attribute that is written, with a key or without one, and with a value where it takes one. */
        private fun AttributeSpec.formAs(keyed: Boolean): String =
            forms.firstOrNull { (':' in it.substringBefore('=')) == keyed && ('=' in it) == (valueKind != ValueKind.NONE) }
                ?: forms.firstOrNull().orEmpty()

        private fun modifiers(typed: String): Completions {
            val parsed = catalog.parseAttributeName(typed.lowercase(), prefix) ?: return NOTHING
            val spec = parsed.spec ?: return NOTHING
            val current = typed.substring(typed.lastIndexOf("__") + 2)
            val dot = current.indexOf('.')
            if (dot >= 0) {
                val modifier = spec.modifiers.firstOrNull { it.name == current.substring(0, dot) } ?: return NOTHING
                // The tags written already, and the one at the caret.
                val tags = current.split('.').drop(1)
                val values =
                    when (modifier.type) {
                        ModifierType.ENUM -> modifier.values
                        ModifierType.DURATION -> if (tags.size > 1) modifier.flags else DURATIONS
                        ModifierType.IDENTS -> modifier.suggest
                        else -> if (tags.size > 1) emptyList() else modifier.suggest
                    }.filter { it !in tags.dropLast(1) }
                val from = offset - (current.length - current.lastIndexOf('.') - 1)
                return Completions(values.map { Completion(it, CompletionKind.VALUE, from) }, alone = true)
            }
            // Those written before the one at the caret and after it.
            val after = text.substring(offset).takeWhile { !it.isWhitespace() && it !in "\"'<>/=" }
            val written =
                (typed.substringBeforeLast("__").split("__").drop(1) + after.split("__").drop(1))
                    .map { it.substringBefore('.').lowercase() }
            val offered =
                spec.modifiers.filter {
                    it.listed && it.name !in written && it.ignoredWith.none { other -> other in written } &&
                        // __case recases the key, and does nothing without one.
                        (it.name != "case" || parsed.key != null)
                }
            val items =
                offered.map {
                    val snippet =
                        when (it.type) {
                            ModifierType.FLAG -> null
                            ModifierType.DURATION -> Snip().text("${it.name}.").place("500ms")
                            ModifierType.ENUM -> Snip().text("${it.name}.").place(it.values.first(), it.values)
                            ModifierType.INT -> Snip().text("${it.name}.").place("50")
                            ModifierType.IDENT, ModifierType.IDENTS -> Snip().text("${it.name}.").place("name")
                        }
                    val form =
                        when (it.type) {
                            ModifierType.FLAG -> ""
                            ModifierType.DURATION -> ".<duration>"
                            ModifierType.ENUM -> ".<${it.values.joinToString("|")}>"
                            ModifierType.INT -> ".<n>"
                            ModifierType.IDENT, ModifierType.IDENTS -> ".<name>"
                        }
                    Completion(
                        it.name,
                        CompletionKind.MODIFIER,
                        offset - current.length,
                        snippet = snippet?.done(),
                        detail = "__${it.name}$form",
                        doc = modifierDoc(it, prefix + spec.name),
                    )
                }
            return ordered(items, alone = true)
        }

        /** The event of `data-on:`, Datastar's own first, then the DOM's; with [value], a value is opened where none follows yet. */
        private fun events(
            typed: String,
            value: Boolean,
        ): Completions {
            val opens = value && valueMissing(CompletionKind.EVENT)
            val from = offset - typed.length

            fun event(
                name: String,
                detail: String,
                doc: String?,
                rank: Int,
            ): Completion {
                // The browser lowercases the key, so webkitAnimationEnd is written as the key Datastar reads it back from.
                val key = wireKey(name, KeyCase.KEBAB, null) ?: name
                val snippet = if (opens) Snip().text("$key=$quote").place().text(quote) else Snip().text(key)
                return Completion(
                    name,
                    CompletionKind.EVENT,
                    from,
                    snippet =
                        snippet.done().takeIf {
                            value
                        },
                    detail = detail,
                    doc = doc,
                    key = "$rank$name",
                )
            }
            val datastar = catalog.datastarEvents.map { event(it.name, "Datastar event", it.doc, 0) }
            val dom =
                if (domEvents) {
                    catalog.domEvents.map {
                        event(
                            it.name,
                            "DOM event",
                            it.mdn?.let { url ->
                                "[MDN]($url)"
                            },
                            1,
                        )
                    }
                } else {
                    emptyList()
                }
            // With the DOM's events in the list, every event the editor knows is there.
            return ordered(datastar + dom, alone = domEvents)
        }
    }

    fun hover(): Hover? {
        if (offset !in 0..text.length) return null
        // A template comment the checks pass over holds nothing of the page (#517).
        if (!kotlin && walked(text, true, source.engine).templateComments.any { offset in it }) return null
        val withKotlin = modules.dsl
        wordAt(ACTION_WORD)?.let { range ->
            val action = catalog.actionsByName[text.substring(range.first + 1, range.last + 1)]
            val foreign = kotlin && analyzer.inForeignDslCall(text, offset, modules)
            if (action != null && !foreign) return Hover(range, actionDoc(action, withKotlin, catalog))
        }
        wordAt(JS_NAME)?.let { range ->
            val word = text.substring(range)
            // The key it is when the caret stands at its end: an option of a backend action, or a key of a signal filter.
            val key = expression(range.last + 1)?.takeIf { it.allowActions }?.let { actionCallAt(it.before, it.before.length)?.option }
            val field = key?.takeIf { it.typed == word }?.fields?.firstOrNull { it.name == word }
            if (field != null) return Hover(range, fetchOptionDoc(field.option))
        }
        stringValue()?.let { return it }
        expression(offset)?.let { e -> codeWord(e)?.let { return it } }
        if (!kotlin || inAttributesKey()) {
            val range = wordAt(ATTRIBUTE_WORD) ?: return null
            val parsed = catalog.parseAttributeName(text.substring(range.first, range.last + 1).lowercase(), prefix) ?: return null
            val spec = parsed.spec ?: return null
            // A modifier and its tags have documentation of their own; `__` starts one.
            val at = offset - range.first
            for (m in parsed.modifiers) {
                if (at !in m.offset - 2..m.offset + m.text.length) continue
                val modifier = spec.modifiers.firstOrNull { it.name == m.name && it.listed } ?: break
                return Hover(range.first + m.offset - 2, range.first + m.offset + m.text.length, modifierDoc(modifier, prefix + spec.name))
            }
            // An event Datastar dispatches, as data-on's key, has documentation of its own.
            val keyStart = range.first + prefix.length + spec.name.length + 1
            val event = catalog.datastarEvents.firstOrNull { spec.name == "on" && it.name == parsed.key }
            if (event != null && offset in keyStart..keyStart + event.name.length) {
                return Hover(keyStart, keyStart + event.name.length, "**${event.name}**\n\n${event.doc}")
            }
            return Hover(range, attributeDoc(spec, prefix, withKotlin))
        }
        // The DSL's functions are documented where the file can call them, and a name in a string is none.
        if (!withKotlin || analyzer.lex(text).stringAt(offset) != null) return null
        val range = wordAt(KOTLIN_WORD) ?: return null
        val word = text.substring(range.first, range.last + 1)
        catalog.attributesByKotlin[word]?.let { return Hover(range, attributeDoc(it, prefix, withKotlin = true, helper = word)) }
        val called = '(' in text.substring(range.last + 1, minOf(text.length, range.last + 3)).substringBefore('\n')
        if (!called) return null
        catalog.actions.firstOrNull { it.kotlin == word }?.let { return Hover(range, actionDoc(it, withKotlin = false, catalog = catalog)) }
        // getExpr, fitExpr: the action with some of its arguments given as expressions.
        val spec = catalog.expressionCallSites[word] ?: return null
        val action = catalog.actions.firstOrNull { it.name == spec.action } ?: return null
        return Hover(range, expressionHelperDoc(word, action, spec, catalog))
    }

    /**
     * A string an option takes, `'never'` in `{retry: 'never'}`, or a type `datastar-fetch` is
     * dispatched with, compared with `evt.detail.type`, where the caret stands in the word.
     */
    private fun stringValue(): Hover? {
        val range = wordAt(VALUE_WORD) ?: return null
        val word = text.substring(range)
        val e = expression(range.last + 1)?.takeIf { it.allowActions } ?: return null
        val value = actionCallAt(e.before, e.before.length)?.value
        if (value != null && value.quoted && value.typed == word && word in value.field.values) {
            return Hover(range, optionValueDoc(value.field.option, word))
        }
        if (e.event != DATASTAR_FETCH || word !in catalog.fetchEvents) return null
        val written = FETCH_TYPE_COMPARED.find(e.before)?.groupValues?.get(1) ?: return null
        val opened = written.length == word.length + 1 && jsRegions(e.before)[e.before.length - written.length - 1] == Region.CODE
        return if (opened) Hover(range, fetchTypeDoc(word, catalog)) else null
    }

    /**
     * A signal, or a name the client hands every expression, where the caret stands on it in the
     * code of expression [e]: not in a string, nor a member of something else.
     */
    private fun codeWord(e: ExpressionAtCaret): Hover? {
        // Kotlin's own dollar, `${'$'}count`, is the `$` the client reads: the word is read from the name after it.
        val dollar = if (kotlin) wordAt(KOTLIN_DOLLAR_SIGNAL) else null
        val range = dollar ?: wordAt(CLIENT_SIGNAL) ?: wordAt(JS_NAME) ?: return null
        if (dollar == null && kotlin && inKotlinTemplate(range.first)) return null
        val word = if (dollar != null) "$" + text.substring(range.first + KOTLIN_DOLLAR.length, range.last + 1) else text.substring(range)
        val read = if (dollar != null) expression(range.first + KOTLIN_DOLLAR.length)?.before?.dropLast(1) ?: return null else e.before
        val inBefore = if (dollar != null) read.length else e.before.length - (offset - range.first)
        // With the caret on the word's first character, the text before it ends where the word starts: the word is read after it.
        if (inBefore < 0 || jsRegions(read + word)[inBefore] != Region.CODE || read.getOrNull(inBefore - 1) == '.') return null
        // A `$` the client reads no name after, as in `$år`, is no signal.
        if (word.startsWith("$")) {
            val name = word.substring(1)
            if (name.isEmpty() || name.first() == '$') return null
            // As the client's signalPath reads it: each part after a dot is a key of the one before.
            val parts = name.split('.')
            val path = "$" + parts.joinToString("") { "['$it']" }
            val owner = parts.dropLast(1).joinToString(".")
            val length =
                if (parts.size > 1 &&
                    parts.last() == "length"
                ) {
                    " Where $owner is an array or a string, `length` is its length."
                } else {
                    ""
                }
            return Hover(range, "**$word**\n\nDatastar reads it as `$path`, the signal path $name in its store.$length")
        }
        val doc =
            when (word) {
                "el" -> {
                    "The element the attribute is on."
                }

                "evt" -> {
                    "The event that ran the expression of ${prefix}on; undefined in the others."
                }

                "patch" -> {
                    "The signals that changed, with their new values: ${prefix}on-signal-patch hands it to its expression.".takeIf {
                        e.patchInScope
                    }
                }

                else -> {
                    null
                }
            } ?: return null
        return Hover(range, "**$word**\n\n$doc")
    }

    /** Whether what stands at [at] is Kotlin's, `$count` or `${count}` in a Kotlin string: Datastar never reads the name. */
    private fun inKotlinTemplate(at: Int): Boolean =
        analyzer
            .lex(text)
            .stringAt(at + 1)
            ?.interpolations
            .orEmpty()
            // A string in the code, `${setExpr("a", "\$b")}`, may be an expression of its own.
            .any { at >= it.start && at < it.end && '"' !in it.text }

    private fun inAttributesKey(): Boolean =
        analyzer.attributesIndexes(text, prefix).any {
            offset in
                it.nameStart..it.nameStart + it.name.length
        }

    /** The first match of [word] on the caret's line that holds the caret, at either end too, as an editor finds the word at a position. */
    private fun wordAt(word: Regex): IntRange? {
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        val lineEnd = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
        return word
            .findAll(text.substring(lineStart, lineEnd))
            .firstOrNull { it.range.first + lineStart <= offset && offset <= it.range.last + 1 + lineStart }
            ?.let { (it.range.first + lineStart)..(it.range.last + lineStart) }
    }
}

private fun Hover(
    range: IntRange,
    markdown: String,
): Hover = Hover(range.first, range.last + 1, markdown)

/** [items] in the order shown: by what each is ordered by, then by label. */
private fun ordered(
    items: List<Completion>,
    alone: Boolean,
): Completions = Completions(items.sortedWith(compareBy<Completion> { it.key ?: it.label }.thenBy { it.label }), alone)

/** The bare lowercase word before the end of [before], or nothing. */
private fun scopeWord(before: String): String =
    SCOPE_WORD
        .find(before)
        ?.groupValues
        ?.get(1)
        .orEmpty()

/** A [Snippet] as it is written: text, and places with what stands there. */
private class Snip {
    private val text = StringBuilder()
    private val places = ArrayList<Place>()

    fun text(s: String) = apply { text.append(s) }

    fun place(
        default: String = "",
        choices: List<String> = emptyList(),
    ) = apply {
        places += Place(text.length, text.length + default.length, choices)
        text.append(default)
    }

    fun done(): Snippet = Snippet(text.toString(), places)
}

/** Where [Brackets] files the commas outside every bracket. */
private const val TOP = -1

/**
 * The brackets of [js] in code, read in one pass: where each closes, and the commas and colons
 * at its own depth. It reads text that does not parse too, as at a caret, which is where it is asked.
 */
internal class Brackets(
    val js: String,
    val regions: ByteArray,
) {
    val close = IntArray(js.length) { -1 }
    private val commas = HashMap<Int, MutableList<Int>>()
    private val colons = HashMap<Int, MutableList<Int>>()

    init {
        val open = ArrayList<Int>()
        var skip = -1
        for (i in js.indices) {
            // A template literal and the code of its `${ }` are brackets too, so that a `}` in the text of one nested
            // inside closes nothing.
            if (regions[i] == Region.TEMPLATE) {
                val inText = open.lastOrNull()?.let { js[it] == '`' } == true
                if (i == skip) continue
                if (inText && js[i] == '\\') skip = i + 1
                if (inText && js.startsWith("\${", i)) skip = (i + 1).also { open += it }
                if (js[i] == '`' && inText) {
                    open.removeAt(open.size - 1)
                } else if (js[i] == '`') {
                    open += i
                }
                if (!inText && js[i] == '}' && open.isNotEmpty()) close[open.removeAt(open.size - 1)] = i
            }
            if (regions[i] != Region.CODE) continue
            when (js[i]) {
                '(', '[', '{' -> open += i
                ')', ']', '}' -> open.removeLastOrNull()?.let { close[it] = i }
                ',' -> commas.getOrPut(open.lastOrNull() ?: TOP) { ArrayList() } += i
                ':' -> open.lastOrNull()?.let { colons.getOrPut(it) { ArrayList() } += i }
            }
        }
    }

    /** The pieces between the bracket at [open] and its close, split at its commas, each trimmed; an empty last one is left out. */
    fun pieces(open: Int): List<IntRange> {
        val end = close[open]
        if (end < 0) return emptyList()
        val cuts = listOf(open) + (commas[open] ?: emptyList()) + end
        val out = cuts.zipWithNext().map { (a, b) -> trim(a + 1, b) }
        return if (out.last().isEmpty()) out.dropLast(1) else out
    }

    /** The commas outside every bracket, in order. */
    val topCommas: List<Int> get() = commas[TOP] ?: emptyList()

    /** The colons of the bracket at [open] at its own depth, in order. */
    fun colons(open: Int): List<Int> = colons[open] ?: emptyList()

    /** [from] until [to] without the white space and comments at either end. */
    fun trim(
        from: Int,
        to: Int,
    ): IntRange {
        var a = from
        var b = to
        while (a < b && (isJsSpace(js[a]) || regions[a] == Region.COMMENT)) a++
        while (b > a && (isJsSpace(js[b - 1]) || regions[b - 1] == Region.COMMENT)) b--
        return a until b
    }
}
