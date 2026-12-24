// Runs inside VS Code's extension host: the scopes VS Code itself colours each .kt file of the workspace by, with the grammars installed.
const vscode = require("vscode");
const fs = require("node:fs");
const path = require("node:path");

exports.run = async () => {
  const job = JSON.parse(fs.readFileSync(process.env.STREAMLORD_REAL_JOB, "utf8"));
  const out = { vscode: vscode.version, files: {} };
  try {
    for (const uri of await vscode.workspace.findFiles("**/*.kt")) {
      const document = await vscode.workspace.openTextDocument(uri);
      // VS Code's own command for its colorize tests: each token's text and scopes as the editor reads them.
      const tokens = await vscode.commands.executeCommand("_workbench.captureSyntaxTokens", uri);
      out.files[path.relative(job.workspace, uri.fsPath)] = { text: document.getText(), tokens: tokens.map((t) => [t.c, t.t]) };
    }
  } catch (e) {
    out.error = String(e?.stack ?? e);
  }
  fs.writeFileSync(job.out, JSON.stringify(out));
};
