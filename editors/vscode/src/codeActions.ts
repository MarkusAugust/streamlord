import * as vscode from "vscode";
import { type Fix, type Issue } from "./analysis.ts";

/** The issues of the last lint per document, so quick fixes can find their edits. */
export class IssueStore {
  private readonly byUri = new Map<string, Issue[]>();
  set(uri: vscode.Uri, issues: Issue[]): void {
    this.byUri.set(uri.toString(), issues);
  }
  get(uri: vscode.Uri): Issue[] {
    return this.byUri.get(uri.toString()) ?? [];
  }
  delete(uri: vscode.Uri): void {
    this.byUri.delete(uri.toString());
  }
}

/** The lightbulb: the fixes of the diagnostics that carry one. */
export class StreamlordCodeActionProvider implements vscode.CodeActionProvider {
  static readonly kinds = [vscode.CodeActionKind.QuickFix];

  constructor(private readonly issues: IssueStore) {}

  provideCodeActions(document: vscode.TextDocument, range: vscode.Range | vscode.Selection, context: vscode.CodeActionContext): vscode.CodeAction[] {
    const actions: vscode.CodeAction[] = [];
    const from = document.offsetAt(range.start);
    const to = document.offsetAt(range.end);
    const action = (fix: Fix, kind: vscode.CodeActionKind) => {
      const a = new vscode.CodeAction(fix.title, kind);
      a.edit = new vscode.WorkspaceEdit();
      a.edit.replace(document.uri, new vscode.Range(document.positionAt(fix.start), document.positionAt(fix.end)), fix.text);
      for (const e of fix.edits ?? []) a.edit.replace(document.uri, new vscode.Range(document.positionAt(e.start), document.positionAt(e.end)), e.text);
      actions.push(a);
      return a;
    };
    for (const issue of this.issues.get(document.uri)) {
      if (!issue.fixes?.length || issue.end < from || issue.start > to) continue;
      const diagnostic = context.diagnostics.find((d) => d.source === "streamlord" && document.offsetAt(d.range.start) === issue.start);
      issue.fixes.forEach((fix, i) => {
        const a = action(fix, vscode.CodeActionKind.QuickFix);
        if (diagnostic) a.diagnostics = [diagnostic];
        a.isPreferred = i === 0 && fix.preferred !== false;
      });
    }
    return actions;
  }
}
