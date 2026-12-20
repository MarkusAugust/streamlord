package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.json.JsonObject

/**
 * The Stream Inspector's signal store, and the replay of it that both editors show: the store as
 * the client held it after each event of the list, and a place among them, [at], that Back and
 * Forward move. Each event is numbered as its card is, from 1 after the list is cleared.
 *
 * The store after an event is the stores before it with the event's patch folded in by
 * [Requests.patchedStore], as the client folds it: JSON merge patch, where a null removes a key.
 * It is folded once, as the event arrives, and kept; a fold copies only the path the patch goes
 * through and shares the rest, so a store kept for each of [limit] events costs little more than
 * the patches. An event that patches no signals keeps the store before it.
 *
 * An event that arrives while an earlier one is shown is kept and counted, and the store shown
 * stays where it is until the user steps or goes back to live.
 */
@InternalStreamlordApi
public class SignalHistory(
    /** How many events it keeps, the newest: as many as the event list shows. */
    public val limit: Int = LIMIT,
) {
    /** The store after each event kept, the oldest first. */
    private val after = ArrayDeque<JsonObject>()

    /** The number of the oldest event kept. */
    private var first = 1

    /** The store as the client holds it now. */
    public var current: JsonObject = JsonObject.EMPTY
        private set

    /** The event whose store is shown, or null when the store shown is [current]. */
    public var at: Int? = null
        private set

    /** The number of the newest event, 0 when there is none. */
    public val newest: Int get() = first + after.size - 1

    /** The number of the oldest event kept, 0 when there is none. */
    public val oldest: Int get() = if (after.isEmpty()) 0 else first

    public val isLive: Boolean get() = at == null

    /** The store shown: the one after the event [at], or [current]. */
    public val store: JsonObject get() = at?.let(::storeAt) ?: current

    public val canBack: Boolean get() = at.let { if (it == null) after.isNotEmpty() else it > first }

    public val canForward: Boolean get() = at != null

    /** Where the store shown is, as both editors say it beside the buttons. */
    public val label: String
        get() {
            val n = at ?: return "Live"
            val newer = newest - n
            return "At event #$n, " + if (newer == 0) "the newest" else "$newer newer"
        }

    /** The store after the event numbered [event], which must be kept. */
    public fun storeAt(event: Int): JsonObject {
        require(event in oldest..newest && after.isNotEmpty()) { "Event $event is not kept: $oldest to $newest are." }
        return after[event - first]
    }

    /**
     * Keep [frame] as the next event, with the store after it, and say what the inspector says of
     * its patch, see [Requests.patchedStore]: null when it is folded whole. The store shown stays
     * where it is.
     */
    public fun add(frame: DatastarFrame): String? {
        val patch = frame.args["signals"]?.takeIf { frame.event == "datastar-patch-signals" }
        val patched = patch?.let { Requests.patchedStore(current, it, frame.args["onlyIfMissing"]) }
        patched?.let { current = it.store }
        after.addLast(current)
        while (after.size > limit) {
            after.removeFirst()
            first++
        }
        at = at?.let { maxOf(it, first) }
        return patched?.message
    }

    /** The store emptied, as Reset signals does; the events before keep their stores, and the store shown is the empty one. */
    public fun reset() {
        current = JsonObject.EMPTY
        at = null
    }

    /** No events, as after Clear: the next is numbered 1 again, and the store is kept as it is. */
    public fun clear() {
        after.clear()
        first = 1
        at = null
    }

    /** Show the store after the event before: from live, after the newest; at the oldest kept, stay. */
    public fun back() {
        val n = at
        at =
            when {
                n == null -> if (after.isEmpty()) null else newest
                n > first -> n - 1
                else -> n
            }
    }

    /** Show the store after the event after; past the newest, live. */
    public fun forward() {
        at = at?.let { if (it >= newest) null else it + 1 }
    }

    public fun toLive() {
        at = null
    }

    @InternalStreamlordApi
    public companion object {
        /** As many events as the event list of either editor keeps lines. */
        public const val LIMIT: Int = 500
    }
}
