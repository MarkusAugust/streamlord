package no.sobernetics.streamlord.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.port.driven.SseSink
import no.sobernetics.streamlord.core.port.driving.patchSignals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * Safari 26.4 to 27.2 holds back a piece of a streamed fetch body that arrives while the page is
 * busy, until the next piece arrives (WebKit bug 322545). A short comment a moment after the last
 * event of a burst is that next piece.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailingCommentTest {
    /** Each write with the virtual time it was made at, in milliseconds. */
    private class TimedSink(
        private val scope: TestScope,
    ) : SseSink {
        val writes = mutableListOf<Pair<Long, String>>()

        override suspend fun write(text: String) {
            writes += scope.currentTime to text
        }

        override suspend fun flush() = Unit

        fun comments(): List<Long> = writes.filter { (_, text) -> text == ": flush\n\n" }.map { it.first }
    }

    private val quiet = Streamlord(heartbeat = null)

    @Test
    fun `an event is followed by comments at 150 ms, 600 ms and 2,4 s`() =
        runTest {
            val sink = TimedSink(this)

            quiet.stream(sink, null) {
                patchSignals("tick" to 1)
                delay(5.seconds)
            }

            assertEquals(listOf(150L, 600L, 2_400L), sink.comments())
        }
}
