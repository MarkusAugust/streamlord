import { request as httpRequest, type IncomingMessage } from "node:http";
import { request as httpsRequest } from "node:https";
import { TLSSocket } from "node:tls";
import { requestFailure, responseReading, streamRequest, StreamReader, type DatastarFrame, type StreamEvent } from "./analysis.ts";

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
  let answered = false;
  try {
    const response = await send(built.url, built.init, signal, connectTimeoutMs, 0);
    answered = true;
    const status = response.statusCode ?? 0;
    const http = `${status} ${response.statusMessage ?? ""}`;
    // Every value, joined as fetch's Headers.get joins them, so a second type is seen.
    const ct = response.headersDistinct["content-type"]?.join(", ") ?? "";
    handlers.onStatus?.("open", { http, contentType: ct });
    const reading = responseReading(status, ct);
    if (!reading.stream) {
      const unread = reading.unread;
      if (unread) response.destroy();
      const text = unread ?? (await readLimited(response, reading.limit, reading.cut));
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
    for await (const value of response) show(stream.feed(decoder.decode(value as Buffer, { stream: true })));
    show(stream.feed(decoder.decode()));
    show(stream.finish());
    handlers.onStatus?.("closed");
  } catch (e) {
    if (signal.aborted) {
      handlers.onStatus?.("closed");
      return;
    }
    handlers.onError?.(describeError(e, built.url, answered));
  }
}

const REDIRECTS = new Set([301, 302, 303, 307, 308]);
/** The headers fetch leaves out when a redirect goes to another origin. */
const CROSS_ORIGIN = ["authorization", "cookie", "proxy-authorization", "host"];
/** As many as fetch follows. */
const MAX_REDIRECTS = 20;

/** The response to [init] at [url], after the redirects fetch would follow. */
function send(url: string, init: Sent, signal: AbortSignal, connectTimeoutMs: number, redirects: number): Promise<IncomingMessage> {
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
    req.on("error", (e) => {
      clearTimeout(timer);
      reject(e);
    });
    req.once("response", (response) => {
      // A connection that fails after the head ends the body, which would otherwise wait for an end that never comes.
      req.on("error", (e) => response.destroy(e));
      const location = response.headers.location;
      const status = response.statusCode ?? 0;
      if (!REDIRECTS.has(status) || !location || redirects >= MAX_REDIRECTS) return resolve(response);
      response.destroy();
      let next: URL;
      try {
        next = new URL(location, target);
      } catch (e) {
        return reject(e);
      }
      // As fetch: a 303, and a 301 or 302 after a POST, goes on as a GET without the body, and
      // credentials and the host stay with their origin.
      const get = status === 303 ? init.method !== "HEAD" : status <= 302 && init.method === "POST";
      const drop = [...(get ? ["content-type"] : []), ...(next.origin === target.origin ? [] : CROSS_ORIGIN)];
      const headers = Object.fromEntries(Object.entries(init.headers).filter(([k]) => !drop.includes(k.toLowerCase())));
      const sent = get ? { method: "GET", headers } : { ...init, headers };
      send(next.href, sent, signal, connectTimeoutMs, redirects + 1).then(resolve, reject);
    });
  });
}

/** The failures the analysis has words for, by the name the port takes. */
type Failure = "refused" | "timeout" | "unresolved" | "reset" | "unanswered" | "cut" | "untrusted" | "plaintext";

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
  // An error from the connection carries a code; one without is no network failure.
  if (answered) return err.code ? "cut" : undefined;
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
  return UNTRUSTED.has(last.code ?? "") ? "untrusted" : undefined;
}

/** The body as text, read up to the limit, so a large response does not land in memory whole. */
async function readLimited(response: IncomingMessage, limit: number, cutMark: string): Promise<string> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of response) {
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
