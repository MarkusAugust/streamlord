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
