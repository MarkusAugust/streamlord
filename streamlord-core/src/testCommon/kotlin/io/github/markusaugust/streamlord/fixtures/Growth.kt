package io.github.markusaugust.streamlord.fixtures

import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.test.fail
import kotlin.time.TimeSource

/*
 * Compiled into the tests of core and of the analysis on the JVM and on Node, and of the IntelliJ
 * plugin. A bound on one time fails on a slow or busy machine; a ratio of times holds, when they are
 * taken the same way. So the work is timed on 64 inputs of a size, on 8 of eight times it and on 1 of
 * 64 times it: each about as long as the others, and a slow machine slows all three alike. Nothing
 * here fails on how long a measurement took, only on how the three compare.
 */

private const val STEP = 8

// Over 64 times the size, work that grows with it costs as much per unit at the end as at the start,
// and work that grows with its square 64 times as much. Eight times lies midway, as the size to the
// power 1.5; on a busy machine the first stayed under three times.
private const val LIMIT = 8.0

private const val ROUNDS = 5

/**
 * Fails when [work] costs eight times as much per unit of size, or more, on an [input] of 64 times
 * [size] as on one of [size]. Each input is built untimed and used once. The three sizes are timed
 * in turn, after a warm-up, and the fastest of each kept: twice where that shows under half the
 * limit, five times otherwise. A size whose work is too quick to time, or whose time is mostly a
 * cost each call has whatever its size, is doubled first. Where the two smaller sizes say the
 * largest is past the limit it is timed once, after their last round, and not at all where they
 * are still past it after their last round. Every other input is one unit longer, so none is the
 * one the work read just before, and the cost is taken per unit; it fails where the input for a size
 * is the input for one more.
 */
internal fun <T> assertGrowsLinearly(
    what: String,
    size: Int,
    input: (n: Int) -> T,
    clock: TimeSource = TimeSource.Monotonic,
    work: (T) -> Unit,
) {
    fun report(
        n: Int,
        micros: List<Long>,
    ) = micros.indices.joinToString(", ") { "${ms(micros[it])} ms for ${count(it)} at ${n * sizeOf(it)}" }

    // Microseconds for the work on the inputs of measurement [k], of n times [sizeOf] k. Every other
    // input is one unit longer, so no input is the one the work read just before: work that keeps
    // what it read last, as the markup's walk does, would otherwise read 63 of the 64 smallest inputs
    // from that and the largest anew.
    fun time(
        n: Int,
        k: Int,
    ): Long {
        val inputs = List(count(k)) { input(n * sizeOf(k) + it % 2) }
        if (inputs.size > 1 && inputs[0] == inputs[1]) {
            fail("$what: the input for ${n * sizeOf(k)} is the input for one more, so the work could read it from what it kept")
        }
        val started = clock.markNow()
        inputs.forEach(work)
        return started.elapsedNow().inWholeMicroseconds
    }
    var n = size
    repeat(2) { for (k in 0..1) time(n, k) }
    while (true) {
        val small = time(n, 0)
        // A cost each call has whatever its size, which 64 calls pay where 8 pay it an eighth as often,
        // hides how the work grows: the size is doubled until it is under a quarter of the smallest's time.
        val fixed = (small - time(n, 1)) / (count(0) - count(1)).toDouble()
        val tooQuick = small < 30_000 && n < size * 8
        val fixedBound = fixed * count(0) >= small / 4.0 && n < size * 16
        if (!tooQuick && !fixedBound) break
        n *= 2
    }
    val best = LongArray(3) { Long.MAX_VALUE }

    // The cost per unit of measurement [k], against that of the smallest.
    fun ratio(k: Int) = best[k] / units(n, k) / (best[0] / units(n, 0))
    for (round in 1..ROUNDS) {
        for (k in 0..1) best[k] = minOf(best[k], time(n, k))
        val step = ratio(1)
        // Past the limit, or the largest then many times the others: they are timed again first, in case
        // one was held up. Work that grows as its square or faster is past the limit in every round.
        if (step >= LIMIT && round == ROUNDS) fail("$what grows faster than its size: ${report(n, best.take(2))}")
        if (step * step >= LIMIT && round < ROUNDS) continue
        best[2] = minOf(best[2], time(n, 2))
        if (round >= 2 && ratio(2) < LIMIT / 2) return
    }
    val growth = ratio(2)
    if (growth >= LIMIT) {
        val exponent = 1 + ln(growth) / ln(sizeOf(2).toDouble())
        fail(
            "$what grows faster than its size: ${report(n, best.toList())}: ${(growth * 10).roundToInt() / 10.0} times the cost per " +
                "unit at 64 times the size, as the size to the power ${(exponent * 100).roundToInt() / 100.0}; the limit is $LIMIT",
        )
    }
}

private fun sizeOf(k: Int): Int =
    if (k == 0) {
        1
    } else if (k == 1) {
        STEP
    } else {
        STEP * STEP
    }

private fun count(k: Int): Int = sizeOf(2 - k)

// The units of the inputs of measurement [k], half of them one longer than n times [sizeOf] k.
private fun units(
    n: Int,
    k: Int,
): Double = (count(k) * n * sizeOf(k) + count(k) / 2).toDouble()

private fun ms(micros: Long) = (micros / 100) / 10.0
