import { describe, it } from "node:test";
import assert from "node:assert/strict";
import * as vscode from "vscode";
import { files, Uri, workspace } from "./vscode-mock.ts";
import { Lint } from "../src/lint.ts";
import { SignalIndex } from "../src/signalIndex.ts";
import { diagnose } from "../src/analysis.ts";

/** An open document as the index reads it: a uri, a language, a version and the text. */
const doc = (path: string, languageId: string, text: string, version = 1, scheme = "file") =>
  ({ uri: { ...Uri.file(path), scheme }, languageId, version, getText: () => text }) as unknown as vscode.TextDocument;

/** Install a stand-in for a workspace event, and hand back what fires it. */
function capture<T>(name: "onDidRenameFiles" | "onDidDeleteFiles" | "onDidOpenTextDocument" | "onDidCloseTextDocument"): { fire: (e: T) => void; restore: () => void } {
  const original = workspace[name];
  let listener: ((e: T) => void) | null = null;
  (workspace as Record<string, unknown>)[name] = (l: (e: T) => void) => {
    listener = l;
    return { dispose: () => {} };
  };
  return { fire: (e) => listener?.(e), restore: () => ((workspace as Record<string, unknown>)[name] = original) };
}

const encode = (text: string) => new TextEncoder().encode(text);
const settle = () => new Promise((resolve) => setImmediate(resolve));

describe("signal index", () => {
  it("reads a template file as markup, by extension or by a configured language", () => {
    const index = new SignalIndex(new Set(["jinja-html"]));
    index.update(doc("/t/page.jte", "plaintext", `<div data-signals:query="''"></div>`));
    index.update(doc("/t/page.j2", "jinja-html", `<div data-signals:open="false"></div>`));
    index.update(doc("/t/notes.txt", "plaintext", `<div data-signals:nope="1"></div>`));
    assert.deepEqual([...index.allDefinitions()].sort(), ["open", "query"]);
  });

  it("reads Spring's settings for a naming strategy, which leaves the classes' names to the codec", async () => {
    const index = new SignalIndex(new Set());
    index.update(doc("/w/src/main/resources/application.yml", "yaml", "server:\n  port: 8080\n"));
    index.update(doc("/w/src/main/resources/logback.yml", "yaml", "spring.jackson.property-naming-strategy: SNAKE_CASE\n"));
    assert.deepEqual([...index.allDefinitions()], []);
    index.update(doc("/w/src/main/resources/application.yml", "yaml", "spring.jackson.property-naming-strategy: SNAKE_CASE\n", 2));
    assert.deepEqual([...index.allDefinitions()], ["renamed:classes"]);
    files.set("/d/application-dev.properties", encode("spring.jackson.property-naming-strategy=SNAKE_CASE\n"));
    const findFiles = workspace.findFiles;
    files.set("/d/applicationContext.properties", encode(`<div data-signals:ctx="1"></div>\n`));
    workspace.findFiles = async (glob?: unknown) =>
      String(glob).includes("application") ? [Uri.file("/d/application-dev.properties"), Uri.file("/d/applicationContext.properties")] : [];
    try {
      const fromDisk = new SignalIndex(new Set());
      await fromDisk.rebuild();
      assert.deepEqual([...fromDisk.allDefinitions()], ["renamed:classes"]);
    } finally {
      workspace.findFiles = findFiles;
      files.clear();
    }
  });

  it("gives the analysis the constants no file declares as anything else", () => {
    const index = new SignalIndex(new Set());
    let fired = 0;
    index.onDidChangeDefinitions(() => fired++);
    index.update(doc("/t/Keys.kt", "kotlin", `const val title = "Home"\nconst val label = "Name"\nprivate const val secret = "s"`, 1));
    assert.deepEqual([...index.allConstants()].sort(), ["label", "title"]);
    index.update(doc("/t/Request.kt", "kotlin", `val title get() = header("title")`, 1));
    assert.deepEqual([...index.allConstants()], ["label"]);
    index.update(doc("/t/Request.kt", "kotlin", `val heading get() = header("title")`, 2));
    assert.deepEqual([...index.allConstants()].sort(), ["label", "title"]);
    assert.equal(fired, 3);
  });

  it("tells the analysis what the workspace marks with @DatastarExpression", () => {
    const index = new SignalIndex(new Set());
    const lint = new Lint(() => {});
    const page = "import no.sobernetics.streamlord.html.*\nfun FlowContent.x(k: Kit, user: String) { div { dataShow(k.busy) }; runOnce(user) }";
    const flagged = () => lint.issues("file:///Page.kt", page, true, "data-", [], null, null, "kotlin", false, index.marked()).map((i) => page.slice(i.start, i.end));
    assert.deepEqual(flagged(), ["k.busy"]);
    index.update(doc("/t/Kit.kt", "kotlin", `import no.sobernetics.streamlord.html.*\nclass Kit { @DatastarExpression val busy = signal("l") }\nfun FlowContent.runOnce(@DatastarExpression e: String) {}`, 1));
    assert.deepEqual(flagged(), ["user"]);
    index.update(doc("/t/Kit.kt", "kotlin", `class Kit { val busy = signal("l") }`, 2));
    assert.deepEqual(flagged(), ["k.busy"]);
  });

  it("reads a document again for the engine its new language names, at the same version (#517)", async () => {
    const index = new SignalIndex(new Set());
    const text = `@* <p data-text="$hidden"></p> *@ <p data-text="$shown"></p>`;
    const reads = async () => [...(await index.allPlaces()).values()].flatMap((p) => p.names.reads.map((r) => r.name));
    files.set("/t/page.html", encode(text));
    try {
      index.update(doc("/t/page.html", "html", text, 1));
      assert.deepEqual(await reads(), ["hidden", "shown"]);
      index.update(doc("/t/page.html", "razor", text, 1));
      assert.deepEqual(await reads(), ["shown"]);
    } finally {
      files.delete("/t/page.html");
    }
  });

    it("says when definitions change, and only then", () => {
    const index = new SignalIndex(new Set());
    let fired = 0;
    index.onDidChangeDefinitions(() => fired++);
    index.update(doc("/t/a.html", "html", `<div data-signals:count="0"></div>`, 1));
    index.update(doc("/t/a.html", "html", `<div data-signals:count="0"></div>`, 1));
    index.update(doc("/t/a.html", "html", `<div data-signals:count="1"></div>`, 2));
    assert.equal(fired, 1);
    index.update(doc("/t/a.html", "html", `<div data-signals:total="1"></div>`, 3));
    assert.equal(fired, 2);
    assert.deepEqual([...index.allDefinitions()], ["total"]);
  });

  it("re-lints the other files for what the server reads only when their verdict can change", () => {
    const index = new SignalIndex(new Set());
    let fired = 0;
    index.onDidChangeDefinitions(() => fired++);
    // What the extension does for a document: read it on each change, and once more when it is linted.
    const edit = (d: vscode.TextDocument) => {
      index.update(d);
      index.readDrift(d);
    };
    edit(doc("/t/Search.kt", "kotlin", `fun Route.s() {\n    get("/s") { call.readSignals().string("query") }\n}`, 1));
    edit(doc("/t/a.html", "html", `<p data-text="$co"></p>`, 1));
    fired = 0;
    // A read typed in a page names nothing the server reads.
    edit(doc("/t/a.html", "html", `<p data-text="$cou"></p>`, 2));
    edit(doc("/t/a.html", "html", `<p data-text="$quer"></p>`, 3));
    assert.equal(fired, 0);
    // Now it names what the handler reads, whose warning goes.
    edit(doc("/t/a.html", "html", `<p data-text="$query"></p>`, 4));
    assert.equal(fired, 1);
    // A handler that reads another name changes only its own verdict.
    edit(doc("/t/Search.kt", "kotlin", `fun Route.s() {\n    get("/s") { call.readSignals().string("page") }\n}`, 2));
    assert.equal(fired, 1);
  });

  it("re-lints the other files when a class or a package changes which class a read names", () => {
    const index = new SignalIndex(new Set());
    let fired = 0;
    index.onDidChangeDefinitions(() => fired++);
    const edit = (d: vscode.TextDocument) => {
      index.update(d);
      index.readDrift(d);
    };
    edit(doc("/t/Form.kt", "kotlin", `package app\n@Serializable\ndata class Form(val query: String = "")`, 1));
    edit(doc("/t/Read.kt", "kotlin", `package app\nfun r() = call.readSignals<Form>()`, 1));
    edit(doc("/t/Twin.kt", "kotlin", `package app\nfun t() = 1`, 1));
    fired = 0;
    // A second class of the name leaves the read naming two, and the first class's warning goes.
    edit(doc("/t/Twin.kt", "kotlin", `package app\n@Serializable\ndata class Form(val mail: String = "")`, 2));
    assert.ok(fired > 0);
    fired = 0;
    // The reader moved to another package names neither.
    edit(doc("/t/Read.kt", "kotlin", `package other\nfun r() = call.readSignals<Form>()`, 2));
    assert.ok(fired > 0);
  });

  it("reads what a document tells the others about server reads when it is linted, not on each change", () => {
    const index = new SignalIndex(new Set());
    const handler = doc("/t/Search.kt", "kotlin", `fun Route.s() {\n    get("/s") { call.readSignals().string("query") }\n}`, 1);
    index.update(handler);
    index.update(doc("/t/a.html", "html", `<p data-text="$query"></p>`, 1));
    assert.deepEqual(index.driftExcept(handler.uri).map((f) => f.declared), [[]]);
    index.readDrift(doc("/t/a.html", "html", `<p data-text="$query"></p>`, 1));
    assert.deepEqual(index.driftExcept(handler.uri).map((f) => f.declared), [["query"]]);
  });

  it("hands the drift check what the others say of signals written at run time and of naming strategies", () => {
    const form = `package app\n\ndata class Form(val query: String = "")\n\nfun r() { val f = call.readSignals<Form>() }\n`;
    const never = (other: vscode.TextDocument) => {
      const index = new SignalIndex(new Set());
      const handler = doc("/t/Form.kt", "kotlin", form, 1);
      for (const d of [handler, other]) {
        index.update(d);
        index.readDrift(d);
      }
      return diagnose(form, true, "data-", [], [...index.allDefinitions()], index.driftExcept(handler.uri), "kotlin", "/t/Form.kt").filter((i) => i.code === "signal-never-declared").map((i) => i.severity);
    };
    assert.deepEqual(never(doc("/t/p.html", "html", `<div data-signals="{other: ''}"></div>`)), ["warning"]);
    assert.deepEqual(never(doc("/t/q.html", "html", `<div data-signals="\${json}"></div>`)), ["hint"]);
    assert.deepEqual(never(doc("/t/application.properties", "properties", "spring.jackson.property-naming-strategy=SNAKE_CASE\n")), []);
  });

  it("rebuilds aside, reads templates from disk and keeps an open document's edits", async () => {
    files.set("/w/page.peb", new TextEncoder().encode(`<div data-signals:fromDisk="1"></div>`));
    files.set("/w/open.html", new TextEncoder().encode(`<div data-signals:stale="1"></div>`));
    const findFiles = workspace.findFiles;
    workspace.findFiles = async () => [Uri.file("/w/page.peb"), Uri.file("/w/open.html")];
    workspace.textDocuments = [doc("/w/open.html", "html", `<div data-signals:edited="1"></div>`) as never];
    try {
      const index = new SignalIndex(new Set());
      index.update(doc("/w/old.html", "html", `<div data-signals:old="1"></div>`));
      const building = index.rebuild();
      // Until the new index is in, the old one answers.
      assert.deepEqual([...index.allDefinitions()], ["old"]);
      await building;
      assert.ok(index.ready);
      // The browser lowercases the attribute name, key and all.
      assert.deepEqual([...index.allDefinitions()].sort(), ["edited", "fromdisk"]);
    } finally {
      workspace.findFiles = findFiles;
      workspace.textDocuments = [];
      files.clear();
    }
  });

  it("leaves a file on disk over the size cap unread, as IntelliJ does", async () => {
    files.set("/big/huge.html", encode(`<div data-signals:huge="1"></div>${" ".repeat(1_000_000)}`));
    files.set("/big/small.html", encode(`<div data-signals:small="1"></div>`));
    const findFiles = workspace.findFiles;
    workspace.findFiles = async () => [Uri.file("/big/huge.html"), Uri.file("/big/small.html")];
    try {
      const index = new SignalIndex(new Set());
      await index.rebuild();
      assert.deepEqual([...index.allDefinitions()], ["small"]);
    } finally {
      workspace.findFiles = findFiles;
      files.clear();
    }
  });

  it("reads a renamed file under its new name", async () => {
    const rename = capture<{ files: { oldUri: unknown; newUri: unknown }[] }>("onDidRenameFiles");
    try {
      const index = new SignalIndex(new Set());
      index.update(doc("/r/page.html", "html", `<div data-signals:count="0"></div>`));
      files.set("/r/index.html", encode(`<div data-signals:count="0"></div>`));
      rename.fire({ files: [{ oldUri: Uri.file("/r/page.html"), newUri: Uri.file("/r/index.html") }] });
      await settle();
      assert.deepEqual([...index.allDefinitions()], ["count"]);
    } finally {
      rename.restore();
      files.clear();
    }
  });

  // The explorer reports a renamed folder once, and no watcher reports the files under it.
  it("reads the files of a renamed folder where they lie now", async () => {
    const rename = capture<{ files: { oldUri: unknown; newUri: unknown }[] }>("onDidRenameFiles");
    try {
      const index = new SignalIndex(new Set());
      index.update(doc("/r/templates/forms/page.html", "html", `<div data-signals:count="0"></div>`));
      files.set("/r/views/forms/page.html", encode(`<div data-signals:count="0"></div>`));
      rename.fire({ files: [{ oldUri: Uri.file("/r/templates"), newUri: Uri.file("/r/views") }] });
      await settle();
      assert.deepEqual([...index.allDefinitions()], ["count"]);
      assert.deepEqual([...(await index.allPlaces()).keys()], ["file:///r/views/forms/page.html"]);
    } finally {
      rename.restore();
      files.clear();
    }
  });

  it("forgets what lay in the folder another is renamed onto", async () => {
    const rename = capture<{ files: { oldUri: unknown; newUri: unknown }[] }>("onDidRenameFiles");
    try {
      const index = new SignalIndex(new Set());
      index.update(doc("/o/new/page.html", "html", `<div data-signals:kept="0"></div>`));
      index.update(doc("/o/old/gone.html", "html", `<div data-signals:replaced="0"></div>`));
      files.set("/o/old/page.html", encode(`<div data-signals:kept="0"></div>`));
      rename.fire({ files: [{ oldUri: Uri.file("/o/new"), newUri: Uri.file("/o/old") }] });
      await settle();
      assert.deepEqual([...index.allDefinitions()], ["kept"]);
    } finally {
      rename.restore();
      files.clear();
    }
  });

  it("reads the disk again when a document that is markup by its language alone is closed with edits not saved", async () => {
    const closed = capture<vscode.TextDocument>("onDidCloseTextDocument");
    try {
      const index = new SignalIndex(new Set(["smarty"]));
      files.set("/t/page.tpl", encode(`<div data-signals:saved="1"></div>`));
      const edited = doc("/t/page.tpl", "smarty", `<div data-signals:draft="1"></div>`, 2);
      index.update(edited);
      assert.deepEqual([...index.allDefinitions()], ["draft"]);
      closed.fire(edited);
      await settle();
      assert.deepEqual([...index.allDefinitions()], ["saved"]);
    } finally {
      closed.restore();
      files.clear();
    }
  });

  // Each change of the prefix reads the workspace again, and typing one in the settings starts several reads.
  it("keeps the last read of the workspace, whichever read ends last", async () => {
    const { findFiles } = workspace;
    const readFile = workspace.fs.readFile;
    files.set("/g/page.html", encode(`<div x-signals:count="1"></div>`));
    workspace.findFiles = async (include?: unknown) => (String(include) === "**/*.kt" ? [Uri.file("/g/page.html")] : []);
    const held: (() => void)[] = [];
    workspace.fs.readFile = async (u) => {
      const bytes = await readFile(u);
      await new Promise<void>((resolve) => held.push(resolve));
      return bytes;
    };
    try {
      let prefix = "data-";
      const index = new SignalIndex(new Set(), () => prefix);
      const first = index.rebuild();
      await settle();
      workspace.fs.readFile = readFile;
      prefix = "x-";
      await index.rebuild();
      assert.deepEqual(index.allDefinitions(), ["count"]);
      held.forEach((resolve) => resolve());
      await first;
      assert.deepEqual(index.allDefinitions(), ["count"]);
    } finally {
      workspace.findFiles = findFiles;
      workspace.fs.readFile = readFile;
      files.clear();
    }
  });

  it("keeps what is created, changed and deleted on disk while the workspace is read", async () => {
    const listeners: Record<string, (u: unknown) => void> = {};
    const on = (name: string) => (l: (u: unknown) => void) => {
      listeners[name] = l;
      return { dispose: () => {} };
    };
    const { createFileSystemWatcher, findFiles } = workspace;
    (workspace as Record<string, unknown>).createFileSystemWatcher = () => ({ onDidChange: on("change"), onDidCreate: on("create"), onDidDelete: on("delete"), dispose: () => {} });
    const page = (name: string) => encode(`<div data-signals:${name}="1"></div>`);
    files.set("/c/changed.html", page("before"));
    files.set("/c/deleted.html", page("gone"));
    files.set("/c/folder/deleted.html", page("gone-too"));
    const listed = [Uri.file("/c/changed.html"), Uri.file("/c/deleted.html"), Uri.file("/c/folder/deleted.html")];
    // The workspace is listed, and its files are read, before the changes below; the read ends after them.
    const reads: (() => void)[] = [];
    const readFile = workspace.fs.readFile;
    workspace.findFiles = async (include?: unknown) => (String(include) === "**/*.kt" ? listed : []);
    workspace.fs.readFile = async (u) => {
      const bytes = await readFile(u);
      await new Promise<void>((resolve) => reads.push(resolve));
      return bytes;
    };
    try {
      const index = new SignalIndex(new Set());
      const building = index.rebuild();
      await settle();
      workspace.fs.readFile = readFile;
      files.set("/c/created.html", page("created"));
      listeners.create?.(Uri.file("/c/created.html"));
      files.set("/c/changed.html", page("after"));
      listeners.change?.(Uri.file("/c/changed.html"));
      files.delete("/c/deleted.html");
      listeners.delete?.(Uri.file("/c/deleted.html"));
      files.delete("/c/folder/deleted.html");
      listeners.delete?.(Uri.file("/c/folder"));
      await settle();
      reads.forEach((resolve) => resolve());
      await building;
      assert.deepEqual([...index.allDefinitions()].sort(), ["after", "created"]);
    } finally {
      workspace.createFileSystemWatcher = createFileSystemWatcher;
      workspace.findFiles = findFiles;
      workspace.fs.readFile = readFile;
      files.clear();
    }
  });

  it("forgets every file under a deleted folder", () => {
    const remove = capture<{ files: unknown[] }>("onDidDeleteFiles");
    try {
      const index = new SignalIndex(new Set());
      index.update(doc("/d/templates/form.html", "html", `<div data-signals:email="''"></div>`));
      index.update(doc("/d/templates-old.html", "html", `<div data-signals:kept="1"></div>`));
      remove.fire({ files: [Uri.file("/d/templates")] });
      assert.deepEqual([...index.allDefinitions()], ["kept"]);
    } finally {
      remove.restore();
    }
  });

  it("leaves out the folders analyzeProject leaves out, below the workspace folder only", async () => {
    const root = "/home/.wt/app";
    const kept = `${root}/src/Page.kt`;
    const inPackage = `${root}/app/src/main/kotlin/com/acme/adapter/out/Page.kt`;
    const left = ["build", "node_modules", ".gradle", "dist", "out", "target", ".idea", "src/.cache", "src/target", "build/generated/src/main/kotlin/out", "src/java/svc/target"];
    const skipped = left.map((f) => `${root}/${f}/Page.kt`);
    const page = (name: string) => `fun FlowContent.page() { div { attributes["data-signals:${name}"] = "1" } }`;
    files.set(kept, encode(page("kept")));
    files.set(inPackage, encode(page("packaged")));
    for (const p of skipped) files.set(p, encode(page("skipped")));
    const listeners: Record<string, (u: unknown) => void> = {};
    const on = (name: string) => (l: (u: unknown) => void) => {
      listeners[name] = l;
      return { dispose: () => {} };
    };
    const { createFileSystemWatcher, findFiles } = workspace;
    const globs: unknown[] = [];
    const includes: string[] = [];
    (workspace as Record<string, unknown>).createFileSystemWatcher = () => ({ onDidChange: on("change"), onDidCreate: on("create"), onDidDelete: on("delete"), dispose: () => {} });
    workspace.findFiles = async (include?: unknown, exclude?: unknown) => {
      globs.push(exclude);
      includes.push(String(include));
      return [...(String(include).includes("src") ? [inPackage] : [kept]), ...skipped].map((p) => Uri.file(p));
    };
    workspace.workspaceFolders = [{ uri: Uri.file(root) }];
    try {
      const index = new SignalIndex(new Set());
      await index.rebuild();
      assert.deepEqual([...index.allDefinitions()].sort(), ["kept", "packaged"]);
      const glob = "**/{build,node_modules,.gradle,dist,out,target,.*}/**";
      assert.match(includes[2] ?? "", /^\*\*\/src\/\*\/\{kotlin,java\}\/\*\*\/\{build,dist,out,target\}\/\*\*\/\*\.\{kt,html,/);
      assert.deepEqual(globs, [glob, glob, "**/{node_modules,.*}/**", glob]);
      for (const p of skipped) {
        listeners.create?.(Uri.file(p));
        listeners.change?.(Uri.file(p));
        index.update(doc(p, "kotlin", page("opened")));
      }
      await settle();
      assert.deepEqual([...index.allDefinitions()].sort(), ["kept", "packaged"]);
    } finally {
      workspace.createFileSystemWatcher = createFileSystemWatcher;
      workspace.findFiles = findFiles;
      workspace.workspaceFolders = undefined;
      files.clear();
    }
  });

  it("reads a document when it is opened, whatever it holds and wherever it lies", async () => {
    const opened = capture<vscode.TextDocument>("onDidOpenTextDocument");
    try {
      const index = new SignalIndex(new Set());
      // No folder holds it, so no read of the workspace finds it; and it reads no signal.
      const alone = doc("/elsewhere/alone.html", "html", `<div data-signals:alone="1"></div>`);
      workspace.textDocuments = [alone as never];
      opened.fire(alone);
      assert.deepEqual([...index.allDefinitions()], ["alone"]);
      assert.deepEqual([...(await index.allPlaces()).keys()], ["file:///elsewhere/alone.html"]);
    } finally {
      opened.restore();
      workspace.textDocuments = [];
    }
  });

  it("reads a document no folder holds under a hidden or a build folder, which is no folder of the workspace's", async () => {
    const opened = capture<vscode.TextDocument>("onDidOpenTextDocument");
    workspace.workspaceFolders = [{ uri: Uri.file("/home/app") }];
    try {
      const index = new SignalIndex(new Set());
      // A checkout in a hidden folder, `~/.wt/x`, or a page kept under `build/`: the folders lie above any the workspace has.
      const hidden = doc("/home/.wt/elsewhere/alone.html", "html", `<div data-signals:alone="1"></div>`);
      const built = doc("/tmp/build/page.html", "html", `<div data-signals:built="1"></div>`);
      workspace.textDocuments = [hidden as never, built as never];
      opened.fire(hidden);
      opened.fire(built);
      assert.deepEqual([...index.allDefinitions()].sort(), ["alone", "built"]);
      assert.deepEqual([...(await index.allPlaces()).keys()].sort(), ["file:///home/.wt/elsewhere/alone.html", "file:///tmp/build/page.html"]);
    } finally {
      opened.restore();
      workspace.textDocuments = [];
      workspace.workspaceFolders = undefined;
    }
  });

  it("leaves a git diff or an untitled buffer out", () => {
    const index = new SignalIndex(new Set());
    index.update(doc("/g/page.html", "html", `<div data-signals:oldName="1"></div>`, 1, "git"));
    index.update(doc("Untitled-1", "html", `<div data-signals:scratch="1"></div>`, 1, "untitled"));
    assert.deepEqual([...index.allDefinitions()], []);
  });
});
