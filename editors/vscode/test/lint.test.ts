import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { Lint } from "../src/lint.ts";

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
    // What the engine writes into an expression is a value from outside, value-as-expression, by the same rules.
    assert.deepEqual(issues("freemarker", backtick), ["value-as-expression"], "FreeMarker writes ${} inside a JavaScript template");
    assert.deepEqual(issues("freemarker", backtick, "untitled:Untitled-1"), ["value-as-expression"], "an untitled FreeMarker file");
    assert.deepEqual(issues("html", backtick), ["expression-syntax"], "JavaScript's own in an HTML file");
    assert.deepEqual(issues("html", backtick, "file:///t/page.ftl"), ["value-as-expression"], "a FreeMarker file VS Code calls HTML, by its name");
    assert.deepEqual(issues("freemarker", `<div data-text="<#if a>$a<#else>$b</#if>"></div>`), [], "a FreeMarker directive");
    assert.deepEqual(issues("php", `<div data-text="<?= htmlspecialchars("a") ?>"></div>`), ["value-as-expression"], "PHP");
    assert.deepEqual(issues("razor", `<div data-on:click="@@post('/save')" data-text="@Model.Name" data-show="@(Model.A + 1)"></div>`), ["value-as-expression", "value-as-expression"], "Razor");
    assert.deepEqual(issues("razor", `<input data-bind:@Model.Key><div data-signals:@(Model.K)="1"></div>`), [], "Razor in a name");
    // Razor writes @@ as the @ Datastar reads: the rest is judged.
    assert.deepEqual(issues("razor", `<div data-on:click="@@post('/save'"></div>`), ["expression-syntax"], "Razor's @@post( is Datastar's @post(");
    // Only the engine's placeholder is left out: what is around it is still judged.
    assert.deepEqual(issues("jte", "<div data-text=\"`Hi ${name}` + ((\"></div>"), ["value-as-expression", "expression-syntax"], "the rest of a jte value");
    // A comment of the engine's own holds no markup; where the engine is not known, the markup in it is read.
    const shw = `<div data-shw="$a"></div>`;
    assert.deepEqual(issues("razor", `@* ${shw} *@`), [], "a Razor comment");
    assert.deepEqual(issues("blade", `{{--\n${shw}\n--}}`), [], "a Blade comment over lines");
    assert.deepEqual(issues("erb", `<%# ${shw} %>`), [], "an ERB comment");
    assert.deepEqual(issues("ejs", `<%# ${shw} %>`), [], "an EJS comment");
    assert.deepEqual(issues("gotemplate", `{{/* ${shw} */}}`), [], "a Go template comment");
    assert.deepEqual(issues("aspnetcorerazor", `@*\n${shw}\n*@`), [], "a Razor comment over lines");
    assert.deepEqual(issues("velocity", `#* ${shw} *#`), [], "a Velocity comment");
    assert.deepEqual(issues("html", `{{-- ${shw} --}}`, "file:///t/page.blade.php"), [], "a Blade file VS Code calls HTML, by its name");
    assert.deepEqual(issues("html", `@* ${shw} *@`), ["unknown-attribute"], "an HTML file");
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
    const said = `fun FlowContent.said() = b { dataText("1 +"); dataShow("\${'$'}nope") }`;
    const imports = "import no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n";
    const body = `fun FlowContent.suppressed(css: String) = div { dataOnClick("go('$css')") }\n${said}\n`;
    // A file annotation stands before the imports, one on a function before the function.
    const page = (annotation: string) => (annotation.startsWith("@file:") ? `${annotation}\n${imports}${body}` : `${imports}${annotation}\n${body}`);
    const codes = (annotation: string) => lint.issues("file:///Page.kt", page(annotation), true, "data-", [], [], null, "kotlin").map((i) => i.code);
    const all = codes("");
    assert.deepEqual([...all].sort(), ["expression-syntax", "unknown-signal", "unsafe-interpolation"], all.join());
    const below = all.filter((code) => code !== "unsafe-interpolation");
    assert.deepEqual(codes('@Suppress("KotlinInterpolationInspection")'), below, "the function it stands on alone");
    assert.deepEqual(codes('@file:Suppress("DatastarExpressionInspection", "UnknownSignalInspection")'), ["unsafe-interpolation"], "the file");
  });
});
