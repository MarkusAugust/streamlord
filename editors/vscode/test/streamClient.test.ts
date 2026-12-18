import { after, before, describe, it } from "node:test";
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import http, { Agent, createServer, type ClientRequest, type IncomingMessage, type RequestOptions, type Server } from "node:http";
import { syncBuiltinESMExports } from "node:module";
import { createServer as createHttpsServer } from "node:https";
import { createServer as createNetServer, type AddressInfo, type Server as NetServer, type Socket } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { brotliCompressSync, deflateSync, gzipSync } from "node:zlib";
import { parseHeaderLines, responseReading, toCurl, type SavedRequest } from "../src/analysis.ts";
import { openStream } from "../src/streamClient.ts";

/** What a server receives: the request target as it stood on the wire, and the body. */
interface Received {
  method: string;
  target: string;
  body: string;
  headers: Record<string, string | string[] | undefined>;
}

let server: Server;
let base = "";
const received: Received[] = [];

before(async () => {
  server = createServer((req, res) => {
    let body = "";
    req.setEncoding("utf8");
    req.on("data", (chunk: string) => (body += chunk));
    req.on("end", () => {
      received.push({ method: req.method ?? "", target: req.url ?? "", body, headers: req.headers });
      if (req.url?.startsWith("/moved-away")) {
        res.writeHead(302, { Location: `http://localhost:${(server.address() as AddressInfo).port}/no-type` });
        return void res.end();
      }
      if (req.url?.startsWith("/moved-nowhere")) {
        res.writeHead(302, { Location: "http://a:99999/" });
        return void res.end();
      }
      if (req.url?.startsWith("/moved-")) {
        res.writeHead(Number(req.url.slice("/moved-".length)), { Location: "/no-type" });
        return void res.end();
      }
      // Responses the client reads by status and Content-Type, not by what the body looks like.
      if (req.url?.startsWith("/no-type")) {
        res.writeHead(200);
        return void res.end("data: x\n\n");
      }
      if (req.url?.startsWith("/html")) {
        res.writeHead(200, { "Content-Type": "text/html" });
        const size = req.url.startsWith("/html-big") ? 2 * 1024 * 1024 : req.url.startsWith("/html-exact") ? 1024 * 1024 : 0;
        return void res.end(size ? "x".repeat(size) : "<p id=\"a\">x</p>");
      }
      // A stream with an error status that stays open: the client reads none of it.
      if (req.url?.startsWith("/missing-open")) {
        res.writeHead(404, { "Content-Type": "text/event-stream" });
        res.write("data: x\n\n");
        return void setTimeout(() => res.end(), 3000);
      }
      if (req.url?.startsWith("/missing")) {
        res.writeHead(404, { "Content-Type": "text/event-stream" });
        return void res.end("data: x\n\n");
      }
      res.writeHead(200, { "Content-Type": "text/event-stream" });
      // Comments after the last message, which only the parser's finish hands back.
      if (req.url?.startsWith("/trailing")) res.end("data: x\n\n: bye\n");
      // A last comment cut inside a character, which only the decoder's final flush hands over.
      else if (req.url?.startsWith("/cut")) res.end(Buffer.concat([Buffer.from("data: x\n\n: bye"), Buffer.from([0xe2])]));
      // Two byte order marks: the parser drops one before the field, the client's decoder too.
      else if (req.url?.startsWith("/two-marks")) res.end(Buffer.concat([Buffer.from([0xef, 0xbb, 0xbf, 0xef, 0xbb, 0xbf]), Buffer.from("event: datastar-patch-signals\ndata: signals {}\n\n")]));
      else if (req.url?.startsWith("/comment-id")) res.end(": c\nid: 7\n\nid: \n\nevent: datastar-patch-signals\ndata: signals {}\n\nid: 8\n\n");
      else res.end('event: datastar-patch-signals\ndata: signals {"ok":true}\n\n');
    });
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});

after(() => server.close());

/** Send the request as the inspector does, and return what arrived plus any error it reported. */
async function send(r: SavedRequest): Promise<{ got: Received | undefined; error: string | undefined }> {
  const before = received.length;
  let error: string | undefined;
  await openStream({ url: r.url, method: r.method, signals: r.signals, headers: parseHeaderLines(r.headers) }, { onError: (m) => (error = m) }, new AbortController().signal);
  return { got: received[before], error };
}

/** The request target and the body of a curl line, as curl would put them on the wire. */
function curlParts(line: string): { target: string; body: string } {
  const url = /^curl -N -X \S+ '([^']*)'/.exec(line)?.[1] ?? "";
  const data = /--data-raw '((?:[^']|'\\'')*)'$/.exec(line)?.[1]?.replace(/'\\''/g, "'") ?? "";
  return { target: url.slice(base.length), body: data };
}

const request = (over: Partial<SavedRequest>): SavedRequest => ({ name: "", url: `${base}/api/feed`, method: "GET", signals: "", headers: "", ...over });

describe("stream client", () => {
  it("sends the client's Accept", async () => {
    const { got } = await send(request({}));
    assert.equal(got?.headers.accept, "text/event-stream, text/html, application/json");
  });

  // As fetch follows them: a 307 keeps the method and the body, and a 303 goes on as a GET without them.
  it("follows a redirect as fetch does", async () => {
    const at = received.length;
    const frames: string[] = [];
    for (const status of [307, 303]) {
      await openStream({ url: `${base}/moved-${status}`, method: "POST", signals: '{"a":1}' }, { onFrame: (f) => frames.push(f.event) }, new AbortController().signal);
    }
    assert.deepEqual(
      received.slice(at).map((r) => `${r.method} ${r.target} ${r.body}`),
      ['POST /moved-307 {"a":1}', 'POST /no-type {"a":1}', 'POST /moved-303 {"a":1}', "GET /no-type "],
    );
    assert.deepEqual(frames, ["message", "message"]);
  });

  it("keeps credentials with their origin across a redirect, as fetch does", async () => {
    const at = received.length;
    await openStream({ url: `${base}/moved-away`, method: "GET", headers: { Cookie: "session=1", Authorization: "Bearer x", "X-Kept": "1" } }, {}, new AbortController().signal);
    assert.deepEqual(
      received.slice(at).map((r) => [r.target.split("?")[0], r.headers.cookie, r.headers.authorization, r.headers["x-kept"]]),
      [
        ["/moved-away", "session=1", "Bearer x", "1"],
        ["/no-type", undefined, undefined, "1"],
      ],
    );
  });

  it("says a redirect to a URL that is not valid failed, instead of waiting", async () => {
    let error = "";
    await openStream({ url: `${base}/moved-nowhere`, method: "GET" }, { onError: (m) => (error = m) }, new AbortController().signal);
    assert.equal(error, `The server at ${base.slice("http://".length)} redirects to http://a:99999/, which is not a valid http:// or https:// URL.`);
  });

  it("reads a 200 without a Content-Type as a stream, as the client does", async () => {
    const frames: string[] = [];
    await openStream({ url: `${base}/no-type`, method: "GET", signals: "", headers: {} }, { onFrame: (f) => frames.push(f.event) }, new AbortController().signal);
    assert.deepEqual(frames, ["message"]);
  });

  it("shows HTML, and any status but 200, as a response without a stream", async () => {
    const shown: string[] = [];
    const frames: string[] = [];
    for (const path of ["/html", "/missing"]) {
      await openStream(
        { url: `${base}${path}`, method: "GET", signals: "", headers: {} },
        { onNonSse: (r) => shown.push(`${r.http}: ${r.body}`), onFrame: (f) => frames.push(f.event) },
        new AbortController().signal,
      );
    }
    assert.deepEqual(
      [shown, frames],
      [['200 OK: <p id="a">x</p>', "404 Not Found: Not read: the client reads no body with a 404, and a stream may never end."], []],
    );
  });

  it("shows a stream with an error status at once, without waiting on its body", async () => {
    const started = performance.now();
    let shown = "";
    await openStream({ url: `${base}/missing-open`, method: "GET", signals: "", headers: {} }, { onNonSse: (r) => (shown = r.http) }, new AbortController().signal);
    assert.equal(shown, "404 Not Found");
    assert.ok(performance.now() - started < 2000, "waited on the body");
  });

  it("reads a response without a stream only up to its limit", async () => {
    let body = "";
    await openStream({ url: `${base}/html-big`, method: "GET", signals: "", headers: {} }, { onNonSse: (r) => (body = r.body) }, new AbortController().signal);
    assert.equal(body, "x".repeat(1024 * 1024) + responseReading(200, "text/plain").cut);
    await openStream({ url: `${base}/html-exact`, method: "GET", signals: "", headers: {} }, { onNonSse: (r) => (body = r.body) }, new AbortController().signal);
    assert.equal(body, "x".repeat(1024 * 1024), "a body of exactly the limit is not cut");
  });

  it("hands over a last comment cut inside a character", async () => {
    const lines: string[] = [];
    await openStream({ url: `${base}/cut`, method: "GET", signals: "", headers: {} }, { onQuiet: (c) => lines.push(c) }, new AbortController().signal);
    assert.deepEqual(lines, [": bye\uFFFD"]);
  });

  it("leaves a second byte order mark in the field's name, as the client does", async () => {
    const events: string[] = [];
    await openStream({ url: `${base}/two-marks`, method: "GET", signals: "", headers: {} }, { onFrame: (f) => events.push(f.event) }, new AbortController().signal);
    assert.deepEqual(events, ["message"]);
  });

  // sendLatest sends its fingerprint in a message of its own, and an empty id before a render of
  // several events: lines, so the frames count events.
  it("shows an id that comes alone as a line, not as a frame", async () => {
    const frames: string[] = [];
    const lines: string[] = [];
    await openStream(
      { url: `${base}/comment-id`, method: "GET", signals: "", headers: {} },
      { onFrame: (f) => frames.push(f.event), onQuiet: (c) => lines.push(c) },
      new AbortController().signal,
    );
    assert.deepEqual([frames, lines], [["datastar-patch-signals"], [": c\nid: 7", "id:", "id: 8"]]);
  });

  it("shows the comments that end a stream after its last message", async () => {
    const lines: string[] = [];
    await openStream({ url: `${base}/trailing`, method: "GET", signals: "", headers: {} }, { onQuiet: (c) => lines.push(c) }, new AbortController().signal);
    assert.deepEqual(lines, [": bye"]);
  });

  it("sends what the curl line shows", async () => {
    const signals = ' { "n" : 1.0, "s": "\\u00e9 x" } ';
    for (const r of [
      request({ url: `${base}/api/feed?flag&q=a%20b+c&datastar=old`, signals, headers: "X-A: 1\n\u001fX-B : 2 " }),
      request({ url: `${base}/api/feed?q=1`, method: "POST", signals }),
      request({ method: "DELETE" }),
    ]) {
      const { got, error } = await send(r);
      assert.equal(error, undefined);
      const curl = curlParts(toCurl(r));
      assert.equal(got?.target, curl.target, r.method);
      assert.equal(got?.body, curl.body, r.method);
      if (r.headers) assert.deepEqual([got?.headers["x-a"], got?.headers["x-b"]], ["1", "2"]);
    }
  });

  it("sends a character beyond ASCII as curl does, in UTF-8", async () => {
    const { got } = await send(request({ url: `${base}/s\u00f8k`, method: "POST" }));
    assert.equal(got?.target, "/s%C3%B8k");
  });

  it("says why a url cannot be sent instead of throwing", async () => {
    assert.deepEqual(await send(request({ url: "/api/feed" })), {
      got: undefined,
      error: "Not an absolute URL: /api/feed. Start it with http:// or https://, or with {{baseUrl}}.",
    });
    const blank = await send(request({ signals: "\u00a0" }));
    assert.equal(blank.got, undefined);
    assert.match(blank.error ?? "", /^Signals are not valid JSON: /);
    assert.deepEqual(await send(request({ url: `${base}/users/{id}` })), {
      got: undefined,
      error: "The URL still holds {id}. Fill in the path parameter before sending.",
    });
  });
});

describe("a connection that fails", () => {
  // Named as written in the URL, as the IntelliJ inspector names it, not by the address tried last.
  it("names localhost when nothing listens there", async () => {
    const server = createServer();
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const port = (server.address() as AddressInfo).port;
    await new Promise<void>((resolve) => server.close(() => resolve()));
    let error: string | undefined;
    await openStream({ url: `http://localhost:${port}/x`, method: "GET", signals: "", headers: {} }, { onError: (m) => (error = m) }, new AbortController().signal);
    assert.equal(error, `Connection refused at localhost:${port}. Is the server running?`);
  });

  /**
   * A port on [host] that takes no connection and refuses none, until [stop]. Node cannot hold a port
   * without answering it, so Python does: macOS lets a connect to a socket bound and not listening
   * time out, and Linux one to a listener whose queue is full.
   */
  async function silentPort(host: string): Promise<{ port: string; stop: () => void }> {
    const python = spawn("python3", [
      "-c",
      `
import socket, sys
host = sys.argv[1]
family = socket.AF_INET6 if ":" in host else socket.AF_INET
def times_out(port, held):
    s = socket.socket(family)
    s.settimeout(0.3)
    try:
        s.connect((host, port))
        held.append(s)
        return False
    except socket.timeout:
        return True
    except ConnectionRefusedError:
        return False
held = []
bound = socket.socket(family)
bound.bind((host, 0))
port = bound.getsockname()[1]
if not times_out(port, held):
    full = socket.socket(family)
    full.bind((host, 0))
    full.listen(1)
    port = full.getsockname()[1]
    if not any(times_out(port, held) for _ in range(50)):
        sys.exit("no connect to a full listener timed out")
print(port, flush=True)
sys.stdin.read()
`,
      host,
    ]);
    const port = await new Promise<string>((resolve, reject) => {
      python.stdout.once("data", (d: Buffer) => resolve(d.toString().trim()));
      python.once("exit", (code) => reject(new Error(`python3 ended with ${code}`)));
      python.once("error", reject);
    });
    return { port, stop: () => python.kill() };
  }

  // With a connect timeout of a second rather than ten, which is all the tests need.
  async function errorFrom(url: string): Promise<string | undefined> {
    let error: string | undefined;
    await openStream({ url, method: "GET", signals: "", headers: {} }, { onError: (m) => (error = m) }, new AbortController().signal, 1000);
    return error;
  }

  // A connection that is never answered times out, and says so: refused would send the user looking
  // for a server that is not running when one may hold the port and not answer.
  it("says a connection that is never answered timed out", async () => {
    const silent = await silentPort("127.0.0.1");
    try {
      assert.equal(await errorFrom(`http://localhost:${silent.port}/x`), `Connection timed out at localhost:${silent.port}.`);
    } finally {
      silent.stop();
    }
  });

  // Node gives up on an address that has not answered in 250 ms and tries the next, and calls the
  // first a timeout; the connection failed because the last one refused.
  it("says refused when the address tried last refused, after one that did not answer", async (t) => {
    let silent;
    try {
      silent = await silentPort("::1");
    } catch {
      return t.skip("no IPv6 loopback on this machine");
    }
    try {
      assert.equal(await errorFrom(`http://localhost:${silent.port}/x`), `Connection refused at localhost:${silent.port}. Is the server running?`);
    } finally {
      silent.stop();
    }
  });
});

/** What the inspector shows for [url]: the frames that came and the errors, once the request has ended. */
async function outcome(url: string): Promise<string> {
  const frames: string[] = [];
  const errors: string[] = [];
  await openStream({ url, method: "GET", signals: "", headers: {} }, { onFrame: (f) => frames.push(f.args.signals ?? f.event), onError: (m) => errors.push(m) }, new AbortController().signal);
  return `frames ${JSON.stringify(frames)}, errors ${JSON.stringify(errors)}`;
}

/** A port on 127.0.0.1 whose every connection [handle] serves, as a crashed, busy or misconfigured server does. */
async function failing(handle: (socket: Socket) => void): Promise<{ port: number; server: NetServer }> {
  const server = createNetServer(handle);
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  return { port: (server.address() as AddressInfo).port, server };
}

/** Runs [then] once the request's head has come in. */
const afterRequest = (socket: Socket, then: () => void) => {
  let head = "";
  socket.on("data", (d: Buffer) => {
    head += d.toString("latin1");
    if (head.includes("\r\n\r\n")) then();
  });
};

const SSE_CHUNKED = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n";
const ONE_EVENT = 'event: datastar-patch-signals\ndata: signals {"n":1}\n\n';
const chunk = (text: string) => `${Buffer.byteLength(text).toString(16)}\r\n${text}\r\n`;

describe("a request that fails", () => {
  // Each says what happened, in the words the two editors share: a server that took the connection
  // is there, and a stream cut short did not end.
  it("says what happened, in the words both editors share", async () => {
    const servers = [
      await failing((s) => afterRequest(s, () => s.end())),
      await failing((s) => afterRequest(s, () => s.resetAndDestroy())),
      await failing((s) => afterRequest(s, () => (s.write(SSE_CHUNKED + chunk(ONE_EVENT)), setTimeout(() => s.end(), 300)))),
      await failing((s) => afterRequest(s, () => (s.write(SSE_CHUNKED + chunk(ONE_EVENT)), setTimeout(() => s.resetAndDestroy(), 300)))),
      // No length and no chunks: the close is the only end such a stream has.
      await failing((s) => afterRequest(s, () => (s.write(`HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n${ONE_EVENT}`), setTimeout(() => s.end(), 300)))),
      // A server without TLS answers what it cannot read at once, as Tomcat and Netty do.
      await failing((s) => s.once("data", () => s.end("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"))),
      // Another service on the port, which answers in a protocol of its own.
      await failing((s) => afterRequest(s, () => s.end("SSH-2.0-OpenSSH_9.6\r\n"))),
    ];
    const [closes, resets, endsMidStream, resetsMidStream, endsByClose, plain, notHttp] = servers.map((s) => s.port);
    try {
      const expected: Record<string, string> = {
        "http://no-such-host.invalid:8080/x": 'frames [], errors ["Host not found: no-such-host.invalid."]',
        [`http://127.0.0.1:${closes}/x`]: `frames [], errors ["The server at 127.0.0.1:${closes} closed the connection without answering."]`,
        [`http://127.0.0.1:${resets}/x`]: `frames [], errors ["The server at 127.0.0.1:${resets} closed the connection without answering."]`,
        [`http://127.0.0.1:${endsMidStream}/x`]: `frames ["{\\"n\\":1}"], errors ["The server at 127.0.0.1:${endsMidStream} closed the connection before the response ended."]`,
        [`http://127.0.0.1:${resetsMidStream}/x`]: `frames ["{\\"n\\":1}"], errors ["The server at 127.0.0.1:${resetsMidStream} closed the connection before the response ended."]`,
        [`http://127.0.0.1:${endsByClose}/x`]: 'frames ["{\\"n\\":1}"], errors []',
        [`https://127.0.0.1:${plain}/x`]: `frames [], errors ["The server at 127.0.0.1:${plain} answered without TLS. Is the URL meant to start with http://?"]`,
        [`http://127.0.0.1:${notHttp}/x`]: `frames [], errors ["The server at 127.0.0.1:${notHttp} answered with something that is not HTTP."]`,
      };
      const got: Record<string, string> = {};
      for (const url of Object.keys(expected)) got[url] = await outcome(url);
      assert.deepEqual(got, expected);
    } finally {
      for (const s of servers) s.server.close();
    }
  });

  // A listener whose queue is full: macOS resets a connect to it, so a server is there and busy, not
  // missing. Which connect it resets is its choice, and it may let the client's in and drop it after,
  // which says the server closed it, so the client tries a few queues until one turns it away. Linux
  // lets the connect time out instead, as "a connection that fails" shows. Node takes every
  // connection it is offered, so Python holds the listener.
  it("says something listens there when the connection is reset as it opens", async (t) => {
    const seen: string[] = [];
    for (let attempt = 0; attempt < 10; attempt++) {
      const python = spawn("python3", [
        "-c",
        `
import socket, sys
full = socket.socket()
full.bind(("127.0.0.1", 0))
full.listen(1)
held = []
said = "none"
for _ in range(20):
    s = socket.socket()
    s.settimeout(0.3)
    try:
        s.connect(full.getsockname())
        held.append(s)
    except socket.timeout:
        said = "times out"
        break
    except ConnectionResetError:
        said = str(full.getsockname()[1])
        break
print(said, flush=True)
sys.stdin.read()
`,
      ]);
      try {
        const said = await new Promise<string>((resolve, reject) => {
          python.stdout.once("data", (d: Buffer) => resolve(d.toString().trim()));
          python.once("exit", (code) => reject(new Error(`python3 ended with ${code}`)));
        });
        if (said === "times out") return t.skip("this system lets the connect time out, and resets none");
        if (said === "none") continue;
        const where = `127.0.0.1:${said}`;
        const got = (await outcome(`http://${where}/x`)).replaceAll(where, "<where>");
        seen.push(got);
        if (got.includes("Connection reset at <where>")) {
          assert.equal(got, 'frames [], errors ["Connection reset at <where> as it opened. Something listens there but did not take the connection."]');
          return;
        }
        assert.equal(got, 'frames [], errors ["The server at <where> closed the connection without answering."]');
      } finally {
        python.kill();
      }
    }
    assert.fail(`No connect was turned away as it opened: ${JSON.stringify(seen)}`);
  });

  it("says a certificate is not trusted, and gives no advice for Node's command line", async () => {
    const dir = mkdtempSync(join(tmpdir(), "streamlord-tls-"));
    try {
      execFileSync("openssl", ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=localhost", "-days", "2", "-keyout", join(dir, "key.pem"), "-out", join(dir, "cert.pem")], { stdio: "ignore" });
      const server = createHttpsServer({ key: readFileSync(join(dir, "key.pem")), cert: readFileSync(join(dir, "cert.pem")) }, (_, res) => res.end());
      await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
      const port = (server.address() as AddressInfo).port;
      try {
        assert.equal(await outcome(`https://127.0.0.1:${port}/x`), `frames [], errors ["The certificate of 127.0.0.1:${port} is not trusted."]`);
      } finally {
        server.close();
      }
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
  // Once the connection is open, only the server or Stop ends the request: a stream may be quiet,
  // and its head slow, for far longer than a connection may take to open.
  it("waits for a slow head and a quiet stream", async () => {
    const slowHead = await failing((s) => afterRequest(s, () => setTimeout(() => s.end(SSE_CHUNKED + chunk(ONE_EVENT) + "0\r\n\r\n"), 1500)));
    const quiet = await failing((s) =>
      afterRequest(s, () => {
        s.write(SSE_CHUNKED + chunk(ONE_EVENT));
        setTimeout(() => s.end(chunk(ONE_EVENT.replace("1", "2")) + "0\r\n\r\n"), 1500);
      }),
    );
    try {
      const got: string[] = [];
      for (const port of [slowHead.port, quiet.port]) {
        const frames: string[] = [];
        const errors: string[] = [];
        await openStream({ url: `http://127.0.0.1:${port}/x`, method: "GET" }, { onFrame: (f) => frames.push(f.args.signals ?? ""), onError: (m) => errors.push(m) }, new AbortController().signal, 500);
        got.push(`frames ${JSON.stringify(frames)}, errors ${JSON.stringify(errors)}`);
      }
      assert.deepEqual(got, ['frames ["{\\"n\\":1}"], errors []', 'frames ["{\\"n\\":1}","{\\"n\\":2}"], errors []']);
    } finally {
      slowHead.server.close();
      quiet.server.close();
    }
  });
});

/** A request as a server heard it: its head as the bytes came, one character a byte, and its body. */
interface Heard {
  line: string;
  head: string;
  body: string;
  header: (name: string) => string[];
}

/** A port on [host] that hears one request a connection, keeps it in [heard], and answers it with the bytes [answer] makes. */
async function answering(answer: (heard: Heard) => Buffer, heard: Heard[] = [], host = "127.0.0.1"): Promise<{ port: number; server: NetServer }> {
  const server = createNetServer((socket) => {
    let data = Buffer.alloc(0);
    socket.on("data", (d: Buffer) => {
      data = Buffer.concat([data, d]);
      const end = data.indexOf("\r\n\r\n");
      if (end < 0) return;
      const head = data.subarray(0, end + 4).toString("latin1");
      const lines = head.split("\r\n");
      const header = (name: string) => lines.slice(1).filter((l) => l.split(":")[0]!.trim().toLowerCase() === name.toLowerCase()).map((l) => l.slice(l.indexOf(":") + 1).trim());
      const length = Number(header("content-length")[0] ?? 0);
      if (data.length < end + 4 + length) return;
      socket.removeAllListeners("data");
      const request = { line: lines[0]!, head, body: data.subarray(end + 4, end + 4 + length).toString("utf8"), header };
      heard.push(request);
      socket.end(answer(request));
    });
    socket.on("error", () => {});
  });
  await new Promise<void>((resolve) => server.listen(0, host, resolve));
  return { port: (server.address() as AddressInfo).port, server };
}

/** The path a request asked for, without the query that a GET's signals go in. */
const path = (h: Heard) => h.line.split(" ")[1]!.split("?")[0]!;

/** An answer with a length, after which the server closes the connection, and says so. */
const response = (status: string, headers: string[] = [], body: Buffer = Buffer.alloc(0)) =>
  Buffer.concat([Buffer.from(`HTTP/1.1 ${status}\r\n${[...headers, `Content-Length: ${body.length}`, "Connection: close"].map((h) => `${h}\r\n`).join("")}\r\n`, "latin1"), body]);

/** What the inspector shows for a request: the status line, a body that is no stream, the frames and the errors. */
async function seen(url: string, over: { method?: string; signals?: string; headers?: Record<string, string> } = {}) {
  let http: string | undefined;
  let body: string | undefined;
  const frames: string[] = [];
  const errors: string[] = [];
  await openStream(
    { url, method: over.method ?? "GET", signals: over.signals ?? "{}", headers: over.headers ?? {} },
    { onStatus: (s, d) => s === "open" && (http = d?.http), onNonSse: (r) => (body = r.body), onFrame: (f) => frames.push(f.args.signals ?? f.event), onError: (m) => errors.push(m) },
    new AbortController().signal,
  );
  return { http, body, frames, errors };
}

const JSON_BODY = `{"compressed":true,"text":"${"hello ".repeat(50)}"}`;

describe("as a browser sends and reads", () => {
  // A header value goes out in the bytes a browser sends, ISO-8859-1, and one a browser refuses is
  // refused before anything is sent, in the words both editors share.
  it("sends a header as the browser sends it, or refuses it as the browser refuses it", async () => {
    const heard: Heard[] = [];
    const s = await answering(() => response("204 No Content"), heard);
    try {
      const url = `http://127.0.0.1:${s.port}/x`;
      assert.deepEqual((await seen(url, { headers: { "X-Name": "Grüße" } })).errors, []);
      assert.deepEqual(heard[0]?.header("x-name"), ["Grüße"]);
      assert.deepEqual((await seen(url, { headers: { "X-Name": "snow ☃" } })).errors, [
        "The header X-Name holds ☃, which a header cannot carry: a header value is ISO-8859-1 (Latin-1) only, as the browser requires.",
      ]);
      assert.deepEqual((await seen(url, { headers: { "X Bad": "v" } })).errors, ["X Bad is not a header name: a name holds only letters, digits and !#$%&'*+-.^_`|~."]);
      assert.equal(heard.length, 1);
    } finally {
      s.server.close();
    }
  });

  it("sends a request the server does not answer once", async () => {
    let heads = 0;
    const s = await failing((socket) => afterRequest(socket, () => (heads++, socket.end())));
    try {
      assert.deepEqual((await seen(`http://127.0.0.1:${s.port}/x`)).errors, [`The server at 127.0.0.1:${s.port} closed the connection without answering.`]);
      assert.equal(heads, 1);
    } finally {
      s.server.close();
    }
  });

  it("shows the server's own reason phrase, or none when it sends none", async () => {
    const s = await answering((h) => response(decodeURIComponent(path(h).slice("/s/".length)), ["Content-Type: application/json"], Buffer.from("{}")));
    try {
      const got: (string | undefined)[] = [];
      for (const status of ["418 I'm a Teapot", "299 Fine Thanks", "202 ", "200 OK"]) got.push((await seen(`http://127.0.0.1:${s.port}/s/${encodeURIComponent(status)}`)).http);
      assert.deepEqual(got, ["418 I'm a Teapot", "299 Fine Thanks", "202", "200 OK"]);
    } finally {
      s.server.close();
    }
  });

  // A body the server compressed is shown as the browser shows it, decoded, and a compressed stream
  // gives its events. An encoding the inspector cannot decode is said, not shown as bytes.
  it("shows a compressed body decoded, and a compressed stream's events", async () => {
    const events = [ONE_EVENT, ONE_EVENT.replace("1", "2"), ONE_EVENT.replace("1", "3")];
    const json = ["Content-Type: application/json"];
    const s = await answering((h) => {
      const at = path(h);
      if (at === "/gzip") return response("200 OK", [...json, "Content-Encoding: gzip"], gzipSync(JSON_BODY));
      if (at === "/x-gzip") return response("200 OK", [...json, "Content-Encoding: x-gzip"], gzipSync(JSON_BODY));
      if (at === "/deflate") return response("200 OK", [...json, "Content-Encoding: deflate"], deflateSync(JSON_BODY));
      if (at === "/br") return response("200 OK", [...json, "Content-Encoding: br"], brotliCompressSync(JSON_BODY));
      if (at === "/both") return response("200 OK", [...json, "Content-Encoding: deflate, gzip"], gzipSync(deflateSync(JSON_BODY)));
      if (at === "/empty") return response("200 OK", [...json, "Content-Encoding: gzip"]);
      if (at === "/sse") return response("200 OK", ["Content-Type: text/event-stream", "Content-Encoding: gzip"], gzipSync(events.join("")));
      return response("200 OK", [...json, "Content-Encoding: compress"], Buffer.from([1, 2, 3]));
    });
    try {
      const base = `http://127.0.0.1:${s.port}`;
      for (const coding of ["gzip", "x-gzip", "deflate", "br", "both"]) assert.deepEqual(await seen(`${base}/${coding}`), { http: "200 OK", body: JSON_BODY, frames: [], errors: [] }, coding);
      // An empty body has no coding to undo, whatever its Content-Encoding says.
      assert.deepEqual(await seen(`${base}/empty`), { http: "200 OK", body: "", frames: [], errors: [] });
      assert.deepEqual(await seen(`${base}/sse`), { http: "200 OK", body: undefined, frames: ['{"n":1}', '{"n":2}', '{"n":3}'], errors: [] });
      assert.deepEqual((await seen(`${base}/compress`)).errors, ["The response is encoded as compress, which this inspector cannot decode. It decodes gzip, deflate and br."]);
    } finally {
      s.server.close();
    }
  });

  // Redirects are followed as fetch follows them: up to 20, then the request fails, as it fails for a
  // Location that is no http or https URL; a 303, and a 301 or 302 after a POST, go on as a GET
  // without the body and the headers that describe it.
  it("follows redirects as fetch follows them, and fails where fetch fails", async () => {
    const heard: Heard[] = [];
    const redirect = (status: number, location: string) => response(`${status} Moved`, [`Location: ${location}`]);
    const s = await answering((h) => {
      const target = path(h);
      if (target.startsWith("/chain/")) {
        const n = Number(target.slice("/chain/".length));
        return n === 0 ? response("200 OK", ["Content-Type: application/json"], Buffer.from('{"end":true}')) : redirect(302, `/chain/${n - 1}`);
      }
      if (target === "/loop") return redirect(302, "/loop");
      if (target.startsWith("/echo/") || h.line.includes("?z=2")) return response("200 OK", ["Content-Type: application/json"], Buffer.from(h.line.split(" ")[1]!));
      if (target.startsWith("/back/")) return redirect(302, decodeURIComponent(target.slice("/back/".length).split("/")[0]!));
      if (target.startsWith("/to/")) {
        const [status, location] = target.slice("/to/".length).split(/\/(.*)/s);
        return redirect(Number(status), decodeURIComponent(location!));
      }
      return response("200 OK", ["Content-Type: application/json"], Buffer.from("{}"));
    }, heard);
    try {
      const base = `http://127.0.0.1:${s.port}`;
      const where = `127.0.0.1:${s.port}`;
      const tooMany = `The request was redirected 20 times, and the server at ${where} redirects it again. A browser follows no more.`;
      assert.deepEqual(await seen(`${base}/chain/20`), { http: "200 OK", body: '{"end":true}', frames: [], errors: [] });
      assert.deepEqual((await seen(`${base}/chain/21`)).errors, [tooMany]);
      assert.deepEqual((await seen(`${base}/loop`)).errors, [tooMany]);
      for (const location of ["http://[::1", "ftp://127.0.0.1/x", "http://127.0.0.1:99999/x"]) {
        assert.deepEqual((await seen(`${base}/to/302/${encodeURIComponent(location)}`)).errors, [`The server at ${where} redirects to ${location}, which is not a valid http:// or https:// URL.`], location);
      }
      // A relative Location is read as a browser reads it.
      const relative: (string | undefined)[] = [];
      for (const location of ["%3Fz%3D2", "..%2F..%2F..%2F..%2F..%2F..%2Fecho%2Fx", ".%2Fy%2F..%2Fz%3Fz%3D2"]) relative.push((await seen(`${base}/back/${location}/a/b`)).body);
      assert.deepEqual(relative, ["/back/%3Fz%3D2/a/b?z=2", "/echo/x", "/back/.%2Fy%2F..%2Fz%3Fz%3D2/a/z?z=2"]);
      const hops = async (method: string, status: number) => {
        heard.length = 0;
        await seen(`${base}/to/${status}/%2Fend`, { method, signals: '{"a":1}', headers: { "Content-Type": "application/json" } });
        return heard.map((h) => `${h.line.split(" HTTP/")[0]} ${JSON.stringify(h.header("content-type"))} ${h.body}`);
      };
      const got: string[][] = [];
      for (const [method, status] of [["POST", 302], ["POST", 301], ["PUT", 303], ["PUT", 302], ["POST", 307]] as const) got.push(await hops(method, status));
      assert.deepEqual(got, [
        ['POST /to/302/%2Fend ["application/json"] {"a":1}', "GET /end [] "],
        ['POST /to/301/%2Fend ["application/json"] {"a":1}', "GET /end [] "],
        ['PUT /to/303/%2Fend ["application/json"] {"a":1}', "GET /end [] "],
        ['PUT /to/302/%2Fend ["application/json"] {"a":1}', 'PUT /end ["application/json"] {"a":1}'],
        ['POST /to/307/%2Fend ["application/json"] {"a":1}', 'POST /end ["application/json"] {"a":1}'],
      ]);
    } finally {
      s.server.close();
    }
  });

  // VS Code sends the request through its proxy agent, which tells the request which proxy it tried
  // and how that failed before it gives up in words of its own (@vscode/proxy-agent's PacProxyAgent).
  // The agent here does the same, as VS Code's patch of node:http puts it in place of the client's.
  it("names a proxy that cannot be reached, not the server the request was for", async () => {
    const dead = await failing(() => {});
    const port = dead.port;
    await new Promise<void>((resolve) => dead.server.close(() => resolve()));
    const original = http.request;
    http.request = ((url: URL, options: RequestOptions, callback?: (r: IncomingMessage) => void) => {
      // addRequest is how node:http hands a request to its agent, and not in Node's types.
      const agent = new Agent() as Agent & { addRequest: (req: ClientRequest) => void };
      // As agent-base's createSocket fails a request: after the agent's own events, through onSocket.
      agent.addRequest = (req: ClientRequest) =>
        process.nextTick(() => {
          const refused = Object.assign(new Error(`connect ECONNREFUSED 127.0.0.1:${port}`), { code: "ECONNREFUSED", syscall: "connect" });
          req.emit("proxy", { proxy: `PROXY 127.0.0.1:${port}`, error: refused });
          (req as ClientRequest & { onSocket: (socket: undefined, error: Error) => void }).onSocket(undefined, new Error(`Failed to establish a socket connection to proxies: PROXY 127.0.0.1:${port}`));
        });
      return original(url, { ...options, agent }, callback);
    }) as typeof http.request;
    syncBuiltinESMExports();
    try {
      assert.deepEqual((await seen("http://remote.invalid:8080/x")).errors, [`The proxy at 127.0.0.1:${port}, which the editor's proxy settings name, cannot be reached.`]);
    } finally {
      http.request = original;
      syncBuiltinESMExports();
    }
  });
});
