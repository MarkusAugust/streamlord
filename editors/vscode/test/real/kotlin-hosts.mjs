// Opens the real run's .kt files in the VS Code installed on this Mac with the extension and one Kotlin extension at a time,
// and checks that VS Code colours them with the scopes the snapshot holds: the snapshot reads Kotlin with a stand-in grammar,
// test/fixtures/host-kotlin.json, and a user's Kotlin comes from an extension. Needs the network once, to install them.
import { execFileSync, spawn } from "node:child_process";
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const extension = join(here, "../..");
const workspace = join(extension, "test/fixtures/real");
const code = process.env.STREAMLORD_REAL_CODE ?? "/Applications/Visual Studio Code.app/Contents/MacOS/Code";
const cli = join(dirname(code), "../Resources/app/bin/code");
// VS Code puts a socket under the user data directory, and a socket's path is short.
const scratch = (process.env.STREAMLORD_REAL_TMP ?? "/tmp/streamlord-real") + "-kotlin";
/** The Kotlin extensions with the most installs, each with a grammar of its own, at the versions last checked. */
const HOSTS = ["mathiasfrohlich.Kotlin@1.7.1", "fwcd.kotlin@0.2.36", "JetBrains.kotlin-server@0.0.245"];
/** A scope the extension's grammars give and no host grammar does, as real.mjs reads one. */
const OWN_SCOPE = /(?:^|\.)(?:datastar|streamlord)(?:\.|$)/;

function fail(message) {
  console.error(message);
  process.exit(1);
}
if (!existsSync(code)) fail(`VS Code is not at ${code}. Install it, or set STREAMLORD_REAL_CODE to its Contents/MacOS/Code.`);

const own = (scopes) => scopes.split(" ").filter((s) => OWN_SCOPE.test(s)).sort().join(" ");

/** The extension's scopes of each character of each line the snapshot records scopes for, by file. */
function recorded(file, lines) {
  const out = new Map();
  const path = join(here, "snapshot", file + ".jsonl");
  if (existsSync(path)) {
    for (const l of readFileSync(path, "utf8").split("\n").filter(Boolean)) {
      const r = JSON.parse(l);
      if (r.what === "scopes") out.set(r.line, r.tokens.flatMap(([text, scopes]) => [...text].map(() => own(scopes))));
    }
  }
  return lines.map((line, i) => out.get(i + 1) ?? [...line].map(() => ""));
}

async function colours(host) {
  const id = host.split("@")[0];
  const dir = join(scratch, id);
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(join(dir, "user/User"), { recursive: true });
  execFileSync(cli, ["--extensions-dir", join(dir, "extensions"), "--user-data-dir", join(dir, "cli"), "--install-extension", host], { stdio: "ignore" });
  // The grammar is what is tested; a language server would only start a JVM.
  writeFileSync(join(dir, "user/User/settings.json"), JSON.stringify({ "kotlin.languageServer.enabled": false, "extensions.autoUpdate": false }));
  const job = { workspace, out: join(dir, "out.json") };
  writeFileSync(join(dir, "job.json"), JSON.stringify(job));
  const env = { ...process.env, STREAMLORD_REAL_JOB: join(dir, "job.json") };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(
    code,
    [
      workspace,
      `--extensionDevelopmentPath=${extension}`,
      `--extensionTestsPath=${join(here, "kotlin-hosts.host.js")}`,
      `--user-data-dir=${join(dir, "user")}`,
      `--extensions-dir=${join(dir, "extensions")}`,
      "--disable-workspace-trust",
      "--skip-welcome",
      "--skip-release-notes",
      "--disable-renderer-backgrounding",
      "--disable-backgrounding-occluded-windows",
    ],
    { env, stdio: ["ignore", "ignore", "pipe"] },
  );
  let stderr = "";
  child.stderr.on("data", (d) => (stderr += d));
  const timer = setTimeout(() => child.kill("SIGKILL"), 10 * 60_000);
  const status = await new Promise((done) => child.on("exit", done));
  clearTimeout(timer);
  if (!existsSync(job.out)) fail(`VS Code exited with ${status} and wrote no result.\n${stderr.slice(-4000)}`);
  const out = JSON.parse(readFileSync(job.out, "utf8"));
  if (out.error) fail(`The run failed inside VS Code ${out.vscode} with ${host}:\n${out.error}`);
  return out;
}

let failed = false;
for (const host of HOSTS) {
  const out = await colours(host);
  const differences = [];
  let coloured = 0;
  for (const [file, f] of Object.entries(out.files).sort()) {
    const lines = f.text.split(/\r?\n/);
    // VS Code's tokens of a file run on without its line breaks.
    const shown = f.tokens.flatMap(([text, scopes]) => [...text].map(() => own(scopes)));
    if (shown.length !== lines.join("").length) {
      differences.push(`${file}: VS Code coloured ${shown.length} of its ${lines.join("").length} characters`);
      continue;
    }
    const want = recorded(file, lines);
    let at = 0;
    lines.forEach((line, i) => {
      const got = shown.slice(at, (at += line.length));
      if (got.some(Boolean)) coloured++;
      const k = got.findIndex((g, j) => g !== want[i][j]);
      if (k >= 0) {
        differences.push(
          `${file}:${i + 1}:${k + 1} ${JSON.stringify(line.slice(Math.max(0, k - 20), k + 20))}\n` +
            `    snapshot: ${want[i][k] || "(none)"}\n    VS Code:  ${got[k] || "(none)"}`,
        );
      }
    });
  }
  // A host whose grammar never loaded colours nothing, which no snapshot line allows.
  if (coloured === 0) differences.push("VS Code gave no file a Streamlord scope: the Kotlin grammar did not load");
  const files = Object.keys(out.files).length;
  console.log(`${host} in VS Code ${out.vscode}: ${files} .kt files, ${coloured} lines coloured by Streamlord, ${differences.length} differ from the snapshot`);
  for (const d of differences.slice(0, 30)) console.log("  " + d);
  failed ||= differences.length > 0;
}
if (failed) fail(`VS Code colours Kotlin otherwise than ${relative(process.cwd(), join(here, "snapshot"))} holds.`);
