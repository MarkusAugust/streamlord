package no.sobernetics.streamlord.spring

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.domain.DatastarEvent
import no.sobernetics.streamlord.core.domain.PatchSignals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A flow on WebFlux gets the trailing comment after a burst, as the streams Streamlord opens do. */
@OptIn(ExperimentalCoroutinesApi::class)
class WebFluxTrailingCommentTest {
    /** Each comment as `: text at ms`, each event as its name at ms, in virtual time. */
    private suspend fun TestScope.sent(
        events: Flow<DatastarEvent>,
        streamlord: Streamlord,
    ): List<String> =
        events
            .asDatastarResponse(streamlord)
            .body!!
            .map { (it.event() ?: ": ${it.comment()}") + " at $currentTime" }
            .toList()

    private val quiet = Streamlord(heartbeat = null)

    @Test
    fun `an event is followed by the comments at 150 ms, 600 ms and 2,4 s, and the flow's end ends them`() =
        runTest {
            val events =
                flow<DatastarEvent> {
                    emit(PatchSignals("""{"n":1}"""))
                    delay(5.seconds)
                }

            assertEquals(
                listOf("datastar-patch-signals at 0", ": flush at 150", ": flush at 600", ": flush at 2400"),
                sent(events, quiet),
            )
        }

    @Test
    fun `a burst gets its comments after its last event`() =
        runTest {
            val events =
                flow<DatastarEvent> {
                    emit(PatchSignals("""{"n":1}"""))
                    delay(100)
                    emit(PatchSignals("""{"n":2}"""))
                    delay(1.seconds)
                }

            assertEquals(
                listOf("datastar-patch-signals at 0", "datastar-patch-signals at 100", ": flush at 250", ": flush at 700"),
                sent(events, quiet),
            )
        }

    @Test
    fun `a flow that ends after its event carries none`() =
        runTest {
            val events = flow<DatastarEvent> { emit(PatchSignals("""{"n":1}""")) }

            assertEquals(listOf("datastar-patch-signals at 0"), sent(events, quiet))
        }

    @Test
    fun `null turns them off`() =
        runTest {
            val events =
                flow<DatastarEvent> {
                    emit(PatchSignals("""{"n":1}"""))
                    delay(5.seconds)
                }

            assertEquals(listOf("datastar-patch-signals at 0"), sent(events, Streamlord(heartbeat = null, trailingComment = null)))
        }

    // As in the core's stream, a comment is a frame: the heartbeat waits its interval after it.
    @Test
    fun `the comments reset the heartbeat's wait`() =
        runTest {
            val events =
                flow<DatastarEvent> {
                    emit(PatchSignals("""{"n":1}"""))
                    delay(3.seconds)
                }

            assertEquals(
                listOf("datastar-patch-signals at 0", ": flush at 150", ": flush at 600", ": keep-alive at 1600", ": flush at 2400"),
                sent(events, Streamlord(heartbeat = 1.seconds, trailingComment = 150.milliseconds)),
            )
        }
}
