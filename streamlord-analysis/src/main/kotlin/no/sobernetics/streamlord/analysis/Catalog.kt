package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.json.JsonArray
import no.sobernetics.streamlord.core.json.JsonBoolean
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.core.protocol.DatastarProtocol

/** The kind of argument a modifier takes. */
@InternalStreamlordApi
public enum class ModifierType { FLAG, DURATION, ENUM, INT, IDENT, IDENTS }

@InternalStreamlordApi
public data class Modifier(
    val name: String,
    val type: ModifierType,
    val flags: List<String> = emptyList(),
    val values: List<String> = emptyList(),
    val min: Int? = null,
    val max: Int? = null,
    /** Modifiers with which the client never reads this one: `__full` and `__half` set the threshold themselves. */
    val ignoredWith: List<String> = emptyList(),
    /** What the modifier does, in the reference's words. */
    val doc: String = "",
    /** What each of [flags] does. */
    val flagDocs: Map<String, String> = emptyMap(),
    /** The values completion offers after the modifier's dot, where the type does not list them. */
    val suggest: List<String> = emptyList(),
    /** Whether the reference lists it for the attribute; one it does not is accepted, and neither offered nor documented. */
    val listed: Boolean = true,
)

/**
 * How Datastar reads the key, which the browser has lowercased: [CAMEL] turns `foo-bar` into the
 * signal `fooBar`; [KEBAB] keeps it unless `__case` says otherwise (events, classes); [RAW] uses
 * it as it is (attributes, style properties).
 */
@InternalStreamlordApi
public enum class KeyCase { CAMEL, KEBAB, RAW }

@InternalStreamlordApi
public enum class ValueKind { EXPRESSION, SIGNAL, FILTER, TEXT, NONE }

/**
 * What Datastar insists on before it applies an attribute: [VALUE] raises an error without a
 * value; [EXCLUSIVE] wants the signal as a key or as a value, exactly one of the two.
 */
@InternalStreamlordApi
public enum class Requires { VALUE, EXCLUSIVE }

@InternalStreamlordApi
public data class AttributeSpec(
    val name: String,
    val pro: Boolean,
    val forms: List<String>,
    val keyed: Boolean,
    val keyRequired: Boolean,
    val keyCase: KeyCase?,
    val valueKind: ValueKind,
    val kotlin: List<String>,
    val modifiers: List<Modifier>,
    val onlyOn: List<String>?,
    val doc: String,
    val requires: Requires? = null,
    /**
     * Whether Datastar reads the expression's value: it then splits the text into statements on
     * `;` and wraps the last one in `return (...)` before compiling. The others are compiled as
     * written, as the body of an event handler.
     */
    val returnsValue: Boolean = false,
    /** Keys a keyless attribute accepts all the same: `data-on-signal-patch:filter` (onSignalPatch.ts:27 in 1.0.5). */
    val keys: List<String> = emptyList(),
    /** The names the expression is handed besides `el`: `evt` in `data-on`, `patch` in `data-on-signal-patch`. */
    val argNames: List<String> = emptyList(),
    /** Whether the key is an HTML attribute's name, which the DSL takes as HTML has it: `data-attr`, `data-animate`. */
    val keyIsAttributeName: Boolean = false,
    /** The page of the reference that describes the attribute, where it is not under its name among the attributes. */
    val reference: String? = null,
)

/**
 * What a value Datastar reads is meant to be: an argument of an action, an option of a backend
 * action, a key of a signal filter. [PATTERN] is a regular expression or a string.
 */
internal enum class ArgumentKind { STRING, NUMBER, BOOLEAN, OBJECT, OPTIONS, FILTER, FUNCTION, PATTERN, ANY }

internal data class ActionSpec(
    val name: String,
    val pro: Boolean,
    val kind: String,
    val signature: String,
    val kotlin: String,
    val doc: String,
) {
    /** The parameters as the signature names them: `@get(uri, options?)` takes `uri` and `options?`. */
    val parameters: List<String>
        get() =
            signature
                .substringAfter('(')
                .substringBeforeLast(')')
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
}

/** Which argument of a Streamlord call holds the Datastar string. */
@InternalStreamlordApi
public data class CallSiteSpec(
    /** A positional index, or `null` for a keyed call's, the catalog's `last`: the argument after the key, or the only one ([CallSite.selectArg]). */
    val arg: Int?,
    val named: String? = null,
    val onlyIfStringArgs: Boolean = false,
    /** The parameters after [arg] that take an expression too, each by its place or its name: `fitExpr`'s ends. */
    val more: List<String> = emptyList(),
    /** Whether the function writes each expression in parentheses, as one value: `getExpr`, `peek`. */
    val oneValue: Boolean = false,
    /** The action whose arguments the function takes as expressions: `get` of `getExpr`, `peek` of `peekFunction`. */
    val action: String? = null,
) {
    val last: Boolean get() = arg == null
}

/**
 * One of core's SSE calls, or an answer that is no stream, as the catalog's `events` lists it: the
 * first argument core judges as it runs ([takes]: `elements`, `selector`, `signals`, `signalNames`,
 * `script` or `url`, null where core judges nothing) and the catalog's flags of it: `stream`,
 * `response`, `names`, `json` and `value`.
 */
internal class EventCallSpec(
    val takes: String?,
    val flags: Set<String>,
) {
    /** It takes an `eventId` and a `retry`. */
    val stream: Boolean get() = "stream" in flags

    /** An answer that is no stream, whose selector goes in a header. */
    val response: Boolean get() = "response" in flags
}

@InternalStreamlordApi
public data class FetchOption(
    val name: String,
    val type: String,
    val default: String,
    /** What the option does, as Datastar 1.0.5's `fetch.ts` reads it. */
    val doc: String = "",
)

/**
 * An option of a backend action, or a key of a signal filter, with what a value of it is meant to
 * be: its [kind], the strings it takes where it takes only some, and what Datastar does with a value
 * it cannot read as meant ([otherwise]): a string outside [values], or a number that is NaN.
 */
internal class ValueField(
    val option: FetchOption,
    val kind: ArgumentKind,
    val values: List<String>,
    val otherwise: String,
) {
    val name: String get() = option.name
    val type: String get() = option.type
}

/** An event Datastar dispatches on the document, with what its listener is handed: not an SSE event, which core.domain.DatastarEvent is. */
@InternalStreamlordApi
public data class DocumentEvent(
    val name: String,
    val doc: String,
)

/** A DOM event, with its page on MDN when TypeScript's lib.dom.d.ts names one, and the interface its listener is handed. */
internal data class DomEvent(
    val name: String,
    val mdn: String?,
    val type: String,
)

/** An interface an event listener is handed, as lib.dom.d.ts declares it: the one it extends and its own members. */
internal class EventInterface(
    val name: String,
    val extends: String?,
    val members: List<EventMember>,
)

/** A member of an [EventInterface]: a property, or a method, and its page on MDN. */
internal class EventMember(
    val name: String,
    val method: Boolean,
    val mdn: String?,
)

/** A rendered attribute name such as `data-on:click__once__debounce.500ms`, taken apart. */
@InternalStreamlordApi
public data class ParsedAttribute(
    val base: String,
    val key: String?,
    val modifiers: List<ParsedModifier>,
    val spec: AttributeSpec?,
)

@InternalStreamlordApi
public data class ParsedModifier(
    val text: String,
    val name: String,
    val args: List<String>,
    /** Offset of the modifier's first character within the attribute name, after the `__`. */
    val offset: Int,
)

/**
 * The Datastar surface Streamlord knows, read from `catalog/datastar-<version>.json`: the single
 * source of truth that the SDK's tests bind to the DSL and the editors bind to their checks.
 */
@InternalStreamlordApi
public class Catalog private constructor(
    raw: JsonObject,
) {
    public val attributes: List<AttributeSpec>
    internal val actions: List<ActionSpec>
    internal val fetchOptions: List<FetchOption>

    /** [fetchOptions] with the kind of each. */
    internal val optionFields: List<ValueField>

    /** The keys of a signal filter: of `filterSignals`, and of the filter `@setAll` and `@toggleAll` take. */
    internal val filterFields: List<ValueField>

    /** The kind of each parameter of each action, in order. */
    internal val actionKinds: Map<String, List<ArgumentKind>>

    /** The strings each parameter of each action takes where it takes only some, in order: the types of `@intl`. */
    internal val actionValues: Map<String, List<List<String>>>

    /** What each parameter of each action is, in order, as the hover says it. */
    internal val parameterDocs: Map<String, List<String>>

    /** The types a `datastar-fetch` event of a backend action's own is dispatched with, in order. */
    internal val fetchEvents: List<String>

    /** What each of [fetchEvents] says of the request. */
    internal val fetchEventDocs: Map<String, String>

    /** The events Datastar dispatches on the document, which `data-on` listens there for on its own (on.ts:54 in 1.0.5). */
    public val datastarEvents: List<DocumentEvent> =
        (raw.array("datastarEvents")?.objects() ?: emptyList()).map { DocumentEvent(it.string("name") ?: "", it.string("doc") ?: "") }

    /** The DOM events an element can be listened to for, from `catalog/dom-events.json`, which no Datastar version changes. */
    internal val domEvents: List<DomEvent> get() = DOM_EVENTS

    /** The names a page's code finds without declaring them, JavaScript's and the browser's, from the same file. */
    internal val browserGlobals: Set<String> get() = BROWSER_GLOBALS

    /** The interfaces those events are handed, and CustomEvent, by name, from the same file. */
    internal val eventInterfaces: Map<String, EventInterface> get() = EVENT_INTERFACES

    /** The names `genRx` compiles every expression with, before a plugin's own `argNames` (engine.ts:567). */
    internal val compiledParameters: List<String>
    internal val patchModes: List<String>
    public val expressionCallSites: Map<String, CallSiteSpec>

    /** Core's SSE calls and answers, by the name a call writes: `PatchElements.remove` for a companion's function. */
    internal val eventCalls: Map<String, EventCallSpec>

    // Of the events, those called by a name of their own, and what each takes.
    private fun eventsTaking(takes: String): List<String> =
        eventCalls.filter { (name, call) -> call.takes == takes && '.' !in name }.keys.toList()

    internal val htmlCallSites: Map<String, CallSiteSpec>
    internal val scriptCallSites: Map<String, CallSiteSpec>
    internal val selectorCallSites: Map<String, CallSiteSpec>

    /**
     * The calls whose arguments are signals by name, the DSL's and core's, each with the flags the
     * catalog gives it: `names`, `json`, `value`.
     */
    public val signalCalls: Map<String, Set<String>>

    /** The expression helpers, whose first argument is a signal name, each with its flags: `reads`, `shared`. */
    public val signalNameHelpers: Map<String, Set<String>>

    /** The options of a backend action's FetchOptions whose value is an expression, each with its flags: `map`. */
    public val expressionOptions: Map<String, Set<String>>

    init {
        val groups = raw.obj("modifierGroups") ?: JsonObject.EMPTY
        attributes =
            raw.array("attributes")!!.objects().map { a ->
                AttributeSpec(
                    name = a.string("name")!!,
                    pro = a.boolean("pro") ?: false,
                    forms = a.array("forms")?.strings() ?: emptyList(),
                    keyed = a.boolean("keyed") ?: false,
                    keyRequired = a.boolean("keyRequired") ?: false,
                    keyCase = a.string("keyCase")?.let { KeyCase.valueOf(it.uppercase()) },
                    valueKind = ValueKind.valueOf((a.string("valueKind") ?: "none").uppercase()),
                    kotlin = a.array("kotlin")?.strings() ?: emptyList(),
                    modifiers =
                        (a.array("modifiers")?.objects() ?: emptyList())
                            .flatMap { m ->
                                val ref = m.string("\$ref")
                                if (ref != null) (groups.array(ref)?.objects() ?: emptyList()).map(::toModifier) else listOf(toModifier(m))
                            }.map { m -> if (m.name in a.array("unlisted")?.strings().orEmpty()) m.copy(listed = false) else m },
                    onlyOn = a.array("onlyOn")?.strings(),
                    doc = a.string("doc") ?: "",
                    requires = a.string("requires")?.let { Requires.valueOf(it.uppercase()) },
                    returnsValue = a.boolean("returnsValue") ?: false,
                    keys = a.array("keys")?.strings() ?: emptyList(),
                    argNames = a.array("argNames")?.strings() ?: emptyList(),
                    keyIsAttributeName = a.boolean("keyIsAttributeName") ?: false,
                    reference = a.string("reference"),
                )
            }
        actions =
            raw.array("actions")!!.objects().map { a ->
                ActionSpec(
                    name = a.string("name")!!,
                    pro = a.boolean("pro") ?: false,
                    kind = a.string("kind") ?: "",
                    signature = a.string("signature") ?: "",
                    kotlin = a.string("kotlin") ?: "",
                    doc = a.string("doc") ?: "",
                )
            }
        actionKinds =
            raw.array("actions")!!.objects().associate { a ->
                a.string("name")!! to (a.array("kinds")?.strings()?.map { ArgumentKind.valueOf(it.uppercase()) } ?: emptyList())
            }
        actionValues =
            raw.array("actions")!!.objects().associate { a ->
                a.string("name")!! to (a.array("values")?.map { (it as JsonArray).strings() } ?: emptyList())
            }
        parameterDocs =
            raw.array("actions")!!.objects().associate { a -> a.string("name")!! to (a.array("parameterDocs")?.strings() ?: emptyList()) }
        optionFields = (raw.array("fetchOptions")?.objects() ?: emptyList()).map(::toField)
        fetchOptions = optionFields.map { it.option }
        filterFields = (raw.array("signalFilter")?.objects() ?: emptyList()).map(::toField)
        val events = raw.array("fetchEvents")?.objects() ?: emptyList()
        fetchEvents = events.map { it.string("name")!! }
        fetchEventDocs = events.associate { it.string("name")!! to (it.string("doc") ?: "") }
        compiledParameters = raw.array("compiledParameters")!!.strings()
        patchModes = raw.obj("sse")?.array("patchModes")?.strings() ?: emptyList()
        val sites = raw.obj("kotlinCallSites") ?: JsonObject.EMPTY
        expressionCallSites = callSites(sites.obj("expression"))
        eventCalls =
            (sites.obj("events") ?: JsonObject.EMPTY)
                .filterKeys { !it.startsWith("\$") }
                .mapValues { (_, value) -> EventCallSpec((value as JsonObject).string("takes"), flags(value)) }
        // Each call takes first what it takes, by the parameter of that name.
        htmlCallSites = eventsTaking("elements").associateWith { CallSiteSpec(0, "elements") }
        scriptCallSites = eventsTaking("script").associateWith { CallSiteSpec(0, "script") }
        selectorCallSites = eventsTaking("selector").associateWith { CallSiteSpec(0, "selector") }
        signalCalls =
            flagged(sites.obj("signals")!!) +
            (eventsTaking("signals") + eventsTaking("signalNames")).associateWith { eventCalls.getValue(it).flags - "stream" - "response" }
        signalNameHelpers = flagged(sites.obj("signalNames")!!)
        expressionOptions = flagged(sites.obj("expressionOptions") ?: JsonObject.EMPTY)
    }

    internal val attributesByName: Map<String, AttributeSpec> = attributes.associateBy { it.name }

    /**
     * The attribute each DSL helper writes from its string argument. dataOnSignalPatch writes
     * data-on-signal-patch from its string and the filter companion from a SignalFilter, so a
     * helper is never its filter.
     */
    internal val attributesByKotlin: Map<String, AttributeSpec> =
        buildMap {
            for (a in attributes) {
                for (k in a.kotlin) if (get(k)?.valueKind != ValueKind.EXPRESSION || a.valueKind == ValueKind.EXPRESSION) put(k, a)
            }
        }
    internal val actionsByName: Map<String, ActionSpec> = actions.associateBy { it.name }

    /**
     * The words an expression may read without declaring them: the parameters it is compiled with
     * and every plugin's `argNames`, without `$` and `__action`, which are the client's own.
     */
    internal val scopeNames: Set<String> =
        (compiledParameters + attributes.flatMap { it.argNames }).filter { it.first().isLetter() && !it.startsWith("__") }.toSet()

    /** The DSL helpers whose first argument is the name of a signal the page declares: those of the attributes whose key is camel-cased. */
    internal val namingHelpers: Set<String> = attributes.filter { it.keyCase == KeyCase.CAMEL }.flatMap { it.kotlin }.toSet()

    /**
     * The DSL calls that take a signal's name, the key, and its expression after it, `dataSignals("name", "...")`: those of
     * the attributes whose key is camel-cased and whose value is an expression.
     */
    internal val signalPairCalls: Set<String> =
        attributes.filter { it.keyCase == KeyCase.CAMEL && it.valueKind == ValueKind.EXPRESSION }.flatMap { it.kotlin }.toSet()

    /** The DSL call of `data-signals`, whose one argument may be an object of signals, and that of `data-computed`. */
    internal val signalsCall: String = attributes.single { it.name == "signals" }.kotlin.single()
    internal val computedCall: String = attributes.single { it.name == "computed" }.kotlin.single()

    /** The DSL calls whose first argument names a signal: alone, `dataBind("name")`, or as the key of a pair. */
    internal val signalNameCalls: Set<String> =
        attributes.filter { it.valueKind == ValueKind.SIGNAL }.flatMap { it.kotlin }.toSet() + signalPairCalls

    /** The attributes whose key is the name of a signal, in which the client camel-cases it. */
    internal val signalKeyAttributes: List<String> = attributes.filter { it.keyCase == KeyCase.CAMEL }.map { it.name }

    /** The backend actions, `@get` and the rest, which send a request. */
    internal val backendActions: List<String> = actions.filter { it.kind == "backend" }.map { it.name }

    /** Every DSL function the analysis looks at, of every kind. */
    internal val allCallSiteNames: Set<String> =
        expressionCallSites.keys + htmlCallSites.keys + scriptCallSites.keys + selectorCallSites.keys

    /** Parse a rendered attribute name such as `data-on:click__once__debounce.500ms` into its parts. */
    public fun parseAttributeName(
        name: String,
        prefix: String,
    ): ParsedAttribute? {
        if (!name.startsWith(prefix)) return null
        val rest = name.substring(prefix.length)
        val parts = rest.split("__")
        val head = parts[0]
        val colon = head.indexOf(':')
        val base = if (colon >= 0) head.substring(0, colon) else head
        val key = if (colon >= 0) head.substring(colon + 1) else null
        val modifiers = ArrayList<ParsedModifier>()
        var offset = prefix.length + head.length
        for (part in parts.drop(1)) {
            offset += 2
            val pieces = part.split(".")
            modifiers += ParsedModifier(text = part, name = pieces[0], args = pieces.drop(1), offset = offset)
            offset += part.length
        }
        return ParsedAttribute(base, key, modifiers, attributesByName[base])
    }

    private fun toField(o: JsonObject): ValueField =
        ValueField(
            FetchOption(o.string("name") ?: "", o.string("type") ?: "", o.string("default") ?: "", o.string("doc") ?: ""),
            ArgumentKind.valueOf((o.string("kind") ?: "any").uppercase()),
            o.array("values")?.strings() ?: emptyList(),
            o.string("otherwise") ?: "",
        )

    private fun toModifier(m: JsonObject): Modifier =
        Modifier(
            name = m.string("name") ?: "",
            type = ModifierType.valueOf((m.string("type") ?: "flag").uppercase()),
            flags = m.array("flags")?.strings() ?: emptyList(),
            values = m.array("values")?.strings() ?: emptyList(),
            min = m.int("min"),
            max = m.int("max"),
            ignoredWith = m.array("ignoredWith")?.strings() ?: emptyList(),
            doc = m.string("doc") ?: "",
            flagDocs = m.obj("flagDocs")?.let { docs -> docs.keys.associateWith { docs.string(it) ?: "" } } ?: emptyMap(),
            suggest = m.array("suggest")?.strings() ?: emptyList(),
        )

    private fun flagged(obj: JsonObject): Map<String, Set<String>> =
        obj
            .filterKeys { !it.startsWith("\$") }
            .mapValues { (_, value) -> flags(value as JsonObject) }

    private fun flags(entry: JsonObject): Set<String> = entry.filterValues { it == JsonBoolean.TRUE }.keys

    private fun callSites(obj: JsonObject?): Map<String, CallSiteSpec> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, CallSiteSpec>()
        for ((name, value) in obj) {
            if (name.startsWith("\$")) continue
            val spec = value as? JsonObject ?: continue
            out[name] =
                CallSiteSpec(
                    arg = spec.int("arg"),
                    named = spec.string("named"),
                    onlyIfStringArgs = spec.boolean("onlyIfStringArgs") ?: false,
                    more = spec.array("more")?.strings() ?: emptyList(),
                    oneValue = spec.boolean("oneValue") ?: false,
                    action = spec.string("action"),
                )
        }
        return out
    }

    @InternalStreamlordApi
    public companion object {
        /** The catalog bundled with this build, for the protocol version the SDK speaks. */
        public val default: Catalog by lazy { load(DatastarProtocol.VERSION) }

        /** The bundled catalog for a Datastar [version]; this build carries one, for [DatastarProtocol.VERSION]. */
        public fun load(version: String): Catalog {
            check(version == CatalogText.VERSION) { "This build carries the catalog for Datastar ${CatalogText.VERSION}, not $version" }
            return parse(CatalogText.JSON)
        }

        /** Read a catalog from its JSON text. */
        public fun parse(json: String): Catalog = Catalog(JsonParser.parseObject(json))

        private val DOM_EVENTS_FILE by lazy { JsonParser.parseObject(CatalogText.DOM_EVENTS) }

        private val DOM_EVENTS: List<DomEvent> by lazy {
            DOM_EVENTS_FILE.array("events")!!.objects().map { DomEvent(it.string("name")!!, it.string("mdn"), it.string("interface")!!) }
        }

        private val BROWSER_GLOBALS: Set<String> by lazy { DOM_EVENTS_FILE.string("globals")!!.split(' ').toSet() }

        private val EVENT_INTERFACES: Map<String, EventInterface> by lazy {
            val all = DOM_EVENTS_FILE.obj("interfaces")!!
            all.keys.associateWith { name ->
                val i = all.obj(name)!!
                EventInterface(
                    name,
                    i.string("extends"),
                    i.array("members")!!.objects().map { EventMember(it.string("name")!!, it.boolean("method")!!, it.string("mdn")) },
                )
            }
        }
    }
}

/** Levenshtein distance, for "did you mean" hints. */
internal fun distance(
    a: String,
    b: String,
): Int {
    val dp = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        var prev = dp[0]
        dp[0] = i
        for (j in 1..b.length) {
            val tmp = dp[j]
            dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = tmp
        }
    }
    return dp[b.length]
}
