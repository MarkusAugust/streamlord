import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { matchesGlob } from "node:path";
import { activate } from "../src/extension.ts";
import { MockDocument, Position, Range, registered, settings, shown, workspace, type CodeAction, type OpenDocument } from "./vscode-mock.ts";

type DocumentFilter = { language?: string; pattern?: string };

/** Whether VS Code hands `doc` to a provider registered for `selector`: a filter's language and pattern must both match, where it has them. */
const selects = (selector: DocumentFilter[], doc: MockDocument) =>
  selector.some((f) => (f.language === undefined || f.language === doc.languageId) && (f.pattern === undefined || matchesGlob(doc.uri.path, f.pattern)));

/** The extension activated over `documents`, and `change`, which tells it that the setting `key` was changed. */
function activated(documents: MockDocument[]) {
  const listeners: ((e: { affectsConfiguration: (section: string) => boolean }) => void)[] = [];
  const { onDidChangeConfiguration } = workspace;
  (workspace as Record<string, unknown>).onDidChangeConfiguration = (l: (typeof listeners)[number]) => {
    listeners.push(l);
    return { dispose: () => {} };
  };
  workspace.textDocuments = documents as unknown as OpenDocument[];
  const context = { subscriptions: [] as { dispose(): void }[], workspaceState: { get: <T>(_k: string, d: T) => d, update: async () => {} } };
  activate(context as never);
  return {
    change: (key: string) => listeners.forEach((l) => l({ affectsConfiguration: (section) => key === section || key.startsWith(`${section}.`) })),
    dispose: () => {
      context.subscriptions.forEach((d) => d.dispose());
      workspace.onDidChangeConfiguration = onDidChangeConfiguration;
      workspace.textDocuments = [];
      settings.clear();
    },
  };
}

describe("the extension, activated", () => {
  // A template no other extension gives a language opens as plain text: it is read by its file name, as the workspace index reads it.
  it("reads a template that opens as plain text by its file name, and leaves other plain text alone", () => {
    const broken = `<button data-on:click="@get('/rides'">Ride</button>`;
    const templates = [".peb", ".jte", ".twig"].map((ext) => new MockDocument(broken, "plaintext", `/w/templates/card${ext}`));
    const notes = new MockDocument(broken, "plaintext", "/w/notes.txt");
    const extension = activated([...templates, notes]);
    try {
      extension.change("streamlord.diagnostics.unknownSignals");
      for (const doc of templates) assert.equal(shown.get(doc.uri.toString())?.length, 1, doc.uri.path);
      assert.equal(shown.get(notes.uri.toString()), undefined);
    } finally {
      extension.dispose();
    }
  });

  // A template another extension claims opens in that extension's language, a Ruby extension's .erb as ruby: its name says what it is.
  // Sinatra's views are .erb alone, HTML too; a name with another extension before .erb, card.js.erb, is a script.
  it("reads a template by its file name whatever language it opens in, and leaves Ruby and PHP code alone", () => {
    const erb = `<span data-text="'<%= name %>'"></span>`;
    const templates = [
      new MockDocument(erb, "ruby", "/w/app/views/card.html.erb"),
      new MockDocument(erb, "erb", "/w/app/views/row.html.erb"),
      new MockDocument(erb, "ruby", "/w/views/card.erb"),
      new MockDocument(`<span data-text="'{{ name }}'"></span>`, "twig", "/w/templates/card.html.twig"),
      new MockDocument(`<span data-text="'{{ $name }}'"></span>`, "php", "/w/views/card.blade.php"),
      new MockDocument(`<span data-text="'@Model.Name'"></span>`, "aspnetcorerazor", "/w/Pages/Card.cshtml"),
      new MockDocument(`<span data-text="'\${name}'"></span>`, "java", "/w/templates/card.jte"),
      new MockDocument(`<span data-text="'{{ name }}'"></span>`, "jinja", "/w/templates/card.njk"),
      new MockDocument(`<span data-text="'{{ .Name }}'"></span>`, "go", "/w/templates/card.gohtml"),
    ];
    const code = [
      new MockDocument(`html = '<span data-text="\\'<%= name %>\\'"></span>'`, "ruby", "/w/app/helpers/card.rb"),
      new MockDocument(`<?php echo '<span data-text="\\'' . $name . '\\'"></span>'; ?>`, "php", "/w/public/index.php"),
      new MockDocument(`$("#card").attr("data-text", "'<%= name %>'");`, "javascript", "/w/app/views/card.js.erb"),
      new MockDocument(`$("#row").attr("data-text", "'<%= name %>'");`, "ruby", "/w/app/views/row.js.erb"),
    ];
    const extension = activated([...templates, ...code]);
    try {
      extension.change("streamlord.diagnostics.unknownSignals");
      for (const doc of templates) assert.deepEqual(shown.get(doc.uri.toString())?.map((d) => (d.code as { value: string }).value), ["value-as-expression"], doc.uri.path);
      for (const doc of code) assert.equal(shown.get(doc.uri.toString()), undefined, doc.uri.path);
      // Completion and hover are offered where the diagnostics are, as VS Code matches a document to the selector they are registered for.
      // A glob cannot tell row.js.erb from card.erb: where the selector takes a script, the provider gives it nothing.
      for (const [kind, method] of [["registerCompletionItemProvider", "provideCompletionItems"], ["registerHoverProvider", "provideHover"]] as const) {
        const [selector, provider] = registered.get(kind) as [DocumentFilter[], Record<string, (...args: unknown[]) => unknown>];
        for (const doc of templates) assert.ok(selects(selector, doc), `${kind}: ${doc.uri.path}`);
        for (const doc of code) assert.ok(!selects(selector, doc) || provider[method]!(doc, doc.positionAt(doc.text.indexOf("text"))) == null, `${kind}: ${doc.uri.path}`);
      }
      const ruby = templates[0]!;
      const [, hover] = registered.get("registerHoverProvider") as [unknown, { provideHover(...args: unknown[]): { contents: unknown[] } | null }];
      assert.ok(hover.provideHover(ruby, ruby.positionAt(ruby.text.indexOf("text"))), "a hover in the template that opens as ruby");
      const [, completion] = registered.get("registerCompletionItemProvider") as [unknown, { provideCompletionItems(...args: unknown[]): { label: unknown }[] }];
      const typed = new MockDocument(`<span data-te></span>`, "ruby", "/w/app/views/typed.html.erb");
      assert.ok(completion.provideCompletionItems(typed, typed.positionAt(typed.text.indexOf("te") + 2)).some((i) => String(typeof i.label === "string" ? i.label : (i.label as { label: string }).label).includes("data-text")), "completion in it");
    } finally {
      extension.dispose();
    }
  });

  // A fix is an edit at the place its problem was last read at, and a document no longer read moves on from it.
  it("offers no fix for a problem it no longer shows, once diagnostics are turned off", () => {
    const doc = new MockDocument(`<button data-on:click="@gett('/items')"></button>`, "html");
    const extension = activated([doc]);
    try {
      const [, provider] = registered.get("registerCodeActionsProvider") as [unknown, { provideCodeActions(...args: unknown[]): CodeAction[] }];
      const fixes = () => provider.provideCodeActions(doc, new Range(new Position(0, 0), doc.positionAt(doc.text.length)), { diagnostics: [] }).map((a) => a.title);
      extension.change("streamlord.diagnostics.unknownSignals");
      assert.equal(shown.get(doc.uri.toString())?.length, 1);
      assert.equal(fixes().length, 1);
      settings.set("streamlord.diagnostics.enabled", false);
      extension.change("streamlord.diagnostics.enabled");
      assert.equal(shown.get(doc.uri.toString()), undefined);
      assert.deepEqual(fixes(), []);
    } finally {
      extension.dispose();
    }
  });
});
