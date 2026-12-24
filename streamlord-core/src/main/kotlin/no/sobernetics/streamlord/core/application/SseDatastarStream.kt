package no.sobernetics.streamlord.core.application

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.StreamRefusedException
import no.sobernetics.streamlord.core.domain.DatastarEvent
import no.sobernetics.streamlord.core.port.driven.SignalsCodec
import no.sobernetics.streamlord.core.port.driven.SseSink
import no.sobernetics.streamlord.core.port.driving.DatastarStream
import no.sobernetics.streamlord.core.port.driving.latestRenders
import no.sobernetics.streamlord.core.protocol.SseEncoder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The one true implementation of [DatastarStream]: encode, take the lock, write, flush, release.
 *
 * The mutex guarantees that events from concurrent coroutines never interleave on the wire,
 * which the SDK specification asks for and which a browser mid-parse would not forgive.
 *
 * Every write passes [authorize] first, which is why a [StreamAuthorization] needs no hook of its
 * own: there is one way out of this class.
 */
internal class SseDatastarStream(
    private val sink: SseSink,
    override val codec: SignalsCodec,
    private val guard: (DatastarEvent) -> DatastarEvent = { it },
    private val authorization: StreamAuthorization? = null,
) : DatastarStream {
    private val lock = Mutex()

    /** Guards the time mark alone, so a slow verdict is never asked for under the write lock. */
    private val gate = Mutex()
    private var asked: TimeSource.Monotonic.ValueTimeMark? = null
    private val refused = AtomicBoolean(false)

    /** One element whenever a frame has reached the client since [pulse] last looked. */
    private val written = Channel<Unit>(Channel.CONFLATED)

    /** One element whenever an event, not a comment, has reached the client since [trail] last looked. */
    private val eventWritten = Channel<Unit>(Channel.CONFLATED)

    /** Whether the authorization has answered no. A handler may have swallowed the exception. */
    internal val isRefused: Boolean get() = refused.get()

    override suspend fun send(event: DatastarEvent) {
        write(SseEncoder.encode(guard(event)), event = true)
    }

    override suspend fun comment(text: String) {
        write(SseEncoder.comment(text))
    }

    // The fingerprint follows the render as an id of its own, so the client holds it only once the
    // render is applied. A render of several events first drops the id the client holds, which
    // stops being what the page shows when the first event lands. Neither costs a flush.
    override suspend fun <S> sendLatest(
        states: Flow<S>,
        minInterval: Duration,
        resumeFrom: String?,
        render: suspend (S) -> List<DatastarEvent>,
    ) {
        latestRenders(states, minInterval, resumeFrom, render) { events, fingerprint ->
            events.forEachIndexed { index, event ->
                val before = if (index == 0 && events.size > 1) SseEncoder.NO_EVENT_ID else ""
                val after = if (index == events.lastIndex) SseEncoder.idMessage(fingerprint) else ""
                write(before + SseEncoder.encode(guard(event)) + after, event = true)
            }
        }
    }

    private suspend fun write(
        text: String,
        event: Boolean = false,
    ) {
        authorize()
        lock.withLock {
            // Asked again under the lock: a writer that passed the check before another
            // coroutine was refused must not get its frame out after the last words.
            if (refused.get()) throw StreamRefusedException()
            emit(text)
            // Only once the event is out, so a write that failed asks for no comment after it.
            if (event) eventWritten.trySend(Unit)
        }
    }

    private suspend fun emit(text: String) {
        sink.write(text)
        sink.flush()
        written.trySend(Unit)
    }

    /**
     * Write a keep-alive comment each time [interval] passes with nothing written, until cancelled.
     *
     * Any frame resets the wait, a comment included, so a busy stream never carries one and an
     * idle stream carries one per [interval]. The comment is an ordinary write: it waits for the
     * lock and passes [authorize], which means an idle stream with an authorization is asked again
     * on the heartbeat's schedule, and a refusal ends it here as it would anywhere else.
     *
     * The first wait is [FIRST_PULSE], or [interval] if it is shorter: some servers, Netty among
     * them, send no headers before the first byte of the body and give up on a response that has
     * written nothing for a while. A stream that writes within it carries no early comment.
     *
     * After a refusal, every comment is refused again, which ends a block that caught its own
     * refusal and went on waiting. A comment of its own also lands in [written], so the wait after
     * it starts at once.
     */
    internal suspend fun pulse(interval: Duration): Nothing {
        var wait = minOf(interval, FIRST_PULSE)
        while (true) {
            if (withTimeoutOrNull(wait) { written.receive() } == null) comment()
            wait = interval
        }
    }

    /**
     * Write a short comment [after] the last event of a burst, and again at four and sixteen times
     * that, until cancelled; an event in between starts the burst over. Comments, a keep-alive or
     * one of the trailing comments themselves, neither start nor end a burst.
     *
     * Safari 26.4 to 27.2 holds back a piece of a streamed fetch body that arrives before the page
     * has asked for it, until a further piece arrives (WebKit bug 322545). Two pieces that arrive
     * while the page is busy are enough: the first answers the read the page has waiting, and the
     * second waits. The comment is that further piece. Written at once after the event, it could
     * travel in the same piece and release nothing, so it waits for a moment of silence; and a page
     * still busy when it lands holds it too, so two more follow, further apart. A stream that sends
     * more often than [after] gets none, and a stream that ends needs none: closing the body
     * releases it.
     *
     * Each comment is an ordinary write, as the heartbeat's is: it waits for the lock, passes
     * [authorize] and resets the heartbeat's wait.
     */
    internal suspend fun trail(after: Duration): Nothing = trailingComments(after, eventWritten) { comment(TRAILING_COMMENT) }

    /**
     * Ask again if the last answer has expired, and end the stream if the answer is no.
     *
     * Called before taking the write lock, so a slow verdict never holds up another writer.
     * Once refused, every write through this stream throws again. A handler that catches the
     * exception and carries on therefore sends nothing more, which is the whole point: the
     * refusal has to hold even when the handler does not stop.
     */
    internal suspend fun authorize() {
        val authorization = authorization ?: return
        if (refused.get()) throw StreamRefusedException()

        val due =
            gate.withLock {
                val last = asked
                if (last != null && last.elapsedNow() < authorization.every) {
                    false
                } else {
                    asked = TimeSource.Monotonic.markNow()
                    true
                }
            }
        if (!due) return
        val allowed =
            try {
                allowed(authorization)
            } catch (e: Throwable) {
                // No answer is no verdict: the next write asks again, where the last one would stand for another interval.
                withContext(NonCancellable) { gate.withLock { asked = null } }
                throw e
            }
        if (allowed) return

        if (!refused.compareAndSet(false, true)) throw StreamRefusedException()
        // Not cancellable: with a heartbeat, the refusal can land in one coroutine while the
        // other is torn down, and the last words go out whole. Bounded instead, so a slow
        // onRefused, or a reader who stopped reading on a suspending sink, cannot hold the stream
        // open forever. A write that blocks its thread is beyond any timeout.
        withContext(NonCancellable) {
            withTimeoutOrNull(StreamAuthorization.LAST_WORDS_LIMIT) { authorization.onRefused(LastWords()) }
        }
        throw StreamRefusedException()
    }

    /*
     * The answer, with a CancellationException of the check's own, such as a withTimeout around a
     * database call, turned into a failure. Thrown as it is, it would end only the coroutine that
     * asked: on the heartbeat that is the heartbeat itself, which stops without a word, and the
     * stream would never be asked again nor find a reader who left.
     */
    private suspend fun allowed(authorization: StreamAuthorization): Boolean =
        try {
            authorization.allows()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw IllegalStateException("The stream's authorization check threw ${e::class.simpleName}: ${e.message}", e)
        }

    /**
     * What [StreamAuthorization.onRefused] writes through. It is a separate stream because the
     * stream itself is closed to everyone by then, and the refusal block is the one caller that
     * may still speak. It takes the same lock, so its frames do not interleave with a write that
     * was already under way.
     */
    private inner class LastWords : DatastarStream {
        override val codec: SignalsCodec get() = this@SseDatastarStream.codec

        override suspend fun send(event: DatastarEvent) {
            val text = SseEncoder.encode(guard(event))
            lock.withLock { emit(text) }
        }

        override suspend fun comment(text: String) {
            val encoded = SseEncoder.comment(text)
            lock.withLock { emit(encoded) }
        }
    }
}

/** The text of a trailing comment, `: flush`, as others who found the Safari bug write it. */
@InternalStreamlordApi
public const val TRAILING_COMMENT: String = "flush"

/** The waits after the first trailing comment, in multiples of the first: at 4 and 16 times it. */
private val TRAILING_STEPS = intArrayOf(3, 12)

/**
 * Call [comment] [after] the last of the elements [events] receives in a burst, and again at four
 * and sixteen times that, until cancelled; an element in between starts the burst over. The one
 * schedule of [Streamlord.trailingComment], for the streams Streamlord opens and for a WebFlux flow.
 */
@InternalStreamlordApi
public suspend fun trailingComments(
    after: Duration,
    events: ReceiveChannel<Unit>,
    comment: suspend () -> Unit,
): Nothing {
    var burst = false
    while (true) {
        if (!burst) events.receive()
        burst = false
        // Silence for `after` since the last event: a burst gets its comments after its end.
        while (withTimeoutOrNull(after) { events.receive() } != null) continue
        comment()
        for (factor in TRAILING_STEPS) {
            if (withTimeoutOrNull(after * factor) { events.receive() } != null) {
                burst = true
                break
            }
            comment()
        }
    }
}

/** Well under the ten seconds Netty allows a response that has written nothing. */
internal val FIRST_PULSE: Duration = 5.seconds
