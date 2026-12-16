package io.github.markusaugust.streamlord.core.protocol

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.JsonParseException
import io.github.markusaugust.streamlord.core.client.regex
import io.github.markusaugust.streamlord.core.domain.DatastarEvent
import io.github.markusaugust.streamlord.core.domain.ElementNamespace
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.domain.SignalNames
import io.github.markusaugust.streamlord.core.domain.Wire
import io.github.markusaugust.streamlord.core.domain.hashOf
import io.github.markusaugust.streamlord.core.json.JsText
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.core.json.JsonShape
import io.github.markusaugust.streamlord.core.protocol.DatastarProtocol.DataLines
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Reads the text a Datastar stream carried back into [DatastarEvent]s. The inverse of
 * [SseEncoder], and pure in the same way: the same text always yields the same events.
 *
 * This is what lets a test assert on what a handler meant rather than on the bytes it happened
 * to produce. A test that compares the whole response as one string goes red when a patch is
 * reordered or a class changes in the markup, which teaches people to stop writing them.
 *
 * It decodes what Datastar defines and nothing else. An event name the protocol does not know
 * is skipped rather than guessed at, because a stream may legitimately carry events meant for
 * something other than Datastar.
 *
 * [ExecuteScript][io.github.markusaugust.streamlord.core.domain.ExecuteScript] does not come
 * back as itself. The specification defines it as a `patch-elements` carrying a `<script>`, that
 * is what goes on the wire, and that is therefore what returns.
 */
@InternalStreamlordApi
public object SseDecoder {
    /**
     * Every Datastar event in [text], in the order the stream carried them.
     *
     * It reads a stream the way Datastar's client does, so that a test cannot pass on a response
     * the client would not act on. A last message with no blank line after it is not an event,
     * mode and namespace tokens are matched exactly as written, and a signal patch needs its
     * signals. Signals written as a JavaScript object literal of plain values, `{foo: 1, bar: 2}` as
     * the reference writes them, come back as the JSON they stand for, since the client runs what
     * `JSON.parse` refuses; signals that would be computed, `{a: 1 + 1}`, are refused. A flag is `true` when it reads `true` once JavaScript's `trim()` is done with it,
     * and an empty selector or `viewTransitionSelector` is none. An element patch with no
     * elements, or only white space as HTML counts it (tab, line feed, form feed, carriage return
     * and space), in a mode that needs them is what the client makes of it. `outer` or `replace`
     * with a selector takes the target out and leaves that white space, if any, in its place as a
     * text node, so it comes back as a [ElementPatchMode.REMOVE]; `inner` puts the white space in
     * place of the target's children and comes back as itself. `append`, `prepend`, `before` and
     * `after` insert the white space as a text node and change no element, and are no event. So
     * is an `outer` or `replace` without a selector whose elements hold no element, text or a
     * comment alone, since the client takes only the elements from it. Any other character, a
     * no-break space among them, is text the client inserts, and the patch comes back with it.
     *
     * Such a frame that also asks for `useViewTransition` still has the client start a view
     * transition, around a patch that changes no element; it is no event all the same, and only the
     * one that removes the target carries the transition.
     *
     * @throws DatastarEventValidationException if a Datastar frame names a mode or namespace that
     *   does not exist, has no `signals` where it needs them, `signals` that are code rather than
     *   values or JSON that is no object, a selector over more than one data line, which the client
     *   joins and no event holds, or a data line with no space after its key; or if any message, Datastar's or not, finished or not, carries a `retry`
     *   that is not a whole number of milliseconds or an `id` the client could not send back as
     *   `last-event-id`: the client takes both from every message. A malformed frame is a bug in
     *   whatever wrote it, and reporting it is more use than dropping it.
     */
    public fun decode(text: String): List<DatastarEvent> = read(text, check = true).mapNotNull(::event)

    /** One frame, for the caller who knows there is exactly one. */
    public fun decodeOne(text: String): DatastarEvent =
        decode(text).singleOrNull()
            ?: throw DatastarEventValidationException(
                "Expected exactly one Datastar event, found ${decode(text).size}",
            )

    /**
     * The SSE messages in [text], decoded as the grammar defines them and no further.
     *
     * Public because a stream carries more than Datastar's own events: a keep-alive comment, an
     * `id:` for resuming, an event from something else entirely. A caller checking any of those
     * needs the message, not the Datastar meaning of it.
     */
    public fun messages(text: String): List<SseMessage> = read(text, check = false)

    // One parser for a whole text and for a stream still arriving: the reader's.
    private fun read(
        text: String,
        check: Boolean,
    ): List<SseMessage> {
        val reader = SseReader()
        val messages = reader.feed(text)
        return reader.finish(check)?.let { messages + it } ?: messages
    }

    /**
     * The Datastar event one message carries, or `null` when it is not one of Datastar's: a
     * comment, an event name the protocol does not define. For messages that arrive one at a
     * time, from an [SseReader].
     *
     * @throws DatastarEventValidationException as [decode] does: for a Datastar frame the client
     *   would reject, and for any message whose `id` or `retry` is one [decode] rejects.
     */
    public fun event(message: SseMessage): DatastarEvent? {
        checkTaken(message.id, message.retry)
        return toEvent(message)
    }

    /**
     * The `id` and `retry` the client takes from any message, Datastar's or not, held to the rules
     * an event is built with ([Wire.eventId] and [Wire.retry]). An `id` goes back as the
     * `last-event-id` header on a reconnect, which only printable ASCII survives. A `retry` must be
     * a whole number of milliseconds, as the SSE grammar says, from 1 to [Int.MAX_VALUE]: the
     * client ignores text it cannot read as a number and reads some it should not, an empty one as
     * zero among them.
     */
    internal fun checkTaken(
        id: String?,
        retry: String?,
    ) {
        // An empty id is no id, and the one value that rule lets through.
        id?.takeIf { it.isNotEmpty() }?.let(Wire::eventId)
        retry?.let { Wire.retry(parseRetry(it)) }
    }

    private fun toEvent(message: SseMessage): DatastarEvent? {
        // Nothing of a message is judged until its event name says it is Datastar's.
        if (message.event != DatastarProtocol.Events.PATCH_ELEMENTS && message.event != DatastarProtocol.Events.PATCH_SIGNALS) return null
        val args = group(message.data)
        val retry = message.retry?.let(::parseRetry)
        // An empty id is valid SSE and means "no id"; the client drops its last-event-id on an
        // empty `id:` line.
        val id = message.id?.takeIf { it.isNotEmpty() }
        return when (message.event) {
            DatastarProtocol.Events.PATCH_ELEMENTS -> {
                // An empty selector is none to the client, which then patches by id (patchElements.ts:46);
                // an empty view transition selector has it run the transition on the document (:74).
                val selector = oneLine(message.data, DataLines.SELECTOR, args)?.takeIf { it.isNotEmpty() }
                val mode = args[DataLines.MODE]?.let(::mode) ?: ElementPatchMode.DEFAULT
                val elements = args[DataLines.ELEMENTS]
                // The client checks the namespace whatever the elements.
                val namespace = args[DataLines.NAMESPACE]?.let(::namespace) ?: ElementNamespace.DEFAULT
                val useViewTransition = isTrue(args[DataLines.USE_VIEW_TRANSITION])
                // Read only for a view transition (patchElements.ts:78), so without one it is none.
                val viewTransitionSelector =
                    oneLine(message.data, DataLines.VIEW_TRANSITION_SELECTOR, args)?.takeIf { it.isNotEmpty() && useViewTransition }
                // The client patches in nothing where the elements are missing or only white space:
                // that empties the target of an inner patch, and removes that of an outer or replace one.
                // Without a selector, those two take only elements, so text or a comment alone is nothing too.
                val nothing =
                    mode != ElementPatchMode.REMOVE &&
                        mode != ElementPatchMode.INNER &&
                        (Wire.htmlBlank(elements) || (selector == null && !holdsElement(elements!!))) &&
                        !(mode.requiresSelector && selector == null)
                when {
                    nothing && selector != null && (mode == ElementPatchMode.OUTER || mode == ElementPatchMode.REPLACE) -> {
                        PatchElements(
                            selector = selector,
                            mode = ElementPatchMode.REMOVE,
                            useViewTransition = useViewTransition,
                            viewTransitionSelector = viewTransitionSelector,
                            eventId = id,
                            retry = retry,
                        )
                    }

                    nothing -> {
                        null
                    }

                    else -> {
                        PatchElements(
                            elements = if (mode == ElementPatchMode.INNER) elements ?: "" else elements,
                            selector = selector,
                            mode = mode,
                            namespace = namespace,
                            useViewTransition = useViewTransition,
                            viewTransitionSelector = viewTransitionSelector,
                            eventId = id,
                            retry = retry,
                        )
                    }
                }
            }

            DatastarProtocol.Events.PATCH_SIGNALS -> {
                PatchSignals(
                    signals =
                        args[DataLines.SIGNALS]?.let(::signals)
                            ?: throw DatastarEventValidationException("A signal patch carried no signals line; the client rejects it"),
                    onlyIfMissing = isTrue(args[DataLines.ONLY_IF_MISSING]),
                    eventId = id,
                    retry = retry,
                )
            }

            else -> {
                null
            }
        }
    }

    // What opens an element to the HTML parser, outside a comment, which runs to the end when it is
    // not closed; text and comments the client never patches in. The parser also ends a comment at
    // `<!-->`, `<!--->` and `--!>`. A `</body>`, `</head>` or `</html>`
    // anywhere outside an `<svg>` has the client read the text as a whole document and patch that
    // element of the page (patchElements.ts).
    private val START_TAG = regex("<[A-Za-z]")
    private val COMMENT = regex("(?s)<!--(?:-?>|.*?(?:--!?>|$))")
    private val SVG = regex("(?s)<svg(?:\\s[^>]*>|>).*?</svg>", RegexOption.IGNORE_CASE)
    private val DOCUMENT_END = regex("</(?:body|head|html)>")

    private fun holdsElement(elements: String): Boolean =
        DOCUMENT_END.containsMatchIn(elements.replace(SVG, "")) || START_TAG.containsMatchIn(elements.replace(COMMENT, ""))

    // The client runs what JSON.parse refuses as JavaScript (jsStrToObject in utils/text.ts), and the
    // reference writes signals as a data-signals value; an object literal of plain values is that JSON.
    private fun signals(text: String): String {
        if (JsonShape.isObject(text)) return text
        return try {
            JsonParser.parseObjectLiteral(text).toJson()
        } catch (_: JsonParseException) {
            val said =
                Wire.notAnObject(text)?.let { (kind, effect) -> "Signals that are $kind and no JSON object: $effect. The stream sent" }
                    ?: "Signals that are neither JSON nor an object literal of plain values, which Datastar's client runs as JavaScript:"
            throw DatastarEventValidationException("$said $text")
        }
    }

    // The client joins the lines of a key with a line break, where an event holds a selector of one
    // line, so a selector the stream wrote over several is told as the stream wrote it.
    private fun oneLine(
        data: List<String>,
        key: String,
        args: Map<String, String>,
    ): String? {
        val value = args[key] ?: return null
        val lines = data.count { it == key || it.startsWith("$key ") }
        if (lines > 1) {
            throw DatastarEventValidationException(
                "A $key over $lines data lines, which the client joins with a line break: '${value.replace("\n", "\\n")}'. " +
                    "A PatchElements holds a $key of one line; write it on one",
            )
        }
        return value
    }

    // isStringTrue in the client's utils/text.ts, with JavaScript's trim().
    private fun isTrue(value: String?): Boolean = value != null && JsText.trim(value) == "true"

    /**
     * Data lines grouped by their first word and rejoined with newlines, which is how the client
     * reads them: `data: elements <li>a</li>` twice is one two-line value, not two values.
     */
    private fun group(data: List<String>): Map<String, String> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (line in data) {
            val space = line.indexOf(' ')
            // The client would read the key as the line minus its last character (fetch.ts:115-117).
            if (space < 0 && line.isNotEmpty()) {
                throw DatastarEventValidationException("A data line needs a space after its key: '$line'")
            }
            val key = if (space < 0) line else line.substring(0, space)
            // The client gathers the lines in a plain object, where a key Object.prototype already
            // has finds no list to push to and throws (fetch.ts:118); the client then reconnects.
            if (key in SignalNames.PROTOTYPE_NAMES) {
                throw DatastarEventValidationException(
                    "A data line's key '$key' is one Datastar's client fails on: it names a property every object has",
                )
            }
            val value = if (space < 0) "" else line.substring(space + 1)
            groups.getOrPut(key) { ArrayList() } += value
        }
        return groups.mapValues { it.value.joinToString("\n") }
    }

    // Digits only, as the SSE grammar has it, where toLongOrNull also takes a sign. Zero is digits
    // too, but it has the client reconnect at once and again without end.
    private fun parseRetry(value: String): Duration {
        val millis =
            value.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
                ?: throw DatastarEventValidationException("retry must be a whole number of milliseconds, not '$value'")
        if (millis ==
            0L
        ) {
            throw DatastarEventValidationException("retry: 0 has the client reconnect with no wait, and its backoff never grows")
        }
        return millis.milliseconds
    }

    // Exact, where ElementPatchMode.fromWire is forgiving: the client compares these tokens as written.
    private fun mode(wire: String): ElementPatchMode =
        ElementPatchMode.entries.firstOrNull { it.wire == wire }
            ?: throw DatastarEventValidationException("Unknown element patch mode: '$wire'")

    private fun namespace(wire: String): ElementNamespace =
        ElementNamespace.entries.firstOrNull { it.wire == wire }
            ?: throw DatastarEventValidationException("Unknown element namespace: '$wire'")
}

/**
 * One Server-Sent Events message, as the grammar defines it and before any Datastar meaning is
 * read into it.
 *
 * @property event The `event:` field, or `null` when the message carried none.
 * @property id The `id:` field, which the client sends back as `last-event-id` on its next try.
 * @property retry The `retry:` field, as written.
 * @property data Every `data:` line, in order, each without its field name.
 * @property comments Every `:` line, which the client ignores and a proxy sees as traffic.
 *
 * The lists are copied, so the message keeps the lines it was made with.
 */
public class SseMessage(
    public val event: String?,
    public val id: String?,
    public val retry: String?,
    data: List<String>,
    comments: List<String>,
) {
    public val data: List<String> = data.toList()
    public val comments: List<String> = comments.toList()

    override fun equals(other: Any?): Boolean =
        other is SseMessage &&
            event == other.event &&
            id == other.id &&
            retry == other.retry &&
            data == other.data &&
            comments == other.comments

    override fun hashCode(): Int = hashOf(event, id, retry, data, comments)

    override fun toString(): String = "SseMessage(event=$event, id=$id, retry=$retry, data=$data, comments=$comments)"
}
