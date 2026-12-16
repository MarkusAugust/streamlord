import assert from "node:assert/strict";

/*
 * The TypeScript twin of Growth.kt in streamlord-core/src/testCommon: the work is timed on 64
 * inputs of a size, on 8 of eight times it and on 1 of 64 times it, each about as long as the
 * others, so a slow or busy machine slows all three alike. Nothing here fails on how long a
 * measurement took, only on how the three compare. Over 64 times the size, work that grows with
 * it costs as much per unit at the end as at the start, and work that grows with its square 64
 * times as much; eight times lies midway.
 */
const STEP = 8;
const LIMIT = 8;
const ROUNDS = 5;

const sizeOf = (k: number) => STEP ** k;
const count = (k: number) => sizeOf(2 - k);
// The units of the inputs of measurement k, half of them one longer than n times sizeOf(k).
const units = (n: number, k: number) => count(k) * n * sizeOf(k) + Math.floor(count(k) / 2);
const ms = (t: number) => t.toFixed(1);

/**
 * Fails when `work` costs eight times as much per unit of size, or more, on an `input` of 64 times
 * `size` as on one of `size`. Each input is built untimed and used once. The three sizes are timed
 * in turn, after a warm-up, and the fastest of each kept: twice where that shows under half the
 * limit, five times otherwise. A size whose work is too quick to time, or whose time is mostly a
 * cost each call has whatever its size, is doubled first. Where the two smaller sizes say the
 * largest is past the limit it is timed once, after their last round, and not at all where they
 * are still past it after their last round. Every other input is one unit longer, so none is the
 * one the work read just before, and the cost is taken per unit; it fails where the input for a size
 * is the input for one more.
 */
export function assertGrowsLinearly<T>(
  what: string,
  size: number,
  input: (n: number) => T,
  work: (input: T) => void,
  now: () => number = () => performance.now(),
): void {
  const report = (n: number, times: number[]) => times.map((t, k) => `${ms(t)} ms for ${count(k)} at ${n * sizeOf(k)}`).join(", ");
  // Every other input is one unit longer, so no input is the one the work read just before: work that
  // keeps what it read last, as the markup's walk does, would otherwise read 63 of the 64 smallest
  // inputs from that and the largest anew.
  const time = (n: number, k: number) => {
    const inputs = Array.from({ length: count(k) }, (_, i) => input(n * sizeOf(k) + (i % 2)));
    if (inputs.length > 1 && inputs[0] === inputs[1]) {
      assert.fail(`${what}: the input for ${n * sizeOf(k)} is the input for one more, so the work could read it from what it kept`);
    }
    const started = now();
    for (const it of inputs) work(it);
    return now() - started;
  };
  let n = size;
  for (let warm = 0; warm < 2; warm++) for (let k = 0; k < 2; k++) time(n, k);
  for (;;) {
    const small = time(n, 0);
    // A cost each call has whatever its size, which 64 calls pay where 8 pay it an eighth as often,
    // hides how the work grows: the size is doubled until it is under a quarter of the smallest's time.
    const fixed = (small - time(n, 1)) / (count(0) - count(1));
    const tooQuick = small < 30 && n < size * 8;
    const fixedBound = fixed * count(0) >= small / 4 && n < size * 16;
    if (!tooQuick && !fixedBound) break;
    n *= 2;
  }
  const best = [Infinity, Infinity, Infinity];
  // The cost per unit of measurement k, against that of the smallest.
  const ratio = (k: number) => best[k]! / units(n, k) / (best[0]! / units(n, 0));
  for (let round = 1; round <= ROUNDS; round++) {
    for (let k = 0; k < 2; k++) best[k] = Math.min(best[k]!, time(n, k));
    const step = ratio(1);
    // Past the limit, or the largest then many times the others: they are timed again first, in case
    // one was held up. Work that grows as its square or faster is past the limit in every round.
    if (step >= LIMIT && round === ROUNDS) assert.fail(`${what} grows faster than its size: ${report(n, best.slice(0, 2))}`);
    if (step * step >= LIMIT && round < ROUNDS) continue;
    best[2] = Math.min(best[2]!, time(n, 2));
    if (round >= 2 && ratio(2) < LIMIT / 2) return;
  }
  const growth = ratio(2);
  if (growth >= LIMIT) {
    const exponent = 1 + Math.log(growth) / Math.log(sizeOf(2));
    assert.fail(
      `${what} grows faster than its size: ${report(n, best)}: ${growth.toFixed(1)} times the cost per unit at 64 times the size, ` +
        `as the size to the power ${exponent.toFixed(2)}; the limit is ${LIMIT}`,
    );
  }
}
