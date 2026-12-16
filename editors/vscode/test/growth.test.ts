import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { assertGrowsLinearly } from "./growth.ts";

/** What assertGrowsLinearly lets through and what it stops, as GrowthTest.kt holds its Kotlin twin to. */
describe("assertGrowsLinearly", () => {
  // Work that takes no time but moves a clock of its own, so a machine of any speed can be played.
  // [slowed] is asked for each call's number. Where it [remembers], an input the same as the one
  // before costs a tenth, as the markup's walk of the text it read last does.
  const machine = (cost: (n: number) => number, slowed: (call: number) => number = () => 1, remembers = false) => {
    let at = 0;
    let calls = 0;
    let largest = 0;
    let last = -1;
    return {
      calls: () => calls,
      largest: () => largest,
      measure: () =>
        assertGrowsLinearly(
          "played",
          96,
          (n) => n,
          (n) => {
            largest = Math.max(largest, n);
            const again = remembers && n === last;
            last = n;
            at += (cost(n) * slowed(calls++)) / (again ? 10 : 1);
          },
          () => at,
        ),
    };
  };
  const power = (perUnit: number, exponent: number) => (n: number) => perUnit * n ** exponent;

  it("fails nothing that grows with its size on a machine so slow that a measurement takes many seconds", () => {
    machine(power(0.525, 1.21)).measure();
    machine(power(1.64, 1)).measure();
  });

  it("passes a cost that steps up once and then grows with the size, on a machine of any speed", () => {
    for (const perUnit of [0.005, 0.8]) machine((n) => perUnit * n * (n > 96 ? 3 : 1)).measure();
  });

  it("fails nothing when the middle size is held up past the limit in one round", () => {
    // As a busy machine did to the grammar's test: 81.8 ms for 64 at 10, 691.8 ms for 8 at 80.
    const firstRound = 3 * (64 + 8);
    machine(power(0.01, 1), (call) => (call >= firstRound + 64 && call < firstRound + 72 ? 12 : 1)).measure();
  });

  it("fails the cube on the two smaller sizes, and never times the largest", () => {
    const played = machine(power(0.001, 3));
    assert.throws(() => played.measure(), assert.AssertionError);
    assert.ok(played.largest() < 96 * 64, `timed an input of ${played.largest()}`);
  });

  it("settles work well under the limit in two rounds", () => {
    const played = machine(power(0.01, 1.1));
    played.measure();
    assert.ok(played.calls() <= 3 * (64 + 8) + 2 * (64 + 8 + 1), `${played.calls()} calls`);
  });

  it("times work that remembers the input it read last on inputs it has not just read", () => {
    // The markup's walk of the text it read last: 152.7 ms for 64 at 2000 against 1351.0 ms for 1 at 128000.
    machine(power(0.01, 1), undefined, true).measure();
    assert.throws(() => machine(power(0.001, 2), undefined, true).measure(), assert.AssertionError);
  });

  it("fails inputs that do not change with the size, since work that keeps what it read last is not timed on them", () => {
    let at = 0;
    assert.throws(
      () => assertGrowsLinearly("one page", 96, () => "<table>", () => (at += 0.01), () => at),
      (e: Error) => e instanceof assert.AssertionError && e.message.includes("one page"),
    );
  });

  it("fails the square, and what lies between it and the limit", () => {
    assert.throws(() => machine(power(0.001, 2)).measure(), assert.AssertionError);
    assert.throws(() => machine(power(0.04, 1.75)).measure(), assert.AssertionError);
  });
});
