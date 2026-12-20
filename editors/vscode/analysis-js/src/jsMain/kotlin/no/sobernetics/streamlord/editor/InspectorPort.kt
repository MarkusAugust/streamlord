@file:OptIn(ExperimentalJsExport::class)

package no.sobernetics.streamlord.editor

import no.sobernetics.streamlord.analysis.Requests
import no.sobernetics.streamlord.analysis.RunningServer
import no.sobernetics.streamlord.analysis.ServerLog
import no.sobernetics.streamlord.analysis.SignalHistory
import no.sobernetics.streamlord.analysis.SseMessage
import no.sobernetics.streamlord.analysis.SseParser
import no.sobernetics.streamlord.analysis.decodeDatastar
import no.sobernetics.streamlord.core.json.JsonWriter
import no.sobernetics.streamlord.analysis.DatastarFrame as AnalysedFrame
import no.sobernetics.streamlord.analysis.RequestsEdit as AnalysedEdit
import no.sobernetics.streamlord.analysis.SavedRequest as AnalysedRequest
import no.sobernetics.streamlord.analysis.findRoutes as analysedRoutes

// The Stream Inspector's half of the port: routes, saved requests and their variables, the request
// as the client sends it, the stream as the client reads it, and what a server's log says.

// ---- Routes and saved requests -----------------------------------------------------------------

@JsExport
interface SavedRequest {
    val name: String
    val url: String
    val method: String

    /** Signals as JSON text, as the user wrote them. */
    val signals: String

    /** One `Name: value` a line. */
    val headers: String
}

/** A Ktor or Spring route in a Kotlin file, with the request the inspector opens for it. */
@JsExport
interface Route {
    val offset: Int
    val method: String
    val path: String

    /** The parameters the route reads and does not need. */
    val optional: Array<String>
    val request: SavedRequest
}

@JsExport
interface RequestsFile {
    val requests: Array<SavedRequest>
    val error: String?

    /** Why each entry that was not read was left out. */
    val skipped: Array<String>
}

/** The requests file after an edit: its new [text], or the [error] that kept it from being written. */
@JsExport
interface RequestsEdit {
    val text: String?
    val error: String?
}

@JsExport
interface InspectorFiles {
    val requests: String
    val env: String
}

private fun plain(r: AnalysedRequest): SavedRequest =
    plain("name" to r.name, "url" to r.url, "method" to r.method, "signals" to r.signals, "headers" to r.headers)

// A request from a saved state or the inspector's page may lack a field a later version added.
private fun analysed(r: SavedRequest): AnalysedRequest {
    val o: dynamic = r
    return AnalysedRequest(
        (o.name as String?) ?: "",
        (o.url as String?) ?: "",
        (o.method as String?) ?: "GET",
        (o.signals as String?) ?: "",
        (o.headers as String?) ?: "",
    )
}

private fun plain(edit: AnalysedEdit): RequestsEdit = plainWithNulls("text" to edit.text, "error" to edit.error)

@JsExport
fun findRoutes(src: String): Array<Route> =
    analysedRoutes(src)
        .map { route ->
            plain<Route>(
                "offset" to route.offset,
                "method" to route.method,
                "path" to route.path,
                "optional" to Requests.routeOptional(route).plain(),
                "request" to plain(AnalysedRequest("", Requests.routeUrl(route), route.method, "", Requests.routeHeaders(route))),
            )
        }.toTypedArray()

/** Where the inspector keeps its requests and its variables, from the workspace folder. */
@JsExport
fun inspectorFiles(): InspectorFiles = plain("requests" to Requests.REQUESTS_FILE, "env" to Requests.ENV_FILE)

/** Why [path] cannot be the requests file, or null. */
@JsExport
fun requestsPathProblem(path: String): String? = Requests.requestsPathProblem(path, "workspace")

/** The requests in the text of the file at [path]; a file that is not there holds none. */
@JsExport
fun parseRequestsFile(
    text: String?,
    path: String,
): RequestsFile {
    val file = Requests.parseRequestsFile(text, path)
    return plain("requests" to file.requests.map(::plain).toTypedArray(), "error" to file.error, "skipped" to file.skipped.plain())
}

@JsExport
fun saveRequest(
    text: String?,
    request: SavedRequest,
    path: String,
): RequestsEdit = plain(Requests.saveRequest(text, analysed(request), path))

@JsExport
fun removeRequest(
    text: String?,
    name: String,
    path: String,
): RequestsEdit = plain(Requests.removeRequest(text, name, path))

/** [recent] with [request] first, once, and no longer than the inspector shows. */
@JsExport
fun pushRecent(
    recent: Array<SavedRequest>,
    request: SavedRequest,
): Array<SavedRequest> = Requests.pushRecent(recent.map(::analysed), analysed(request)).map(::plain).toTypedArray()

@JsExport
fun newRequestLabel(
    saved: Int,
    recent: Int,
): String = Requests.newRequestLabel(saved, recent)

// ---- Variables ---------------------------------------------------------------------------------

@JsExport
interface Variable {
    val name: String
    val value: String

    /** `default`, `env` or `running`. */
    val source: String

    /** The debug session a running server's address came from. */
    val origin: String?
}

/** The variables a request may name, and what reading them found wrong. */
@JsExport
interface Environment {
    val vars: Array<Variable>
    val errors: Array<String>

    /** Each variable's value by its name. */
    val values: dynamic

    /** The variables as the inspector lists them. */
    val described: String
}

@JsExport
interface ResolvedRequest {
    val request: SavedRequest
    val errors: Array<String>

    /** The keys the request needs that the env file does not set. */
    val unset: Array<String>
}

@JsExport
interface VariableCompletion {
    val from: Int
    val to: Int
    val items: Array<Variable>
}

private fun plain(v: Requests.Variable): Variable =
    plain("name" to v.name, "value" to v.value, "source" to v.source.name.lowercase(), "origin" to v.origin)

// The sources are those plain() writes: the extension hands back what environment() gave it.
private fun analysed(vars: Array<Variable>): List<Requests.Variable> =
    vars.map { Requests.Variable(it.name, it.value, Requests.VariableSource.valueOf(it.source.uppercase()), it.origin) }

private fun running(
    url: String?,
    name: String?,
): RunningServer? = url?.let { RunningServer(it, name ?: "") }

/**
 * The variables from the text of the env file, which may be missing, over [defaultUrl]; a server
 * the editor saw start, at [runningUrl], gives `baseUrl` where the file sets none. A file with
 * errors gives none of its own.
 */
@JsExport
fun environment(
    text: String?,
    defaultUrl: String,
    runningUrl: String?,
    runningName: String?,
): Environment {
    val env = Requests.environment(text, defaultUrl, running(runningUrl, runningName))
    val vars = env.vars
    return plain(
        "vars" to vars.map(::plain).toTypedArray(),
        "errors" to env.errors.plain(),
        "values" to record(Requests.variableValues(vars)),
        "described" to Requests.describeVariables(vars),
    )
}

/** The env file's text with [keys] added, `baseUrl` as [baseUrl], or null when it is not a JSON object. */
@JsExport
fun withEnvVariables(
    text: String?,
    keys: Array<String>,
    baseUrl: String,
): String? = Requests.withEnvVariables(text, keys.toList(), baseUrl)

@JsExport
fun withBaseUrl(
    text: String?,
    url: String,
): String? = Requests.withBaseUrl(text, url)

/** [request] with each `{{name}}` filled in from [vars]. */
@JsExport
fun resolveRequest(
    request: SavedRequest,
    vars: Array<Variable>,
): ResolvedRequest {
    val resolved = Requests.resolveRequest(analysed(request), analysed(vars))
    return plain("request" to plain(resolved.request), "errors" to resolved.errors.plain(), "unset" to resolved.unset.plain())
}

/** The variables to offer at [caret] in [text], the text of the field [field]: `url`, `signals` or `headers`. */
@JsExport
fun variableCompletions(
    text: String,
    caret: Int,
    field: String,
    vars: Array<Variable>,
): VariableCompletion? {
    val known = Requests.Field.entries.firstOrNull { it.name.lowercase() == field }
    return Requests.variableCompletions(text, caret, known, analysed(vars))?.let {
        plain("from" to it.from, "to" to it.to, "items" to it.items.map(::plain).toTypedArray())
    }
}

@JsExport
fun unreachableHint(
    url: String,
    vars: Array<Variable>,
    runningUrl: String?,
    runningName: String?,
): String? = Requests.unreachableHint(url, analysed(vars), running(runningUrl, runningName))

@JsExport
fun baseUrlSuggestion(
    vars: Array<Variable>,
    runningUrl: String?,
    runningName: String?,
): String? = Requests.baseUrlSuggestion(analysed(vars), running(runningUrl, runningName))

// ---- The request as the client sends it --------------------------------------------------------

/** What to hand `fetch`, or the [error] that keeps the request from being sent. */
@JsExport
interface StreamRequest {
    val url: String?
    val method: String?

    /** A header's value by its name; none on a request that is refused. */
    val headers: Any?
    val body: String?
    val error: String?
}

/** How a response is read: as a [stream] of events, or as a body, [unread] when it is not worth reading. */
@JsExport
interface ResponseReading {
    val stream: Boolean
    val unread: String?

    /** How many bytes of a body are read, and what is written after one cut there. */
    val limit: Int
    val cut: String
}

@JsExport
fun toCurl(request: SavedRequest): String = Requests.toCurl(analysed(request))

/** The name a request is offered when it is saved: its method and the path the server is asked for. */
@JsExport
fun suggestName(request: SavedRequest): String = Requests.suggestName(analysed(request))

/**
 * What the inspector says when the request to [url], as it was sent, failed as [kind] says: the name
 * of a `Requests.Failure` in lower case, such as `refused` or `untrusted`.
 */
@JsExport
fun requestFailure(
    kind: String,
    url: String,
): String = Requests.failure(Requests.Failure.valueOf(kind.uppercase()), url)

/** Whether [message] is one of those that say the server cannot be reached, so the inspector can say where it might be. */
@JsExport
fun saysUnreachable(message: String): Boolean = Requests.saysUnreachable(message)

/** The signals as they go out: the JSON without the white space around it. */
@JsExport
fun compactSignals(signals: String): String = Requests.compactSignals(signals)

/** The headers written one a line, each value by its name. */
@JsExport
fun parseHeaderLines(text: String): dynamic = record(Requests.parseHeaderLines(text))

/**
 * The request Datastar's client would send: the signals in the query for a GET or a DELETE and in
 * the body otherwise, its own headers, and [headers], an object of the user's, over them.
 */
@JsExport
fun streamRequest(
    url: String,
    method: String,
    signals: String?,
    headers: dynamic,
): StreamRequest = plain(Requests.streamRequest(url, method, signals ?: "", entries(headers)))

private fun plain(request: Requests.StreamRequest): StreamRequest =
    when (request) {
        is Requests.StreamRequest.Refused -> {
            plain("error" to request.error)
        }

        is Requests.StreamRequest.Sent -> {
            plain(
                "url" to request.url,
                "method" to request.method,
                "headers" to record(request.headers),
                "body" to request.body,
            )
        }
    }

/**
 * What comes after a response of [status] to the request [url], [method], [headers] and [body], as
 * fetch follows redirects: null when the response is the answer, the request to send next, or the
 * [StreamRequest.error] that fails it. [next] is [location] resolved against [url] by the URL parser,
 * null when it cannot read it, and [followed] is how many redirects came before.
 */
@JsExport
fun redirectRequest(
    url: String,
    method: String,
    headers: dynamic,
    body: String?,
    status: Int,
    location: String?,
    next: String?,
    followed: Int,
): StreamRequest? =
    Requests.redirect(Requests.StreamRequest.Sent(url, method, entries(headers), body), status, location, next, followed)?.let(::plain)

/** How to read a body: the content codings to [undo], last first, or the [error] that says it cannot be read. */
@JsExport
interface ContentDecoding {
    val undo: Array<String>
    val error: String?
}

/** How to read a body whose Content-Encoding says [contentEncoding], every value joined with commas, by an editor that decodes [decodes]. */
@JsExport
fun contentDecoding(
    contentEncoding: String?,
    decodes: Array<String>,
): ContentDecoding =
    Requests.contentDecoding(contentEncoding, decodes.toList()).let { plain("undo" to it.undo.plain(), "error" to it.error) }

@JsExport
fun responseReading(
    status: Int,
    contentType: String?,
): ResponseReading =
    plain(
        "stream" to Requests.readsAsStream(status, contentType),
        "unread" to Requests.unreadBody(status, contentType),
        "limit" to Requests.NON_STREAM_LIMIT,
        "cut" to Requests.NON_STREAM_CUT,
    )

/** What to say under an answer of [status] that is no stream, or null. */
@JsExport
fun emptyBodyHint(
    status: Int,
    body: String,
): String? = Requests.emptyBodyHint(status, body)

// ---- The stream as the client reads it ---------------------------------------------------------

@JsExport
interface DatastarFrame {
    val event: String
    val id: String?
    val retry: Int?

    /** Each argument's value by its name: `selector`, `elements`, `signals`. */
    val args: dynamic
    val raw: String

    /** When it was read, in milliseconds since 1970. */
    val receivedAt: Double
}

/** One thing a stream said: a [quiet] message as it was written, or a [frame]. */
@JsExport
interface StreamEvent {
    val quiet: String?
    val frame: DatastarFrame?
}

/** The signal store shown, and where the replay of it is, as the buttons beside it show it. */
@JsExport
interface ReplayView {
    /** The store shown, as JSON text. */
    val store: String

    /** The event whose store is shown, or null when it is the store now. */
    val at: Int?

    /** The number of the newest event, 0 when there is none. */
    val newest: Int

    /** Where the store shown is, as the panel says it. */
    val label: String

    /** Whether Back and Forward have somewhere to go. */
    val back: Boolean
    val forward: Boolean

    /** Whether the store shown is the store now. */
    val live: Boolean
}

/** Reads a response body as Datastar's client reads it, chunk by chunk as it arrives. */
@JsExport
class StreamReader {
    private val parser = SseParser()

    private fun shown(message: SseMessage): StreamEvent {
        message.quiet?.let { return plain("quiet" to it) }
        val frame = decodeDatastar(message, 0)
        return plain(
            "frame" to
                plainWithNulls<DatastarFrame>(
                    "event" to frame.event,
                    "id" to frame.id,
                    "retry" to frame.retry,
                    "args" to record(frame.args),
                    "raw" to frame.raw,
                    "receivedAt" to js("Date.now()"),
                ),
        )
    }

    fun feed(chunk: String): Array<StreamEvent> = parser.feed(chunk).map(::shown).toTypedArray()

    /** What the stream held when it ended without a blank line after it. */
    fun finish(): Array<StreamEvent> = listOfNotNull(parser.finish()).map(::shown).toTypedArray()
}

/**
 * The signal store as the client holds it after each event, and the replay of it: the store the
 * IntelliJ plugin keeps, by the same [SignalHistory].
 */
@JsExport
class SignalReplay {
    private val history = SignalHistory()

    /**
     * Keep [frame] as the next event, folding its signal patch into the store as the client does;
     * what the inspector says of the patch where it is not folded whole, see [Requests.patchedStore].
     */
    fun add(frame: DatastarFrame): String? {
        val o: dynamic = frame
        return history.add(AnalysedFrame(frame.event, null, null, entries(o.args), "", 0L))
    }

    /** Empty the store now, as Reset signals does. */
    fun reset() = history.reset()

    /** Forget the events, as Clear does; the next is numbered 1. */
    fun clear() = history.clear()

    fun back() = history.back()

    fun forward() = history.forward()

    fun toLive() = history.toLive()

    fun view(): ReplayView =
        plainWithNulls(
            "store" to JsonWriter.write(history.store, NO_LIMIT),
            "at" to history.at,
            "newest" to history.newest,
            "label" to history.label,
            "back" to history.canBack,
            "forward" to history.canForward,
            "live" to history.isLive,
        )
}

// The client nests as deep as a stream says. The limit the SDK reads a request under is its own.
private const val NO_LIMIT = Int.MAX_VALUE

// ---- A server's log ----------------------------------------------------------------------------

/** [line] without the escape sequences a coloured console log holds. */
@JsExport
fun plainLogLine(line: String): String = ServerLog.plain(line)

/** The base URL a server announces in [line], or null. */
@JsExport
fun serverStartedAt(line: String): String? = ServerLog.startedAt(line)

/** Whether [line] is a warning or an error, which belongs under a request that failed. */
@JsExport
fun isServerProblem(line: String): Boolean = ServerLog.isProblem(line)
