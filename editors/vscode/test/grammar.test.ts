import { describe, it, before } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import type * as textmate from "vscode-textmate";
import { assertGrowsLinearly } from "./growth.ts";

/**
 * Tokenizes samples through the real TextMate engine with our grammars injected into minimal
 * host grammars, and asserts the scopes that carry colors.
 */

const require = createRequire(import.meta.url);
// Both packages are CommonJS/UMD; load them through require so their exports resolve.
const tm: typeof textmate = require("vscode-textmate");
const oniguruma: typeof import("vscode-oniguruma") = require("vscode-oniguruma");
const root = new URL("../", import.meta.url);
const read = (rel: string) => JSON.parse(readFileSync(new URL(rel, root), "utf8")) as textmate.IRawGrammar;

const grammars: Record<string, textmate.IRawGrammar> = {
  "source.kotlin": read("test/fixtures/host-kotlin.json"),
  "text.html.basic": read("test/fixtures/host-html.json"),
  "source.datastar": read("syntaxes/datastar-expression.tmLanguage.json"),
  "streamlord.kotlin.injection": read("syntaxes/kotlin-injection.tmLanguage.json"),
  "streamlord.kotlin.dsl.injection": read("syntaxes/kotlin-dsl-injection.tmLanguage.json"),
  "streamlord.html.injection": read("syntaxes/html-injection.tmLanguage.json"),
  "streamlord.kotlin.template.injection": read("syntaxes/kotlin-template-injection.tmLanguage.json"),
  "streamlord.kotlin.template2.injection": read("syntaxes/kotlin-template2-injection.tmLanguage.json"),
  // VS Code's own Handlebars grammar, which brings its own tags; a template language that wraps HTML as jte's does.
  "text.html.handlebars": read("test/fixtures/host-handlebars.json"),
  // The grammars of maj2c.jte-template-syntax-highlight (.jte and .kte) and dawhite.mustache, as they ship; see host-grammars-LICENSES.txt.
  "text.html.jte": read("test/fixtures/host-jte.json"),
  // VS Code's own Java grammar, which the jte grammar's placeholders hold; an empty stand-in here.
  "source.java": { scopeName: "source.java", patterns: [] } as unknown as textmate.IRawGrammar,
  "source.mustache": tm.parseRawGrammar(readFileSync(new URL("test/fixtures/host-mustache.tmLanguage", root), "utf8"), "host-mustache.tmLanguage"),
  "streamlord.placeholders.jte.injection": read("syntaxes/placeholders-jte-injection.tmLanguage.json"),
  "streamlord.placeholders.handlebars.injection": read("syntaxes/placeholders-handlebars-injection.tmLanguage.json"),
  "streamlord.placeholders.mustache.injection": read("syntaxes/placeholders-mustache-injection.tmLanguage.json"),
  "streamlord.placeholders.html.injection": read("syntaxes/placeholders-html-injection.tmLanguage.json"),
  "streamlord.placeholders.freemarker.injection": read("syntaxes/placeholders-freemarker-injection.tmLanguage.json"),
  "streamlord.placeholders.velocity.injection": read("syntaxes/placeholders-velocity-injection.tmLanguage.json"),
  "streamlord.placeholders.razor.injection": read("syntaxes/placeholders-razor-injection.tmLanguage.json"),
  "streamlord.html.element.injection": read("syntaxes/html-element-injection.tmLanguage.json"),
  "streamlord.kotlin.template3.injection": read("syntaxes/kotlin-template3-injection.tmLanguage.json"),
  "text.html.derivative": { scopeName: "text.html.derivative", patterns: [{ include: "text.html.basic" }] } as unknown as textmate.IRawGrammar,
  // Stand-ins for the template languages whose grammars other extensions bring, each with the rules of its own the injections name.
  "text.html.ftl": {
    scopeName: "text.html.ftl",
    patterns: [{ include: "text.html.basic" }],
    repository: {
      interpolation: { begin: "(\\$|#)\\{", end: "\\}", name: "meta.interpolation.freemarker" },
      directive: { begin: "</?(#)([A-Za-z_][A-Za-z0-9_-]*)", end: ">", name: "meta.directive.freemarker" },
    },
  } as unknown as textmate.IRawGrammar,
  "text.html.velocity": { scopeName: "text.html.velocity", patterns: [{ include: "text.html.basic" }, { include: "text.velocity" }] } as unknown as textmate.IRawGrammar,
  "text.velocity": {
    scopeName: "text.velocity",
    patterns: [{ include: "#directives" }],
    repository: { directives: { begin: "((#)\\b(?:if|elseif|foreach)\\b)\\s*(\\()", end: "(\\))", name: "source.velocity.embedded" } },
  } as unknown as textmate.IRawGrammar,
  "text.html.cshtml": {
    scopeName: "text.html.cshtml",
    patterns: [{ include: "text.html.basic" }],
    repository: { "explicit-razor-expression": { begin: "(@)\\(", end: "\\)", name: "meta.expression.explicit.cshtml" } },
  } as unknown as textmate.IRawGrammar,
  // Twig's and PHP's grammars bring their tags as injections of their own, which reach into any region of the file.
  "text.html.twig": {
    scopeName: "text.html.twig",
    patterns: [{ include: "text.html.basic" }],
    injections: { "L:text.html.twig -comment": { patterns: [{ begin: "\\{\\{", end: "\\}\\}", name: "meta.tag.template.value.twig" }] } },
  } as unknown as textmate.IRawGrammar,
  "text.html.php": {
    scopeName: "text.html.php",
    patterns: [{ include: "text.html.basic" }],
    injections: { "L:text.html.php meta.tag": { patterns: [{ begin: "<\\?(?:php|=)", end: "\\?>", name: "meta.embedded.line.php" }] } },
  } as unknown as textmate.IRawGrammar,
};

/** The extension's grammars, injected where its package.json says, as VS Code injects them. */
const contributed = (JSON.parse(readFileSync(new URL("package.json", root), "utf8")) as { contributes: { grammars: { scopeName: string; injectTo?: string[] }[] } }).contributes.grammars;

let registry: textmate.Registry;

before(async () => {
  const wasm = readFileSync(require.resolve("vscode-oniguruma/release/onig.wasm"));
  await oniguruma.loadWASM(wasm.buffer.slice(wasm.byteOffset, wasm.byteOffset + wasm.byteLength) as ArrayBuffer);
  registry = new tm.Registry({
    onigLib: Promise.resolve({
      createOnigScanner: (patterns: string[]) => new oniguruma.OnigScanner(patterns),
      createOnigString: (s: string) => new oniguruma.OnigString(s),
    }),
    loadGrammar: async (scope: string) => grammars[scope] ?? null,
    getInjections: (scope: string) => contributed.filter((g) => g.injectTo?.includes(scope)).map((g) => g.scopeName),
  });
});

/** The tokens Kotlin's grammar gives a line by itself, with none of the extension's grammars injected. */
async function baseTokens(line: string): Promise<{ text: string; scopes: string[] }[]> {
  const plain = new tm.Registry({
    onigLib: Promise.resolve({
      createOnigScanner: (patterns: string[]) => new oniguruma.OnigScanner(patterns),
      createOnigString: (s: string) => new oniguruma.OnigString(s),
    }),
    loadGrammar: async (scope: string) => grammars[scope] ?? null,
  });
  const grammar = await plain.loadGrammar("source.kotlin");
  assert.ok(grammar);
  return grammar.tokenizeLine(line, tm.INITIAL).tokens.map((t) => ({ text: line.slice(t.startIndex, t.endIndex), scopes: t.scopes }));
}

/** The DSL's import, after which a file's DSL calls are Streamlord's. */
const DSL_IMPORT = "import no.sobernetics.streamlord.html.*";

/** A reader of one line of `scope`, loaded first so a timing measures the reading alone; a Kotlin line follows the DSL's import. */
async function lineReader(scope: string): Promise<(line: string) => void> {
  const grammar = await registry.loadGrammar(scope);
  assert.ok(grammar);
  const start = scope === "source.kotlin" ? grammar.tokenizeLine(DSL_IMPORT, tm.INITIAL).ruleStack : tm.INITIAL;
  return (line) => void grammar.tokenizeLine(line, start);
}

/** The tokens of `line`; a Kotlin line is read in a file that imports the DSL, unless `withDsl` is false. */
async function tokens(scope: string, line: string, withDsl = true): Promise<{ text: string; scopes: string[] }[]> {
  if (scope === "source.kotlin" && withDsl) return (await tokenLines(scope, [DSL_IMPORT, line]))[1]!;
  const grammar = await registry.loadGrammar(scope);
  assert.ok(grammar);
  const result = grammar.tokenizeLine(line, tm.INITIAL);
  return result.tokens.map((t) => ({ text: line.slice(t.startIndex, t.endIndex), scopes: t.scopes }));
}

const scopeOf = (toks: { text: string; scopes: string[] }[], text: string) => toks.find((t) => t.text === text)?.scopes.join(" ") ?? `<no token '${text}'>`;

/** Tokenize several lines in sequence, carrying the rule stack, and return the tokens of each line. */
async function tokenLines(scope: string, lines: string[]): Promise<{ text: string; scopes: string[] }[][]> {
  const grammar = await registry.loadGrammar(scope);
  assert.ok(grammar);
  let stack = tm.INITIAL;
  const out: { text: string; scopes: string[] }[][] = [];
  for (const line of lines) {
    const result = grammar.tokenizeLine(line, stack);
    out.push(result.tokens.map((t) => ({ text: line.slice(t.startIndex, t.endIndex), scopes: t.scopes })));
    stack = result.ruleStack;
  }
  return out;
}

describe("kotlin injection grammar", () => {
  // A file calls the DSL's top-level functions only through its import, so without one a DSL-named call is somebody else's.
  it("colours a DSL call only in a file that imports the DSL", async () => {
    const call = `dataText("\\$count + 1")`;
    const embedded = (t: { text: string; scopes: string[] }[]) => t.some((x) => x.scopes.includes("meta.embedded.inline.datastar"));
    assert.ok(embedded(await tokens("source.kotlin", call)), "with the import");
    assert.ok(!embedded(await tokens("source.kotlin", call, false)), "without it");
    const inPackage = await tokenLines("source.kotlin", ["package no.sobernetics.streamlord.html", call]);
    assert.ok(embedded(inPackage[1]!), "in the DSL's own package");
    // An import inside a comment or a raw string opens nothing, and a name that only starts as the package is another.
    for (const [why, lines] of [
      ["in a block comment", ["/*", DSL_IMPORT, "*/", call]],
      ["in a raw string", ['val sample = """', DSL_IMPORT, '"""', call]],
      ["another package", ["package no.sobernetics.streamlord.htmlx", call]],
    ] as const) {
      const t = await tokenLines("source.kotlin", [...lines]);
      const last = t[t.length - 1]!;
      assert.ok(!embedded(last), why);
      // Opened there, the region would never let the comment or the string close.
      assert.ok(last.every((x) => !x.scopes.some((s) => s.startsWith("comment.block") || s.startsWith("string.quoted.triple"))), `${why}: closed`);
    }
  });

  // kotlinx.html's own form is Datastar in every file, as an attribute in HTML is.
  it("colours kotlinx.html's attributes form with and without the import", async () => {
    const line = `button { attributes["data-on:click__debounce.500ms"] = "\\$count++; @post('/x')" }`;
    for (const withDsl of [false, true]) {
      const t = await tokens("source.kotlin", line, withDsl);
      assert.match(scopeOf(t, "on"), /entity\.other\.attribute-name\.datastar/, `name, import ${withDsl}`);
      assert.match(scopeOf(t, "debounce"), /datastar/, `modifier, import ${withDsl}`);
      assert.match(scopeOf(t, "post"), /entity\.name\.function\.action\.backend\.datastar/, `value, import ${withDsl}`);
      assert.match(scopeOf(t, "count"), /meta\.embedded\.inline\.datastar/, `signal, import ${withDsl}`);
    }
    const embedded = (t: { text: string; scopes: string[] }[]) => t.some((x) => x.scopes.includes("meta.embedded.inline.datastar"));
    // Only a value the diagnostics judge: an expression attribute's, the whole statement, in double-quoted literals.
    for (const [why, source] of [
      ["a signal name", `input { attributes["data-bind"] = "username" }`],
      ["a nonce", `script { attributes["data-nonce"] = "r4nd0m-ABC" }`],
      ["a raw string", `button { attributes["data-on:click"] = """@post('/x')""" }`],
    ] as const) {
      const t = await tokens("source.kotlin", source, false);
      assert.ok(!embedded(t), why);
      assert.ok(t.some((x) => x.scopes.some((s) => s.startsWith("entity.other.attribute-name.datastar"))), `${why}: the name`);
    }
    assert.ok(embedded(await tokens("source.kotlin", `span { attributes["data-text"] = "\\$a"; x() }`, false)), "followed by another statement");
    const assigned = await tokens("source.kotlin", `span { attributes["data-text"] = "\\$a" }`, false);
    assert.match(scopeOf(assigned, "="), /keyword\.operator\.assignment\.kotlin/, "the assignment keeps its colour");
    assert.ok(!(await tokens("source.kotlin", `div { attributes["data-text_x"] = "y" }`, false)).some((x) => x.scopes.some((s) => s.includes("datastar"))), "one underscore is no modifier");
    // A raw string in a DSL call is the expression too, and closes where it does: taking its first quote for a literal's mispaired the rest.
    for (const source of [`dataText($$"""$x""")`, `dataOn("click", $$"""$x""")`]) {
      const t = await tokenLines("source.kotlin", [DSL_IMPORT, source, "val y = 2"]);
      assert.ok(embedded(t[1]!), source);
      assert.ok(t[2]!.every((x) => !x.scopes.some((s) => s.startsWith("string"))), `${source}: the next line is code`);
    }
    // A + chain is read as the one string it makes: each literal is the expression's, on its own line too, and the code between is Kotlin's.
    const joined = await tokens("source.kotlin", `span { attributes["data-text"] = "\\$a + " + b }`, false);
    assert.match(scopeOf(joined, "a"), /meta\.embedded\.inline\.datastar/, "the literal of a value joined to more");
    assert.ok(!scopeOf(joined, " b").includes("datastar") && !scopeOf(joined, "b").includes("datastar"), "the Kotlin value joined to it");
    const lines = await tokenLines("source.kotlin", [
      "fun FORM.f() {",
      `    attributes["data-on:click"] =`,
      `        "evt.preventDefault() && " +`,
      `        "@post('/order')"`,
      `    val after = "plain"`,
      "}",
    ]);
    assert.match(scopeOf(lines[2]!, "evt"), /datastar/, "a literal on the line after the assignment");
    assert.match(scopeOf(lines[3]!, "post"), /entity\.name\.function\.action\.backend\.datastar/, "the last literal of the chain");
    assert.ok(lines[4]!.every((x) => !x.scopes.some((sc) => sc.includes("datastar"))), "the statement after the chain is Kotlin's");
    const named = await tokens("source.kotlin", `div { attributes["data-text"] = handler }`, false);
    assert.match(scopeOf(named, "text"), /entity\.other\.attribute-name\.datastar/, "a key whose value is no literal");
    // A data-* attribute of the page's own, or a typo, is no Datastar attribute.
    for (const other of [`div { attributes["data-color"] = "success" }`, `div { attributes["data-onn:click"] = "x" }`]) {
      const t = await tokens("source.kotlin", other, false);
      assert.ok(t.every((x) => !x.scopes.some((s) => s.includes("datastar"))), other);
    }
  });

  it("knows exactly the catalog's attributes, and its expression attributes, in the attributes form", () => {
    const catalog = JSON.parse(readFileSync(new URL("../../catalog/datastar-1.0.5.json", root), "utf8")) as { attributes: { name: string; valueKind: string }[] };
    const grammar = JSON.parse(readFileSync(new URL("syntaxes/kotlin-injection.tmLanguage.json", root), "utf8"));
    const [value, chain, name] = grammar.repository["attributes-index"].patterns as [{ begin: string }, { begin: string }, { match: string }];
    // The alternation of names: the group after data-(?:star-)?.
    const names = (pattern: string) => /\(\?:((?:[a-z-]+\|)+[a-z-]+)\)/.exec(pattern)?.[1]?.split("|").sort() ?? [];
    const of = (kinds: (k: string) => boolean) => [...new Set(catalog.attributes.filter((a) => kinds(a.valueKind)).map((a) => a.name))].sort();
    assert.deepEqual(names(name.match), of(() => true));
    assert.deepEqual(names(value.begin), of((k) => k === "expression"));
    assert.deepEqual(names(chain.begin), of((k) => k === "expression"));
    assert.ok(names(value.begin).length > 10 && names(name.match).length > names(value.begin).length);
  });

  it("leaves a DSL call written in a string alone, and keeps scripts, in a file with the import", async () => {
    const embedded = (t: { text: string; scopes: string[] }[], scope: string) => t.some((x) => x.scopes.includes(scope));
    assert.ok(!embedded(await tokens("source.kotlin", `val s = """dataText("\\$x")"""`), "meta.embedded.inline.datastar"), "a call in a string");
    assert.ok(!embedded(await tokens("source.kotlin", `/* dataText("\\$x") */`), "meta.embedded.inline.datastar"), "a call in a comment");
    assert.ok(embedded(await tokens("source.kotlin", `executeScript("""console.log(1)""")`), "meta.embedded.block.javascript"), "script");
  });

  it("opens the file's DSL region once, and adds nothing to Kotlin's own scopes", async () => {
    const lines = await tokenLines("source.kotlin", [DSL_IMPORT, "import no.sobernetics.streamlord.html.signal", "val x = 1"]);
    for (const line of lines) for (const t of line) assert.equal(t.scopes.filter((s) => s === "meta.dsl-file.streamlord").length, 1, t.text);
    const bare = await tokens("source.kotlin", "val x = 1", false);
    assert.deepEqual(lines[2]!.map((t) => t.scopes.filter((s) => s !== "meta.dsl-file.streamlord")), bare.map((t) => t.scopes));
  });

  // The client reads a signal as \$(\w+(?:[.-]\w+)*) (engine.ts): digits and hyphens are part of the name.
  it("reads a signal as far as the client does", async () => {
    const t = await tokens("source.kotlin", `dataText($$"$123 + $foo-bar + $items.0.name")`);
    assert.match(scopeOf(t, "123"), /variable\.other\.constant\.signal\.datastar/);
    assert.match(scopeOf(t, "foo-bar"), /variable\.other\.constant\.signal\.datastar/);
    assert.match(scopeOf(t, "items"), /variable\.other\.constant\.signal\.datastar/);
    assert.match(scopeOf(t, ".0.name"), /variable\.other\.property\.signal-path\.datastar/);
  });

  it("highlights datastar tokens inside dsl strings", async () => {
    const t = await tokens("source.kotlin", `dataOnClick("\\$count++; @post('/x', {contentType: 'form', retry: 'never'})")`);
    assert.match(scopeOf(t, "count"), /variable\.other\.constant\.signal\.datastar/);
    assert.match(scopeOf(t, "$"), /punctuation\.definition\.signal\.datastar/);
    assert.match(scopeOf(t, "post"), /entity\.name\.function\.action\.backend\.datastar/);
    assert.match(scopeOf(t, "@"), /punctuation\.definition\.action\.datastar/);
    assert.match(scopeOf(t, "contentType"), /support\.type\.property-name\.option\.datastar/);
    assert.match(scopeOf(t, "++"), /keyword\.operator\.increment\.datastar/);
    assert.match(scopeOf(t, "/x"), /string\.quoted\.single\.datastar/);
    assert.ok(t.every((x) => !x.scopes.includes("markup.underline.link.datastar")), "no url underline");
  });

  it("highlights the second argument of dataOn and keeps plain kotlin strings alone", async () => {
    const t = await tokens("source.kotlin", `dataOn("keydown", "evt.key === 'Escape' && (\\$open = false)")`);
    assert.match(scopeOf(t, "evt"), /variable\.language\.scope\.datastar/);
    assert.match(scopeOf(t, "key"), /variable\.other\.property\.datastar/);
    assert.match(scopeOf(t, "false"), /constant\.language\.datastar/);
    assert.match(scopeOf(t, '"keydown"'), /string\.quoted\.double\.kotlin/);
    assert.ok(!scopeOf(t, '"keydown"').includes("datastar"), "the event name is not an expression");
    const plain = await tokens("source.kotlin", `println("$count @post(x)")`);
    assert.ok(plain.every((x) => !x.scopes.some((s) => s.includes("datastar"))), "no injection into unrelated strings");
  });

  it("accepts a multi-dollar prefix on a DSL call's string", async () => {
    const dsl = await tokens("source.kotlin", `dataOnClick($$"$count++")`);
    assert.match(scopeOf(dsl, "count"), /variable\.other\.constant\.signal\.datastar/);
  });

});

describe("html injection grammar", () => {
  it("highlights data-* attributes and their expressions in html files", async () => {
    const t = await tokens("text.html.basic", `<form data-on:submit__prevent="@post('/save')" data-persist class="x">`);
    assert.match(scopeOf(t, "submit"), /entity\.other\.attribute-name\.datastar\.key/);
    assert.match(scopeOf(t, "prevent"), /keyword\.other\.modifier\.datastar/);
    assert.match(scopeOf(t, "post"), /entity\.name\.function\.action\.backend\.datastar/);
    assert.match(scopeOf(t, "persist"), /entity\.other\.attribute-name\.datastar\.plugin/);
    assert.match(scopeOf(t, "class"), /entity\.other\.attribute-name\.html/);
    assert.ok(!scopeOf(t, "class").includes("datastar"));
  });

  it("supports the aliased prefix", async () => {
    const t = await tokens("text.html.basic", `<div data-star-on-intersect__threshold.50="x()">`);
    assert.match(scopeOf(t, "data-star-"), /attribute-name\.datastar\.prefix/);
    assert.match(scopeOf(t, "on-intersect"), /attribute-name\.datastar\.plugin/);
    assert.match(scopeOf(t, "50"), /constant\.numeric\.datastar/);
  });

  it("leaves a data-* attribute of the page's own, or a typo, to HTML", async () => {
    const others = [`<div data-color="success">`, `<div data-onn:click="x()">`, `<div data-tooltip>`, `<div data-signalsx:a="1">`];
    // A name that starts as one of the catalog's is not one: the check after the name keeps these out.
    others.push(`<div data-ignored>`, `<div data-persistent>`, `<div data-showx>`, `<div data-on-intersects="x()">`);
    for (const other of others) {
      const t = await tokens("text.html.basic", other);
      assert.ok(t.every((x) => !x.scopes.some((s) => s.includes("datastar"))), other);
    }
    const t = await tokens("text.html.basic", `<div data-on-intersect="x()" data-ignore-morph data-show="$open">`);
    assert.match(scopeOf(t, "on-intersect"), /attribute-name\.datastar\.plugin/);
    assert.match(scopeOf(t, "ignore-morph"), /attribute-name\.datastar\.plugin/);
    assert.match(scopeOf(t, "show"), /attribute-name\.datastar\.plugin/);
    // The browser lowercases a name, and so do the checks.
    const upper = await tokens("text.html.basic", `<div DATA-SHOW="$open" data-On:Click="x()">`);
    assert.match(scopeOf(upper, "SHOW"), /attribute-name\.datastar\.plugin/);
    assert.match(scopeOf(upper, "On"), /attribute-name\.datastar\.plugin/);
  });

  it("reads only the value of an attribute that takes an expression as one", async () => {
    const t = await tokens("text.html.basic", `<input data-bind="user.name" data-show="$open">`);
    assert.match(scopeOf(t, "bind"), /attribute-name\.datastar\.plugin/);
    // A signal's name, as the client reads it, not an expression.
    assert.match(scopeOf(t, "user"), /variable\.other\.constant\.signal\.datastar/);
    assert.match(scopeOf(t, ".name"), /variable\.other\.property\.signal-path\.datastar/);
    assert.ok(!scopeOf(t, "user").includes("meta.embedded.inline.datastar"), scopeOf(t, "user"));
    assert.ok(t.some((x) => x.text.includes("open") && x.scopes.includes("meta.embedded.inline.datastar")));
  });

  it("knows exactly the catalog's attributes", () => {
    const catalog = JSON.parse(readFileSync(new URL("../../catalog/datastar-1.0.5.json", root), "utf8")) as { attributes: { name: string; valueKind: string }[] };
    const grammar = JSON.parse(readFileSync(new URL("syntaxes/html-injection.tmLanguage.json", root), "utf8"));
    const names = (pattern: string) => /\(\?i:((?:[a-z-]+\|)*[a-z-]+)\)\)/.exec(pattern)?.[1]?.split("|").sort() ?? [];
    const of = (kinds: (k: string) => boolean) => [...new Set(catalog.attributes.filter((a) => kinds(a.valueKind)).map((a) => a.name))].sort();
    // A filter, {include: /x/}, is an object the client evaluates; a signal attribute names a signal.
    assert.deepEqual(names(grammar.repository["datastar-attribute-expression"].begin), of((k) => k === "expression" || k === "filter"));
    assert.deepEqual(names(grammar.repository["datastar-attribute-signal"].begin), of((k) => k === "signal"));
    assert.deepEqual(names(grammar.repository["datastar-attribute-plain"].begin), of((k) => k === "text" || k === "none"));
    // Every attribute is read by one of the three.
    const all = ["expression", "signal", "plain"].flatMap((k) => names(grammar.repository[`datastar-attribute-${k}`].begin)).sort();
    assert.deepEqual(all, of(() => true));
  });

  it("knows exactly the catalog's fetch options, and filterSignals' two keys", () => {
    const catalog = JSON.parse(readFileSync(new URL("../../catalog/datastar-1.0.5.json", root), "utf8")) as { fetchOptions: { name: string }[] };
    const grammar = JSON.parse(readFileSync(new URL("syntaxes/datastar-expression.tmLanguage.json", root), "utf8"));
    const keys = /\\b\(([A-Za-z|]+)\)/.exec(grammar.repository["option-keys"].match)?.[1]?.split("|").sort();
    assert.deepEqual(keys, [...catalog.fetchOptions.map((o) => o.name), "include", "exclude"].sort());
  });
});

/** A token's own scopes: everything but the regions it sits in. */
const own = (t: { scopes: string[] }) => t.scopes.filter((s) => !/^(meta|text|source)\./.test(s)).join(" ");

/** Each token that is not white space, with its own scopes. */
async function kinds(scope: string, line: string, withDsl = true): Promise<[string, string][]> {
  return (await tokens(scope, line, withDsl)).filter((t) => t.text.trim() !== "").map((t) => [t.text, own(t)]);
}

/** The tokens of `line` from the first whose text is `from` on, and up to the one whose text is `to`. */
function between(all: [string, string][], from: string, to?: string): [string, string][] {
  const start = all.findIndex(([text]) => text === from);
  assert.ok(start >= 0, `no token '${from}' in ${JSON.stringify(all)}`);
  const rest = all.slice(start);
  const end = to === undefined ? rest.length : rest.findIndex(([text], i) => i > 0 && text === to) + 1;
  assert.ok(end > 0, `no token '${to}'`);
  return rest.slice(0, end);
}

const S = {
  prefix: "entity.other.attribute-name.datastar.prefix",
  plugin: "entity.other.attribute-name.datastar.plugin",
  colon: "entity.other.attribute-name.datastar punctuation.separator.key.datastar",
  key: "entity.other.attribute-name.datastar.key",
  sigil: "entity.other.attribute-name.datastar punctuation.definition.modifier.datastar",
  dot: "entity.other.attribute-name.datastar punctuation.separator.argument.datastar",
  modifier: "keyword.other.modifier.datastar",
  arg: "variable.other.enummember.modifier-arg.datastar",
  number: "constant.numeric.datastar",
  duration: "constant.numeric.duration.datastar",
  dollar: "variable.other.constant.signal.datastar punctuation.definition.signal.datastar",
  signal: "variable.other.constant.signal.datastar",
  path: "variable.other.property.signal-path.datastar",
  at: "entity.name.function.action.datastar punctuation.definition.action.datastar",
  action: "entity.name.function.action.datastar",
  backendAt: "entity.name.function.action.backend.datastar punctuation.definition.action.datastar",
  backend: "entity.name.function.action.backend.datastar",
  identifier: "variable.other.readwrite.datastar",
  property: "variable.other.property.datastar",
  objectKey: "variable.other.property.key.datastar",
  option: "support.type.property-name.option.datastar",
  method: "entity.name.function.method.datastar",
  call: "entity.name.function.datastar",
  global: "support.class.global.datastar",
  accessor: "punctuation.accessor.datastar",
  punctuation: "punctuation.datastar",
  arithmetic: "keyword.operator.arithmetic.datastar",
  assignment: "keyword.operator.assignment.datastar",
  bitwise: "keyword.operator.bitwise.datastar",
  spread: "keyword.operator.spread.datastar",
  arrow: "storage.type.function.arrow.datastar",
  escape: "constant.character.escape.kotlin",
  dollarEscape: "constant.character.escape.dollar.kotlin",
  stringStart: "string.quoted.double.html punctuation.definition.string.begin.html",
  stringEnd: "string.quoted.double.html punctuation.definition.string.end.html",
  singleStart: "string.quoted.single.html punctuation.definition.string.begin.html",
  singleEnd: "string.quoted.single.html punctuation.definition.string.end.html",
  ktStart: "punctuation.definition.string.begin.kotlin string.quoted.double.kotlin",
  ktEnd: "punctuation.definition.string.end.kotlin string.quoted.double.kotlin",
  ktRawStart: "punctuation.definition.string.begin.kotlin string.quoted.triple.kotlin",
  ktRawEnd: "punctuation.definition.string.end.kotlin string.quoted.triple.kotlin",
  templateBegin: "punctuation.definition.template-expression.begin.kotlin",
  templateEnd: "punctuation.definition.template-expression.end.kotlin",
  template: "variable.other.readwrite.kotlin",
};

describe("datastar colours, every token exactly", () => {
  it("splits an attribute name, with a modifier after one with an argument", async () => {
    const t = await kinds("text.html.basic", `<div data-on:keydown__case.kebab__window__debounce.500ms__threshold.50="x">`);
    assert.deepEqual(between(t, "data-", "50"), [
      ["data-", S.prefix],
      ["on", S.plugin],
      [":", S.colon],
      ["keydown", S.key],
      ["__", S.sigil],
      ["case", S.modifier],
      [".", S.dot],
      ["kebab", S.arg],
      ["__", S.sigil],
      ["window", S.modifier],
      ["__", S.sigil],
      ["debounce", S.modifier],
      [".", S.dot],
      ["500ms", S.duration],
      ["__", S.sigil],
      ["threshold", S.modifier],
      [".", S.dot],
      ["50", S.number],
    ]);
  });

  it("colours every part of plain JavaScript", async () => {
    const t = await kinds("text.html.basic", `<div data-text="foo = {a: Math.max(x.length), b: go(() => typeof y)}; ...$g; @peek(() => 1)">`);
    assert.deepEqual(between(t, "foo", "1"), [
      ["foo", S.identifier],
      ["=", S.assignment],
      ["{", S.punctuation],
      ["a", S.objectKey],
      [":", "punctuation.separator.key-value.datastar"],
      ["Math", S.global],
      [".", S.accessor],
      ["max", S.method],
      ["(", S.punctuation],
      ["x", S.identifier],
      [".", S.accessor],
      ["length", S.property],
      [")", S.punctuation],
      [",", S.punctuation],
      ["b", S.objectKey],
      [":", "punctuation.separator.key-value.datastar"],
      ["go", S.call],
      ["(", S.punctuation],
      ["(", S.punctuation],
      [")", S.punctuation],
      ["=>", S.arrow],
      ["typeof", "keyword.operator.expression.typeof.datastar"],
      ["y", S.identifier],
      [")", S.punctuation],
      ["}", S.punctuation],
      [";", S.punctuation],
      ["...", S.spread],
      ["$", S.dollar],
      ["g", S.signal],
      [";", S.punctuation],
      ["@", S.at],
      ["peek", S.action],
      ["(", S.punctuation],
      ["(", S.punctuation],
      [")", S.punctuation],
      ["=>", S.arrow],
      ["1", S.number],
    ]);
  });

  it("gives each keyword the scope TypeScript's grammar gives it", async () => {
    const t = await kinds("text.html.basic", `<div data-init="if (x in o) return new A(this); let v = void delete a instanceof B; async function f() { await g }">`);
    const of = (w: string) => t.find(([text]) => text === w)?.[1];
    assert.equal(of("if"), "keyword.control.conditional.datastar");
    assert.equal(of("return"), "keyword.control.flow.datastar");
    assert.equal(of("await"), "keyword.control.flow.datastar");
    assert.equal(of("in"), "keyword.operator.expression.in.datastar");
    assert.equal(of("instanceof"), "keyword.operator.expression.instanceof.datastar");
    assert.equal(of("void"), "keyword.operator.expression.void.datastar");
    assert.equal(of("delete"), "keyword.operator.expression.delete.datastar");
    assert.equal(of("new"), "keyword.operator.new.datastar");
    assert.equal(of("this"), "variable.language.this.datastar");
    assert.equal(of("let"), "storage.type.datastar");
    assert.equal(of("function"), "storage.type.function.datastar");
    assert.equal(of("async"), "storage.modifier.async.datastar");
  });

  it("reads numbers and operators as JavaScript does", async () => {
    const t = await kinds("text.html.basic", `<div data-text=".5 + 10n ~ 1_000 ^ 0xFF | 1e3 & 2 ** 3">`);
    assert.deepEqual(between(t, ".5", "3"), [
      [".5", S.number],
      ["+", S.arithmetic],
      ["10n", S.number],
      ["~", S.bitwise],
      ["1_000", S.number],
      ["^", S.bitwise],
      ["0xFF", S.number],
      ["|", S.bitwise],
      ["1e3", S.number],
      ["&", S.bitwise],
      ["2", S.number],
      ["**", S.arithmetic],
      ["3", S.number],
    ]);
  });

  it("divides after a value, opens a regex after an operator, and knows comments", async () => {
    const t = await kinds("text.html.basic", `<div data-text="$a / 2 / $b /* $c */ + f(/x/) // $d">`);
    assert.deepEqual(between(t, "$", "// $d"), [
      ["$", S.dollar],
      ["a", S.signal],
      ["/", S.arithmetic],
      ["2", S.number],
      ["/", S.arithmetic],
      ["$", S.dollar],
      ["b", S.signal],
      ["/* $c */", "comment.block.datastar"],
      ["+", S.arithmetic],
      ["f", S.call],
      ["(", S.punctuation],
      ["/x/", "string.regexp.datastar"],
      [")", S.punctuation],
      ["// $d", "comment.line.double-slash.datastar"],
    ]);
    assert.equal(t[t.length - 2]![1], S.stringEnd, "the comment ends where the value does");
    const after = await kinds("text.html.basic", `<div data-text="$a++ / $b / 2" data-show="/'/.test($c)">`);
    assert.ok(!after.some(([, s]) => s === "string.regexp.datastar" && after.find(([x]) => x === "/ $b /")), "a slash after ++ divides");
    assert.deepEqual(between(after, "/'/"), [["/'/", "string.regexp.datastar"], [".", S.accessor], ["test", S.method], ["(", S.punctuation], ["$", S.dollar], ["c", S.signal], [")", S.punctuation], ['"', S.stringEnd], [">", "punctuation.definition.tag.end.html"]]);
  });

  it("reads an HTML entity quote as a string, an unquoted value as an expression", async () => {
    const t = await kinds("text.html.basic", `<div data-text="&quot;x&quot; + 1" data-show=$open>`);
    assert.deepEqual(between(t, "&quot;", "1"), [
      ["&quot;", "string.quoted.double.datastar punctuation.definition.string.begin.datastar"],
      ["x", "string.quoted.double.datastar"],
      ["&quot;", "string.quoted.double.datastar punctuation.definition.string.end.datastar"],
      ["+", S.arithmetic],
      ["1", S.number],
    ]);
    assert.deepEqual(between(t, "show"), [
      ["show", S.plugin],
      ["=", "punctuation.separator.key-value.html"],
      ["$", S.dollar],
      ["open", S.signal],
      [">", "punctuation.definition.tag.end.html"],
    ]);
  });

  it("reads a filter's object, and a signal attribute's name", async () => {
    const t = await kinds("text.html.basic", `<div data-persist="{include: /^a/}" data-indicator="busy" data-ref='box'>`);
    assert.deepEqual(between(t, "{", "}"), [
      ["{", S.punctuation],
      ["include", S.option],
      [":", "punctuation.separator.key-value.datastar"],
      ["/^a/", "string.regexp.datastar"],
      ["}", S.punctuation],
    ]);
    assert.deepEqual(between(t, "indicator"), [
      ["indicator", S.plugin],
      ["=", "punctuation.separator.key-value.html"],
      ['"', S.stringStart],
      ["busy", S.signal],
      ['"', S.stringEnd],
      ["data-", S.prefix],
      ["ref", S.plugin],
      ["=", "punctuation.separator.key-value.html"],
      ["'", S.singleStart],
      ["box", S.signal],
      ["'", S.singleEnd],
      [">", "punctuation.definition.tag.end.html"],
    ]);
  });

  it("colours SVG and MathML attributes", async () => {
    for (const line of [`<svg data-on:click="$a++"><circle data-attr:r="$r"/></svg>`, `<math data-show="$m"></math>`]) {
      const t = await tokens("text.html.basic", line);
      assert.ok(t.some((x) => x.scopes.includes(S.plugin)), line);
      assert.ok(t.some((x) => x.scopes.includes(S.signal)), line);
    }
  });

  it("colours a template language's HTML: Handlebars, jte and Mustache", async () => {
    for (const scope of ["text.html.handlebars", "text.html.jte", "source.mustache"]) {
      const t = await kinds(scope, `<div data-on:click="$a++" data-color="x">{{name}}</div>`);
      assert.deepEqual(between(t, "data-", "a"), [["data-", S.prefix], ["on", S.plugin], [":", S.colon], ["click", S.key], ["=", "punctuation.separator.key-value.html"], ['"', S.stringStart], ["$", S.dollar], ["a", S.signal]], scope);
      assert.ok(!t.some(([text, s]) => text.includes("color") && s.includes("datastar")), scope);
    }
    const injected = contributed.find((g) => g.scopeName === "streamlord.html.injection")!.injectTo!;
    for (const scope of ["text.html.basic", "text.html.derivative", "text.html.handlebars", "text.html.jte", "source.mustache", "source.kotlin"]) assert.ok(injected.includes(scope), scope);
  });
});

describe("datastar colours in Kotlin strings", () => {
  it("leaves a Kotlin template to Kotlin, and reads an escaped dollar as a signal", async () => {
    const t = await kinds("source.kotlin", `div { dataText("$n + \\$total + \${'$'}m + \${x}") }`);
    assert.deepEqual(between(t, '"', '"'), [['"', S.ktStart], ["$", S.templateBegin], ["n", S.template], ["+", S.arithmetic], ["\\", S.escape], ["$", S.dollar], ["total", S.signal], ["+", S.arithmetic], ["${'$'}", S.dollarEscape], ["m", S.signal], ["+", S.arithmetic], ["${", S.templateBegin], ["x", "identifier.kotlin"], ["}", S.templateEnd], ['"', S.ktEnd]]);
    const multi = await kinds("source.kotlin", `div { dataShow($$"$open && $\${id} > 0") }`);
    assert.deepEqual(between(multi, "$", "0"), [["$", S.dollar], ["open", S.signal], ["&&", "keyword.operator.comparison.datastar"], ["$${", S.templateBegin], ["id", "identifier.kotlin"], ["}", S.templateEnd], [">", S.arithmetic], ["0", S.number]]);
  });

  it("colours a DSL call's expression on the next line, in a raw string, by name, and as a lone object", async () => {
    const next = await tokenLines("source.kotlin", [DSL_IMPORT, "div { dataOn(", '    "click",', '    "\\$a++",', ") }", "val y = 2"]);
    assert.ok(next[3]!.some((x) => x.scopes.includes(S.signal)), "the expression on its own line");
    assert.ok(!next[2]!.some((x) => x.scopes.includes("meta.embedded.inline.datastar")), "the event is no expression");
    assert.ok(next[5]!.every((x) => !x.scopes.some((s) => s.startsWith("string") || s.includes("datastar"))), "the next statement is code");
    const first = await tokenLines("source.kotlin", [DSL_IMPORT, "div { dataText(", '    "\\$a"', ") }"]);
    assert.ok(first[2]!.some((x) => x.scopes.includes(S.signal)), "a first argument on its own line");
    const raw = await kinds("source.kotlin", `div { dataText($$"""$a + 1""") }`);
    assert.deepEqual(between(raw, '$$"""', '"""'), [['$$"""', S.ktRawStart], ["$", S.dollar], ["a", S.signal], ["+", S.arithmetic], ["1", S.number], ['"""', S.ktRawEnd]]);
    for (const call of [`dataOnClick(expression = "\\$b++")`, `dataSignals("{a: \\$b}")`, `dataClass("{x: \\$b}")`, `dataAttr("{x: \\$b}")`, `dataStyle("{x: \\$b}")`, `dataComputed("{x: () => \\$b}")`, `dataAnimate("{x: \\$b}")`]) {
      const t = await kinds("source.kotlin", `div { ${call} }`);
      assert.ok(t.some(([text, s]) => text === "b" && s === S.signal), call);
    }
    const receiver = await tokens("source.kotlin", `fun f() { sse.executeScript("console.log(1)") }`, false);
    assert.ok(receiver.some((x) => x.scopes.includes("meta.embedded.block.javascript")), "a call after a receiver");
  });

  it("colours the expression of each DSL expression helper, and of each option of FetchOptions that takes one", async () => {
    const pro = "import no.sobernetics.streamlord.html.pro.*";
    for (const call of [
      ...["getExpr", "postExpr", "putExpr", "patchExpr", "deleteExpr", "queryExpr", "setAllExpr"].map((fn) => `dataOnClick(${fn}("\\$b"))`),
      `dataText(fitExpr("\\$b", "0", "1", "0", "1"))`,
      `dataText(fitExpr("1", signal("m"), "\\$b", "0", "1"))`,
      `dataOnClick(clipboardExpr("\\$b"))`,
      `dataOnClick(post("/x") { payloadExpr = "{id: \\$b}" })`,
      `dataOnClick(get("/x") { requestCancellationExpr = "\\$b" })`,
      `dataOnClick(get("/x") { headerExprs = mapOf("X-Id" to "\\$b") })`,
    ]) {
      const t = (await tokenLines("source.kotlin", [DSL_IMPORT, pro, `div { ${call} }`]))[2]!;
      assert.ok(t.some((x) => x.text === "b" && x.scopes.includes(S.signal)), call);
    }
    const receiver = await kinds("source.kotlin", `fun f(form: Form) { form.payloadExpr = "\\$b" }`);
    assert.ok(receiver.every(([, s]) => s !== S.signal), "an option set on a receiver is another's");
    // A header's name, and what follows the call, are no expression.
    const t = await kinds("source.kotlin", `div { dataOnClick(get("/x") { headerExprs = mapOf("X-b" to "1") }); val s = "\\$b" }`);
    assert.ok(t.every(([, s]) => s !== S.signal), JSON.stringify(t));
  });

  it("colours the DSL's signal names", async () => {
    for (const [call, name] of [[`dataBind("user.name")`, "user"], [`dataRef("box")`, "box"], [`dataIndicator("busy")`, "busy"], [`dataSignals("count", "0")`, "count"], [`dataComputed("total", "\\$a")`, "total"]] as const) {
      const t = await kinds("source.kotlin", `div { ${call} }`);
      assert.ok(t.some(([text, s]) => text === name && s === S.signal), `${call}: ${JSON.stringify(t)}`);
    }
  });

  // The analysis reads a + chain that starts with a literal as the one expression it makes, as it does in kotlinx.html's attributes form.
  it("colours every literal of an expression a DSL call joins with +, and leaves what is joined between them to Kotlin", async () => {
    const action = "entity.name.function.action.backend.datastar";
    const literals = (t: { text: string; scopes: string[] }[]) => t.filter((x) => x.scopes.includes("meta.embedded.inline.datastar")).map((x) => x.text).join("");
    for (const [call, coloured] of [
      [`dataOnClick($$"$lanternCount > 0 && " + "@post('/lanterns')")`, "$lanternCount > 0 && @post('/lanterns')"],
      [`dataOnClick("\\$a && "+"@post('/x')")`, "\\$a && @post('/x')"],
      [`dataText("\\$a + " + b + " + \\$c")`, "\\$a +  + \\$c"],
      [`dataOn("click", "\\$a && " + "@get('/x')")`, "\\$a && @get('/x')"],
      [`dataComputed("total", "\\$a + " + "\\$b")`, "\\$a + \\$b"],
      [`dataOnClick(expression = "\\$a && " + "@get('/x')")`, "\\$a && @get('/x')"],
      [`dataOn(event = "click", expression = "\\$a && " + "@get('/x')")`, "\\$a && @get('/x')"],
      [`dataOnClick(post("/x") { payloadExpr = "{a: " + "\\$a}" })`, "{a: \\$a}"],
      // A literal that a value joined in holds is the value's, and so is one after another operator.
      [`dataText("\\$a + " + f("b") + g("c"))`, "\\$a + "],
      [`dataText("\\$a" == "b")`, "\\$a"],
    ] as const) {
      const t = await tokens("source.kotlin", `div { ${call}; val s = "x" + "y" }`);
      // What is coloured is the literals' text alone: the + between them, and the statement after, are Kotlin's.
      assert.equal(literals(t), coloured, call);
    }
    const post = await tokens("source.kotlin", `div { dataOnClick($$"$lanternCount > 0 && " + "@post('/lanterns')") }`);
    assert.match(scopeOf(post, "post"), new RegExp(action.replaceAll(".", "\\.")), "the action in the second literal");
    // Over lines: a literal on the line after a +, and the statement after the chain is Kotlin's.
    for (const lines of [
      ["div { dataOnClick(", `    "\\$a && " +`, `    "@post('/x')"`, ") }", `val after = "plain" + "x"`],
      ["div { dataOnClick(", `    "\\$a && " +`, "", `    "@post('/x')")`, "}", `val after = "plain" + "x"`],
      [`div { dataOnClick("\\$a && " +`, `    "@post('/x')") }`, `val after = "plain" + "x"`],
      [`div { dataOn("click", "\\$a && " +`, `    "@post('/x')") }`, `val after = "plain" + "x"`],
      ["div {", `    dataOnClick(get("/x") { payloadExpr = "{a: \\$a, " +`, `        "b: \\$b}" })`, "}", `val after = "plain" + "x"`],
    ]) {
      const t = await tokenLines("source.kotlin", [DSL_IMPORT, ...lines]);
      const first = t.findIndex((l) => l.some((x) => x.text === "a" && x.scopes.includes(S.signal)));
      assert.ok(first > 0, `${lines.join(" / ")}: the first literal`);
      assert.ok(t.slice(first + 1).some((l) => l.some((x) => x.scopes.includes(action) || x.scopes.includes(S.signal))), `${lines.join(" / ")}: the literal on a later line`);
      assert.ok(t[t.length - 1]!.every((x) => !x.scopes.some((s) => s.includes("datastar") || s.includes("streamlord") && !s.startsWith("meta.dsl-file"))), `${lines.join(" / ")}: the next statement`);
    }
    // A chain that ends at its line leaves the literal of the next line alone.
    const ended = await tokenLines("source.kotlin", [DSL_IMPORT, `div { dataText("\\$a")`, `    "\\$b".let(::println) }`]);
    assert.ok(!ended[2]!.some((x) => x.scopes.includes("meta.embedded.inline.datastar")), "a literal after the call ended");
    const options = await tokenLines("source.kotlin", [DSL_IMPORT, `div { dataOnClick(get("/x") {`, `    payloadExpr = "{a: \\$a}"`, `    headerExprs = mapOf("X-Id" to "\\$b")`, "}) }"]);
    assert.ok(options[3]!.some((x) => x.text === "b" && x.scopes.includes(S.signal)), "the option on the line after an option");
  });

  it("reads a long line without backtracking", async () => {
    const value = (n: number) => Array.from({ length: n }, () => "$a / 2 / $b + {k: {n: [($c)]}}").join(" + ");
    const html = await lineReader("text.html.basic");
    const kotlin = await lineReader("source.kotlin");
    assertGrowsLinearly("an expression in HTML", 6, (n) => `<div data-text="${value(n)}">`, html);
    assertGrowsLinearly("an expression in the DSL", 6, (n) => `div { dataText("${value(n).replaceAll("$", "\\$")}") }`, kotlin);
    assertGrowsLinearly("slashes and braces", 30, (n) => `<div data-text="${"/".repeat(4 * n)}${"{".repeat(n)}">`, html);
  });
});

describe("the lists both editors share", () => {
  it("knows the catalog's backend actions, and the DSL's call sites", () => {
    const catalog = JSON.parse(readFileSync(new URL("../../catalog/datastar-1.0.5.json", root), "utf8")) as {
      actions: { name: string; kind: string }[];
      kotlinCallSites: { expression: Record<string, { arg: number | string; more?: string[] }> };
    };
    const expr = JSON.parse(readFileSync(new URL("syntaxes/datastar-expression.tmLanguage.json", root), "utf8"));
    const backend = /\(((?:[a-z]+\|)+[a-z]+)\)/.exec(expr.repository.action.match)?.[1]?.split("|").sort();
    assert.deepEqual(backend, catalog.actions.filter((a) => a.kind === "backend").map((a) => a.name).sort());
    const razor = JSON.parse(readFileSync(new URL("syntaxes/placeholders-razor-injection.tmLanguage.json", root), "utf8"));
    assert.deepEqual(/\(((?:[a-z]+\|)+[a-z]+)\)/.exec(razor.patterns[0].match)?.[1]?.split("|").sort(), backend, "Razor's @@ before a backend action");
    const kt = JSON.parse(readFileSync(new URL("syntaxes/kotlin-injection.tmLanguage.json", root), "utf8"));
    const names = (pattern: string) => /\\b\(?:?\(\?:((?:[A-Za-z]+\|)*[A-Za-z]+)\)/.exec(pattern)?.[1]?.split("|").sort() ?? [];
    const sites = Object.entries(catalog.kotlinCallSites.expression).filter(([n]) => !n.startsWith("$"));
    const at = (arg: (a: number | string) => boolean) => sites.filter(([, s]) => arg(s.arg) && !s.more).map(([n]) => n).sort();
    assert.deepEqual(names(kt.repository["expression-call-first-arg"].patterns[0].begin), at((a) => a === 0));
    assert.deepEqual(names(kt.repository["expression-call-every-arg"].begin), sites.filter(([, s]) => s.more).map(([n]) => n).sort());
    assert.deepEqual(names(kt.repository["expression-call-second-arg"].patterns[0].begin), at((a) => a === 1 || a === "last"));
    assert.deepEqual(names(kt.repository["expression-call-lone-object"].patterns[0].begin), at((a) => a === "last"));
  });
});

describe("what is not Datastar's", () => {
  // Each engine writes its placeholders before the browser reads the value, as the analysis and IntelliJ have it.
  it("leaves a template engine's placeholder in a Datastar value to the engine's grammar", async () => {
    for (const [scope, open, engine] of [
      ["text.html.jte", "${", "statement.jte"],
      ["text.html.handlebars", "{{", "handlebars"],
      ["source.mustache", "{{", "mustache"],
    ] as const) {
      const close = open === "${" ? "}" : "}}";
      const t = await tokens(scope, `<div data-on:click="$sel = '${open}item.id${close}'; $n = ${open}count${close}" data-nonce="${open}token${close}" data-show="$a">`);
      for (const name of ["item", "count", "token"]) {
        const tok = t.find((x) => x.text.includes(name))!;
        // Inside a JavaScript string the engine's scope stands within the string's; nothing of Datastar's is inside it.
        const at = tok.scopes.findIndex((s, i) => i > 0 && s.includes(engine));
        assert.ok(at >= 0, `${scope} ${name}: ${tok.scopes.join(" ")}`);
        assert.ok(!tok.scopes.slice(at).some((s) => s.includes("datastar")), `${scope} ${name}: ${tok.scopes.join(" ")}`);
      }
      assert.ok(t.some((x) => x.text === "sel" && x.scopes.includes(S.signal)), `${scope}: the signal`);
      assert.ok(t.some((x) => x.text === "a" && x.scopes.includes(S.signal)), `${scope}: the next attribute`);
    }
  });

  it("colours an attribute of SVG and MathML in the tag, never the element's text", async () => {
    const t = await tokens("text.html.basic", `<svg data-show="$a"><circle data-attr:r="$r"/><text>Use data-show="$x" here</text></svg>`);
    assert.ok(t.some((x) => x.text === "a" && x.scopes.includes(S.signal)));
    assert.ok(t.some((x) => x.text === "r" && x.scopes.includes(S.signal)));
    assert.ok(!t.some((x) => x.text === "x" && x.scopes.some((s) => s.includes("datastar"))), "the text of <text>");
    const m = await tokens("text.html.basic", `<math><mi>data-text="$z"</mi></math>`);
    assert.ok(!m.some((x) => x.scopes.some((s) => s.includes("datastar"))), "the text of <mi>");
  });

  it("gives an object key's colon a punctuation scope, and a signal attribute only a name", async () => {
    const t = await kinds("text.html.basic", `<div data-signals="{slots: 8}" data-on:click="@post('/x', {retry: 'never'})" data-indicator="a b">`);
    assert.deepEqual(between(t, "slots", "8"), [["slots", S.objectKey], [":", "punctuation.separator.key-value.datastar"], ["8", S.number]]);
    assert.deepEqual(between(t, "retry", ":"), [["retry", S.option], [":", "punctuation.separator.key-value.datastar"]]);
    assert.ok(!t.some(([text, s]) => (text === "a" || text === "b") && s.includes("signal")), JSON.stringify(t));
    const ternary = await kinds("text.html.basic", `<div data-text="$a ? 1 : 2">`);
    assert.deepEqual(between(ternary, "?", "2"), [["?", S.arithmetic], ["1", S.number], [":", S.arithmetic], ["2", S.number]]);
  });

  it("reads a literal that leaves its HTML open in time that grows with it", async () => {
    const kotlin = await lineReader("source.kotlin");
    assertGrowsLinearly("a literal of opening tags alone", 40, (n) => `val h = "${"<p ".repeat(n)}"`, kotlin);
    assertGrowsLinearly("a raw literal of quotes that never ends", 40, (n) => `val h = """<p>${'" '.repeat(n)}`, kotlin);
    assertGrowsLinearly("a template of strings", 20, (n) => `val h = "<p>\${f(${'"a", '.repeat(n)}"b")}</p>"`, kotlin);
    assertGrowsLinearly("templates after a quote that never closes", 20, (n) => `// writes "<p>${"\${a} ".repeat(n)}`, kotlin);
    assertGrowsLinearly("raw strings in a template that never closes", 10, (n) => `val h = """<ul>\${f(${'"""x""", '.repeat(n)}`, kotlin);
    assertGrowsLinearly("empty raw strings in a template that never closes", 10, (n) => `val h = "<ul>\${f(${'"""""", '.repeat(n)}1)</ul>"`, kotlin);
    assertGrowsLinearly("chars that are quotes in a template that never closes", 20, (n) => `val h = "<p>\${${"'\"'".repeat(n)}`, kotlin);
    assertGrowsLinearly("templates in a string in a template that never closes", 20, (n) => `val h = "<p>\${f("${"\${x}".repeat(n)}`, kotlin);
  });

  it("reads a long line of DSL calls in time that grows with it", async () => {
    const line = (n: number) => Array.from({ length: n }, (_, i) => `dataOn("click", "\\$c${i}++; @post('/x')"); `).join("");
    assertGrowsLinearly("a line of DSL calls", 20, line, await lineReader("source.kotlin"));
  });
});

describe("Kotlin strings the analysis reads as Datastar", () => {
  const text = <T extends { text: string }>(t: T[]) => t.filter((x) => x.text.trim() !== "");
  const kindsOf = (t: { text: string; scopes: string[] }[]): [string, string][] => text(t).map((x) => [x.text, own(x)]);

  it("colours the named arguments of a call that takes two", async () => {
    for (const [call, signal, plain] of [
      [`dataOn(event = "input", expression = "\\$q = el.value")`, "q", "input"],
      [`dataOn(expression = "\\$q++", event = "click")`, "q", "click"],
      [`dataSignals(name = "flag", expression = "\\$on")`, "on", null],
      [`dataComputed(name = "total", expression = "\\$a + 1")`, "a", null],
      [`dataClass(name = "hidden", expression = "!\\$open")`, "open", "hidden"],
      [`dataAttr(name = "title", expression = "\\$t")`, "t", "title"],
    ] as const) {
      const t = (await tokenLines("source.kotlin", [DSL_IMPORT, `div { ${call} }`]))[1]!;
      assert.ok(t.some((x) => x.text === signal && x.scopes.includes(S.signal)), `${call}: ${JSON.stringify(kindsOf(t))}`);
      if (plain) assert.ok(!t.some((x) => x.text.includes(plain) && x.scopes.some((s) => s.includes("datastar"))), `${call}: ${plain} is no expression`);
    }
    const named = (await tokenLines("source.kotlin", [DSL_IMPORT, `div { dataSignals(name = "flag", expression = "true") }`]))[1]!;
    assert.ok(named.some((x) => x.text === "flag" && x.scopes.includes(S.signal)), "the signal a pair names");
  });

});

describe("HTML values the analysis reads as Datastar", () => {
  const datastar = (t: { scopes: string[] }) => t.scopes.some((s) => s.includes("datastar"));

  it("keeps an unclosed string, template, comment or regex to its own value", async () => {
    for (const value of [`"'Hello"`, '"`tpl"', '"$a /* note"', '"@post([[@{/save}]])"', '"`a ${$b"', "'`tpl'", `'"x'`, "'$a /* n'", "'/a'"]) {
      const lines = await tokenLines("text.html.basic", [`<div data-text=${value} id="x"></div>`, `<p class="after">one</p>`]);
      assert.match(scopeOf(lines[0]!, "id"), /entity\.other\.attribute-name\.html/, value);
      assert.match(scopeOf(lines[1]!, "class"), /entity\.other\.attribute-name\.html/, value);
      assert.ok(lines[1]!.every((x) => !datastar(x)), value);
    }
    const kt = await tokenLines("source.kotlin", [DSL_IMPORT, `div { dataText("'Hello"); dataShow("\\$a /* x") }`, "val y = 2"]);
    assert.ok(kt[1]!.some((x) => x.text === "a" && x.scopes.includes(S.signal)), "the next call's expression");
    assert.ok(kt[2]!.every((x) => !x.scopes.some((s) => s.startsWith("string") || s.includes("datastar"))), "the next line is code");
  });

  it("gives a value's quotes the string scope HTML gives them", async () => {
    const t = await tokens("text.html.basic", `<div data-text="$a" data-show='$b' data-bind="c" data-ref='d' data-nonce="e">`);
    const quotes = t.filter((x) => x.text === '"' || x.text === "'");
    assert.equal(quotes.length, 10);
    for (const q of quotes) assert.ok(q.scopes.includes(q.text === '"' ? "string.quoted.double.html" : "string.quoted.single.html"), q.scopes.join(" "));
  });

  it("leaves a template engine's placeholder in an HTML file to the engine, and Thymeleaf's own attributes alone", async () => {
    const t = await tokens("text.html.derivative", `<div data-text="{{ user.name }} + $count" data-show="{% if a %}$x{% endif %}" data-on:click="@post('/x/{{id}}')">`);
    for (const name of ["user", "if", "id"]) {
      const tok = t.find((x) => x.text.includes(name))!;
      const at = tok.scopes.findIndex((s) => s.includes("placeholder"));
      assert.ok(at >= 0 && !tok.scopes.slice(at).some((s) => s.includes("datastar")), `${name}: ${tok.scopes.join(" ")}`);
    }
    assert.ok(t.some((x) => x.text === "count" && x.scopes.includes(S.signal)));
    assert.ok(t.some((x) => x.text === "x" && x.scopes.includes(S.signal)));
    const th = await tokens("text.html.derivative", `<div th:attr="data-signals=\${signals}" data-text="$y">`);
    assert.ok(!th.some((x) => x.text.includes("signals") && datastar(x)), JSON.stringify(th.map((x) => [x.text, own(x)])));
    assert.ok(th.some((x) => x.text === "y" && x.scopes.includes(S.signal)));
    // A ${ in a JavaScript template is JavaScript's own.
    const js = await tokens("text.html.derivative", "<div data-text=\"`Hi ${$name}`\">");
    assert.ok(js.some((x) => x.text === "name" && x.scopes.includes(S.signal)));
  });

  it("colours Datastar in FreeMarker, Velocity, Twig, PHP and Razor, each engine's placeholders left to it", async () => {
    for (const [scope, placeholder, engine] of [
      ["text.html.ftl", "${user.id}", "freemarker"],
      ["text.html.ftl", "<#if a>", "freemarker"],
      ["text.html.velocity", "${user.id}", "velocity"],
      ["text.html.velocity", "#if($a)", "velocity"],
      ["text.html.twig", "{{ user.id }}", "twig"],
      ["text.html.php", "<?= $user ?>", "php"],
      ["text.html.cshtml", "@(Model.Id)", "cshtml"],
    ] as const) {
      const t = await tokens(scope, `<div data-color="x" data-text="${placeholder} + $count" data-on:click="$a++">`);
      assert.ok(!t.some((x) => x.text.includes("color") && datastar(x)), `${scope}: another's data-*`);
      assert.ok(t.some((x) => x.text === "count" && x.scopes.includes(S.signal)), `${scope} ${placeholder}: ${JSON.stringify(t.map((x) => [x.text, own(x)]))}`);
      assert.ok(t.some((x) => x.text === "click" && x.scopes.includes(S.key)), scope);
      // The engine's scopes, past the file's own: nothing of Datastar's inside them.
      const at = (x: { scopes: string[] }) => x.scopes.findIndex((s, i) => i > 0 && (s.endsWith(`.${engine}`) || s.includes(`.${engine}.`)));
      const inside = t.filter((x) => at(x) > 0);
      assert.ok(inside.length > 0 && inside.every((x) => !x.scopes.slice(at(x)).some((s) => s.includes("datastar"))), `${scope} ${placeholder}`);
    }
    // Each engine's own: a FreeMarker directive is text to Twig, and Velocity's $name is a signal.
    const twig = await tokens("text.html.twig", `<div data-text="<#if a> + $b">`);
    assert.ok(!twig.some((x) => x.scopes.some((s) => s.includes("freemarker"))));
    const vm = await tokens("text.html.velocity", `<div data-text="$b + 1">`);
    assert.ok(vm.some((x) => x.text === "b" && x.scopes.includes(S.signal)));
  });

  it("reads a line of many attributes in time that grows with its length", async () => {
    const line = (n: number) => "<div " + Array.from({ length: n }, (_, i) => `data-on:click${i}__debounce.5ms="$c${i}++; @post('/x/${i}', {a: ${i}})"`).join(" ") + ">";
    const time = async (n: number) => {
      const started = performance.now();
      await tokens("text.html.basic", line(n));
      return performance.now() - started;
    };
    await time(200);
    const short = Math.max(await time(400), 1);
    const long = await time(1600);
    // Four times the attributes; a cost that grows with the square would take sixteen times as long.
    assert.ok(long < short * 8, `400 attributes ${short.toFixed(0)} ms, 1600 ${long.toFixed(0)} ms`);
  });
});

describe("what the review of the highlighting fixes found", () => {
  it("reads Razor's @@ as Datastar's @, an action", async () => {
    const t = await kinds("text.html.cshtml", `<div data-on:click="@@post('/save')" data-show="@@peek(() => 1)">`);
    // The first @ is Razor's escape, the second the @ of Datastar's action, which the browser reads.
    assert.deepEqual(between(t, "post").length > 0 && between(t, "=", "post").slice(-3), [["@", "constant.character.escape.razor.transition"], ["@", S.backendAt], ["post", S.backend]]);
    assert.deepEqual(between(t, "peek").length > 0 && t.slice(t.findIndex(([x]) => x === "peek") - 2, t.findIndex(([x]) => x === "peek") + 1), [["@", "constant.character.escape.razor.transition"], ["@", S.at], ["peek", S.action]]);
  });

  it("colours a key of any letters, and keeps the assignment of a named argument", async () => {
    const html = await tokens("text.html.basic", `<div data-signals:år="1" data-on:my-évent="$a">`);
    assert.match(scopeOf(html, "år"), /entity\.other\.attribute-name\.datastar\.key/);
    assert.match(scopeOf(html, "my-évent"), /entity\.other\.attribute-name\.datastar\.key/);
    for (const call of [`dataOn(event = "input", expression = "\\$q")`, `dataText(expression = "\\$q")`, `dataSignals(name = "n", expression = "1")`]) {
      const t = (await tokenLines("source.kotlin", [DSL_IMPORT, `div { ${call} }`]))[1]!;
      const assigns = t.filter((x) => x.text === "=");
      assert.ok(assigns.length > 0 && assigns.every((x) => x.scopes.includes("keyword.operator.assignment.kotlin")), `${call}: ${JSON.stringify(assigns.map((x) => x.scopes))}`);
    }
  });

  it("leaves FreeMarker's directives and PHP's tags in an HTML file's value out, as the analysis does", async () => {
    const t = await tokens("text.html.derivative", `<div data-text="<#if a>$a</#if> <?= $b ?> <@m/>" data-show="$c">`);
    for (const name of ["if a", "= $b", "m/"]) {
      const tok = t.find((x) => x.text.includes(name))!;
      assert.ok(tok.scopes.includes("meta.template.placeholder.streamlord"), `${name}: ${tok.scopes.join(" ")}`);
    }
    assert.ok(t.some((x) => x.text === "c" && x.scopes.includes(S.signal)));
  });
});

