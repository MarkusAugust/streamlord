import { request as httpRequest, type IncomingMessage } from "node:http";
import { request as httpsRequest } from "node:https";
import { pipeline, type Readable } from "node:stream";
import { TLSSocket } from "node:tls";
import { constants, createBrotliDecompress, createGunzip, createInflate } from "node:zlib";
import { contentDecoding, redirectRequest, requestFailure, responseReading, streamRequest, StreamReader, type DatastarFrame, type StreamEvent } from "./analysis.ts";

/**
 * The network half of the Stream Inspector, free of any editor API so it can be tested against a
 * real server. Opens a Datastar request exactly as the browser client would (signals in the
 * query string for GET and DELETE, in the body otherwise, `Datastar-Request: true`) and reports
 * what comes back. The URL and the signals are the ones the curl export writes.
 *
 * It sends with node:http, not fetch. VS Code hands every fetch in the extension host an undici
 * agent of its own, which ends a response whose head or next bytes take longer than 300 s, and
 * drops any agent the extension passes, so a quiet stream could not be kept open. node:http has no
 * such limit, and VS Code adds its proxy and certificate support to it as it does to fetch.
 */

export interface StreamRequest {
  url: string;
  method: string;
  /** Signals as JSON text, as the user wrote them; empty or `undefined` sends `{}`. */
  signals?: string;
  headers?: Record<string, string>;
}

export interface StreamHandlers {
  onStatus?: (status: "connecting" | "open" | "closed", detail?: { http?: string; contentType?: string }) => void;
  onFrame?: (frame: DatastarFrame) => void;
  /** A message the page applies nothing of, such as a keep-alive comment or an id alone, as it was written. */
  onQuiet?: (text: string) => void;
  onNonSse?: (response: { http: string; contentType: string; body: string; headers: Record<string, string> }) => void;
  onError?: (message: string) => void;
}

interface Sent {
  method: string;
  headers: Record<string, string>;
  body?: string;
}

/** How long a connection may take to open, the TLS handshake included, as long as IntelliJ's client allows. */
const CONNECT_TIMEOUT_MS = 10_000;

/** The content codings this inspector decodes: those node:zlib has and a browser decodes. */
const DECODES = ["gzip", "deflate", "br"];

/** A failure already said in the analysis's words. */
class Said extends Error {}

/** A request that failed on its way, with the URL of the hop it failed on, which a redirect may have changed. */
class Failed extends Error {
  constructor(
    readonly error: unknown,
    readonly url: string,
  ) {
    super(String((error as Error)?.message));
  }
}

export function buildRequest(req: StreamRequest): { url: string; init: Sent } | { error: string } {
  const built = streamRequest(req.url, req.method, req.signals, req.headers ?? {});
  if (built.error || !built.url || !built.method) return { error: built.error ?? "" };
  return { url: built.url, init: { method: built.method, headers: built.headers, body: built.body ?? undefined } };
}

/**
 * Open the stream and pump events to the handlers until it closes, errors or is aborted. Once the
 * connection is open, the response may take as long as it likes, and a stream may be quiet for as
 * long as it likes; [connectTimeoutMs] is for the tests.
 */
export async function openStream(req: StreamRequest, handlers: StreamHandlers, signal: AbortSignal, connectTimeoutMs = CONNECT_TIMEOUT_MS): Promise<void> {
  const built = buildRequest(req);
  if ("error" in built) {
    handlers.onError?.(built.error);
    return;
  }
  handlers.onStatus?.("connecting");
  let answered: string | undefined;
  try {
    const { response, url } = await send(built.url, built.init, signal, connectTimeoutMs, 0);
    answered = url;
    const status = response.statusCode ?? 0;
    const http = `${status} ${response.statusMessage ?? ""}`.trim();
    // Every value, joined as fetch's Headers.get joins them, so a second type is seen.
    const ct = response.headersDistinct["content-type"]?.join(", ") ?? "";
    handlers.onStatus?.("open", { http, contentType: ct });
    const reading = responseReading(status, ct);
    const unread = reading.unread;
    const decoding = contentDecoding(response.headersDistinct["content-encoding"]?.join(", ") ?? null, DECODES);
    if (!unread && decoding.error) {
      response.destroy();
      handlers.onError?.(decoding.error);
      return;
    }
    const body = unread ? response : decoded(response, decoding.undo);
    if (!reading.stream) {
      if (unread) response.destroy();
      const text = unread ?? (await readLimited(body, response, reading.limit, reading.cut));
      const datastarHeaders: Record<string, string> = {};
      for (const [k, v] of Object.entries(response.headersDistinct)) if (k.startsWith("datastar-") && v) datastarHeaders[k] = v.join(", ");
      handlers.onNonSse?.({ http, contentType: ct, body: text, headers: datastarHeaders });
      handlers.onStatus?.("closed");
      return;
    }
    const stream = new StreamReader();
    // The byte order mark is the stream reader's to drop, before each field as the client drops it.
    const decoder = new TextDecoder("utf-8", { ignoreBOM: true });
    const show = (events: StreamEvent[]) => {
      for (const event of events) {
        if (event.frame) handlers.onFrame?.(event.frame);
        else handlers.onQuiet?.(event.quiet ?? "");
      }
    };
    for await (const value of body) show(stream.feed(decoder.decode(value as Buffer, { stream: true })));
    show(stream.feed(decoder.decode()));
    show(stream.finish());
    handlers.onStatus?.("closed");
  } catch (e) {
    if (signal.aborted) {
      handlers.onStatus?.("closed");
      return;
    }
    if (e instanceof Said) return void handlers.onError?.(e.message);
    if (e instanceof Failed) return void handlers.onError?.(describeError(e.error, e.url, false));
    handlers.onError?.(describeError(e, answered ?? built.url, answered !== undefined));
  }
}

/**
 * [response]'s body with its content codings undone, last first; an error on the way ends the last stream with it.
 * An empty body, or one that ends inside a block, gives what it holds, as fetch reads it (undici flushes the same way).
 */
function decoded(response: IncomingMessage, undo: string[]): Readable {
  const decoder = (coding: string) =>
    coding === "gzip"
      ? createGunzip({ finishFlush: constants.Z_SYNC_FLUSH })
      : coding === "br"
        ? createBrotliDecompress({ finishFlush: constants.BROTLI_OPERATION_FLUSH })
        : createInflate({ finishFlush: constants.Z_SYNC_FLUSH });
  return undo.reduce<Readable>((input, coding) => pipeline(input, decoder(coding), () => {}), response);
}

/** The response to [init] at [url], and the URL it came from, after the redirects fetch would follow. */
function send(url: string, init: Sent, signal: AbortSignal, connectTimeoutMs: number, followed: number): Promise<{ response: IncomingMessage; url: string }> {
  return new Promise((resolve, reject) => {
    const target = new URL(url);
    const secure = target.protocol === "https:";
    const req = (secure ? httpsRequest : httpRequest)(target, { method: init.method, headers: init.headers, signal, agent: false });
    // Named as the system names a connect that is not answered in time.
    const timer = setTimeout(() => req.destroy(Object.assign(new Error(`connect ETIMEDOUT ${target.host}`), { code: "ETIMEDOUT" })), connectTimeoutMs);
    // Sent once the connection is open: the wait for it is the only one with a limit, and a TLS
    // handshake that fails says why instead of failing the write.
    req.once("socket", (socket) => {
      const open = () => {
        clearTimeout(timer);
        req.end(init.body);
      };
      // A proxy's agent hands over a TLS socket whose tunnel is open and whose handshake has not run.
      const tls = socket instanceof TLSSocket;
      if (socket.connecting || (tls && !socket.authorized && !socket.authorizationError)) socket.once(tls ? "secureConnect" : "connect", open);
      else open();
    });
    // VS Code's proxy agent (@vscode/proxy-agent) says which proxy it tried and how that went, and
    // then fails the request in words of its own that name no cause.
    let proxyFailed: string | undefined;
    req.on("proxy", (e: { proxy?: string; error?: unknown }) => (proxyFailed = e.error ? e.proxy : undefined));
    req.on("error", (e) => {
      clearTimeout(timer);
      // The proxy as the PAC result names it, such as "PROXY 127.0.0.1:3128".
      const proxy = proxyFailed?.trim().split(/\s+/)[1];
      reject(proxy ? new Said(requestFailure("proxy", `http://${proxy}`)) : new Failed(e, url));
    });
    req.once("response", (response) => {
      // A connection that fails after the head ends the body, which would otherwise wait for an end that never comes.
      req.on("error", (e) => response.destroy(e));
      const location = response.headers.location;
      let next: string | null = null;
      try {
        if (location !== undefined) next = new URL(location, target).href;
      } catch {
        // The analysis says why a Location the URL parser cannot read fails the request.
      }
      const r = redirectRequest(url, init.method, init.headers, init.body ?? null, response.statusCode ?? 0, location ?? null, next, followed);
      if (!r) return resolve({ response, url });
      response.destroy();
      if (r.error || !r.url || !r.method) return reject(new Said(r.error ?? ""));
      send(r.url, { method: r.method, headers: r.headers as Record<string, string>, body: r.body ?? undefined }, signal, connectTimeoutMs, followed + 1).then(resolve, reject);
    });
  });
}

/** The failures the analysis has words for, by the name the port takes. */
type Failure = "refused" | "timeout" | "unresolved" | "reset" | "unanswered" | "cut" | "untrusted" | "plaintext" | "not_http";

/** Node's codes for a certificate it does not trust: an issuer it does not know, its own signature, a date, or a name it is not for. */
const UNTRUSTED = new Set([
  "DEPTH_ZERO_SELF_SIGNED_CERT",
  "SELF_SIGNED_CERT_IN_CHAIN",
  "UNABLE_TO_GET_ISSUER_CERT",
  "UNABLE_TO_GET_ISSUER_CERT_LOCALLY",
  "UNABLE_TO_VERIFY_LEAF_SIGNATURE",
  "CERT_UNTRUSTED",
  "CERT_REJECTED",
  "CERT_HAS_EXPIRED",
  "CERT_NOT_YET_VALID",
  "ERR_TLS_CERT_ALTNAME_INVALID",
]);

interface SystemError {
  code?: string;
  syscall?: string;
  message?: string;
  errors?: SystemError[];
}

/** What went wrong with the request to [url], read once from what Node gives; [answered] when the response had begun. */
export function describeError(e: unknown, url: string, answered: boolean): string {
  const err = e as Error & SystemError;
  const kind = failure(err, answered);
  if (kind) return requestFailure(kind, url);
  return err.code ? `${err.code}: ${err.message}` : err.message;
}

function failure(err: SystemError, answered: boolean): Failure | undefined {
  // An error from the connection carries a code; one without is no network failure. A body that is
  // no gzip, deflate or br is said in zlib's words; one that ends too soon was cut.
  if (answered) return err.code && (!err.code.startsWith("Z_") || err.code === "Z_BUF_ERROR") && !err.code.startsWith("ERR__ERROR") ? "cut" : undefined;
  // A host with several addresses fails as an AggregateError, and the attempt that ended it is the
  // last: Node calls an address it gave up on after 250 ms timed out, and tries the next.
  const last = err.errors?.at(-1) ?? err;
  switch (last.code) {
    case "ETIMEDOUT":
      return "timeout";
    case "ECONNREFUSED":
      return "refused";
    case "ENOTFOUND":
      return "unresolved";
    case "ECONNRESET":
      return last.syscall === "connect" ? "reset" : "unanswered";
    case "EPIPE":
      return "unanswered";
    case "ERR_SSL_WRONG_VERSION_NUMBER":
      return "plaintext";
  }
  // Node's HTTP parser names each way an answer is not HTTP with a code of this family.
  if (last.code?.startsWith("HPE_")) return "not_http";
  return UNTRUSTED.has(last.code ?? "") ? "untrusted" : undefined;
}

/** The [body] of [response] as text, read up to the limit, so a large response does not land in memory whole. */
async function readLimited(body: Readable, response: IncomingMessage, limit: number, cutMark: string): Promise<string> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of body) {
    chunks.push(chunk as Buffer);
    size += (chunk as Buffer).length;
    if (size > limit) break;
  }
  const cut = size > limit;
  if (cut) response.destroy();
  const bytes = Buffer.concat(chunks);
  const text = new TextDecoder().decode(cut ? bytes.subarray(0, limit) : bytes);
  return cut ? text + cutMark : text;
}
