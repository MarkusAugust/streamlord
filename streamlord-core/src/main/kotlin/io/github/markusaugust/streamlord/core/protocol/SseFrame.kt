package io.github.markusaugust.streamlord.core.protocol

import io.github.markusaugust.streamlord.core.DatastarEventValidationException
import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.domain.Wire
import io.github.markusaugust.streamlord.core.domain.hashOf
import kotlin.time.Duration

/**
 * A single Server-Sent Event, decomposed into its fields but not yet rendered.
 *
 * Adapters that must feed a framework's own SSE type (Spring's `ServerSentEvent`, for
 * instance) use the frame; adapters that own the wire call [render].
 *
 * A frame built by hand is held to what an event is: no field can carry a line break and so a
 * line of its own, the [id] is one the client can send back, and the [retry] is one it can use.
 * The data lines are copied, so a line added to the list afterwards never reaches the wire.
 */
@InternalStreamlordApi
public class SseFrame(
    public val event: String,
    public val id: String? = null,
    public val retry: Duration? = null,
    dataLines: List<String> = emptyList(),
) {
    public val dataLines: List<String> = dataLines.toList()

    init {
        noLineBreak(event, "event")
        // An empty id is valid SSE: the client drops its last-event-id on one.
        id?.takeIf { it.isNotEmpty() }?.let(Wire::eventId)
        retry?.let(Wire::retry)
        // NUL is harmless in data, where markup can carry one, and only refused in the id.
        // `this.`: the parameter of that name is the caller's own, and what is checked must be the copy that is sent.
        for (line in this.dataLines) noLineBreak(line, "data")
    }

    /** All data lines joined with `\n`, the form most SSE libraries accept as one `data` value. */
    public val data: String get() = dataLines.joinToString("\n")

    /**
     * Render the frame in the exact order the SDK specification demands:
     * `event`, `id` (if any), `retry` (if not the default), one `data` line per entry, blank line.
     */
    public fun render(): String =
        buildString(64 + dataLines.sumOf { it.length + 8 }) {
            append("event: ").append(event).append('\n')
            id?.let { append("id: ").append(it).append('\n') }
            retry?.takeIf { it != DatastarProtocol.DEFAULT_RETRY }?.let {
                append("retry: ").append(it.inWholeMilliseconds).append('\n')
            }
            for (line in dataLines) append("data: ").append(line).append('\n')
            append('\n')
        }

    override fun equals(other: Any?): Boolean =
        other is SseFrame && event == other.event && id == other.id && retry == other.retry && dataLines == other.dataLines

    override fun hashCode(): Int = hashOf(event, id, retry, dataLines)

    override fun toString(): String = "SseFrame(event=$event, id=$id, retry=$retry, dataLines=$dataLines)"
}

private fun noLineBreak(
    value: String,
    field: String,
) {
    if ('\n' in value || '\r' in value) throw DatastarEventValidationException("$field must not contain a line break")
}
