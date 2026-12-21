import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import { parse } from "parse5";
import { signalsOf } from "../src/analysis.ts";

/*
 * Which signals markup declares, as the analysis reads it and as a browser builds the tree (#411). `data-ignore`
 * hides the signals declared in the element that holds it and in everything the browser puts inside that element,
 * and the browser's tree is not the one the tags spell: a `<p>` is closed by a `<form>`, a `</form>` in a
 * template is no end tag, a `<div>` in a table goes before the table. parse5 builds the tree as the HTML standard
 * says; the markup is generated, so the comparison reaches shapes nobody wrote a test for.
 *
 * A file of markup is read by the browser in one of two ways, and the analysis cannot tell which: as a page, or
 * as a fragment Datastar patches in, which it parses inside `<body><template>` (patchElements.ts in Datastar
 * 1.0.5). A table part, a nested form and a `</form>` are read differently in a template. The analysis differs
 * where its answer is neither.
 *
 * Each difference found is in tree-builder/known.json. A new one fails, and so does one that is gone, so a fix
 * shows in the file. `STREAMLORD_RECORD=tree-builder` writes the file anew.
 */

const KNOWN = new URL("fixtures/tree-builder/known.json", import.meta.url);
const RECORD = process.env.STREAMLORD_RECORD === "tree-builder";

type Node = { nodeName: string; attrs?: { name: string; value: string }[]; childNodes?: Node[]; content?: Node };

/**
 * The names the browser's tree declares: each `data-signals:name` outside an element with `data-ignore`. A
 * [fragment] is read as Datastar reads the elements of a patch.
 */
function declaredInTree(markup: string, fragment: boolean): string[] {
  const out: string[] = [];
  const walk = (node: Node, ignored: boolean) => {
    const attrs = node.attrs ?? [];
    const hidden = ignored || attrs.some((a) => a.name === "data-ignore");
    if (!hidden) for (const a of attrs) if (a.name.startsWith("data-signals:")) out.push(a.name.slice("data-signals:".length));
    for (const child of node.childNodes ?? []) walk(child, hidden);
    // A template's elements are in its content, which Datastar reads once a copy of it is in the page. Where the
    // copy goes is not known, so it is taken to be where the template is, as the analysis takes it.
    for (const child of node.content?.childNodes ?? []) walk(child, hidden);
  };
  // Datastar parses a patch with DOMParser, which runs no script, so a `<noscript>` there holds elements; a page
  // loaded with scripts on reads it as text.
  const document = (fragment ? parse(`<body><template>${markup}</template></body>`, { scriptingEnabled: false }) : parse(markup)) as unknown as Node;
  walk(fragment ? templateOf(document)! : document, false);
  // A formatting element the browser opens again, `<b>` after a `</p>`, keeps its attributes in the copy.
  return [...new Set(out)].sort();
}

function templateOf(node: Node): Node | undefined {
  if (node.nodeName === "template") return node.content;
  for (const child of node.childNodes ?? []) {
    const found = templateOf(child);
    if (found) return found;
  }
  return undefined;
}

function declaredByAnalysis(markup: string): string[] {
  return [...signalsOf(markup, false, "data-").definitions].sort();
}

/** The cases #411 names, then markup generated from a fixed seed. */
const WRITTEN = [
  `<form data-ignore><template></form></template><div data-signals:a="1"></div>`,
  `<svg><table data-ignore></table><div data-signals:a="1"></div></svg>`,
  `<table data-ignore><div data-signals:a="1"></div></table>`,
  `<p data-ignore>x<form>y</form><div data-signals:a="1"></div>`,
  `<form><span data-ignore></form><div data-signals:a="1"></div></span>`,
  `<form><form data-ignore><div data-signals:a="1"></div></form></form>`,
  `<form data-ignore><xmp></form></xmp><div data-signals:a="1"></div>`,
  `<form data-ignore><!-- </form> --><div data-signals:a="1"></div>`,
  `<form data-ignore/><div data-signals:a="1"></div>`,
  `<p><b data-signals:a="1"></p>y`,
  // A `</template>` that ends Datastar's: what follows is in the body, a cell there is dropped, and neither is patched.
  `</template><td data-signals:a="1"></td>`,
  `<template></template></template><tr data-signals:a="1"></tr>`,
];

const TAGS = [
  "div", "span", "p", "form", "template", "table", "tbody", "tr", "td", "caption", "colgroup", "svg", "math", "mi",
  "mtext", "foreignObject", "desc", "title", "ul", "li", "a", "button", "object", "xmp", "iframe", "style", "textarea",
  "script", "noembed", "noscript", "b", "h1", "pre", "dd",
];
// No select, option or optgroup: the standard changed how a select is read in 2025, which the analysis and the
// browsers follow and parse5 8.1.1 does not.
const LONE = [`<form/>`, `<br>`, `<input>`, `<img>`, `x`, `<!-- </form> -->`];

/** A small generator of a fixed sequence, so every run reads the same markup. */
function random(seed: number): () => number {
  return () => {
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function generated(count: number): string[] {
  const next = random(411);
  const pick = <T>(xs: T[]) => xs[Math.floor(next() * xs.length)]!;
  const cases: string[] = [];
  for (let c = 0; c < count; c++) {
    let name = 0;
    let ignores = 0;
    const parts: string[] = [];
    const length = 3 + Math.floor(next() * 8);
    for (let i = 0; i < length; i++) {
      const roll = next();
      if (roll < 0.55) {
        const tag = pick(TAGS);
        let attrs = "";
        if (ignores < 2 && next() < 0.3) (attrs += " data-ignore"), ignores++;
        if (next() < 0.35) attrs += ` data-signals:s${name++}="1"`;
        // A `/>` closes an element of svg or MathML, and nothing in HTML.
        parts.push(`<${tag}${attrs}${next() < 0.1 ? "/" : ""}>`);
      } else if (roll < 0.85) parts.push(`</${pick(TAGS)}>`);
      else parts.push(pick(LONE));
    }
    if (ignores === 0) continue;
    parts.push(`<div data-signals:s${name++}="1"></div>`);
    cases.push(parts.join(""));
  }
  return cases;
}

type Difference = { markup: string; page: string[]; fragment: string[]; analysis: string[] };

describe("the signals markup declares, against the browser's tree", () => {
  it("differ only where known.json says", () => {
    const found: Difference[] = [];
    for (const markup of [...WRITTEN, ...generated(3000)]) {
      const page = declaredInTree(markup, false);
      const fragment = declaredInTree(markup, true);
      const analysis = declaredByAnalysis(markup);
      if (analysis.join() !== page.join() && analysis.join() !== fragment.join()) found.push({ markup, page, fragment, analysis });
    }
    if (RECORD) {
      // One difference to a line, so a fix shows as the lines it takes out.
      writeFileSync(KNOWN, "[\n" + found.map((d) => JSON.stringify(d)).join(",\n") + "\n]\n");
      return;
    }
    const known = JSON.parse(readFileSync(KNOWN, "utf8")) as Difference[];
    const key = (d: Difference) => JSON.stringify(d);
    const knownKeys = new Set(known.map(key));
    const foundKeys = new Set(found.map(key));
    const fresh = found.filter((d) => !knownKeys.has(key(d)));
    const gone = known.filter((d) => !foundKeys.has(key(d)));
    assert.deepEqual(
      { fresh, gone },
      { fresh: [], gone: [] },
      "fresh differences from the browser's tree, or known ones that are gone; STREAMLORD_RECORD=tree-builder writes known.json anew",
    );
  });
});
