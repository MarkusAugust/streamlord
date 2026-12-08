import { describe, it, mock } from "node:test";
import assert from "node:assert/strict";
import { Later } from "../src/later.ts";

describe("work put off until a document has been left alone", () => {
  it("runs once for a key, a while after the last request for it", () => {
    mock.timers.enable({ apis: ["setTimeout"] });
    try {
      const ran: string[] = [];
      const later = new Later(250);
      later.request("a", () => ran.push("first"));
      mock.timers.tick(200);
      later.request("a", () => ran.push("second"));
      later.request("b", () => ran.push("other"));
      mock.timers.tick(200);
      assert.deepEqual(ran, []);
      mock.timers.tick(50);
      assert.deepEqual(ran, ["second", "other"]);
    } finally {
      mock.timers.reset();
    }
  });

  // A document closed right after an edit would get its diagnostics back, with no editor to clear them from.
  it("never runs for a key that was dropped, nor for any once it is disposed", () => {
    mock.timers.enable({ apis: ["setTimeout"] });
    try {
      const ran: string[] = [];
      const later = new Later(250);
      later.request("closed", () => ran.push("closed"));
      later.request("open", () => ran.push("open"));
      later.drop("closed");
      mock.timers.tick(250);
      assert.deepEqual(ran, ["open"]);
      later.request("open", () => ran.push("after"));
      later.dispose();
      mock.timers.tick(250);
      assert.deepEqual(ran, ["open"]);
    } finally {
      mock.timers.reset();
    }
  });
});
