#!/usr/bin/env node
/**
 * Generates what VS Code can serve on its own from the catalog: HTML custom data for the
 * built-in HTML language service (attribute completion and hover in .html files) and snippets
 * for Kotlin and HTML, and the Kotlin and HTML injection grammars. Run by `npm run build`; the outputs are committed so the vsix is
 * reproducible without this step.
 */
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { domEventsFile, pinnedLibDom } from "./domEvents.mjs";
import { withExpressionWords } from "./expressionWords.mjs";
import { htmlElementInjectionGrammar, htmlInjectionGrammar, htmlPlaceholdersGrammar } from "./htmlGrammar.mjs";
import { grammarText, kotlinDslInjectionGrammar, kotlinInjectionGrammar, kotlinTemplateInjectionGrammar } from "./kotlinGrammar.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, "..");
const catalog = JSON.parse(readFileSync(join(root, "../../catalog/datastar-1.0.5.json"), "utf8"));
const groups = catalog.modifierGroups;

const expand = (mods) => mods.flatMap((m) => (m.$ref ? groups[m.$ref] : [m]));
const modifierText = (m) => {
  switch (m.type) {
    case "flag":
      return `__${m.name}`;
    case "duration":
      return `__${m.name}.500ms` + (m.flags?.length ? ` (.${m.flags.join(", .")})` : "");
    case "enum":
      return `__${m.name}.${m.values.join("|")}`;
    case "int":
      return `__${m.name}.50`;
    case "ident":
      return `__${m.name}.name`;
    case "idents":
      return `__${m.name}.a.b`;
    default:
      return `__${m.name}`;
  }
};

const docFor = (a) => {
  // A modifier the reference does not list for the attribute is accepted, and not documented.
  const mods = expand(a.modifiers).filter((m) => !(a.unlisted ?? []).includes(m.name));
  const lines = [a.doc, "", ...a.forms.map((f) => "`" + f + "`")];
  if (mods.length) lines.push("", "**Modifiers:** " + mods.map((m) => "`" + modifierText(m) + "`").join(", "));
  if (a.pro) lines.push("", "_Datastar Pro. Requires the Pro bundle, which you license and load yourself._");
  return lines.join("\n");
};

// ---- HTML custom data ---------------------------------------------------------------------
const customData = {
  version: 1.1,
  globalAttributes: catalog.attributes.map((a) => ({
    name: "data-" + a.name,
    description: { kind: "markdown", value: docFor(a) },
    references: [{ name: "Datastar reference", url: a.reference ?? `https://data-star.dev/reference/attributes#data-${a.name}` }],
  })),
};
writeFileSync(join(root, "html-customdata.json"), JSON.stringify(customData, null, 2) + "\n");

// ---- HTML snippets -------------------------------------------------------------------------
const htmlSnippets = {};
for (const a of catalog.attributes) {
  // Without its key an attribute that takes an expression takes an object instead, so it is written with one.
  const keyed = a.keyed && (a.keyRequired || a.valueKind === "expression");
  const key = keyed ? ":${1:" + ({ on: "click", style: "property", animate: "attribute" }[a.name] ?? "name") + "}" : "";
  const value = a.valueKind === "none" ? "" : a.valueKind === "signal" ? '="${2:signal}"' : a.valueKind === "filter" ? '="${2:{include: /.*/\\}}"' : a.valueKind === "text" ? '="${2:value}"' : '="${2:expression}"';
  htmlSnippets[`data-${a.name}`] = {
    prefix: `data-${a.name}`,
    body: `data-${a.name}${key}${value}`,
    description: a.doc,
  };
}
htmlSnippets["data-on:click @post"] = { prefix: "data-on:click", body: `data-on:click="@post('\${1:/path}')"`, description: "Post signals to the server on click." };
htmlSnippets["data-init @get"] = { prefix: "data-init", body: `data-init="@get('\${1:/path}')"`, description: "Open a stream when the page loads or the element is patched in." };
mkdirSync(join(root, "snippets"), { recursive: true });
writeFileSync(join(root, "snippets/html.json"), JSON.stringify(htmlSnippets, null, 2) + "\n");

// ---- DOM events, which both editors offer after data-on: -----------------------------------
writeFileSync(join(root, "../../catalog/dom-events.json"), domEventsFile(pinnedLibDom()));

// ---- The Kotlin and HTML injection grammars, whose lists are the catalog's ------------------
writeFileSync(join(root, "syntaxes/kotlin-injection.tmLanguage.json"), grammarText(kotlinInjectionGrammar(catalog)));
writeFileSync(join(root, "syntaxes/kotlin-dsl-injection.tmLanguage.json"), grammarText(kotlinDslInjectionGrammar()));
const htmlInjection = htmlInjectionGrammar(catalog);
writeFileSync(join(root, "syntaxes/html-injection.tmLanguage.json"), grammarText(htmlInjection));
writeFileSync(join(root, "syntaxes/html-element-injection.tmLanguage.json"), grammarText(htmlElementInjectionGrammar(htmlInjection)));
const templateSyntax = JSON.parse(readFileSync(join(root, "../../catalog/template-syntax.json"), "utf8"));
writeFileSync(join(root, "syntaxes/placeholders-html-injection.tmLanguage.json"), grammarText(htmlPlaceholdersGrammar(templateSyntax)));
const expressionFile = join(root, "syntaxes/datastar-expression.tmLanguage.json");
const words = JSON.parse(readFileSync(join(root, "../../catalog/javascript-words.json"), "utf8"));
writeFileSync(expressionFile, grammarText(withExpressionWords(JSON.parse(readFileSync(expressionFile, "utf8")), words)));
for (const n of [1, 2, 3]) {
  writeFileSync(join(root, `syntaxes/kotlin-template${n === 1 ? "" : n}-injection.tmLanguage.json`), grammarText(kotlinTemplateInjectionGrammar(n)));
}

console.log(`generated the Kotlin injection grammars, catalog/dom-events.json, html-customdata.json (${customData.globalAttributes.length} attributes) and snippets/html.json (${Object.keys(htmlSnippets).length} snippets)`);
