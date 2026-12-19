import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { activate } from "../src/extension.ts";
import { MockDocument, Position, Range, registered, settings, shown, workspace, type CodeAction, type OpenDocument } from "./vscode-mock.ts";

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
