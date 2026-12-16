package io.github.markusaugust.streamlord.core.domain

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.client.hex
import io.github.markusaugust.streamlord.core.json.JsonWriter
import io.github.markusaugust.streamlord.core.protocol.DatastarProtocol
import org.intellij.lang.annotations.Language

/**
 * A plain, non-streaming HTTP response the Datastar client (1.0.2+) understands without SSE.
 *
 * When a fetch action receives `text/html`, `application/json` or `text/javascript` instead of
 * an event stream, the client turns the body into a single patch and reads its options from
 * `datastar-*` response headers. This is the cheapest possible reply for a one-shot request:
 * no stream, no framing, one body.
 *
 * Adapters translate a [DatastarResponse] into the framework's response type. A response is a
 * value like an event: checked when it is made, a map given to it copied, and equal to another
 * when every field is.
 */
public sealed interface DatastarResponse {
    /** Full `Content-Type` value: `text/html` and `text/javascript` with `charset=utf-8`, `application/json` without. */
    public val contentType: String

    /** The response body. */
    public val body: String

    /** Datastar option headers to set on the response. */
    public val headers: Map<String, String>
}

/**
 * A `text/html` body patched as elements. Mirrors [PatchElements].
 *
 * @property viewTransitionSelector CSS selector of the element to run the view transition on, the
 *   document when `null`. Sent only with [useViewTransition], as in [PatchElements].
 */
public class ElementsResponse(
    public val elements: String,
    public val selector: String? = null,
    public val mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    public val namespace: ElementNamespace = ElementNamespace.DEFAULT,
    public val useViewTransition: Boolean = false,
    public val viewTransitionSelector: String? = null,
) : DatastarResponse {
    init {
        selector?.let { Wire.selector(it) }
        viewTransitionSelector?.let { Wire.selector(it, "viewTransitionSelector") }
        listOfNotNull(selector, viewTransitionSelector).forEach(Wire::headerSelector)
        if (selector == null) EventRules.modeWithoutSelector(mode)?.let { throw DatastarEventValidationException(it) }
        EventRules.elements(elements, mode, selector, namespace, response = true)?.let { throw DatastarEventValidationException(it) }
    }

    override val contentType: String get() = DatastarProtocol.CONTENT_TYPE_HTML
    override val body: String get() = Wire.loneSurrogatesReplaced(elements)
    override val headers: Map<String, String>
        get() =
            buildMap {
                selector?.let { put(DatastarProtocol.Headers.SELECTOR, it) }
                if (mode != ElementPatchMode.DEFAULT) put(DatastarProtocol.Headers.MODE, mode.wire)
                if (namespace != ElementNamespace.DEFAULT) put(DatastarProtocol.Headers.NAMESPACE, namespace.wire)
                if (useViewTransition) {
                    put(DatastarProtocol.Headers.USE_VIEW_TRANSITION, "true")
                    viewTransitionSelector?.let { put(DatastarProtocol.Headers.VIEW_TRANSITION_SELECTOR, it) }
                }
            }

    override fun equals(other: Any?): Boolean =
        other is ElementsResponse &&
            elements == other.elements &&
            selector == other.selector &&
            mode == other.mode &&
            namespace == other.namespace &&
            useViewTransition == other.useViewTransition &&
            viewTransitionSelector == other.viewTransitionSelector

    override fun hashCode(): Int = hashOf(elements, selector, mode, namespace, useViewTransition, viewTransitionSelector)

    override fun toString(): String =
        "ElementsResponse(elements=$elements, selector=$selector, mode=$mode, namespace=$namespace, " +
            "useViewTransition=$useViewTransition, viewTransitionSelector=$viewTransitionSelector)"
}

/** An `application/json` body patched as signals. Mirrors [PatchSignals]. */
public class SignalsResponse(
    @Language("JSON") public val signals: String,
    public val onlyIfMissing: Boolean = false,
) : DatastarResponse {
    init {
        Wire.signals(signals)
    }

    override val contentType: String get() = DatastarProtocol.CONTENT_TYPE_JSON
    override val body: String get() = Wire.loneSurrogatesEscaped(signals)
    override val headers: Map<String, String>
        get() = if (onlyIfMissing) mapOf(DatastarProtocol.Headers.ONLY_IF_MISSING to "true") else emptyMap()

    override fun equals(other: Any?): Boolean = other is SignalsResponse && signals == other.signals && onlyIfMissing == other.onlyIfMissing

    override fun hashCode(): Int = hashOf(signals, onlyIfMissing)

    override fun toString(): String = "SignalsResponse(signals=$signals, onlyIfMissing=$onlyIfMissing)"
}

/**
 * A `text/javascript` body executed in the browser. Mirrors [ExecuteScript], also in that a
 * surrogate without its other half, in the script or an attribute, reaches the client as U+FFFD,
 * as it does in the `<script>` element a stream sends: UTF-8 has no bytes for it.
 */
public class ScriptResponse(
    @Language("JavaScript") public val script: String,
    attributes: Map<String, String> = emptyMap(),
) : DatastarResponse {
    public val attributes: Map<String, String> = attributes.toMap()

    init {
        EventRules.script(script)?.let { throw DatastarEventValidationException(it) }
        // `this.`: the parameter of that name is the caller's own, and what is checked must be the copy that is sent.
        for ((name, value) in this.attributes) {
            (EventRules.scriptAttributeName(name, autoRemove = false) ?: EventRules.scriptAttributeValue(value))?.let {
                throw DatastarEventValidationException(it)
            }
        }
    }

    override val contentType: String get() = DatastarProtocol.CONTENT_TYPE_JAVASCRIPT
    override val body: String get() = Wire.loneSurrogatesReplaced(script)
    override val headers: Map<String, String>
        get() =
            if (attributes.isEmpty()) {
                emptyMap()
            } else {
                // As \u escapes: the header reaches the client as Latin-1, and JSON.parse restores them.
                mapOf(
                    DatastarProtocol.Headers.SCRIPT_ATTRIBUTES to
                        asciiOnly(JsonWriter.write(attributes.mapValues { Wire.loneSurrogatesReplaced(it.value) })),
                )
            }

    override fun equals(other: Any?): Boolean = other is ScriptResponse && script == other.script && attributes == other.attributes

    override fun hashCode(): Int = hashOf(script, attributes)

    override fun toString(): String = "ScriptResponse(script=$script, attributes=$attributes)"
}

/** JSON text with every character past printable ASCII written as a `\u` escape, which only a string can hold. */
private fun asciiOnly(json: String): String =
    buildString(json.length) {
        for (c in json) if (c in ' '..'~') append(c) else append("\\u").append(hex(c.code, 4))
    }
