package io.github.markusaugust.streamlord.core.domain

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.JsonParseException
import io.github.markusaugust.streamlord.core.client.hex
import io.github.markusaugust.streamlord.core.client.isHtmlSpace
import io.github.markusaugust.streamlord.core.client.regex
import io.github.markusaugust.streamlord.core.json.JsonArray
import io.github.markusaugust.streamlord.core.json.JsonBoolean
import io.github.markusaugust.streamlord.core.json.JsonNull
import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.core.json.JsonShape
import io.github.markusaugust.streamlord.core.json.JsonString
import io.github.markusaugust.streamlord.core.json.pastSafeInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Guards at the gate of the wire format.
 *
 * Server-Sent Events are line-oriented. A value that smuggles a line break into a single-line
 * field (`selector`, `id`, a header) could forge extra data lines and make the client patch
 * elements nobody asked for. Everything that becomes a single wire line passes through here.
 */
@InternalStreamlordApi
public object Wire {
    private val LINE_BREAKS = regex("\r\n|\r|\n")
    private val ATTRIBUTE_NAME = regex("[A-Za-z_:][A-Za-z0-9_:.-]*")

    // The end tag that closes the element early, in any case, and the three Datastar's client takes
    // for a whole document, which drops the script or appends a second html element: those it
    // tests in lower case only (patchElements.ts), so `</BODY>` is left as written.
    private val END_TAGS = regex("</(?:[sS][cC][rR][iI][pP][tT]|body|head|html)")

    // After <!--, a <script that a name boundary follows sends the tokenizer into a state where
    // </script> no longer ends the element.
    private val OPEN_SCRIPT = regex("<([sS])(?=[cC][rR][iI][pP][tT][\\t\\n\\u000C\\r />])")

    /**
     * [json] with each surrogate that lacks its other half written as a `\uXXXX` escape, which is
     * how the built-in writer and `JSON.stringify` keep one: UTF-8 cannot carry it, and the bytes
     * would otherwise read `?`. In valid JSON such a surrogate can only stand inside a string.
     */
    internal fun loneSurrogatesEscaped(json: String): String = mapLoneSurrogates(json) { "\\u" + hex(it.code, 4) }

    /**
     * [html] with each surrogate that lacks its other half as U+FFFD, the replacement character the
     * browser itself puts in its place: no byte and no character reference brings one into HTML.
     */
    internal fun loneSurrogatesReplaced(html: String): String = mapLoneSurrogates(html) { "\uFFFD" }

    private inline fun mapLoneSurrogates(
        text: String,
        replacement: (Char) -> String,
    ): String {
        val first = text.indices.firstOrNull { isLone(text, it) } ?: return text
        val out = StringBuilder(text.length + 8).append(text, 0, first)
        for (i in first until text.length) {
            if (isLone(text, i)) out.append(replacement(text[i])) else out.append(text[i])
        }
        return out.toString()
    }

    private fun isLone(
        text: String,
        i: Int,
    ): Boolean {
        val c = text[i]
        return when {
            c.isHighSurrogate() -> text.getOrNull(i + 1)?.isLowSurrogate() != true
            c.isLowSurrogate() -> text.getOrNull(i - 1)?.isHighSurrogate() != true
            else -> false
        }
    }

    /**
     * Whether [html] is missing or only white space as HTML counts it: tab, line feed, form feed,
     * carriage return and space, which the browser shows as nothing between elements. Any other
     * character is text it shows, a no-break space, U+3000 and U+001C among them, which Kotlin's
     * `isBlank()` counts as blank, and JavaScript's `trim()` too for the first two.
     */
    internal fun htmlBlank(html: String?): Boolean = html == null || html.all { it.isHtmlSpace() }

    /**
     * Whether [html] gives the client nothing to patch in [mode]: [htmlBlank], or, for an `outer`
     * or `replace` without a selector, blank as Kotlin's `isBlank()` has it. That patch takes only
     * the elements from what it is sent, so a no-break space or U+3000 there changes nothing.
     */
    internal fun noElements(
        html: String?,
        mode: ElementPatchMode,
        selector: String?,
    ): Boolean =
        if (selector == null && (mode == ElementPatchMode.OUTER || mode == ElementPatchMode.REPLACE)) {
            html.isNullOrBlank()
        } else {
            htmlBlank(html)
        }

    /** Split text into lines on `\r\n`, `\r` or `\n`, exactly as the SSE grammar does. */
    public fun lines(text: String): List<String> = text.split(LINE_BREAKS)

    /** Reject values that cannot live on a single SSE line or HTTP header. */
    public fun singleLine(
        value: String,
        field: String,
    ): String {
        for (ch in value) {
            if (ch == '\n' || ch == '\r' || ch == '\u0000') {
                throw DatastarEventValidationException("$field must not contain line breaks or NUL characters")
            }
        }
        return value
    }

    /**
     * Reject signals that are not one JSON object. Datastar's client reads signals with
     * `JSON.parse` and, when that fails, runs the text as JavaScript, so text that is not JSON is
     * code in the browser; an array or a string would arrive as an object keyed `0`, `1` and on.
     * A key the client cannot hold, at any depth, is rejected too; see [SignalNames]. So is an
     * integer past 2^53, which a codec writes from a `Long` and `JSON.parse` rounds.
     */
    internal fun signals(value: String): String {
        var refused: String? = null
        val shaped =
            JsonShape.isObject(value, { if (refused == null) refused = pastSafeInteger(it) }) { key, objectUnder ->
                if (refused == null) refused = SignalNames.keyProblem(key, objectUnder)?.let { "signals hold the key '$key': $it" }
            }
        if (!shaped) {
            throw DatastarEventValidationException(
                notAnObject(value)?.let { (kind, effect) -> "signals must be one JSON object, not $kind: $effect" }
                    ?: "signals must be one JSON object: Datastar's client runs signals that are not JSON as JavaScript",
            )
        }
        refused?.let { throw DatastarEventValidationException(it) }
        return value
    }

    /**
     * What [value] is, where it is JSON and no object, and what the client makes of it: `JSON.parse`
     * takes it, and the patch walks it with `for...in`, which finds an array's indexes and a
     * string's, and nothing in a number, a boolean or null. Null where it is not JSON, or an object.
     */
    internal fun notAnObject(value: String): Pair<String, String>? =
        when (
            val parsed =
                try {
                    JsonParser.parse(value)
                } catch (_: JsonParseException) {
                    return null
                }
        ) {
            is JsonObject -> null
            is JsonArray -> "an array" to "the client patches its items as signals named 0, 1 and on"
            is JsonString -> "a string" to "the client patches its characters as signals named 0, 1 and on"
            is JsonNumber -> "a number" to NOTHING_PATCHED
            is JsonBoolean -> "a boolean" to NOTHING_PATCHED
            is JsonNull -> "null" to NOTHING_PATCHED
        }

    private const val NOTHING_PATCHED = "the client patches nothing from it"

    /**
     * Reject an event id that would not come back as it was written. It returns as the
     * `last-event-id` header on a reconnect, and printable ASCII is what reliably survives the trip:
     * `fetch` cannot send a character above U+00FF, Node's `fetch` refuses a control character,
     * Tomcat and Netty answer one with 400, which ends the client's retries, and Ktor's CIO reads
     * the header as UTF-8, so a Latin-1 character arrives as U+FFFD. A space at either end is
     * stripped on the way, so the server would get another id.
     */
    internal fun eventId(value: String): String {
        if (value.isEmpty()) throw DatastarEventValidationException("eventId must not be empty")
        value.firstOrNull { it !in ' '..'~' }?.let {
            throw DatastarEventValidationException(
                "eventId must be printable ASCII, not U+${hex(it.code, 4).uppercase()}: it goes back as the last-event-id header",
            )
        }
        if (value.first() == ' ' || value.last() == ' ') {
            throw DatastarEventValidationException("eventId must not start or end with a space: the client strips it")
        }
        return value
    }

    /**
     * Reject a retry the client cannot use as written: a whole number of milliseconds from 1 to
     * [Int.MAX_VALUE]. The line carries whole milliseconds, so a fraction would be cut off, and
     * one under a millisecond would read `retry: 0`, a reconnect with no wait whose backoff never
     * grows from zero. Over [Int.MAX_VALUE] the browser's timer overflows.
     */
    internal fun retry(value: Duration): Duration {
        if (value.isInfinite() ||
            value < 1.milliseconds ||
            value > Int.MAX_VALUE.milliseconds ||
            value.inWholeNanoseconds % 1_000_000 != 0L
        ) {
            throw DatastarEventValidationException("retry must be a whole number of milliseconds from 1 to ${Int.MAX_VALUE}, not $value")
        }
        return value
    }

    /** Reject blank or multi-line CSS selectors. */
    public fun selector(
        value: String,
        field: String = "selector",
    ): String {
        if (value.isBlank()) throw DatastarEventValidationException("$field must not be blank")
        return singleLine(value, field)
    }

    /**
     * Reject a selector an answer that is no stream sends as a header. A header travels as Latin-1 to
     * the client, which reads it so, and some servers send UTF-8 and others drop what Latin-1 lacks:
     * only printable ASCII arrives as written.
     */
    internal fun headerSelector(value: String): String {
        value.firstOrNull { it !in ' '..'~' }?.let {
            throw DatastarEventValidationException(
                "A selector in a response header must be printable ASCII, not U+${hex(
                    it.code,
                    4,
                ).uppercase()}; send it in a stream instead",
            )
        }
        return value
    }

    /** Reject anything that is not a syntactically sane HTML attribute name. */
    public fun attributeName(name: String): String {
        if (ATTRIBUTE_NAME.matchEntire(name) == null) {
            throw DatastarEventValidationException("'$name' is not a valid HTML attribute name")
        }
        return name
    }

    /** Escape a value for use inside a double-quoted HTML attribute. */
    public fun escapeAttribute(value: String): String =
        buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '&' -> append("&amp;")
                    '"' -> append("&quot;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    else -> append(ch)
                }
            }
        }

    /**
     * Make a script body safe to embed in a `<script>` element and to patch as one.
     *
     * `</script`, in any case, ends the element early, and `</body>`, `</head>` and `</html>`, in
     * lower case, make Datastar's client read the patch as a whole document; each becomes `<\/…`
     * with its letters as they were. After a `<!--`, a `<script` keeps the element open past its
     * `</script>`, so its `s` becomes `\x73`, or `\x53` for an `S`. Inside a JavaScript string,
     * regex or template literal every one of these means what it meant, and outside of one none
     * was valid JavaScript anyway.
     */
    public fun escapeScriptBody(script: String): String {
        val ended = script.replace(END_TAGS) { "<\\/${it.value.substring(2)}" }
        val comment = ended.indexOf("<!--")
        if (comment < 0) return ended
        return ended.substring(0, comment) +
            ended.substring(comment).replace(OPEN_SCRIPT) { "<\\x" + hex(it.groupValues[1][0].code, 2) }
    }
}
