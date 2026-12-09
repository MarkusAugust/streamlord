package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.application.Streamlord
import io.github.markusaugust.streamlord.core.domain.DatastarEvent
import io.github.markusaugust.streamlord.core.domain.InterpolatedExpressionException
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.port.driven.BufferedSseSink
import io.github.markusaugust.streamlord.core.port.driven.SseSink
import io.github.markusaugust.streamlord.core.port.driving.DatastarStream
import io.github.markusaugust.streamlord.core.protocol.SseDecoder
import io.github.markusaugust.streamlord.core.protocol.SseEncoder
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class SendLatestTest {
    private fun count(n: Int) = listOf(PatchElements("""<b id="count">$n</b>"""))

    private suspend fun sent(
        resumeFrom: String? = null,
        interval: Int = 0,
        states: kotlinx.coroutines.flow.Flow<Int>,
    ): List<PatchElements> {
        val sink = BufferedSseSink()
        Streamlord().stream(sink).sendLatest(states, interval.milliseconds, resumeFrom) { count(it) }
        return SseDecoder.decode(sink.text()).map { it as PatchElements }
    }

    // The 1.0.5 client takes an id as its line arrives (fetch.ts, getMessages), before the event
    // is applied, and drops the one it holds on an empty id. So wherever the wire is cut, it holds
    // a fingerprint only for a render it shows whole: the id follows the render's last event, and
    // a render of several events first drops the id of the one before.
    @Test
    fun `the fingerprint follows each render in a message of its own`() =
        runTest {
            val sink = BufferedSseSink()
            val renders =
                listOf(
                    listOf(PatchElements("""<b id="count">1</b>""")),
                    listOf(PatchSignals("""{"n":2}"""), PatchElements("""<b id="count">2</b>""")),
                )

            Streamlord().stream(sink).sendLatest(flowOf(0, 1)) { renders[it] }

            assertEquals(
                SseEncoder.encode(renders[0][0]) + "id: ${SseEncoder.fingerprint(renders[0])}\n\n" +
                    "id: \n\n" + SseEncoder.encode(renders[1][0]) +
                    SseEncoder.encode(renders[1][1]) + "id: ${SseEncoder.fingerprint(renders[1])}\n\n",
                sink.text(),
            )
            assertEquals(3, sink.flushCount)
        }

    @Test
    fun `the id the stream sent is the one that resumes it`() =
        runTest {
            val first = BufferedSseSink()
            Streamlord().stream(first).sendLatest(flowOf(1)) { count(it) }

            val again = BufferedSseSink()
            Streamlord().stream(again).sendLatest(flowOf(1), resumeFrom = SseDecoder.messages(first.text()).last().id) { count(it) }

            assertEquals("", again.text())
        }

    @Test
    fun `the last event of a render passes the guard as the others do`() =
        runTest {
            val guarded = Streamlord(guardElements = true)
            val unsafe = PatchElements("""<div id="a" data-text=""></div>""")
            assertFailsWith<InterpolatedExpressionException> { guarded.guard(unsafe) }

            assertFailsWith<InterpolatedExpressionException> {
                guarded.stream(BufferedSseSink()).sendLatest(flowOf(1)) { listOf(PatchSignals("{}"), unsafe) }
            }
        }

    @Test
    fun `a render that changes nothing is not sent`() =
        runTest {
            assertEquals(2, sent(states = flowOf(1, 1, 1, 2, 2)).size)
        }

    // The first goes at once; of those within the interval after it, only the newest follows.
    @Test
    fun `a burst within the interval costs two renders`() =
        runTest {
            val states =
                flow {
                    emit(1)
                    delay(10)
                    emit(2)
                    delay(10)
                    emit(3)
                    delay(500)
                    emit(4)
                }

            assertEquals(listOf(1, 3, 4).map { """<b id="count">$it</b>""" }, sent(interval = 100, states = states).map { it.elements })
        }

    @Test
    fun `a reconnect that already shows the first render is not sent it again`() =
        runTest {
            val shown = SseEncoder.fingerprint(count(1))

            assertEquals(listOf("""<b id="count">2</b>"""), sent(resumeFrom = shown, states = flowOf(1, 2)).map { it.elements })
        }

    @Test
    fun `a reconnect that shows something older gets the latest`() =
        runTest {
            val older = SseEncoder.fingerprint(count(0))

            assertEquals(1, sent(resumeFrom = older, states = flowOf(1)).size)
        }

    @Test
    fun `the events of a render keep their own ids`() =
        runTest {
            val sink = BufferedSseSink()
            val render = listOf(PatchSignals("""{"n":1}""", eventId = "mine"), PatchElements("""<b id="count">1</b>""", eventId = "last"))

            Streamlord().stream(sink).sendLatest(flowOf(1)) { render }

            assertEquals(listOf("mine", "last"), SseDecoder.decode(sink.text()).map { it.eventId })
            assertEquals(SseEncoder.fingerprint(render), SseDecoder.messages(sink.text()).last().id)
        }

    // A stream that is not the SDK's own has only send to write with.
    @Test
    fun `a stream of one's own carries the fingerprint on the last event`() =
        runTest {
            val sent = mutableListOf<DatastarEvent>()
            val own =
                object : DatastarStream {
                    override val codec get() = Streamlord().codec

                    override suspend fun send(event: DatastarEvent) {
                        sent += event
                    }

                    override suspend fun comment(text: String) = Unit
                }
            val render = listOf(PatchSignals("""{"n":1}""", eventId = "mine"), PatchElements("""<b id="count">1</b>"""))

            own.sendLatest(flowOf(1)) { render }

            assertEquals(listOf("mine", SseEncoder.fingerprint(render)), sent.map { it.eventId })
        }

    @Test
    fun `the fingerprint ignores event ids and sees every byte else`() {
        assertEquals(
            SseEncoder.fingerprint(listOf(PatchSignals("""{"n":1}""", eventId = "a"))),
            SseEncoder.fingerprint(listOf(PatchSignals("""{"n":1}""", eventId = "b"))),
        )
        assertNotEquals(
            SseEncoder.fingerprint(listOf(PatchSignals("""{"n":1}"""))),
            SseEncoder.fingerprint(listOf(PatchSignals("""{"n":1}""", onlyIfMissing = true))),
        )
        assertEquals(22, SseEncoder.fingerprint(count(1)).length)
    }

    @Test
    fun `an empty render sends nothing, and a negative interval is refused`() =
        runTest {
            val sink = BufferedSseSink()
            Streamlord().stream(sink).sendLatest(flowOf(1)) { emptyList() }
            assertEquals("", sink.text())

            assertFailsWith<IllegalArgumentException> { sent(interval = -1, states = flowOf(1)) }
        }

    // States that arrive while a render is under way wait for it, and only the newest is next.
    @Test
    fun `states that arrive during a slow render are folded into the newest`() =
        runTest {
            val sink = BufferedSseSink()
            val states =
                flow {
                    emit(1)
                    delay(10)
                    emit(2)
                    delay(10)
                    emit(3)
                }

            Streamlord().stream(sink).sendLatest(states) {
                delay(100)
                count(it)
            }

            assertEquals(
                listOf(1, 3).map { """<b id="count">$it</b>""" },
                SseDecoder.decode(sink.text()).map { (it as PatchElements).elements },
            )
        }

    // The interval runs from the start of one sent render, on the coroutine's own clock, so a
    // render that takes most of it leaves only the rest to wait.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a slow render counts towards the interval`() =
        runTest {
            val sentAt = ArrayList<Long>()
            val sink =
                object : SseSink {
                    override suspend fun write(text: String) {
                        sentAt += testScheduler.currentTime
                    }

                    override suspend fun flush() = Unit
                }
            val states =
                flow {
                    emit(1)
                    delay(10)
                    emit(2)
                }

            Streamlord().stream(sink).sendLatest(states, minInterval = 100.milliseconds) {
                delay(80)
                count(it)
            }

            assertEquals(listOf(80L, 180L), sentAt)
        }

    @Test
    fun `an endless interval is refused`() =
        runTest {
            assertFailsWith<IllegalArgumentException> {
                Streamlord().stream(BufferedSseSink()).sendLatest(flowOf(1), Duration.INFINITE) { count(it) }
            }
        }

    // A render that never suspends, as a blocking template engine's does, still counts. It moves
    // the clock without giving up the thread, so the interval counts it only if it started first.
    @Test
    fun `a render that never suspends counts towards the interval`() {
        val clock = HandClock()
        val sentAt = ArrayList<Long>()
        val sink =
            object : SseSink {
                override suspend fun write(text: String) {
                    sentAt += clock.now
                }

                override suspend fun flush() = Unit
            }

        clock.run {
            Streamlord().stream(sink).sendLatest(flowOf(1, 2), minInterval = 200.milliseconds) {
                clock.now += 150
                count(it)
            }
        }

        assertEquals(listOf(150L, 350L), sentAt)
        assertEquals(400L, clock.now)
    }
}

/**
 * One thread, and a clock that moves when a test moves it or when every coroutine waits on a
 * delay. A test scheduler runs whatever is queued as its time advances, so it cannot stand for a
 * render that holds the thread while time passes.
 */
@OptIn(InternalCoroutinesApi::class)
private class HandClock :
    CoroutineDispatcher(),
    Delay {
    var now = 0L

    private class Timer(
        val at: Long,
        val order: Long,
        val continuation: CancellableContinuation<Unit>,
    )

    private val ready = ArrayDeque<Runnable>()
    private val timers = PriorityQueue(compareBy<Timer>({ it.at }, { it.order }))
    private var scheduled = 0L

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        ready.addLast(block)
    }

    override fun scheduleResumeAfterDelay(
        timeMillis: Long,
        continuation: CancellableContinuation<Unit>,
    ) {
        timers.add(Timer(now + timeMillis, scheduled++, continuation))
    }

    fun run(block: suspend () -> Unit) {
        var outcome: Result<Unit>? = null
        CoroutineScope(this).launch { outcome = runCatching { block() } }
        while (outcome == null) {
            val task = ready.removeFirstOrNull()
            if (task != null) {
                task.run()
                continue
            }
            val timer = checkNotNull(timers.poll()) { "nothing left to run or wait for" }
            if (!timer.continuation.isActive) continue
            now = maxOf(now, timer.at)
            timer.continuation.resume(Unit)
        }
        outcome!!.getOrThrow()
    }
}
