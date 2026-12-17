package io.github.markusaugust.streamlord.test

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.JsonParseException
import io.github.markusaugust.streamlord.core.domain.DatastarEvent
import io.github.markusaugust.streamlord.core.domain.ElementNamespace
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.ExecuteScript
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.domain.Wire
import io.github.markusaugust.streamlord.core.json.JsonArray
import io.github.markusaugust.streamlord.core.json.JsonBoolean
import io.github.markusaugust.streamlord.core.json.JsonNull
import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.core.json.JsonString
import io.github.markusaugust.streamlord.core.json.JsonValue
import io.github.markusaugust.streamlord.core.json.JsonWriter
import io.github.markusaugust.streamlord.core.json.SignalPatchException
import io.github.markusaugust.streamlord.core.json.mergePatchAsClient
import io.github.markusaugust.streamlord.core.json.toBigDecimalOrNull
import io.github.markusaugust.streamlord.core.protocol.DatastarProtocol
import io.github.markusaugust.streamlord.core.protocol.DatastarProtocol.DataLines
import io.github.markusaugust.streamlord.core.protocol.SseDecoder
import io.github.markusaugust.streamlord.core.protocol.SseEncoder
import io.github.markusaugust.streamlord.core.protocol.SseMessage
import kotlin.reflect.KClass
import kotlin.time.Duration

/**
 * What a Datastar response said, ready to be asserted on.
 *
 * ```kotlin
 * val events = datastarEvents(client.get("/feed").bodyAsText())
 *
 * events.assertPatchElements(selector = "#feed", mode = ElementPatchMode.APPEND)
 * events.assertSignal("heads", 13)
 * ```
 *
 * It is a `List<DatastarEvent>`, so your own framework's assertions work on it unchanged and
 * these are a convenience rather than a cage.
 *
 * **Every assertion here is satisfied by one matching event and ignores the rest.** A test about
 * markup should not go red because a handler started patching a signal as well. When the whole
 * stream is the point, and sometimes it is, [assertExactly] says so out loud.
 *
 * Nothing in this module binds a test framework. A failure is an `AssertionError`, which every
 * runner understands, so kotlin.test, JUnit, Kotest and TestNG all work and none is required.
 */
public class DatastarEvents internal constructor(
    private val events: List<DatastarEvent>,
    /** Every SSE message, Datastar's or not: comments, ids, anything else the stream carried. */
    public val messages: List<SseMessage>,
) : List<DatastarEvent> by events {
    /**
     * The signal store as the browser would hold it once the whole stream has been applied:
     * every [PatchSignals] folded in the way the Datastar client merges one, in order.
     *
     * So a signal patched twice reads as its last value, and one patched to `null` is gone,
     * which is what a test usually means when it asks what a signal ended up as. `onlyIfMissing`
     * is honoured leaf by leaf, as the client honours it: a nested object is still walked, and
     * only the values that are already there are left alone. A `null` inside a stored array, and
     * the empty slot a deleted index leaves, read as `""`, which is what the client hands an expression
     * and sends to the server.
     *
     * @throws AssertionError if a patch carried signals that are not a JSON object.
     */
    public val signals: JsonObject by lazy {
        var store = JsonObject.EMPTY
        for (event in events.filterIsInstance<PatchSignals>()) {
            val patch =
                try {
                    JsonParser.parseObject(event.signals)
                } catch (e: JsonParseException) {
                    fail("A signal patch is not a JSON object (${e.message}): ${event.signals}")
                }
            store = fold(store, patch, event.onlyIfMissing)
        }
        store
    }

    /** The client's merge, with the empty slot limit of the core function turned into the assertion it is here. */
    private fun fold(
        target: JsonObject,
        patch: JsonObject,
        ifMissing: Boolean,
    ): JsonObject =
        try {
            mergePatchAsClient(target, patch, ifMissing)
        } catch (e: SignalPatchException) {
            throw AssertionError(e.message)
        }

    /**
     * One element patch matching every argument given, ignoring the arguments left out.
     *
     * @param selector The `selector` the patch targets.
     * @param mode The patch mode. Remember the default is [ElementPatchMode.OUTER]; a patch sent
     *   without a mode matches `OUTER` here, because that is what the client will do with it.
     * @param elements The markup, compared whole, a line break of any kind being one line break.
     * @param containing A fragment the markup must contain, for the common case where the whole
     *   of it is not the point.
     * @param namespace The namespace; a patch sent without one matches [ElementNamespace.HTML].
     * @param useViewTransition Whether the patch runs in a view transition.
     * @param viewTransitionSelector The element the view transition runs on.
     * @param eventId The SSE `id:` the frame carried.
     * @param retry The SSE `retry:` the frame carried.
     * @return the matching patch, so a test can go on asserting on it with its own tools.
     */
    public fun assertPatchElements(
        selector: String? = null,
        mode: ElementPatchMode? = null,
        elements: String? = null,
        containing: String? = null,
        namespace: ElementNamespace? = null,
        useViewTransition: Boolean? = null,
        viewTransitionSelector: String? = null,
        eventId: String? = null,
        retry: Duration? = null,
    ): PatchElements {
        val wanted = Wanted(selector, mode, elements, containing, namespace, useViewTransition, viewTransitionSelector, eventId, retry)
        return events.filterIsInstance<PatchElements>().firstOrNull(wanted::matches) ?: fail("No element patch with $wanted")
    }

    /**
     * That no element patch matches every argument given, the arguments being those of
     * [assertPatchElements]. With none, that the stream patched no elements at all.
     *
     * An [io.github.markusaugust.streamlord.core.domain.ExecuteScript] goes on the wire as the
     * element patch that appends its `<script>` to `body`, and comes back as one, so a stream that
     * ran a script fails a call with no arguments.
     */
    public fun assertNoPatchElements(
        selector: String? = null,
        mode: ElementPatchMode? = null,
        elements: String? = null,
        containing: String? = null,
        namespace: ElementNamespace? = null,
        useViewTransition: Boolean? = null,
        viewTransitionSelector: String? = null,
        eventId: String? = null,
        retry: Duration? = null,
    ) {
        val wanted = Wanted(selector, mode, elements, containing, namespace, useViewTransition, viewTransitionSelector, eventId, retry)
        val found = events.filterIsInstance<PatchElements>().firstOrNull(wanted::matches)
        if (found != null) fail("Expected no element patch with $wanted, found ${describe(found)}")
    }

    /** What an element patch is asked to be; `null` asks nothing. */
    private class Wanted(
        val selector: String?,
        val mode: ElementPatchMode?,
        val elements: String?,
        val containing: String?,
        val namespace: ElementNamespace?,
        val useViewTransition: Boolean?,
        val viewTransitionSelector: String?,
        val eventId: String?,
        val retry: Duration?,
    ) {
        fun matches(patch: PatchElements): Boolean =
            (selector == null || patch.selector == selector) &&
                (mode == null || patch.mode == mode) &&
                (elements == null || patch.elements?.let(::carried) == carried(elements)) &&
                (containing == null || patch.elements?.let(::carried)?.contains(carried(containing)) == true) &&
                (namespace == null || patch.namespace == namespace) &&
                (useViewTransition == null || patch.useViewTransition == useViewTransition) &&
                (viewTransitionSelector == null || patch.viewTransitionSelector == viewTransitionSelector) &&
                (eventId == null || patch.eventId == eventId) &&
                (retry == null || patch.retry == retry)

        override fun toString(): String =
            listOfNotNull(
                selector?.let { "selector $it" },
                mode?.let { "mode ${it.wire}" },
                elements?.let { "elements exactly $it" },
                containing?.let { "elements containing $it" },
                namespace?.let { "namespace ${it.wire}" },
                useViewTransition?.let { "useViewTransition $it" },
                viewTransitionSelector?.let { "viewTransitionSelector $it" },
                eventId?.let { "event id $it" },
                retry?.let { "retry $it" },
            ).ifEmpty { listOf("any shape") }.joinToString(", ")
    }

    /**
     * One signal patch matching every argument given.
     *
     * To ask what a signal ended up as, rather than that some patch carried it, use
     * [assertSignal]: a stream may set a signal and change it again.
     */
    public fun assertPatchSignals(
        signals: String? = null,
        containing: String? = null,
        onlyIfMissing: Boolean? = null,
    ): PatchSignals {
        val wanted =
            listOfNotNull(
                signals?.let { "signals exactly $it" },
                containing?.let { "signals containing $it" },
                onlyIfMissing?.let { "onlyIfMissing $it" },
            )
        return events.filterIsInstance<PatchSignals>().firstOrNull { patch ->
            (signals == null || carried(patch.signals) == carried(signals)) &&
                (containing == null || carried(patch.signals).contains(carried(containing))) &&
                (onlyIfMissing == null || patch.onlyIfMissing == onlyIfMissing)
        } ?: fail("No signal patch with ${wanted.ifEmpty { listOf("any shape") }.joinToString(", ")}")
    }

    /**
     * The value a signal ended up with once the whole stream was applied.
     *
     * [expected] is compared as JSON, so `13`, `"ash"` and `true` say what they look like, and
     * numbers are compared by value: `13`, `13.0` and `1.3e1` are one number, as they are in the
     * browser. A nested path is reached with dots, `assertSignal("address.city", "Thurn")`, and a
     * value in an array by its index, `assertSignal("tags.0", "ash")`.
     *
     * `null` means the signal is not there, which is all a `null` ever leaves behind: patching a
     * signal to `null` removes it. It is the same question [assertNoSignal] asks. Only a `null`
     * an array holds stays, and is `""` there, as the client reads it: `["a", null]` has a `tags.1`.
     */
    public fun assertSignal(
        name: String,
        expected: Any?,
    ) {
        val actual = path(name)
        val wanted = JsonParser.parse(JsonWriter.write(expected))
        if (wanted is JsonNull) {
            if (actual != null) fail("Signal '$name' is ${actual.toJson()}, expected it not to be set")
            return
        }
        if (actual == null || !same(actual, wanted)) {
            fail("Signal '$name' is ${actual?.toJson() ?: "not set"}, expected ${wanted.toJson()}")
        }
    }

    /** That a signal never arrived at all, or was removed by a later patch. */
    public fun assertNoSignal(name: String) {
        val actual = path(name)
        if (actual != null) fail("Signal '$name' is ${actual.toJson()}, expected it not to be set")
    }

    /** That the stream carried no Datastar events, whatever else it carried. */
    public fun assertNoEvents() {
        if (events.isNotEmpty()) fail("Expected no Datastar events")
    }

    /**
     * That the stream was exactly these events, in this order and no others.
     *
     * The strict counterpart to the rest of this class, for a handler where the number of events
     * is the point: the counter that must send thirty and not thirty-one.
     *
     * Two events are the same when they put the same frame on the wire. So an `ExecuteScript` is
     * the element patch it is sent as, a `retry` of the protocol default is no `retry` at all, and
     * signals are compared as JSON rather than as text.
     */
    public fun assertExactly(vararg expected: DatastarEvent) {
        if (events.map(::frame) != expected.map(::frame)) {
            fail(
                "Expected exactly ${expected.size} ${if (expected.size == 1) "event" else "events"}:\n" +
                    expected.joinToString("\n") { "  " + describe(it) },
            )
        }
    }

    /**
     * That the stream was exactly these kinds of event, in this order and no others, whatever
     * each one carried: `assertEventTypes(PatchElements::class, PatchSignals::class)`.
     *
     * For a test about the shape of a stream, where [assertExactly] would have to spell out every
     * event in full. An [io.github.markusaugust.streamlord.core.domain.ExecuteScript] comes back
     * from the wire as the [PatchElements] it is sent as, so asking for one, or for the sealed
     * [DatastarEvent] itself, which no event is exactly, throws [IllegalArgumentException].
     */
    public fun assertEventTypes(vararg types: KClass<out DatastarEvent>) {
        for (type in types) {
            require(type == PatchElements::class || type == PatchSignals::class) {
                "${type.simpleName} never comes back from the wire; ask for PatchElements or PatchSignals"
            }
        }
        if (events.map { it::class } != types.toList()) {
            if (types.isEmpty()) fail("Expected no Datastar events")
            fail(
                "Expected exactly these event types: ${types.joinToString(", ") { it.simpleName.orEmpty() }}; " +
                    "found ${events.joinToString(", ") { it::class.simpleName.orEmpty() }.ifEmpty { "none" }}",
            )
        }
    }

    /**
     * The value at a dotted path in the folded store, or `null` when nothing is there. No key holds
     * a dot: [PatchSignals] refuses one, since the client could not reach it. A part under an array
     * is its index as JavaScript names one, with no sign and no leading zero.
     */
    private fun path(name: String): JsonValue? =
        name.split('.').fold<String, JsonValue?>(signals) { here, key ->
            when (here) {
                is JsonObject -> here[key]
                is JsonArray -> key.toIntOrNull()?.takeIf { it.toString() == key }?.let(here::getOrNull)
                else -> null
            }
        }

    /** JSON equality with numbers compared by value, so `13` is `13.0`. */
    private fun same(
        a: JsonValue,
        b: JsonValue,
    ): Boolean =
        when {
            a is JsonNumber && b is JsonNumber -> a.toBigDecimalOrNull()?.let { x -> b.toBigDecimalOrNull()?.compareTo(x) == 0 } ?: (a == b)
            a is JsonObject && b is JsonObject -> a.keys == b.keys && a.all { (key, value) -> same(value, b.getValue(key)) }
            a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
            else -> a == b
        }

    /** The frame an event puts on the wire, with its signals in one spelling. */
    private fun frame(event: DatastarEvent): String =
        SseEncoder.encode(
            if (event is PatchSignals) {
                PatchSignals(
                    runCatching { JsonParser.parse(event.signals).toJson() }.getOrDefault(event.signals),
                    event.onlyIfMissing,
                    event.eventId,
                    event.retry,
                )
            } else {
                event
            },
        )

    /** Every failure prints the stream, because the first question is always what it did send. */
    private fun fail(what: String): Nothing = throw AssertionError(withStream(what))

    /** [what], then what the stream carried, as every failure here prints it. */
    internal fun withStream(what: String): String =
        buildString {
            append(what)
            append(".\n\nThe stream carried ")
            if (events.isEmpty()) {
                append("no Datastar events")
                if (messages.isNotEmpty()) append(" and ${messages.size} other message(s)")
                append(".")
            } else {
                append("${events.size} ${if (events.size == 1) "event" else "events"}:\n")
                events.forEach { append("  ").append(describe(it)).append('\n') }
            }
        }

    private fun describe(event: DatastarEvent): String = SseEncoder.encode(event).trimEnd().replace("\n", " | ")

    override fun toString(): String = events.joinToString("\n") { describe(it) }

    /** Equal to any list of the same events in the same order, as a list is; [messages] are not compared. */
    override fun equals(other: Any?): Boolean = other is List<*> && events == other

    override fun hashCode(): Int = events.hashCode()
}

/**
 * [text] with each line break as a stream carries it: an event's lines are its data lines, so CRLF
 * and CR arrive as LF. An answer that is no stream keeps its body as sent, and is read alike.
 */
private fun carried(text: String): String = Wire.lines(text).joinToString("\n")

/**
 * Read a Datastar response body back into the events it carried.
 *
 * Give it whatever your test host hands you: `client.get("/feed").bodyAsText()` on Ktor,
 * `response.contentAsString` on Spring's `MockHttpServletResponse`. For an answer that is no
 * stream, hand over its headers as well, to the other `datastarEvents`.
 */
public fun datastarEvents(wire: String): DatastarEvents = DatastarEvents(SseDecoder.decode(wire), SseDecoder.messages(wire))

/**
 * Read any Datastar answer back into the events it carried, a stream or one that is no stream, by
 * its content type, as Datastar's client reads it. [header] looks a response header up by its
 * name, without regard to case: `response.headers::get` on Ktor, `response::getHeader` on Spring's
 * `MockHttpServletResponse`.
 *
 * ```kotlin
 * val response = client.get("/search")
 * datastarEvents(response.bodyAsText(), response.headers::get).assertPatchElements(selector = "#results")
 * ```
 *
 * `text/html` is one element patch, with the selector, mode, namespace and view transition the
 * `datastar-*` headers give it, `application/json` one signal patch, with `datastar-only-if-missing`,
 * and `text/javascript` the `<script>` the client appends to the head, with the attributes of
 * `datastar-script-attributes`, which comes back as the element patch that does that, as a script
 * on a stream comes back as the one that appends it to the body. The client finds each type
 * anywhere in the `Content-Type`, in the case written there, and reads any other answer as a
 * stream, as [datastarEvents] of the body does; a header with no value is no option. It acts on a
 * `200` alone, which is the test's to check.
 *
 * @throws io.github.markusaugust.streamlord.core.DatastarEventValidationException for an answer the
 *   client would reject, as [datastarEvents] of a stream does.
 */
public fun datastarEvents(
    body: String,
    header: (name: String) -> String?,
): DatastarEvents {
    val type = header("Content-Type").orEmpty()

    // The data lines a stream would carry for what the headers say, as the client gathers them.
    fun answer(
        event: String,
        content: String,
        vararg options: Pair<String, String>,
    ): DatastarEvents {
        val data = options.mapNotNull { (line, name) -> header(name)?.takeIf { it.isNotEmpty() }?.let { "$line $it" } } + "$content $body"
        return DatastarEvents(listOfNotNull(SseDecoder.event(SseMessage(event, null, null, data, emptyList()))), emptyList())
    }
    return when {
        "text/html" in type -> {
            answer(
                DatastarProtocol.Events.PATCH_ELEMENTS,
                DataLines.ELEMENTS,
                DataLines.SELECTOR to DatastarProtocol.Headers.SELECTOR,
                DataLines.MODE to DatastarProtocol.Headers.MODE,
                DataLines.NAMESPACE to DatastarProtocol.Headers.NAMESPACE,
                DataLines.USE_VIEW_TRANSITION to DatastarProtocol.Headers.USE_VIEW_TRANSITION,
                DataLines.VIEW_TRANSITION_SELECTOR to DatastarProtocol.Headers.VIEW_TRANSITION_SELECTOR,
            )
        }

        "application/json" in type -> {
            answer(
                DatastarProtocol.Events.PATCH_SIGNALS,
                DataLines.SIGNALS,
                DataLines.ONLY_IF_MISSING to DatastarProtocol.Headers.ONLY_IF_MISSING,
            )
        }

        "text/javascript" in type -> {
            val header = header(DatastarProtocol.Headers.SCRIPT_ATTRIBUTES)?.takeIf { it.isNotEmpty() }
            // The client runs nothing for a script of white space alone, and nothing at all when its header throws.
            if (body.isBlank()) return DatastarEvents(emptyList(), emptyList())
            val script = ExecuteScript(body, autoRemove = false, attributes = header?.let(::scriptAttributes).orEmpty())
            DatastarEvents(listOf(PatchElements(script.scriptTag, selector = "head", mode = ElementPatchMode.APPEND)), emptyList())
        }

        else -> {
            datastarEvents(body)
        }
    }
}

/**
 * The attributes the client sets on a script from [header]: each entry `Object.entries` finds in
 * what `JSON.parse` gives, a name in ASCII lower case, as `setAttribute` makes it on an HTML element, and a value
 * made the string JavaScript's `String()` makes of it. A number or a boolean has none; anything
 * else throws in the client, and the script is not run.
 */
private fun scriptAttributes(header: String): Map<String, String> {
    fun refused(): Nothing =
        throw DatastarEventValidationException("datastar-script-attributes throws in the client, which runs no script: $header")
    val parsed =
        try {
            JsonParser.parse(header)
        } catch (_: JsonParseException) {
            refused()
        }
    return when (parsed) {
        is JsonObject -> {
            parsed.entries.associate { (name, value) ->
                name.map { if (it in 'A'..'Z') it + 32 else it }.joinToString("") to
                    jsString(value)
            }
        }

        is JsonNumber, is JsonBoolean -> {
            emptyMap()
        }

        is JsonArray -> {
            if (parsed.isEmpty()) emptyMap() else refused()
        }

        is JsonString -> {
            if (parsed.value.isEmpty()) emptyMap() else refused()
        }

        is JsonNull -> {
            refused()
        }
    }
}

/** What JavaScript's `String()` makes of [value]: an array joined by commas, with null as nothing, an object `[object Object]`. */
private fun jsString(value: JsonValue): String =
    when (value) {
        is JsonString -> value.value
        is JsonNumber -> jsNumber(value.toDouble())
        is JsonBoolean -> value.value.toString()
        is JsonNull -> "null"
        is JsonArray -> value.joinToString(",") { if (it is JsonNull) "" else jsString(it) }
        is JsonObject -> "[object Object]"
    }

/** A number as JavaScript writes it, in the shortest digits that read back as it: `1.5`, `100`, `1e-7`, `1e+21`. */
private fun jsNumber(d: Double): String {
    val size = kotlin.math.abs(d)
    if (d == 0.0 || (size >= 1e-6 && size < 1e21)) {
        return java.math
            .BigDecimal(d.toString())
            .stripTrailingZeros()
            .toPlainString()
    }
    val (mantissa, exponent) = d.toString().split('E')
    return mantissa.removeSuffix(".0") + "e" + (if (exponent.startsWith('-')) "" else "+") + exponent
}
