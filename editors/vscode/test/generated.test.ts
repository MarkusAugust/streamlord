import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { htmlElementInjectionGrammar, htmlInjectionGrammar, htmlPlaceholdersGrammar } from "../scripts/htmlGrammar.mjs";
import { grammarText, kotlinDslInjectionGrammar, kotlinInjectionGrammar, kotlinTemplateInjectionGrammar } from "../scripts/kotlinGrammar.mjs";
import { withExpressionWords } from "../scripts/expressionWords.mjs";
import { diagnose } from "../src/analysis.ts";

/** What `npm run build` writes from the catalog for VS Code's own HTML service and its snippets. */
describe("generated files", () => {
  it("html custom data and snippets are current and well-formed", () => {
    const data = JSON.parse(readFileSync(new URL("../html-customdata.json", import.meta.url), "utf8"));
    assert.equal(data.version, 1.1);
    const names = data.globalAttributes.map((a: { name: string }) => a.name);
    assert.ok(names.includes("data-on") && names.includes("data-persist"));
    assert.ok(data.globalAttributes.every((a: { description: { value: string }; references: unknown[] }) => a.description.value.length > 10 && a.references.length === 1));
    // The reference has data-nonce on its security page, and no anchor for it among the attributes.
    const nonce = data.globalAttributes.find((a: { name: string }) => a.name === "data-nonce");
    assert.equal(nonce.references[0].url, "https://data-star.dev/reference/security#content-security-policy");
    const snippets = JSON.parse(readFileSync(new URL("../snippets/html.json", import.meta.url), "utf8"));
    assert.equal(snippets["data-on"].body, 'data-on:${1:click}="${2:expression}"');
    // A value Datastar takes as text, not as an expression.
    assert.equal(snippets["data-nonce"].body, 'data-nonce="${2:value}"');
    assert.equal(snippets["data-preserve-attr"].body, 'data-preserve-attr="${2:value}"');
    const kotlin = JSON.parse(readFileSync(new URL("../snippets/kotlin.json", import.meta.url), "utf8"));
    assert.ok(Object.keys(kotlin).length >= 10);
  });

  it("an HTML snippet filled in as its placeholders suggest has no mistake in it", () => {
    const snippets: Record<string, { body: string; description: string }> = JSON.parse(readFileSync(new URL("../snippets/html.json", import.meta.url), "utf8"));
    // What two attributes need beside them: a request to follow, and the attribute that is filtered.
    const beside: Record<string, string> = { "data-indicator": ` data-on:click="@get('/x')"`, "data-on-signal-patch-filter": ' data-on-signal-patch="x()"' };
    const wrong = Object.entries(snippets).flatMap(([name, { body }]) => {
      const filled = body.replace(/\$\{\d+:((?:\\\}|[^}])*)\}/g, (_, value: string) => value.replaceAll("\\}", "}"));
      const tag = name === "data-nonce" ? "html" : "div";
      const found = diagnose(`<${tag} ${filled}${beside[name] ?? ""}></${tag}>`, false, "data-", [], null, null, "html", "/page.html");
      // That it needs Datastar Pro is so however it is filled in.
      return found.filter((i) => i.code !== "pro-attribute").map((i) => `${filled}: [${i.code}] ${i.message}`);
    });
    assert.deepEqual(wrong, []);
    assert.equal(snippets["data-computed"]?.body, 'data-computed:${1:name}="${2:expression}"');
    assert.equal(snippets["data-style"]?.body, 'data-style:${1:property}="${2:expression}"');
  });

  it("says Pro once in the description of a Pro snippet", () => {
    const snippets: Record<string, { description: string }> = JSON.parse(readFileSync(new URL("../snippets/html.json", import.meta.url), "utf8"));
    assert.deepEqual(Object.values(snippets).map((s) => s.description).filter((d) => (d.match(/\bPro\b/g) ?? []).length > 1), []);
    assert.match(snippets["data-persist"]?.description ?? "", /^Pro\. /);
  });

  // VS Code writes a command as its category, a colon and its title.
  it("no command's title repeats its category", () => {
    const { commands } = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8")).contributes;
    assert.deepEqual(commands.filter((c: { title: string; category: string }) => c.title.startsWith(c.category)), []);
  });

  // A hand edit to a generated grammar is lost at the next build: the generator is what to change.
  it("the generated grammars are what their generators write", () => {
    const catalog = JSON.parse(readFileSync(new URL("../../../catalog/datastar-1.0.5.json", import.meta.url), "utf8"));
    assert.equal(readFileSync(new URL("../syntaxes/kotlin-injection.tmLanguage.json", import.meta.url), "utf8"), grammarText(kotlinInjectionGrammar(catalog)));
    assert.equal(readFileSync(new URL("../syntaxes/kotlin-dsl-injection.tmLanguage.json", import.meta.url), "utf8"), grammarText(kotlinDslInjectionGrammar()));
    assert.equal(readFileSync(new URL("../syntaxes/html-injection.tmLanguage.json", import.meta.url), "utf8"), grammarText(htmlInjectionGrammar(catalog)));
    assert.equal(readFileSync(new URL("../syntaxes/html-element-injection.tmLanguage.json", import.meta.url), "utf8"), grammarText(htmlElementInjectionGrammar(htmlInjectionGrammar(catalog))));
    const syntax = JSON.parse(readFileSync(new URL("../../../catalog/template-syntax.json", import.meta.url), "utf8"));
    assert.equal(readFileSync(new URL("../syntaxes/placeholders-html-injection.tmLanguage.json", import.meta.url), "utf8"), grammarText(htmlPlaceholdersGrammar(syntax)));
    const expression = readFileSync(new URL("../syntaxes/datastar-expression.tmLanguage.json", import.meta.url), "utf8");
    const words = JSON.parse(readFileSync(new URL("../../../catalog/javascript-words.json", import.meta.url), "utf8"));
    assert.equal(expression, grammarText(withExpressionWords(JSON.parse(expression), words)), "the expression grammar's words");
    for (const n of [1, 2, 3] as const) {
      const file = `../syntaxes/kotlin-template${n === 1 ? "" : n}-injection.tmLanguage.json`;
      assert.equal(readFileSync(new URL(file, import.meta.url), "utf8"), grammarText(kotlinTemplateInjectionGrammar(n)), file);
    }
  });
});
