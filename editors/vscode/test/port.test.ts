import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import {
  SignalReplay,
  baseUrlSuggestion,
  complete,
  diagnose,
  driftFactsOf,
  environment,
  findRoutes,
  hover,
  parseHeaderLines,
  signalPlaces,
  signalSiteAt,
  signatureHelp,
  signalsOf,
  StreamReader,
  streamRequest,
  variableCompletions,
  type DriftFacts,
  type Fix,
  type Issue,
} from "../src/analysis.ts";

/**
 * The port as the adapters meet it: the Kotlin analysis compiled to JavaScript, handing plain
 * objects over. The corpus in `fixtures/corpus`, which the analysis's own tests judge case by case
 * on the JVM and on Node, is run through it once more here, for what only this side of the
 * boundary can show.
 */

interface Expected {
  code: string;
  start?: number;
  end?: number;
  severity?: string;
  message?: string;
  fixes?: string[];
}
interface Case {
  name: string;
  source: string;
  prefix?: string;
  constants?: string[];
  /** The file's path, whose extension names the template engine that writes into it. */
  path?: string;
  /** What a host knows of the project beyond the file: whether it has streamlord-kotlinx-html, whether it has core, which calls are not Streamlord's. */
  htmlDsl?: boolean;
  core?: boolean;
  foreign?: string[];
  issues: Expected[];
}

/** The source with a fix applied: its own replacement and the edits it brings, the last first. */
function applied(source: string, fix: Fix): string {
  const edits = [{ start: fix.start, end: fix.end, text: fix.text }, ...(fix.edits ?? [])].sort((a, b) => b.start - a.start);
  return edits.reduce((text, e) => text.slice(0, e.start) + e.text + text.slice(e.end), source);
}

const byCode = (a: Issue, b: Issue) => ((a.code ?? "") < (b.code ?? "") ? -1 : (a.code ?? "") > (b.code ?? "") ? 1 : 0);
const dir = new URL("./fixtures/corpus/", import.meta.url);

/**
 * The files whose cases call the DSL without importing it, which the corpus reads as a host that
 * leaves the file's modules open. The port reads them from the imports, as the editor has to, so
 * those cases are the analysis's own suites' to judge.
 */
const MODULES_LEFT_OPEN = new Set(["kotlin.json", "kotlin-sdk.json"]);

describe("the corpus through the port", () => {
  let judged = 0;
  for (const file of readdirSync(dir).sort()) {
    const corpus = JSON.parse(readFileSync(new URL(file, dir), "utf8")) as { kind: string; cases: Case[] };
    // The checks no adapter asks for are not the port's to run.
    if ((corpus.kind !== "html" && corpus.kind !== "kotlin") || MODULES_LEFT_OPEN.has(file)) continue;
    it(`judges every case in ${file} as written`, () => {
      for (const c of corpus.cases) {
        // What a host knows beyond the text it cannot tell the port.
        if (c.htmlDsl !== undefined || c.core !== undefined || c.foreign !== undefined) continue;
        const found = diagnose(c.source, corpus.kind === "kotlin", c.prefix ?? "data-", c.constants ?? [], null, null, null, c.path ?? null);
        const actual = [...found].sort((a, b) => a.start - b.start || a.end - b.end || byCode(a, b));
        const seen = actual.map((i, n) => {
          const o: Expected = { code: i.code ?? "" };
          // An expected issue without a range is checked by code only; a severity or a message is checked where the case gives one.
          if (c.issues[n]?.start !== undefined || !c.issues[n]) Object.assign(o, { start: i.start, end: i.end });
          if (c.issues[n]?.severity !== undefined) o.severity = i.severity;
          if (c.issues[n]?.message !== undefined) o.message = i.message;
          if (i.fixes?.length) o.fixes = i.fixes.map((f) => applied(c.source, f));
          return o;
        });
        assert.deepEqual(seen, c.issues, `${file}: ${c.name}`);
        judged++;
      }
    });
  }
  it("reaches most of the corpus", () => assert.ok(judged > 400, `judged ${judged} cases`));
});

describe("what crosses the port", () => {
  const html = `<div data-signals:count="0" data-text="$cuont" data-on:click="@gett('/x')"></div>`;

  it("is plain: own properties, arrays and strings that survive JSON", () => {
    const issues = diagnose(html, false, "data-", [], ["count"], null);
    assert.ok(Array.isArray(issues));
    const unknown = issues.find((i) => i.code === "unknown-signal");
    assert.ok(unknown, JSON.stringify(issues));
    assert.equal(Object.getPrototypeOf(unknown), Object.prototype);
    assert.deepEqual(JSON.parse(JSON.stringify(unknown)), unknown);
    assert.equal(typeof unknown.start, "number");
    assert.equal(unknown.severity, "warning");
  });

  it("leaves an optional property out where there is nothing to say", () => {
    const [issue] = diagnose(`<div data-text="1 +"></div>`, false, "data-", [], null, null);
    assert.ok(issue);
    assert.equal("fixes" in issue, false);
    assert.equal(issue.fixes ?? null, null);
  });

  it("makes a fix's text when it is read, and the same each time", () => {
    const fixes = diagnose(html, false, "data-", [], ["count"], null).flatMap((i) => i.fixes ?? []);
    assert.ok(fixes.length > 0);
    for (const fix of fixes) {
      assert.equal(typeof fix.text, "string");
      assert.equal(fix.text, fix.text);
      assert.ok(Object.keys(fix).includes("text"));
    }
  });

  it("reports a signal no file defines only when told what the workspace defines", () => {
    const codes = (defined: string[] | null) => diagnose(html, false, "data-", [], defined, null).map((i) => i.code);
    assert.equal(codes(null).includes("unknown-signal"), false);
    assert.equal(codes(["count"]).includes("unknown-signal"), true);
    assert.equal(codes(["count", "cuont"]).includes("unknown-signal"), false);
  });

  it("reports a signal a handler reads that no page declares, only when told what the other files declare", () => {
    const handler = `fun Route.search() {\n    get("/s") { val q = call.readSignals().string("query") }\n}`;
    const codes = (others: DriftFacts[] | null) => diagnose(handler, true, "data-", [], [], others).map((i) => i.code);
    assert.deepEqual(codes(null), []);
    assert.deepEqual(codes([]), ["signal-never-declared"]);
    assert.deepEqual(codes([driftFactsOf(`<input data-bind:query>`, false, "data-")]), []);
  });

  it("reads what the file itself declares with the prefix it is given, as IntelliJ does", () => {
    const file = `fun Route.search() {\n    get("/s") { val q = call.readSignals().string("query") }\n}\nfun FlowContent.page() { input { attributes["data-ds-bind:query"] = "" } }`;
    assert.deepEqual(diagnose(file, true, "data-ds-", [], [], []).map((i) => i.code), []);
  });

  it("reports a property of a class another file reads signals into, which no page declares", () => {
    const form = `import kotlinx.serialization.Serializable\n\n@Serializable\ndata class Form(val query: String, val page: Int)`;
    const reads = driftFactsOf(`fun Route.search() {\n    post("/s") { val form = call.readSignals<Form>() }\n}`, true, "data-");
    const page = driftFactsOf(`<input data-bind:query>`, false, "data-");
    const [issue, ...rest] = diagnose(form, true, "data-", [], [], [reads, page]);
    assert.deepEqual(rest, []);
    assert.deepEqual(issue && [issue.code, form.slice(issue.start, issue.end)], ["signal-never-declared", "page"]);
    assert.deepEqual(diagnose(form, true, "data-", [], [], [page]), []);
  });

  it("names the prefix setting as VS Code names it", () => {
    const [issue] = diagnose(`<div data-star-on:click="x()"></div>`, false, "data-", [], null, null);
    assert.equal(issue?.code, "prefix-mismatch");
    assert.equal(issue?.message, "This is an aliased Datastar attribute, but the prefix is set to data-. Check streamlord.attributePrefix.");
  });

  it("reads a Kotlin file with the modules its imports show", () => {
    const call = `fun page() = div { dataText("1 +") }`;
    const withDsl = `import no.sobernetics.streamlord.html.dataText\n${call}`;
    assert.deepEqual(diagnose(call, true, "data-", [], null, null), []);
    assert.equal(diagnose(withDsl, true, "data-", [], null, null).length, 1);
  });

  it("takes back what it handed out", () => {
    const places = signalPlaces(html, false, "data-");
    const defined = signalsOf(html, false, "data-").definitions;
    assert.deepEqual(defined, ["count"]);
    const site = signalSiteAt(places, defined, html.indexOf("count") + 1);
    assert.deepEqual(site && { signal: site.signal, kind: site.declaration?.kind }, { signal: "count", kind: "key" });
  });

  it("hands completion over as data", () => {
    const [item] = complete("<div data-on:click__deb", 23, false, "data-", [], [], [], true).filter((i) => i.label === "debounce");
    assert.deepEqual(JSON.parse(JSON.stringify(item)), {
      label: "debounce",
      kind: "modifier",
      replaceFrom: 20,
      replaceTo: 23,
      snippet: { text: "debounce.500ms", places: [{ start: 9, end: 14, choices: [] }] },
      detail: "__debounce.<duration>",
      doc:
        "**__debounce** on data-on\n\nDebounce the event listener.\n\n**Tags:**  \n`.500ms`: the duration, in milliseconds, or `.1s` in seconds.  \n" +
        "`.leading`: Debounce with leading edge.  \n`.notrailing`: Debounce without trailing edge.\n\n`.leading` and `.notrailing` come after the duration.",
    });
    assert.deepEqual(signatureHelp("<div data-on:click=\"@get('/x', ", 30, false, "data-")?.parameters, [[5, 8], [10, 18]]);
  });

  it("gives no help in a comment of the engine the document's language or its path names (#517)", () => {
    const text = "@* <div data-text=\"$co\" data-on:load=\"@get('/x')\"></div> *@";
    const value = text.indexOf("$co") + 3;
    const call = text.indexOf("@get(") + 5;
    for (const [languageId, path, answers] of [
      ["razor", "/w/page.html", false],
      ["html", "/w/page.cshtml", false],
      ["html", "/w/page.html", true],
    ] as const) {
      const what = `${languageId} ${path}`;
      assert.equal(complete(text, value, false, "data-", ["count"], [], [], true, languageId, path).length > 0, answers, `completion, ${what}`);
      assert.equal(hover(text, call - 2, false, "data-", languageId, path) !== null, answers, `hover, ${what}`);
      assert.equal(signatureHelp(text, call, false, "data-", languageId, path) !== null, answers, `parameter help, ${what}`);
      assert.equal(signalPlaces(text, false, "data-", path, languageId).reads.length > 0, answers, `reads, ${what}`);
    }
  });

  it("opens a route as the request the inspector sends", () => {
    const [route] = findRoutes(`fun Route.x() { get("/items/{id}") { call.respondText("") } }`);
    assert.deepEqual(route && { method: route.method, path: route.path, url: route.request.url }, { method: "GET", path: "/items/{id}", url: "{{baseUrl}}/items/{{id}}" });
  });

  it("reads a stream chunk by chunk and folds a patch into the store", () => {
    const reader = new StreamReader();
    assert.deepEqual(reader.feed(": hello\n\nevent: datastar-patch-signals\ndata: signals {\"a\""), [{ quiet: ": hello" }]);
    const [event] = reader.feed(": 1}\n\n");
    assert.equal(event?.frame?.event, "datastar-patch-signals");
    assert.equal(event?.frame?.id, null);
    assert.equal(typeof event?.frame?.receivedAt, "number");
    const patched = applySignalPatch(`{"b":2}`, event?.frame?.args.signals);
    assert.deepEqual({ ...patched, store: JSON.parse(patched.store) }, { store: { b: 2, a: 1 } });
    const refused = applySignalPatch(`{"b":2}`, `{"a":1,"__proto__":{"x":1}}`);
    assert.deepEqual(JSON.parse(refused.store), { b: 2, a: 1 });
    assert.match(refused.message ?? "", /^Streamlord refuses this signal patch on purpose: .* The store shown keeps the keys before it\.$/);
  });
  it("keeps a header whatever it is named", () => {
    const headers = parseHeaderLines("__proto__: a\nconstructor: b\ntoString: c\nX-Token: d");
    assert.deepEqual(Object.entries(headers), [["__proto__", "a"], ["constructor", "b"], ["toString", "c"], ["X-Token", "d"]]);
    const sent = streamRequest("http://localhost:8080/x", "GET", "{}", headers).headers as Record<string, string>;
    assert.deepEqual([sent["__proto__"], sent["constructor"], sent["toString"], sent["X-Token"]], ["a", "b", "c", "d"]);
  });

  it("answers for a field it does not know as for none of those it knows", () => {
    const vars = environment(`{"baseUrl":"http://localhost:1","params":{"token":"t"}}`, "http://localhost:8080", undefined, undefined).vars;
    // A field that is none of the three takes the params, and none of the variables with a field of their own.
    assert.deepEqual(variableCompletions("{{", 2, "nowhere", vars)?.items.map((v) => v.name), ["token"]);
    assert.equal(variableCompletions("{{b", 3, "nowhere", vars), null);
    assert.equal(baseUrlSuggestion(vars, "http://localhost:2", "demo"), "http://localhost:2");
  });
  it("folds a patch nested deeper than the SDK reads from a request, as the client does", () => {
    const deep = '{"a":'.repeat(200) + "1" + "}".repeat(200);
    const patched = applySignalPatch(`{"b":2}`, deep);
    assert.deepEqual([patched.store, patched.message], [`{"b":2,"a":${deep.slice(5, -1)}}`, undefined]);
    // And once more into the store that now holds it.
    assert.equal(applySignalPatch(patched.store, deep).store, patched.store);
  });
  it("leaves the store as it was for a patch too deep or too long to fold, and says so", () => {
    for (const patch of ['{"a":'.repeat(200_000) + "1" + "}".repeat(200_000), '{"a":1' + "0".repeat(1000) + "}"]) {
      const patched = applySignalPatch(`{"b":2}`, patch);
      assert.equal(patched.store, `{"b":2}`);
      assert.match(patched.message ?? "", /the client takes.*left as it was/);
    }
  });
});

/** A frame of a signal patch, as the stream reader hands one over. */
const signalPatch = (signals: string) => ({ event: "datastar-patch-signals", id: null, retry: null, args: { signals }, raw: "", receivedAt: 0 });

/** The store after `patch` lands on one that holds `store`, and what is said of it, through the replay the extension keeps. */
function applySignalPatch(store: string, patch: string): { store: string; message?: string } {
  const replay = new SignalReplay();
  replay.add(signalPatch(store));
  const message = replay.add(signalPatch(patch));
  return { store: replay.view().store, ...(message ? { message } : {}) };
}

describe("the replay of the signal store, through the port", () => {
  it("keeps the store after each event and steps through them, the newer ones said", () => {
    const replay = new SignalReplay();
    replay.add(signalPatch('{"a":1,"b":{"c":2}}'));
    replay.add({ event: "datastar-patch-elements", id: null, retry: null, args: { elements: "<p>x</p>" }, raw: "", receivedAt: 0 });
    replay.add(signalPatch('{"b":{"c":null},"d":4}'));
    assert.deepEqual(replay.view(), { store: '{"a":1,"b":{},"d":4}', at: null, newest: 3, label: "Live", back: true, forward: false, live: true });
    replay.back();
    replay.back();
    assert.deepEqual(replay.view(), { store: '{"a":1,"b":{"c":2}}', at: 2, newest: 3, label: "At event #2, 1 newer", back: true, forward: true, live: false });
    replay.add(signalPatch('{"e":5}'));
    assert.equal(replay.view().label, "At event #2, 2 newer");
    replay.forward();
    assert.equal(replay.view().at, 3);
    replay.toLive();
    assert.equal(replay.view().store, '{"a":1,"b":{},"d":4,"e":5}');
    replay.reset();
    assert.equal(replay.view().store, "{}");
    replay.clear();
    assert.deepEqual(replay.view(), { store: "{}", at: null, newest: 0, label: "Live", back: false, forward: false, live: true });
  });
});
