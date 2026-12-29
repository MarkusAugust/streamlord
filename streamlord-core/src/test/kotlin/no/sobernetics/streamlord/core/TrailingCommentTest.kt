package no.sobernetics.streamlord.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.domain.PatchSignals
import no.sobernetics.streamlord.core.port.driven.BufferedSseSink
import no.sobernetics.streamlord.core.port.driven.SseSink
import no.sobernetics.streamlord.core.port.driving.patchSignals
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Safari 26.4 to 27.2 holds back a piece of a streamed fetch body that arrives before the page has
 * asked for it, until a further piece arrives (WebKit bug 322545), as when two arrive while the page
 * is busy. A short comment a moment after the last event of a burst is that further piece.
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

    @Test
    fun `a burst gets its comments after its last event`() =
        runTest {
            val sink = TimedSink(this)

            quiet.stream(sink, null) {
                patchSignals("tick" to 1)
                delay(100)
                patchSignals("tick" to 2)
                delay(5.seconds)
            }

            assertEquals(listOf(250L, 700L, 2_500L), sink.comments())
        }

    @Test
    fun `an event between the comments starts them over`() =
        runTest {
            val sink = TimedSink(this)

            quiet.stream(sink, null) {
                patchSignals("tick" to 1)
                delay(300)
                patchSignals("tick" to 2)
                delay(5.seconds)
            }

            assertEquals(listOf(150L, 450L, 900L, 2_700L), sink.comments())
        }

    @Test
    fun `a stream that sends more often than the wait carries none`() =
        runTest {
            val sink = TimedSink(this)

            quiet.stream(sink, null) {
                repeat(20) {
                    patchSignals("tick" to it)
                    delay(100)
                }
            }

            assertEquals(emptyList(), sink.comments())
        }

    // Closing the body releases what Safari holds, so a plain response closes at once.
    @Test
    fun `a stream that ends after its events carries none and does not wait`() =
        runTest {
            val sink = TimedSink(this)

            quiet.stream(sink, null) { patchSignals("done" to true) }

            assertEquals(emptyList(), sink.comments())
            assertEquals(0L, currentTime)
        }

    @Test
    fun `comments start no burst, its own and a keep-alive alike`() =
        runTest {
            val sink = TimedSink(this)

            Streamlord(heartbeat = 1.seconds).stream(sink, null) {
                comment("hello")
                delay(5.seconds)
            }

            assertEquals(emptyList(), sink.comments())
        }

    @Test
    fun `a render of sendLatest is followed by the comments`() =
        runTest {
            val sink = TimedSink(this)

            quiet.stream(sink, null) {
                sendLatest(flowOf(1)) { listOf(PatchSignals("""{"n":$it}""")) }
                delay(5.seconds)
            }

            assertEquals(listOf(150L, 600L, 2_400L), sink.comments())
        }

    @Test
    fun `each comment is flushed on its own`() =
        runTest {
            val sink = BufferedSseSink()

            quiet.stream(sink, null) {
                patchSignals("tick" to 1)
                delay(5.seconds)
            }

            assertEquals(4, sink.flushCount, "the event and three comments")
        }

    @Test
    fun `the wait is the instance's`() =
        runTest {
            val sink = TimedSink(this)

            Streamlord(heartbeat = null, trailingComment = 1.seconds).stream(sink, null) {
                patchSignals("tick" to 1)
                delay(20.seconds)
            }

            assertEquals(listOf(1_000L, 4_000L, 16_000L), sink.comments())
        }

    @Test
    fun `150 ms by default`() {
        assertEquals(150.milliseconds, Streamlord().trailingComment)
        assertEquals(150.milliseconds, Streamlord.DEFAULT_TRAILING_COMMENT)
    }

    @Test
    fun `null turns them off`() =
        runTest {
            val sink = TimedSink(this)

            Streamlord(heartbeat = null, trailingComment = null).stream(sink, null) {
                patchSignals("tick" to 1)
                delay(5.seconds)
            }

            assertEquals(emptyList(), sink.comments())
        }

    // A heartbeat shorter than the wait is no reason to refuse it: the keep-alive is then the next
    // piece itself.
    @Test
    fun `the wait must be positive and finite, whatever the heartbeat`() {
        assertFailsWith<IllegalArgumentException> { Streamlord(trailingComment = 0.seconds) }
        assertFailsWith<IllegalArgumentException> { Streamlord(trailingComment = (-1).seconds) }
        assertFailsWith<IllegalArgumentException> { Streamlord(trailingComment = Duration.INFINITE) }
        Streamlord(heartbeat = 50.milliseconds)
    }

    // A servlet's block may block its thread; the comment must not wait for it.
    @Test
    fun `the comments run in the context the heartbeat is given`() {
        val timers = Executors.newSingleThreadExecutor { Thread(it, "timers") }.asCoroutineDispatcher()
        val threads = mutableListOf<String>()
        val sink =
            object : SseSink {
                override suspend fun write(text: String) {
                    if (text == ": flush\n\n") synchronized(threads) { threads += Thread.currentThread().name }
                }

                override suspend fun flush() {}
            }

        timers.use {
            runBlocking {
                Streamlord(heartbeat = null).stream(sink, null, heartbeat = null, heartbeatContext = timers) {
                    patchSignals("tick" to 1)
                    Thread.sleep(800)
                }
            }
        }

        assertEquals(
            listOf("timers", "timers"),
            threads.map { it.substringBefore(" @") },
            "at 150 and 600 ms, while the block held its thread",
        )
    }
}
