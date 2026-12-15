/**
 * Just enough of the `vscode` module to run the completion and hover providers under node:test.
 * Loaded through the resolve hook in `test/hooks.mjs`.
 */

export class Position {
  readonly line: number;
  readonly character: number;
  constructor(line: number, character: number) {
    this.line = line;
    this.character = character;
  }
  translate(lineDelta = 0, characterDelta = 0): Position {
    return new Position(this.line + lineDelta, this.character + characterDelta);
  }
}

export class Range {
  readonly start: Position;
  readonly end: Position;
  constructor(start: Position, end: Position) {
    this.start = start;
    this.end = end;
  }
}

export const CompletionItemKind = {
  Text: 0, Method: 1, Function: 2, Constructor: 3, Field: 4, Variable: 5, Class: 6, Interface: 7, Module: 8, Property: 9,
  Unit: 10, Value: 11, Enum: 12, Keyword: 13, Snippet: 14, Color: 15, File: 16, Reference: 17, Folder: 18, EnumMember: 19,
  Constant: 20, Struct: 21, Event: 22, Operator: 23, TypeParameter: 24,
} as const;

export class CompletionItem {
  label: string | { label: string; detail?: string; description?: string };
  kind?: number;
  detail?: string;
  documentation?: unknown;
  range?: Range;
  insertText?: unknown;
  sortText?: string;
  filterText?: string;
  constructor(label: string | { label: string; detail?: string; description?: string }, kind?: number) {
    this.label = label;
    this.kind = kind;
  }
}

export class SnippetString {
  value: string;
  constructor(value: string) {
    this.value = value;
  }
}

export class MarkdownString {
  value: string;
  constructor(value: string) {
    this.value = value;
  }
}

export class ParameterInformation {
  label: string | [number, number];
  documentation?: string | MarkdownString;
  constructor(label: string | [number, number], documentation?: string | MarkdownString) {
    this.label = label;
    this.documentation = documentation;
  }
}

export class SignatureInformation {
  label: string;
  documentation?: unknown;
  parameters: ParameterInformation[] = [];
  constructor(label: string, documentation?: unknown) {
    this.label = label;
    this.documentation = documentation;
  }
}

export class SignatureHelp {
  signatures: SignatureInformation[] = [];
  activeSignature = 0;
  activeParameter = 0;
}

export class Hover {
  contents: unknown;
  range?: Range;
  constructor(contents: unknown, range?: Range) {
    this.contents = contents;
    this.range = range;
  }
}

export class Disposable {
  private readonly fn: () => void;
  constructor(fn: () => void = () => {}) {
    this.fn = fn;
  }
  dispose(): void {
    this.fn();
  }
}

export const ConfigurationTarget = { Global: 1, Workspace: 2, WorkspaceFolder: 3 } as const;

export const ViewColumn = { Active: -1, Beside: -2, One: 1, Two: 2, Three: 3 } as const;

const noop = () => new Disposable();

export class EventEmitter<T> {
  private readonly listeners: ((e: T) => void)[] = [];
  readonly event = (listener: (e: T) => void) => {
    this.listeners.push(listener);
    return new Disposable();
  };
  fire(e: T): void {
    for (const l of this.listeners) l(e);
  }
  dispose(): void {}
}

export interface MockUri {
  scheme: string;
  path: string;
  toString: () => string;
}

const uri = (path: string): MockUri => ({ scheme: "file", path, toString: () => `file://${path}` });

export const Uri = {
  file: uri,
  parse: (value: string) => uri(value.replace(/^file:\/\//, "")),
  joinPath: (base: MockUri, ...parts: string[]) => {
    const segments = [...base.path.split("/"), ...parts.flatMap((p) => p.split("/"))];
    const out: string[] = [];
    for (const seg of segments) {
      if (seg === "..") out.pop();
      else if (seg !== "" && seg !== ".") out.push(seg);
    }
    return uri(`/${out.join("/")}`);
  },
};

/** The disk the store reads and writes, by path. A path not here is a file that is not found. */
export const files = new Map<string, Uint8Array>();

/** The paths that are there and cannot be read, and what reading each throws. */
export const unreadable = new Map<string, Error>();

/** The settings that are set, by full key such as `streamlord.inspector.requestsFile`; any other has its default. */
export const settings = new Map<string, unknown>();

export class FileSystemError extends Error {
  readonly code: string;
  constructor(message: string, code = "Unknown") {
    super(message);
    this.name = `${code} (FileSystemError)`;
    this.code = code;
  }
  static FileNotFound(u?: MockUri): FileSystemError {
    return new FileSystemError(`Unable to read file '${u?.path ?? ""}' (EntryNotFound (FileSystemError): no such file)`, "FileNotFound");
  }
}

/** An open editor's document, which may hold text not yet saved to `files`. */
export interface OpenDocument {
  uri: MockUri;
  text: string;
  getText(): string;
  positionAt(offset: number): Position;
  offsetAt(p: Position): number;
}

export class Location {
  constructor(
    readonly uri: MockUri,
    readonly range: Range,
  ) {}
}

export class RelativePattern {
  readonly baseUri: MockUri;
  constructor(
    base: { uri: MockUri } | MockUri,
    readonly pattern: string,
  ) {
    this.baseUri = "uri" in base ? base.uri : base;
  }
}

export class WorkspaceEdit {
  readonly replacements: { uri: MockUri; range: Range; text: string }[] = [];
  replace(u: MockUri, range: Range, text: string): void {
    this.replacements.push({ uri: u, range, text });
  }
}

/** The kinds a code action provider names: a quick fix on a diagnostic, and the refactorings a caret is offered without one. */
export const CodeActionKind = {
  Empty: { value: "" },
  QuickFix: { value: "quickfix" },
  Refactor: { value: "refactor" },
  RefactorRewrite: { value: "refactor.rewrite" },
} as const;

export class CodeAction {
  title: string;
  kind?: { value: string };
  edit?: WorkspaceEdit;
  diagnostics?: unknown[];
  isPreferred?: boolean;
  constructor(title: string, kind?: { value: string }) {
    this.title = title;
    this.kind = kind;
  }
}

export const workspace = {
  onDidSaveTextDocument: noop,
  onDidChangeTextDocument: noop,
  onDidDeleteFiles: noop,
  onDidRenameFiles: noop,
  onDidCloseTextDocument: noop,
  onDidOpenTextDocument: noop,
  onDidChangeConfiguration: noop,
  createFileSystemWatcher: () => ({ onDidChange: noop, onDidCreate: noop, onDidDelete: noop, dispose: () => {} }),
  findFiles: async (): Promise<MockUri[]> => [],
  workspaceFolders: undefined as { uri: MockUri }[] | undefined,
  textDocuments: [] as OpenDocument[],
  applyEdit: async (edit: WorkspaceEdit) => {
    for (const r of edit.replacements) {
      const doc = workspace.textDocuments.find((d) => d.uri.toString() === r.uri.toString());
      if (doc) doc.text = doc.text.slice(0, doc.offsetAt(r.range.start)) + r.text + doc.text.slice(doc.offsetAt(r.range.end));
    }
    return true;
  },
  fs: {
    readFile: async (u?: MockUri) => {
      const failure = u && unreadable.get(u.path);
      if (failure) throw failure;
      const bytes = u && files.get(u.path);
      if (!bytes) throw FileSystemError.FileNotFound(u);
      return bytes;
    },
    writeFile: async (u: MockUri, bytes: Uint8Array) => {
      files.set(u.path, bytes);
    },
    createDirectory: async () => {},
  },
  getConfiguration: (section?: string) => ({
    get: <T>(k: string, d: T) => {
      const key = section ? `${section}.${k}` : k;
      return settings.has(key) ? (settings.get(key) as T) : d;
    },
    update: async () => {},
  }),
};

export const window = {
  showInformationMessage: () => {},
  createOutputChannel: () => ({ appendLine: () => {}, dispose: () => {} }),
  onDidChangeActiveColorTheme: noop,
};

export const DiagnosticSeverity = { Error: 0, Warning: 1, Information: 2, Hint: 3 } as const;

export class Diagnostic {
  source?: string;
  code?: unknown;
  constructor(
    readonly range: Range,
    readonly message: string,
    readonly severity?: number,
  ) {}
}

/** The diagnostics an activated extension shows, by the document's uri. */
export const shown = new Map<string, Diagnostic[]>();

/** What an activated extension registered, by the name of the call and with its arguments. */
export const registered = new Map<string, unknown[]>();
const register = (name: string) => (...args: unknown[]) => {
  registered.set(name, args);
  return new Disposable();
};

export const languages = {
  createDiagnosticCollection: () => ({
    set: (u: MockUri, list: Diagnostic[]) => void shown.set(u.toString(), list),
    delete: (u: MockUri) => void shown.delete(u.toString()),
    dispose: () => shown.clear(),
  }),
  registerCodeLensProvider: register("registerCodeLensProvider"),
  registerCompletionItemProvider: register("registerCompletionItemProvider"),
  registerHoverProvider: register("registerHoverProvider"),
  registerSignatureHelpProvider: register("registerSignatureHelpProvider"),
  registerDefinitionProvider: register("registerDefinitionProvider"),
  registerReferenceProvider: register("registerReferenceProvider"),
  registerRenameProvider: register("registerRenameProvider"),
  registerCodeActionsProvider: register("registerCodeActionsProvider"),
};

export const commands = { registerCommand: noop };

export const debug = { registerDebugAdapterTrackerFactory: noop, onDidTerminateDebugSession: noop };

/** A TextDocument over a string, with the two lookups the providers use. */
export class MockDocument {
  private readonly lineStarts: number[] = [0];
  readonly text: string;
  readonly languageId: string;
  readonly uri: { toString: () => string; path: string };
  constructor(text: string, languageId: string) {
    this.text = text;
    this.languageId = languageId;
    this.uri = { toString: () => `file:///mock.${languageId}`, path: `/mock.${languageId}` };
    for (let i = 0; i < text.length; i++) if (text[i] === "\n") this.lineStarts.push(i + 1);
  }
  getText(range?: Range): string {
    if (!range) return this.text;
    return this.text.slice(this.offsetAt(range.start), this.offsetAt(range.end));
  }
  offsetAt(p: Position): number {
    return (this.lineStarts[p.line] ?? 0) + p.character;
  }
  positionAt(offset: number): Position {
    let line = 0;
    while (line + 1 < this.lineStarts.length && (this.lineStarts[line + 1] ?? 0) <= offset) line++;
    return new Position(line, offset - (this.lineStarts[line] ?? 0));
  }
  lineAt(line: number) {
    const start = this.lineStarts[line] ?? 0;
    const end = this.lineStarts[line + 1] !== undefined ? (this.lineStarts[line + 1] ?? 0) - 1 : this.text.length;
    return { text: this.text.slice(start, end) };
  }
  /** Word range using the given regex, like VS Code does. */
  getWordRangeAtPosition(p: Position, re: RegExp): Range | undefined {
    const lineText = this.lineAt(p.line).text;
    const g = new RegExp(re.source, re.flags.includes("g") ? re.flags : re.flags + "g");
    let m: RegExpExecArray | null;
    while ((m = g.exec(lineText)) !== null) {
      if (m.index <= p.character && p.character <= m.index + m[0].length) {
        return new Range(new Position(p.line, m.index), new Position(p.line, m.index + m[0].length));
      }
      if (m[0].length === 0) g.lastIndex++;
    }
    return undefined;
  }
}
