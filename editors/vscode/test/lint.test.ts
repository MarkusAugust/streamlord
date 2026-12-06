import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { Lint } from "../src/lint.ts";
import { rewriteAt, WorkspaceIndex } from "../src/analysis.ts";

describe("what the analysis finds in the open documents", () => {
  // Templates nested deeper than the stack: the analysis throws a RangeError on it.
  const tooDeep = 'val a = "' + '${"'.repeat(20_000) + "x" + '"}'.repeat(20_000) + '"';
  const flawed = 'val b = div { attributes["data-on:click"] = "@Post(\'/x\')" }';

  it("gives a document the analysis throws on no diagnostics and one line in the log, and reads the others", () => {
    const lines: string[] = [];
    const lint = new Lint((line) => lines.push(line));
    assert.deepEqual(lint.issues("file:///deep.kt", tooDeep, true, "data-", [], null, null), []);
    assert.equal(lint.issues("file:///flawed.kt", flawed, true, "data-", [], null, null).length, 1);
    assert.equal(lines.length, 1);
    assert.match(lines[0]!, /file:\/\/\/deep\.kt/);
    assert.match(lines[0]!, /Maximum call stack size exceeded/);
  });

  it("says it once while the document stays as it is, and again after it has been read", () => {
    const lines: string[] = [];
    const lint = new Lint((line) => lines.push(line));
    lint.issues("file:///deep.kt", tooDeep, true, "data-", [], null, null);
    lint.issues("file:///deep.kt", tooDeep + " ", true, "data-", [], null, null);
    assert.equal(lines.length, 1);
    lint.issues("file:///deep.kt", flawed, true, "data-", [], null, null);
    lint.issues("file:///deep.kt", tooDeep, true, "data-", [], null, null);
    assert.equal(lines.length, 2);
  });

  // The engine is named by VS Code's language id, so a file associated with an engine, or untitled, gets its rules, and else by the file's name.
  it("leaves each engine's own syntax out of the checks, and judges the rest", () => {
    const lint = new Lint(() => {});
    const issues = (language: string, page: string, key = "file:///page.x") => lint.issues(key, page, false, "data-", [], null, null, language).map((i) => i.code);
    const backtick = `<div data-text="\`Hi \${user.name!'x'}\`"></div>`;
    assert.deepEqual(issues("freemarker", backtick), [], "FreeMarker writes ${} inside a JavaScript template");
    assert.deepEqual(issues("freemarker", backtick, "untitled:Untitled-1"), [], "an untitled FreeMarker file");
    assert.deepEqual(issues("html", backtick), ["expression-syntax"], "JavaScript's own in an HTML file");
    assert.deepEqual(issues("html", backtick, "file:///t/page.ftl"), [], "a FreeMarker file VS Code calls HTML, by its name");
    assert.deepEqual(issues("freemarker", `<div data-text="<#if a>$a<#else>$b</#if>"></div>`), [], "a FreeMarker directive");
    assert.deepEqual(issues("php", `<div data-text="<?= htmlspecialchars("a") ?>"></div>`), [], "PHP");
    assert.deepEqual(issues("razor", `<div data-on:click="@@post('/save')" data-text="@Model.Name" data-show="@(Model.A + 1)"></div>`), [], "Razor");
    assert.deepEqual(issues("razor", `<input data-bind:@Model.Key><div data-signals:@(Model.K)="1"></div>`), [], "Razor in a name");
    // Razor writes @@ as the @ Datastar reads: the rest is judged.
    assert.deepEqual(issues("razor", `<div data-on:click="@@post('/save'"></div>`), ["expression-syntax"], "Razor's @@post( is Datastar's @post(");
    // Only the engine's placeholder is left out: what is around it is still judged.
    assert.deepEqual(issues("jte", "<div data-text=\"`Hi ${name}` + ((\"></div>"), ["expression-syntax"], "the rest of a jte value");
  });

  it("names the setting that turns off the check of signals the project does not declare", () => {
    const lint = new Lint(() => {});
    const [issue] = lint.issues("file:///page.html", `<p data-text="$nope"></p>`, false, "data-", [], [], null, "html");
    assert.equal(issue?.code, "unknown-signal");
    assert.equal(
      issue!.message,
      "No markup or code in the project defines the signal 'nope'. Declared by pages outside this project, or patched from JSON text built elsewhere? " +
        "Open the folder that holds both, or turn the setting streamlord.diagnostics.unknownSignals off.",
    );
  });

  it("leaves out what @Suppress with an inspection's name stands on, as IntelliJ does", () => {
    const lint = new Lint(() => {});
    const said = `fun said() = "<b data-text='1 +'></b><i data-text='\${'$'}nope'></i>"`;
    const page = (annotation: string) => `${annotation}\nfun suppressed(css: String) = "<style>$css</style>"\n${said}\n`;
    const codes = (annotation: string) => lint.issues("file:///Page.kt", page(annotation), true, "data-", [], [], null, "kotlin").map((i) => i.code);
    const all = codes("");
    assert.deepEqual([...all].sort(), ["expression-syntax", "unknown-signal", "unsafe-interpolation"], all.join());
    const below = all.filter((code) => code !== "unsafe-interpolation");
    assert.deepEqual(codes('@Suppress("KotlinInterpolationInspection")'), below, "the function it stands on alone");
    assert.deepEqual(codes('@file:Suppress("DatastarExpressionInspection", "UnknownSignalInspection")'), ["unsafe-interpolation"], "the file");
  });
});

it("a workspace with the official SDK and nothing of Streamlord gets no advice it cannot follow", () => {
  const index = new WorkspaceIndex("data-");
  const view = 'fun view(q: String) = "<p>$q</p>"\n';
  const said = () => new Lint(() => {}).issues("file:///View.kt", view, true, "data-", [], null, null, "kotlin", index.withoutStreamlord())[0]!.message;
  assert.match(said(), /interpolate/);
  assert.equal(index.put("Sse.kt", "import dev.datastar.kotlin.sdk.blocking.ServerSentEventGenerator\n", "kotlin", true), true);
  assert.doesNotMatch(said(), /interpolate/);
  assert.equal(rewriteAt(view, 24, 24, "data-", [], index.withoutStreamlord()) ?? null, null);
  assert.equal(index.put("Ours.kt", "import io.github.markusaugust.streamlord.core.domain.Html\n", "kotlin", true), true);
  assert.match(said(), /interpolate/);
});
