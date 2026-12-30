import * as vscode from "vscode";
import { defaultPrefix, languageOfFile, markupByName, workspaceFiles, type Issue, type Route } from "./analysis.ts";
import { IssueStore, StreamlordCodeActionProvider } from "./codeActions.ts";
import { applyRecommendedColors, followThemeChange, removeRecommendedColors } from "./colors.ts";
import { StreamlordCompletionProvider } from "./completion.ts";
import { StreamlordHoverProvider } from "./hover.ts";
import { Inspector } from "./inspector.ts";
import { Later } from "./later.ts";
import { Lint } from "./lint.ts";
import { RequestStore } from "./requestStore.ts";
import { RouteLensProvider } from "./routeLens.ts";
import { RunningServers } from "./serverLog.ts";
import { StreamlordSignatureHelpProvider } from "./signatureHelp.ts";
import { SignalIndex } from "./signalIndex.ts";
import { SignalNavigationProvider } from "./signalNavigation.ts";

/** Languages that get HTML-side support, from the setting; Kotlin always gets the Kotlin side. */
function markupLanguages(): string[] {
  return vscode.workspace.getConfiguration("streamlord").get<string[]>("languages", ["html"]).filter((l) => l !== "kotlin");
}

export function activate(context: vscode.ExtensionContext): void {
  const config = () => vscode.workspace.getConfiguration("streamlord");
  // A blank prefix is the default one, as in IntelliJ: no Datastar bundle reads an attribute without one.
  const prefix = () => config().get<string>("attributePrefix", defaultPrefix()).trim() || defaultPrefix();
  const markup = new Set(markupLanguages());
  // A template is read by its file name, as the workspace index reads it, whatever language another extension gives it:
  // a Ruby extension opens .html.erb as ruby. One no extension gives a language, .peb, .jte or .twig, opens as plain text,
  // and is read by its extension; other plain text, and Ruby's and PHP's own files, are left alone.
  const files = workspaceFiles();
  const plainTemplates = `**/*.{${files.markupExtensions.join(",")}}`;
  const namedTemplates = `**/*.{${files.markupNames.join(",")}}`;
  const fileName = (document: vscode.TextDocument) => document.uri.path.slice(document.uri.path.lastIndexOf("/") + 1);
  const plainMarkup = (document: vscode.TextDocument) => document.languageId === "plaintext" && languageOfFile(fileName(document)) === "html";
  const isMarkup = (document: vscode.TextDocument) => markup.has(document.languageId) || plainMarkup(document) || markupByName(fileName(document));
  // A glob cannot tell card.erb, a view, from card.js.erb, a script, so every .erb is selected and a provider answers
  // only in a document that is read.
  const selector: vscode.DocumentSelector = [
    { language: "kotlin" },
    ...[...markup].map((language) => ({ language })),
    { language: "plaintext", pattern: plainTemplates },
    { pattern: namedTemplates },
    { pattern: "**/*.erb" },
  ];
  const isRead = (document: vscode.TextDocument) => document.languageId === "kotlin" || isMarkup(document);
  const reading = <T extends object>(provider: T): T =>
    new Proxy(provider, {
      get(target, key) {
        const value: unknown = Reflect.get(target, key, target);
        if (typeof value !== "function") return value;
        const takesDocument = typeof key === "string" && (key.startsWith("provide") || key === "prepareRename");
        return takesDocument
          ? (document: vscode.TextDocument, ...rest: unknown[]) => (isRead(document) ? value.apply(target, [document, ...rest]) : undefined)
          : value.bind(target);
      },
    });
  const issues = new IssueStore();

  const diagnostics = vscode.languages.createDiagnosticCollection("streamlord");
  const log = vscode.window.createOutputChannel("Streamlord");
  const checks = new Lint((line) => log.appendLine(line));
  const signals = new SignalIndex(markup, prefix);
  const navigation = new SignalNavigationProvider(signals, prefix);
  const running = new RunningServers();
  // A debug session's output is the one an extension may read, so that is where a server is seen to start.
  context.subscriptions.push(
    vscode.debug.registerDebugAdapterTrackerFactory("*", {
      createDebugAdapterTracker: (session) => ({
        onDidSendMessage: (m: { type?: string; event?: string; body?: { category?: string; output?: string } }) => {
          if (m.type === "event" && m.event === "output" && m.body?.output && m.body.category !== "telemetry") running.feed(session.id, session.name, m.body.output);
        },
      }),
    }),
    vscode.debug.onDidTerminateDebugSession((session) => running.end(session.id)),
  );
  const store = new RequestStore(context, running);
  const inspector = new Inspector(context, store, running);
  const later = new Later(250);

  const lint = (document: vscode.TextDocument) => {
    const kotlin = document.languageId === "kotlin";
    const read = config().get<boolean>("diagnostics.enabled", true) && (kotlin || (isMarkup(document) && config().get<boolean>("diagnostics.html", true)));
    // A document no longer read has no problems to show, and none to offer a fix for.
    if (!read) {
      diagnostics.delete(document.uri);
      issues.delete(document.uri);
      return;
    }
    const signalsDefined = defined(document);
    const others = signalsDefined && kotlin ? signals.driftExcept(document.uri) : null;
    const found = checks.issues(document.uri.toString(), document.getText(), kotlin, prefix(), kotlin ? signals.allConstants() : [], signalsDefined, others, document.languageId, signals.withoutStreamlord(), kotlin ? signals.marked() : undefined);
    issues.set(document.uri, found);
    diagnostics.set(
      document.uri,
      found.map((i) => {
        const d = new vscode.Diagnostic(new vscode.Range(document.positionAt(i.start), document.positionAt(i.end)), i.message, severity(i.severity));
        d.source = "streamlord";
        d.code = { value: i.code, target: vscode.Uri.parse(i.link) };
        return d;
      }),
    );
  };

  /**
   * The signals the workspace defines, which a `$name` is checked against, or null while the check
   * is off: until the workspace has been read once, and when it is turned off. The check of what
   * the server reads against what the pages declare goes with it.
   */
  const defined = (document: vscode.TextDocument): string[] | null => {
    if (!signals.ready || !config().get<boolean>("diagnostics.unknownSignals", true)) return null;
    // The index reads this version of the document once; a lint right after an edit finds it read.
    signals.update(document);
    signals.readDrift(document);
    return signals.allDefinitions();
  };

  const schedule = (document: vscode.TextDocument) => {
    if (document.languageId !== "kotlin" && !isMarkup(document)) return;
    later.request(document.uri.toString(), () => lint(document));
  };

  context.subscriptions.push(
    diagnostics,
    log,
    signals,
    store,
    later,
    vscode.languages.registerCodeLensProvider({ language: "kotlin" }, new RouteLensProvider()),
    vscode.commands.registerCommand("streamlord.inspector.openWith", (route: Route) => inspector.openWithRoute(route)),
    vscode.workspace.onDidOpenTextDocument(schedule),
    // A signal defined or removed in one file changes what the others may read; the first read of the workspace is such a change.
    signals.onDidChangeDefinitions(() => vscode.workspace.textDocuments.forEach(schedule)),
    vscode.workspace.onDidChangeTextDocument((e) => schedule(e.document)),
    vscode.workspace.onDidCloseTextDocument((d) => {
      later.drop(d.uri.toString());
      diagnostics.delete(d.uri);
      issues.delete(d.uri);
    }),
    vscode.workspace.onDidChangeConfiguration((e) => {
      if (e.affectsConfiguration("streamlord.languages")) void vscode.window.showInformationMessage("Streamlord: reload the window for the new language list to take effect.");
      else if (e.affectsConfiguration("streamlord")) {
        // The signals a file declares are read under the prefix, so a new one reads the workspace again.
        if (e.affectsConfiguration("streamlord.attributePrefix")) void signals.rebuild();
        vscode.workspace.textDocuments.forEach(lint);
      }
    }),
    vscode.languages.registerCompletionItemProvider(selector, reading(new StreamlordCompletionProvider(signals, prefix)), "$", "@", "#", "_", ".", "-", ":"),
    vscode.languages.registerHoverProvider(selector, reading(new StreamlordHoverProvider(prefix))),
    vscode.languages.registerSignatureHelpProvider(selector, reading(new StreamlordSignatureHelpProvider(prefix)), "(", ","),
    vscode.languages.registerDefinitionProvider(selector, reading(navigation)),
    vscode.languages.registerReferenceProvider(selector, reading(navigation)),
    vscode.languages.registerRenameProvider(selector, reading(navigation)),
    vscode.languages.registerCodeActionsProvider(selector, reading(new StreamlordCodeActionProvider(issues)), { providedCodeActionKinds: StreamlordCodeActionProvider.kinds }),
    vscode.commands.registerCommand("streamlord.inspector.open", () => inspector.open()),
    vscode.commands.registerCommand("streamlord.colors.apply", () => applyRecommendedColors()),
    vscode.commands.registerCommand("streamlord.colors.remove", () => removeRecommendedColors()),
    vscode.window.onDidChangeActiveColorTheme(() => void followThemeChange()),
    vscode.commands.registerCommand("streamlord.reindexSignals", async () => {
      const n = await signals.rebuild();
      void vscode.window.showInformationMessage(`Streamlord: indexed ${n} signal names.`);
    }),
  );

  vscode.workspace.textDocuments.forEach(schedule);
  void signals.rebuild();
}

export function deactivate(): void {
  // nothing to release beyond context.subscriptions
}

function severity(s: Issue["severity"]): vscode.DiagnosticSeverity {
  switch (s) {
    case "error":
      return vscode.DiagnosticSeverity.Error;
    case "warning":
      return vscode.DiagnosticSeverity.Warning;
    case "info":
      return vscode.DiagnosticSeverity.Information;
    default:
      return vscode.DiagnosticSeverity.Hint;
  }
}
