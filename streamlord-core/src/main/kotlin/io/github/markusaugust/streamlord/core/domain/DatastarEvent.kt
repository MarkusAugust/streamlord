package io.github.markusaugust.streamlord.core.domain

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.client.asciiLowercase
import io.github.markusaugust.streamlord.core.client.regex
import io.github.markusaugust.streamlord.core.json.JsonWriter
import io.github.markusaugust.streamlord.core.protocol.DatastarAttributes
import org.intellij.lang.annotations.Language
import kotlin.time.Duration

/**
 * An event bound for the browser over the Datastar SSE protocol (v1.0.5).
 *
 * The protocol itself knows only two rites, `datastar-patch-elements` and
 * `datastar-patch-signals`. Streamlord models a third, [ExecuteScript], because the SDK
 * specification defines it as sugar over the first and every developer wants it. Older
 * incantations such as `merge-fragments`, `remove-fragments`, `merge-signals` and
 * `remove-signals` belong to Datastar 0.x and are gone: removal is a [PatchElements] with
 * [ElementPatchMode.REMOVE], and a signal is removed by patching it to `null`.
 *
 * Every event is an immutable value. Validation happens at construction, so an event that
 * exists can always be written to the wire, and a map given to one is copied, so a change to it
 * afterwards reaches neither the event nor the wire. Two events are equal when every field is.
 */
public sealed interface DatastarEvent {
    /**
     * Optional SSE `id:` line. Datastar's client sends the last one it read as `last-event-id` when
     * the same action reconnects, never on a new action. It reads the id before the data, so a
     * frame cut off partway is skipped on resume.
     */
    public val eventId: String?

    /**
     * Optional SSE `retry:` line, a whole number of milliseconds from 1 to [Int.MAX_VALUE]: how
     * long the client waits before it reconnects. It holds for the rest of the action, across reconnects too, until a
     * later frame sets another. `null` leaves the client's current interval in place, which is
     * the action's `retryInterval` (1000 ms unless set) until a frame has changed it. 1000 ms is
     * never written, as the SDK specification has it, so a stream that has changed the interval
     * goes back with 999 or 1001 ms. `retryMaxCount` counts every reconnect of the action, one that
     * reached a 200 too, and `retryMaxWait` caps the backoff after the first wait, not this value.
     */
    public val retry: Duration?
}

/**
 * Patch one or more complete HTML elements into the DOM.
 *
 * Datastar demands *elements*, not fragments: each top-level node must be a complete element,
 * and when no [selector] is given each of them must carry an `id` so the client can find its
 * counterpart: one without it skips, with only a console warning. `Streamlord(guardElements = true)`
 * refuses such a patch; the event itself takes it, since the SDK specification's own tests send one.
 *
 * @property elements The HTML to patch. May be `null` only when [mode] is [ElementPatchMode.REMOVE],
 *   and only white space as HTML counts it (tab, line feed, form feed, carriage return, space)
 *   only for [ElementPatchMode.INNER], where it empties the target. An `outer` or `replace`
 *   without a [selector] takes only elements, so there anything Kotlin's `isBlank()` counts as
 *   blank is refused too, a no-break space and U+3000 among them; with a selector, and in the
 *   other modes, the client inserts those as text, and they are taken.
 * @property selector CSS selector for the target. Required for every mode except OUTER and REPLACE.
 * @property mode How the elements are driven into the DOM. Defaults to OUTER (morph).
 * @property namespace The namespace of the new elements. Defaults to HTML. In [ElementNamespace.SVG]
 *   and [ElementNamespace.MATHML] the client parses the markup inside an `<svg>` or a `<math>`, so an
 *   HTML element there, which closes it, is refused, outside a `<foreignObject>` or the like; in HTML
 *   an SVG or MathML element outside its own root, such as a bare `<circle>`, is refused, since the
 *   browser would make it an HTML element that draws nothing.
 * @property useViewTransition Wrap the patch in the View Transitions API.
 * @property viewTransitionSelector CSS selector of the element to run the view transition on, the
 *   document when `null`. Sent only with [useViewTransition], since the client reads it for nothing
 *   else, so `useViewTransition = animate` can name the element whatever `animate` is.
 */
public class PatchElements(
    public val elements: String? = null,
    public val selector: String? = null,
    public val mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    public val namespace: ElementNamespace = ElementNamespace.DEFAULT,
    public val useViewTransition: Boolean = false,
    public val viewTransitionSelector: String? = null,
    override val eventId: String? = null,
    override val retry: Duration? = null,
) : DatastarEvent {
    init {
        validateCommon(eventId, retry)
        selector?.let { Wire.selector(it) }
        viewTransitionSelector?.let { Wire.selector(it, "viewTransitionSelector") }
        if (selector == null) EventRules.modeWithoutSelector(mode)?.let { throw DatastarEventValidationException(it) }
        EventRules.elements(elements, mode, selector, namespace, response = false)?.let { throw DatastarEventValidationException(it) }
    }

    override fun equals(other: Any?): Boolean =
        other is PatchElements &&
            elements == other.elements &&
            selector == other.selector &&
            mode == other.mode &&
            namespace == other.namespace &&
            useViewTransition == other.useViewTransition &&
            viewTransitionSelector == other.viewTransitionSelector &&
            eventId == other.eventId &&
            retry == other.retry

    override fun hashCode(): Int = hashOf(elements, selector, mode, namespace, useViewTransition, viewTransitionSelector, eventId, retry)

    override fun toString(): String =
        "PatchElements(elements=$elements, selector=$selector, mode=$mode, namespace=$namespace, " +
            "useViewTransition=$useViewTransition, viewTransitionSelector=$viewTransitionSelector, eventId=$eventId, retry=$retry)"

    public companion object {
        /** A patch that removes every element matching [selector]. */
        public fun remove(
            selector: String,
            useViewTransition: Boolean = false,
            viewTransitionSelector: String? = null,
            eventId: String? = null,
            retry: Duration? = null,
        ): PatchElements =
            PatchElements(
                selector = selector,
                mode = ElementPatchMode.REMOVE,
                useViewTransition = useViewTransition,
                viewTransitionSelector = viewTransitionSelector,
                eventId = eventId,
                retry = retry,
            )
    }
}

/**
 * Patch signals into the browser's signal store using RFC 7386 JSON Merge Patch semantics:
 * a key with a value is set, a key set to `null` is removed, nested objects merge recursively.
 *
 * @property signals A JSON object as text. Use a codec or the built-in
 *   [io.github.markusaugust.streamlord.core.json.JsonWriter] to produce it. Anything else
 *   throws [io.github.markusaugust.streamlord.core.DatastarEventValidationException]: Datastar's
 *   client runs signals that are not JSON as JavaScript. A key the client cannot hold, at any
 *   depth, throws the same: `__proto__`, a property of `Object.prototype` with an object under
 *   it, or one holding `.` ([SignalNames]).
 * @property onlyIfMissing Only set signals that do not already exist on the client.
 */
public class PatchSignals(
    @Language("JSON") public val signals: String,
    public val onlyIfMissing: Boolean = false,
    override val eventId: String? = null,
    override val retry: Duration? = null,
) : DatastarEvent {
    init {
        validateCommon(eventId, retry)
        Wire.signals(signals)
    }

    override fun equals(other: Any?): Boolean =
        other is PatchSignals &&
            signals == other.signals &&
            onlyIfMissing == other.onlyIfMissing &&
            eventId == other.eventId &&
            retry == other.retry

    override fun hashCode(): Int = hashOf(signals, onlyIfMissing, eventId, retry)

    override fun toString(): String = "PatchSignals(signals=$signals, onlyIfMissing=$onlyIfMissing, eventId=$eventId, retry=$retry)"

    public companion object {
        /**
         * A patch that removes signals by name, as `removeSignals` on a stream sends it, for code
         * that builds the events itself, as a `Flow` of them does. A dotted name removes a nested
         * signal, and a name under another one being removed is left out. A name with a hyphen is
         * refused; remove such a key with the JSON form, `PatchSignals("""{"form": {"first-name": null}}""")`.
         */
        public fun remove(
            vararg names: String,
            eventId: String? = null,
            retry: Duration? = null,
        ): PatchSignals =
            PatchSignals(
                JsonWriter.write(SignalNames.nested(removedNames(names.asList()).map { it to null })),
                eventId = eventId,
                retry = retry,
            )
    }
}

/**
 * Execute JavaScript in the browser. On the wire this is a [PatchElements] that appends a
 * `<script>` element to `body`, exactly as the Datastar SDK specification prescribes.
 *
 * @property script One or more lines of JavaScript. `</script` inside it is neutralised.
 * @property autoRemove Add `data-effect="el.remove()"` so the script tag vanishes after it runs. The
 *   attribute follows [io.github.markusaugust.streamlord.core.protocol.DatastarAttributes.prefix], so the
 *   aliased bundle gets `data-star-effect`.
 * @property attributes Extra attributes for the script tag, such as `type`. Under CSP mode
 *   Datastar re-creates every script it patches in and sets the nonce itself, from the one the
 *   page was loaded with, so a nonce passed here is overwritten. With CSP mode off the client
 *   copies the script's attributes as the page then holds them, and under a policy sent as a
 *   header the browser has already emptied a nonce attribute by then (HTML's nonce hiding), so
 *   the copy carries none; only a policy from a `<meta>` tag leaves it. Use CSP mode. Not the
 *   effect attribute while [autoRemove] is on: the browser keeps the first of two, yours, and
 *   the removal would be lost.
 */
public class ExecuteScript(
    @Language("JavaScript") public val script: String,
    public val autoRemove: Boolean = true,
    attributes: Map<String, String> = emptyMap(),
    override val eventId: String? = null,
    override val retry: Duration? = null,
) : DatastarEvent {
    public val attributes: Map<String, String> = attributes.toMap()

    init {
        validateCommon(eventId, retry)
        EventRules.script(script)?.let { throw DatastarEventValidationException(it) }
        // `this.`: the parameter of that name is the caller's own, and what is checked must be the copy that is sent.
        for (name in this.attributes.keys) {
            EventRules.scriptAttributeName(name, autoRemove)?.let { throw DatastarEventValidationException(it) }
        }
    }

    /** The script element exactly as it is sent to the browser. */
    @InternalStreamlordApi
    public val scriptTag: String
        get() =
            buildString {
                append("<script")
                for ((name, value) in attributes) {
                    append(' ')
                        .append(name)
                        .append("=\"")
                        .append(Wire.escapeAttribute(value))
                        .append('"')
                }
                if (autoRemove) append(' ').append(DatastarAttributes.name("effect")).append("=\"el.remove()\"")
                append('>')
                append(Wire.escapeScriptBody(script))
                append("</script>")
            }

    override fun equals(other: Any?): Boolean =
        other is ExecuteScript &&
            script == other.script &&
            autoRemove == other.autoRemove &&
            attributes == other.attributes &&
            eventId == other.eventId &&
            retry == other.retry

    override fun hashCode(): Int = hashOf(script, autoRemove, attributes, eventId, retry)

    override fun toString(): String =
        "ExecuteScript(script=$script, autoRemove=$autoRemove, attributes=$attributes, eventId=$eventId, retry=$retry)"

    public companion object {
        /**
         * Send the browser to another page, as `redirect` on a stream does, for code that builds the
         * events itself. The URL is quoted, and the navigation runs from a `setTimeout`, as the
         * official SDKs do, so the script element is applied and removed before the page unloads.
         *
         * @throws DatastarEventValidationException for a URL with a scheme that does more than navigate, such
         *   as `javascript:`: only a relative URL or an `http`, `https`, `mailto` or `tel` one is followed.
         */
        public fun redirect(url: String): ExecuteScript {
            if (!safeUrl(url)) {
                throw DatastarEventValidationException("redirect follows a relative URL or an http, https, mailto or tel one, not '$url'")
            }
            return ExecuteScript("setTimeout(() => { window.location.href = ${JsonWriter.writeString(url)} })")
        }

        /** Put [url] in the address bar in place of the current history entry, as `replaceUrl` on a stream does. */
        public fun replaceUrl(url: String): ExecuteScript =
            ExecuteScript("window.history.replaceState(window.history.state, '', ${JsonWriter.writeString(url)})")

        /** Put [url] in the address bar as a new history entry, as `pushUrl` on a stream does. */
        public fun pushUrl(url: String): ExecuteScript = ExecuteScript("window.history.pushState(null, '', ${JsonWriter.writeString(url)})")
    }

    /** The wire-level event this script becomes. */
    internal fun toPatchElements(): PatchElements =
        PatchElements(
            elements = scriptTag,
            selector = "body",
            mode = ElementPatchMode.APPEND,
            eventId = eventId,
            retry = retry,
        )
}

private fun validateCommon(
    eventId: String?,
    retry: Duration?,
) {
    eventId?.let(Wire::eventId)
    retry?.let(Wire::retry)
}

/** The same event with [id] as its SSE `id:`, or none when it is `null`. */
internal fun DatastarEvent.withEventId(id: String?): DatastarEvent =
    when (this) {
        is PatchElements -> PatchElements(elements, selector, mode, namespace, useViewTransition, viewTransitionSelector, id, retry)
        is PatchSignals -> PatchSignals(signals, onlyIfMissing, id, retry)
        is ExecuteScript -> ExecuteScript(script, autoRemove, attributes, id, retry)
    }

/** The hash a data class gives its fields, for the values that are written out as plain classes. */
internal fun hashOf(vararg fields: Any?): Int = fields.fold(0) { hash, field -> 31 * hash + field.hashCode() }

/** The names a removal of [names] removes: each once, and none under another name it removes. */
internal fun removedNames(names: List<String>): List<String> = names.distinct().filter { name -> names.none { name.startsWith("$it.") } }

private val SCHEME = regex("^([A-Za-z][A-Za-z0-9+.-]*):")
private val SAFE_SCHEMES = setOf("http", "https", "mailto", "tel")

/**
 * Whether a URL is relative or carries a scheme that only navigates. Read the way a browser
 * reads it: tabs and line breaks are dropped wherever they are and leading control characters
 * and spaces are skipped, which is how `java\tscript:` gets past a naive check.
 */
internal fun safeUrl(url: String): Boolean {
    val read = url.filterNot { it == '\t' || it == '\n' || it == '\r' }.trimStart { it <= ' ' }
    val scheme = SCHEME.find(read)?.groupValues?.get(1) ?: return true
    return scheme.asciiLowercase() in SAFE_SCHEMES
}
