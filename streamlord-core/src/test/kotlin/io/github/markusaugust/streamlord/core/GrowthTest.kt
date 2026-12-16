package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.math.pow
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** What assertGrowsLinearly, which the timing tests are held to, lets through and what it stops. */
class GrowthTest {
    private var sink = 0L

    private fun linear(n: Int) {
        var x = 0L
        for (i in 0 until n * 20) x += (i xor (x ushr 3).toInt()).toLong()
        sink += x
    }

    private fun quadratic(n: Int) {
        var x = 0L
        for (i in 0 until n) for (j in 0 until n) x += ((i * j) xor (x ushr 3).toInt()).toLong()
        sink += x
    }

    // A cost each call has whatever its size, as a parser set up for every input: some tens of
    // microseconds, and slowed by a busy machine as the rest of the work is.
    private fun fixedCost() = linear(1_200)

    @Test
    fun `work that grows with its size passes, with a fixed cost too, and so does sorting`() {
        assertGrowsLinearly("linear", 1_000, { it }) { linear(it) }
        assertGrowsLinearly("linear and a fixed cost", 1_000, { it }) {
            fixedCost()
            linear(it)
        }
        assertGrowsLinearly("sorting", 1_000, { n -> IntArray(n) { Random.nextInt() } }) { it.sort() }
    }

    @Test
    fun `work that grows with its square fails, behind a fixed cost too`() {
        assertFailsWith<AssertionError> { assertGrowsLinearly("quadratic", 100, { it }) { quadratic(it) } }
        assertFailsWith<AssertionError> {
            assertGrowsLinearly("quadratic and a fixed cost", 100, { it }) {
                fixedCost()
                quadratic(it)
            }
        }
    }

    // Work that takes no time but moves a clock of its own, so a machine of any speed can be played:
    // [cost] is what an input of a size takes, and [slowed] is asked for each call's number. Where it
    // [remembers], an input the same as the one before costs a tenth, as the markup's walk of the text
    // it read last does.
    private class Machine(
        val cost: (Int) -> Duration,
        val slowed: (call: Int) -> Double = { 1.0 },
        val remembers: Boolean = false,
    ) {
        val clock = TestTimeSource()
        var calls = 0
        var largest = 0
        private var last = -1

        fun measure(size: Int) =
            assertGrowsLinearly("played", size, { it }, clock) {
                largest = maxOf(largest, it)
                val again = remembers && it == last
                last = it
                clock += cost(it) * slowed(calls++) / if (again) 10 else 1
            }
    }

    private fun power(
        perUnit: Duration,
        exponent: Double,
    ) = { n: Int -> perUnit * n.toDouble().pow(exponent) }

    @Test
    fun `a machine so slow that a measurement takes many seconds fails nothing that grows with its size`() {
        // The two reds of CI: 8.4 s for 64 at 96 with 13.1 s for 8 at 768, and 20.1 s for 8 at 1536.
        Machine(power(525.microseconds, 1.21)).measure(96)
        Machine(power(1_640.microseconds, 1.0)).measure(96)
    }

    @Test
    fun `work between the limit and the square fails on a slow machine without an hour's wait`() {
        val machine = Machine(power(40.microseconds, 1.75))
        val started = machine.clock.markNow()
        assertFailsWith<AssertionError> { machine.measure(96) }
        assertTrue(started.elapsedNow() < 30.minutes, "waited ${started.elapsedNow()}")
    }

    @Test
    fun `work that grows as its cube fails on the two smaller sizes, and the largest is never timed`() {
        val machine = Machine(power(1.microseconds, 3.0))
        assertFailsWith<AssertionError> { machine.measure(96) }
        assertTrue(machine.largest < 96 * 64, "timed an input of ${machine.largest}")
    }

    @Test
    fun `a cost that steps up once and then grows with the size passes on a machine of any speed`() {
        for (perUnit in listOf(5.microseconds, 800.microseconds)) {
            Machine({ n -> perUnit * n * if (n > 96) 3 else 1 }).measure(96)
        }
    }

    @Test
    fun `one slow measurement of either larger size fails nothing`() {
        // After the warm-up and the sizing come the rounds, three measurements each of 64, 8 and 1 calls.
        val firstRound = 3 * (64 + 8)
        Machine(power(10.microseconds, 1.0), slowed = { if (it in firstRound + 64 until firstRound + 72) 4.0 else 1.0 }).measure(96)
        Machine(power(10.microseconds, 1.0), slowed = { if (it == firstRound + 72) 12.0 else 1.0 }).measure(96)
    }

    @Test
    fun `the middle size held up past the limit in one round fails nothing`() {
        // As a busy machine did to the grammar's test: 81.8 ms for 64 at 10, 691.8 ms for 8 at 80.
        val firstRound = 3 * (64 + 8)
        Machine(power(10.microseconds, 1.0), slowed = { if (it in firstRound + 64 until firstRound + 72) 12.0 else 1.0 }).measure(96)
    }

    @Test
    fun `work well under the limit is settled in two rounds`() {
        val machine = Machine(power(10.microseconds, 1.1))
        machine.measure(96)
        assertTrue(machine.calls <= 3 * (64 + 8) + 2 * (64 + 8 + 1), "${machine.calls} calls")
    }

    @Test
    fun `work that remembers the input it read last is timed on inputs it has not just read`() {
        // The markup's walk of the text it read last: 152.7 ms for 64 at 2000 against 1351.0 ms for 1 at 128000.
        Machine(power(10.microseconds, 1.0), remembers = true).measure(96)
        assertFailsWith<AssertionError> { Machine(power(1.microseconds, 2.0), remembers = true).measure(96) }
    }

    @Test
    fun `inputs that do not change with the size fail, since work that keeps what it read last is not timed on them`() {
        val clock = TestTimeSource()
        val failure =
            assertFailsWith<AssertionError> {
                assertGrowsLinearly("one page", 96, { "<table>" }, clock) { clock += 10.microseconds }
            }
        assertTrue("one page" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `the square fails on a played machine too`() {
        assertFailsWith<AssertionError> { Machine(power(1.microseconds, 2.0)).measure(96) }
        assertFailsWith<AssertionError> { Machine(power(1.seconds / 1_000, 1.6)).measure(96) }
    }
}
