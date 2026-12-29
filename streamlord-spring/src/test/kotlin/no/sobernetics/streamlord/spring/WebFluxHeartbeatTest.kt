package no.sobernetics.streamlord.spring

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.domain.DatastarEvent
import no.sobernetics.streamlord.core.domain.PatchSignals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// The trailing comment after each event is off here, so that the comments counted are the heartbeat's;
// WebFluxTrailingCommentTest has both.

/** A flow on WebFlux keeps a proxy from closing it as the other adapters do: a comment whenever it has been quiet. */
class WebFluxHeartbeatTest {
    private fun quiet(gap: Duration) =
        flow<DatastarEvent> {
            emit(PatchSignals("""{"n":1}"""))
            delay(gap)
            emit(PatchSignals("""{"n":2}"""))
        }

    /** Each event by its name, each comment as `: text`. */
    private suspend fun sent(
        gap: Duration,
        streamlord: Streamlord,
    ) = quiet(gap)
        .asDatastarResponse(streamlord)
        .body!!
        .toList()
        .map { it.event() ?: ": ${it.comment()}" }

    @Test
    fun `a quiet flow carries the bean's heartbeat, and the flow's end ends it`() =
        runTest {
            assertEquals(
                listOf("datastar-patch-signals", ": keep-alive", ": keep-alive", "datastar-patch-signals"),
                sent(gap = 75.seconds, streamlord = Streamlord(heartbeat = 30.seconds, trailingComment = null)),
            )
        }

    // As the core's stream: some servers, Netty among them, send no headers before a first byte.
    @Test
    fun `a flow that has sent nothing yet gets its first comment within five seconds`() =
        runTest {
            val late =
                flow<DatastarEvent> {
                    delay(8.seconds)
                    emit(PatchSignals("""{"n":1}"""))
                }
            val sent = late.asDatastarResponse(Streamlord(heartbeat = 30.seconds, trailingComment = null)).body!!.toList()
            assertEquals(listOf(": keep-alive", "datastar-patch-signals"), sent.map { it.event() ?: ": ${it.comment()}" })
        }

    @Test
    fun `a flow that is never quiet that long carries none`() =
        runTest {
            assertEquals(
                listOf("datastar-patch-signals", "datastar-patch-signals"),
                sent(gap = 25.seconds, streamlord = Streamlord(heartbeat = 30.seconds, trailingComment = null)),
            )
        }

    @Test
    fun `a bean without a heartbeat writes none`() =
        runTest {
            assertEquals(
                listOf("datastar-patch-signals", "datastar-patch-signals"),
                sent(gap = 95.seconds, streamlord = Streamlord(heartbeat = null, trailingComment = null)),
            )
        }

    @Test
    fun `an event resets the wait`() =
        runTest {
            val busy =
                flow<DatastarEvent> {
                    emit(PatchSignals("""{"n":1}"""))
                    delay(20.seconds)
                    emit(PatchSignals("""{"n":2}"""))
                    delay(25.seconds)
                }
            val sent = busy.asDatastarResponse(Streamlord(heartbeat = 30.seconds, trailingComment = null)).body!!.toList()
            assertEquals(listOf("datastar-patch-signals", "datastar-patch-signals"), sent.map { it.event() ?: ": ${it.comment()}" })
        }

    @Test
    fun `a client that leaves ends a flow that never would`() =
        runTest {
            val endless =
                flow<DatastarEvent> {
                    while (true) {
                        emit(PatchSignals("""{"n":1}"""))
                        delay(1.seconds)
                    }
                }
            val sent =
                endless
                    .asDatastarResponse(Streamlord(heartbeat = 30.seconds, trailingComment = null))
                    .body!!
                    .take(3)
                    .toList()
            assertEquals(3, sent.size)
        }
}
