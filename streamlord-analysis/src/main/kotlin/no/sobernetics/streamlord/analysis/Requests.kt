package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.JsonParseException
import no.sobernetics.streamlord.core.client.ClientRequest
import no.sobernetics.streamlord.core.client.charCount
import no.sobernetics.streamlord.core.client.codePointFrom
import no.sobernetics.streamlord.core.client.codePointString
import no.sobernetics.streamlord.core.client.formEncoded
import no.sobernetics.streamlord.core.client.hex
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.json.JsonArray
import no.sobernetics.streamlord.core.json.JsonNumber
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.core.json.JsonString
import no.sobernetics.streamlord.core.json.JsonValue
import no.sobernetics.streamlord.core.json.SignalPatchException
import no.sobernetics.streamlord.core.json.mergePatchAsClient
import no.sobernetics.streamlord.core.json.toPrettyJson
import no.sobernetics.streamlord.core.protocol.DatastarProtocol

/*
 * Saved requests for the Stream Inspector: the file format, variable substitution, the recent
 * list and the curl export. Editor-independent, and the same file format as the VS Code
 * extension, so a team shares `.streamlord/inspector.json` across editors.
 */

@InternalStreamlordApi
public data class SavedRequest(
    val name: String,
    val url: String,
    val method: String = "GET",
    /** Signals as JSON text (may contain variables). */
    val signals: String = "",
    /** Headers as `Name: value` lines (may contain variables). */
    val headers: String = "",
)

@InternalStreamlordApi
public data class RequestsFile(
    val requests: List<SavedRequest>,
    /** Why the file could not be read, when it is not JSON or not a requests file; saving over it would lose what it holds. */
    val error: String? = null,
    /** One message for each entry that is not read, for the user to be told: it stays in the file, and out of the list. */
    val skipped: List<String> = emptyList(),
) {
    @InternalStreamlordApi
    public companion object {
        public val EMPTY: RequestsFile = RequestsFile(emptyList())
    }
}

/** The text of the requests file after a change, or the reason the file cannot be changed: exactly one is set. */
@InternalStreamlordApi
public data class RequestsEdit(
    val text: String?,
    val error: String?,
)

@InternalStreamlordApi
public object Requests {
    /** How much of a response without a stream the inspector reads. */
    public const val NON_STREAM_LIMIT: Int = 1024 * 1024

    /** What ends a body cut at [NON_STREAM_LIMIT]. */
    public const val NON_STREAM_CUT: String = "\n\n(cut at 1 MiB)"

    /**
     * What to show in place of a body the inspector does not read, or null when it reads it: a
     * stream with any status but 200. The client reads no body then, and a stream may never end,
     * which would leave the panel open with nothing in it.
     */
    public fun unreadBody(
        status: Int,
        contentType: String?,
    ): String? =
        if (status != 200 && DatastarProtocol.CONTENT_TYPE_EVENT_STREAM in (contentType ?: "")) {
            "Not read: the client reads no body with a $status, and a stream may never end."
        } else {
            null
        }

    /**
     * Whether the client reads this response as a stream: a 200 that is not HTML, JSON or
     * JavaScript, a missing Content-Type included (fetch.ts:587-655). It matches the types as
     * written, as the client does. Any other response is shown without a stream; the client acts
     * on no body at all unless the status is 200.
     */
    public fun readsAsStream(
        status: Int,
        contentType: String?,
    ): Boolean {
        val type = contentType ?: ""
        return status == 200 && "text/html" !in type && "application/json" !in type && "text/javascript" !in type
    }

    public const val REQUESTS_FILE: String = ".streamlord/inspector.json"
    public const val ENV_FILE: String = ".streamlord/env.json"
    public const val RECENT_LIMIT: Int = 10

    /** The methods of the backend actions, in the catalog's order. */
    public val METHODS: List<String> = Catalog.default.backendActions.map { it.uppercase() }

    private val VARIABLE = regex("""\{\{\s*([A-Za-z_][A-Za-z0-9_.-]*)\s*\}\}""")
    private val PATH_VARIABLE = regex("""\{([A-Za-z_][A-Za-z0-9_]*)(?::[^{}]*)?\}""")
    private val OPTIONAL_SEGMENT = regex("""/\{([A-Za-z_][A-Za-z0-9_]*)\?\}""")
    private val ABSOLUTE = regex("""^([A-Za-z][A-Za-z0-9+.-]*)://""")
    private val LEADING_VARIABLE = regex("""^\{\{\s*[A-Za-z_][A-Za-z0-9_.-]*\s*\}\}""")
    private val PATH_PARAM_TEXT = regex("""\{[^{}]*\}""")
    private const val NOT_SENDABLE = "\"<>\\^`|"

    /**
     * Parse the requests file leniently: an entry that cannot be read is left out and named in
     * [RequestsFile.skipped]. Text that is not JSON, or not shaped as a requests file, is reported in
     * [RequestsFile.error], so a save does not write over it. An empty file holds no requests.
     */
    public fun parseRequestsFile(
        text: String?,
        path: String = REQUESTS_FILE,
    ): RequestsFile = if (text == null) RequestsFile.EMPTY else readRequests(text.removePrefix("\uFEFF"), path).file

    /** Whether a file's text holds nothing: no character but the whitespace JSON allows between values. */
    private fun empty(text: String): Boolean = text.all { it in " \t\n\r" }

    /** The file as read, and each entry of its list in file order: the request it is, or null when it is not read. */
    private class ReadRequests(
        val file: RequestsFile,
        val entries: List<SavedRequest?> = emptyList(),
        val root: JsonObject? = null,
    )

    private fun readRequests(
        json: String,
        path: String,
    ): ReadRequests {
        if (empty(json)) return ReadRequests(RequestsFile.EMPTY)
        val raw =
            try {
                JsonParser.parse(json)
            } catch (e: JsonParseException) {
                return ReadRequests(RequestsFile(emptyList(), "$path is not valid JSON ${lineAndColumn(json, e.position)}."))
            } catch (_: Exception) {
                return ReadRequests(RequestsFile(emptyList(), "$path is not valid JSON."))
            }
        if (raw !is JsonObject) {
            return ReadRequests(RequestsFile(emptyList(), "$path is not a requests file: it must be an object with a \"requests\" list."))
        }
        raw["version"]?.let { version ->
            if ((version as? JsonNumber)?.toJson()?.toDoubleOrNull() != 1.0) {
                val written = topLevelValues(json)["version"] ?: version.toJson()
                return ReadRequests(
                    RequestsFile(emptyList(), "$path is version $written of the requests file, and this Streamlord reads version 1."),
                )
            }
        }
        val list =
            when (val member = raw["requests"]) {
                null -> return ReadRequests(RequestsFile.EMPTY, root = raw)
                is JsonArray -> member
                else -> return ReadRequests(RequestsFile(emptyList(), "$path is not a requests file: \"requests\" must be a list."))
            }
        val skipped = ArrayList<String>()
        // Where the first entry of each name stands: a file holds a name once, and a later entry of it is not read.
        val named = HashMap<String, Int>()
        val entries =
            list.mapIndexed { index, item ->
                val missing =
                    when {
                        item !is JsonObject -> {
                            "it is not an object"
                        }

                        item.string("name") == null -> {
                            "it has no \"name\""
                        }

                        item.string("url") == null -> {
                            "it has no \"url\""
                        }

                        else -> {
                            val key = nameKey(item.string("name")!!)
                            val first = named[key]
                            if (first == null) named[key] = index + 1
                            first?.let { "request $it has its name" }
                        }
                    }
                if (missing != null) {
                    skipped += "Request ${index + 1} in $path is not read: $missing."
                    return@mapIndexed null
                }
                item as JsonObject
                val method = (item.string("method") ?: "GET").uppercase()
                val signals = item["signals"]
                val headers = item["headers"]
                SavedRequest(
                    name = item.string("name")!!,
                    url = item.string("url")!!,
                    method = if (method in METHODS) method else "GET",
                    signals =
                        when (signals) {
                            is JsonString -> signals.value

                            // As written in the file: a second writer would spell numbers past 2^53 and escapes its own way.
                            is JsonObject, is JsonArray -> rawMember(json, index) ?: signals.toPrettyJson()

                            else -> ""
                        },
                    headers =
                        when (headers) {
                            is JsonString -> {
                                headers.value
                            }

                            is JsonObject -> {
                                val raw = rawHeaders(json, index)
                                headers.entries.joinToString("\n") { (k, v) ->
                                    "$k: ${(v as? JsonString)?.value ?: compactJson(raw[k] ?: v.toJson())}"
                                }
                            }

                            else -> {
                                ""
                            }
                        },
                )
            }
        return ReadRequests(RequestsFile(entries.filterNotNull(), skipped = skipped), entries, raw)
    }

    internal fun serializeRequestsFile(file: RequestsFile): String {
        val sb = StringBuilder("{\n  \"version\": 1,\n  \"requests\": [")
        file.requests.forEachIndexed { i, r ->
            sb.append(if (i == 0) "\n" else ",\n")
            sb.append("    ").append(entryText(r))
        }
        if (file.requests.isNotEmpty()) sb.append("\n  ")
        sb.append("]\n}\n")
        return sb.toString()
    }

    /**
     * One entry as the file holds it, from its `{` to its `}`, to stand four spaces in. [signals] and
     * [headers] are the values as JSON; [more] are members to keep after them, each as written.
     */
    private fun entryText(
        r: SavedRequest,
        signals: String = JsonString(r.signals).toJson(),
        headers: String = JsonString(r.headers).toJson(),
        more: List<String> = emptyList(),
    ): String {
        val sb = StringBuilder("{\n")
        sb.append("      \"name\": ").append(JsonString(r.name).toJson()).append(",\n")
        sb.append("      \"url\": ").append(JsonString(r.url).toJson()).append(",\n")
        sb.append("      \"method\": ").append(JsonString(r.method).toJson()).append(",\n")
        sb.append("      \"signals\": ").append(signals).append(",\n")
        sb.append("      \"headers\": ").append(headers)
        for (member in more) sb.append(",\n      ").append(member)
        return sb.append("\n    }").toString()
    }

    /** Where the list of a requests file stands in its text, and each of its entries. */
    private class Listed(
        /** The offsets of `[` and of `]`. */
        val open: Int,
        val close: Int,
        /** Each entry from its first character to just past its last. */
        val spans: List<IntRange>,
    )

    /** The list of [json], which has parsed as a requests file; null when its root has no `requests`. */
    private fun listed(json: String): Listed? {
        val scan = JsonScan(json)
        var found: Listed? = null
        scan.members(scan.skipSpace(0)) { key, start, _ ->
            if (key != "requests" || json[start] != '[') return@members
            val spans = ArrayList<IntRange>()
            val end =
                scan.elements(start) { elementStart, elementEnd ->
                    spans += elementStart until elementEnd
                    elementEnd
                }
            found = Listed(start, end - 1, spans)
        }
        return found
    }

    /**
     * The text of the requests file with [request] saved in it: in place of the entry of its name, or
     * else where the names keep their order. The file is changed where the entry stands and nowhere
     * else, so what a person or a newer Streamlord wrote in it stays: other members, entries that
     * are not read, the layout. A missing or empty file is written anew.
     */
    public fun saveRequest(
        text: String?,
        request: SavedRequest,
        path: String = REQUESTS_FILE,
    ): RequestsEdit {
        if (text == null ||
            empty(text.removePrefix("\uFEFF"))
        ) {
            return RequestsEdit(serializeRequestsFile(RequestsFile(listOf(request))), null)
        }
        val bom = if (text.startsWith("\uFEFF")) "\uFEFF" else ""
        val json = text.removePrefix("\uFEFF")
        val read = readRequests(json, path)
        read.file.error?.let { return RequestsEdit(null, it) }
        // What is written follows the line endings of the file it is written into.
        val crlf = "\r\n" in json

        // Text copied from the file has them already, so each line break is counted once.
        fun written(lines: String) = if (crlf) lines.replace("\r\n", "\n").replace("\n", "\r\n") else lines
        val list = listed(json)
        if (list == null) {
            if (read.root.isNullOrEmpty()) return RequestsEdit(serializeRequestsFile(RequestsFile(listOf(request))), null)
            val scan = JsonScan(json)
            var last = 0
            scan.members(scan.skipSpace(0)) { _, _, end -> last = end }
            val added = written(",\n  \"requests\": [\n    ${entryText(request)}\n  ]")
            return RequestsEdit(bom + json.substring(0, last) + added + json.substring(last), null)
        }
        val key = nameKey(request.name)
        val first = read.entries.indices.firstOrNull { i -> read.entries[i]?.let { nameKey(it.name) == key } == true }
        if (first == null) {
            val before = read.entries.indices.firstOrNull { i -> read.entries[i]?.let { nameKey(it.name) > key } == true }
            val entry = entryText(request)
            val (at, added, rest) =
                when {
                    before != null -> Triple(list.spans[before].first, "$entry,\n    ", list.spans[before].first)
                    list.spans.isNotEmpty() -> Triple(list.spans.last().last + 1, ",\n    $entry", list.spans.last().last + 1)
                    else -> Triple(list.open + 1, "\n    $entry\n  ", list.close)
                }
            return RequestsEdit(bom + json.substring(0, at) + written(added) + json.substring(rest), null)
        }
        if (read.entries[first] == request) return RequestsEdit(text, null)
        val span = list.spans[first]
        val old = JsonParser.parse(json.substring(span.first, span.last + 1)) as JsonObject
        val more = ArrayList<String>()
        JsonScan(json).membersAsWritten(span.first) { keyStart, keyEnd, member, start, end ->
            if (member !in ENTRY_KEYS) more += json.substring(keyStart, keyEnd) + ": " + json.substring(start, end)
        }
        val entry = entryText(request, signalsAs(old["signals"], request.signals), headersAs(old["headers"], request.headers), more)
        return RequestsEdit(bom + json.substring(0, span.first) + written(entry) + json.substring(span.last + 1), null)
    }

    /**
     * The text of the requests file without the entries named [name], and everything else as it was.
     * A file that holds none, or is missing, is returned as it is.
     */
    public fun removeRequest(
        text: String?,
        name: String,
        path: String = REQUESTS_FILE,
    ): RequestsEdit {
        if (text == null || empty(text.removePrefix("\uFEFF"))) return RequestsEdit(text ?: "", null)
        val bom = if (text.startsWith("\uFEFF")) "\uFEFF" else ""
        val json = text.removePrefix("\uFEFF")
        val read = readRequests(json, path)
        read.file.error?.let { return RequestsEdit(null, it) }
        val key = nameKey(name)
        val first = read.entries.indices.firstOrNull { i -> read.entries[i]?.let { nameKey(it.name) == key } == true }
        return if (first == null) RequestsEdit(text, null) else RequestsEdit(bom + without(json, first), null)
    }

    /** [json] without the entry at [index] of its list, and without the comma that set it apart. */
    private fun without(
        json: String,
        index: Int,
    ): String {
        val list = listed(json)!!
        val spans = list.spans
        return when {
            spans.size == 1 -> json.substring(0, list.open + 1) + json.substring(list.close)
            index < spans.lastIndex -> json.substring(0, spans[index].first) + json.substring(spans[index + 1].first)
            else -> json.substring(0, spans[index - 1].last + 1) + json.substring(spans[index].last + 1)
        }
    }

    private val ENTRY_KEYS = setOf("name", "url", "method", "signals", "headers")

    /** The signals of a saved entry as JSON: an object as written when the entry held one before and still can, or else text. */
    private fun signalsAs(
        old: JsonValue?,
        signals: String,
    ): String {
        val trimmed = signals.trim(' ', '\t', '\r', '\n')
        val stillObject =
            (old is JsonObject || old is JsonArray) && runCatching { JsonParser.parse(trimmed) is JsonObject }.getOrDefault(false)
        return if (stillObject) trimmed else JsonString(signals).toJson()
    }

    /** The headers of a saved entry as JSON: an object when the entry held one before and each line is one header of its own name, or else text. */
    private fun headersAs(
        old: JsonValue?,
        headers: String,
    ): String {
        val text = JsonString(headers).toJson()
        if (old !is JsonObject) return text
        val members = ArrayList<Pair<String, String>>()
        for (line in headers.split('\n').filter { l -> l.any { it !in " \t\r" } }) {
            val colon = line.indexOf(':')
            val name = if (colon > 0) line.substring(0, colon).trim(' ', '\t') else ""
            if (name.isEmpty() || members.any { nameKey(it.first) == nameKey(name) }) return text
            members += name to line.substring(colon + 1).trim(' ', '\t', '\r')
        }
        if (members.isEmpty()) return text
        return members.joinToString(", ", "{ ", " }") { (k, v) -> "${JsonString(k).toJson()}: ${JsonString(v).toJson()}" }
    }

    /**
     * A name in lowercase, one character at a time, compared code unit by code unit. Lowercasing
     * the whole string would depend on the runtime: the JVM and V8 disagree on where a sigma is final.
     */
    private fun nameKey(name: String): String {
        val out = StringBuilder(name.length)
        var i = 0
        while (i < name.length) {
            val cp = name.codePointFrom(i)
            out.append(codePointString(cp).lowercase())
            i += charCount(cp)
        }
        return out.toString()
    }

    /** The first entry of the request list, saying what else is in it, so the list reads as the place to find them. */
    public fun newRequestLabel(
        saved: Int,
        recent: Int,
    ): String {
        val counts = listOfNotNull(if (saved > 0) "$saved saved" else null, if (recent > 0) "$recent recent" else null)
        return if (counts.isEmpty()) "New request…" else "New request… (${counts.joinToString(", ")})"
    }

    /**
     * The name a request is offered when it is saved: its method and the path written in its URL.
     * The scheme and host are left out, and so is a variable that opens the URL, such as
     * `{{baseUrl}}`, with what follows it up to the path; a variable inside the path stays as
     * written. A URL with a host and no path is named `/`, as every client sends it, and one with
     * neither by its method alone.
     */
    public fun suggestName(r: SavedRequest): String {
        val url = r.url.trim()
        val start = ABSOLUTE.find(url)?.value?.length ?: LEADING_VARIABLE.find(url)?.value?.length
        val path =
            if (start == null) {
                url
            } else {
                // A variable may stand for the scheme alone, so its `://` is part of the start.
                val rest = url.substring(start).removePrefix("://")
                val end = rest.indexOfAny(charArrayOf('/', '?', '#'))
                if (end < 0) "" else rest.substring(end)
            }.substringBefore('#').substringBefore('?')
        return when {
            path.isNotEmpty() -> "${r.method} $path"
            start != null -> "${r.method} /"
            else -> r.method
        }
    }

    private const val REFUSED = "Connection refused at "
    private const val TIMED_OUT = "Connection timed out at "
    private const val NOT_FOUND = "Host not found: "

    /**
     * How a request failed before or while its response came. Each editor reads it once from what its
     * HTTP client throws, and [failure] says it in the same words in both.
     */
    @InternalStreamlordApi
    public enum class Failure {
        /** Nothing listens at the host and port. */
        REFUSED,

        /** Nothing answered the connection in time. */
        TIMEOUT,

        /** The host has no address. */
        UNRESOLVED,

        /** The connection was reset as it opened: something listens there and did not take it, as a listener with a full queue does. */
        RESET,

        /** The server took the connection and closed it before it answered. */
        UNANSWERED,

        /** The connection broke before the response ended: inside a chunk or a length, or with a reset. */
        CUT,

        /** The server's certificate is not trusted. */
        UNTRUSTED,

        /** The URL says https and the server answered without TLS. */
        PLAINTEXT,

        /** The proxy the editor's settings name for the URL cannot be reached; the URL given is the proxy's. */
        PROXY,

        /** The server answered with something that does not read as an HTTP response. */
        NOT_HTTP,
    }

    /** What the inspector says when the request to [url], as it was sent, failed as [kind] says. */
    public fun failure(
        kind: Failure,
        url: String,
    ): String {
        val (host, port) = hostAndPort(url)
        val where = "$host:$port"
        return when (kind) {
            Failure.REFUSED -> "$REFUSED$where. Is the server running?"
            Failure.TIMEOUT -> "$TIMED_OUT$where."
            Failure.UNRESOLVED -> "$NOT_FOUND$host."
            Failure.RESET -> "Connection reset at $where as it opened. Something listens there but did not take the connection."
            Failure.UNANSWERED -> "The server at $where closed the connection without answering."
            Failure.CUT -> "The server at $where closed the connection before the response ended."
            Failure.UNTRUSTED -> "The certificate of $where is not trusted."
            Failure.PLAINTEXT -> "The server at $where answered without TLS. Is the URL meant to start with http://?"
            Failure.PROXY -> "The proxy at $where, which the editor's proxy settings name, cannot be reached."
            Failure.NOT_HTTP -> "The server at $where answered with something that is not HTTP."
        }
    }

    /** The host of [url] as written, brackets and all, and its port, or the scheme's when it names none. */
    private fun hostAndPort(url: String): Pair<String, String> {
        val scheme = ABSOLUTE.find(url)?.groupValues?.get(1) ?: ""
        val start = if (scheme.isEmpty()) 0 else scheme.length + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        val (host, port) = splitHostPort(url.substring(start, end).substringAfterLast('@'))
        return host to port.removePrefix(":").ifEmpty { if (scheme.equals("https", ignoreCase = true)) "443" else "80" }
    }

    /** [hostPort] split before the `:` of its port, which the second part keeps; an IPv6 host keeps its brackets. */
    private fun splitHostPort(hostPort: String): Pair<String, String> {
        val hostEnd =
            if (hostPort.startsWith('[')) hostPort.indexOf(']') + 1 else hostPort.indexOf(':').let { if (it < 0) hostPort.length else it }
        return hostPort.substring(0, hostEnd) to hostPort.substring(hostEnd)
    }

    /** Whether [message] is one of those that say the server cannot be reached, so the inspector can say where it might be. */
    public fun saysUnreachable(message: String): Boolean =
        message.startsWith(REFUSED) || message.startsWith(TIMED_OUT) || message.startsWith(NOT_FOUND)

    /** The variables with a field of their own, in the order the inspector lists them. Every other name is a param. */
    internal val ENV_KEYS: List<String> = listOf("baseUrl", "signals", "headers")

    /** The key in `.streamlord/env.json` that holds the values of the parameters a route reads. */
    public const val PARAMS: String = "params"

    private const val INVALID = "$ENV_FILE is not valid"

    /** `.streamlord/env.json` as read: each key that is set and valid, and what is wrong with the rest. */
    internal data class Env(
        val baseUrl: String?,
        /** Compact JSON, spelled as in the file. */
        val signals: String?,
        val headers: List<Pair<String, String>>?,
        /** The values of `{{name}}` in the URL and headers, such as a request parameter of a route. */
        val params: List<Pair<String, String>>?,
        val errors: List<String>,
    )

    /**
     * Read `.streamlord/env.json`. Only `baseUrl` (text), `signals` (an object), `headers` and
     * `params` (objects of texts) are allowed, and anything else is reported rather than ignored, so
     * a typo does not quietly leave a value unset.
     */
    internal fun parseEnv(rawText: String): Env {
        val errors = ArrayList<String>()
        val text = rawText.removePrefix("\uFEFF")
        if (empty(text)) return Env(null, null, null, null, emptyList())
        val raw =
            try {
                JsonParser.parse(text)
            } catch (e: JsonParseException) {
                return Env(null, null, null, null, listOf("$ENV_FILE is not valid JSON ${lineAndColumn(text, e.position)}."))
            } catch (_: Exception) {
                return Env(null, null, null, null, listOf("$ENV_FILE is not valid JSON."))
            }
        if (raw !is JsonObject) {
            return Env(null, null, null, null, listOf("$INVALID: it must be an object with baseUrl, signals, headers or params."))
        }
        var baseUrl: String? = null
        var signals: String? = null
        var headers: List<Pair<String, String>>? = null
        var params: List<Pair<String, String>>? = null
        for ((key, value) in raw) {
            when (key) {
                "baseUrl" -> {
                    when {
                        value !is JsonString -> errors += "$INVALID: baseUrl must be text, such as \"http://localhost:8080\"."
                        !HTTP.containsMatchIn(value.value) -> errors += "$INVALID: baseUrl must start with http:// or https://."
                        else -> baseUrl = value.value.trimEnd('/')
                    }
                }

                "signals" -> {
                    // From the text, not written anew, so 1.0 stays 1.0 and the VS Code extension arrives at the same signals.
                    if (value !is JsonObject) {
                        errors += "$INVALID: signals must be a JSON object, such as {\"search\": \"ash\"}."
                    } else {
                        signals = compactSignals(topLevelValues(text)["signals"] ?: "{}")
                    }
                }

                "headers" -> {
                    if (value !is JsonObject) {
                        errors += "$INVALID: headers must be an object of names and values, such as {\"Authorization\": \"Bearer token\"}."
                    } else {
                        val notText = value.filterValues { it !is JsonString }.keys
                        for (name in notText) errors += "$INVALID: the value of the header \"$name\" must be text."
                        if (notText.isEmpty()) headers = value.map { (k, v) -> k to (v as JsonString).value }
                    }
                }

                PARAMS -> {
                    if (value !is JsonObject) {
                        errors += "$INVALID: params must be an object of names and values, such as {\"orderNumber\": \"123\"}."
                    } else {
                        val before = errors.size
                        for ((name, v) in value) {
                            when {
                                name in ENV_KEYS -> {
                                    errors += "$INVALID: \"$name\" cannot be a param; {{$name}} is a variable of its own."
                                }

                                PARAM_NAME.matchEntire(name) == null -> {
                                    errors +=
                                        "$INVALID: \"$name\" cannot be a param name; {{$name}} would not be read."
                                }

                                v !is JsonString -> {
                                    errors += "$INVALID: the value of the param \"$name\" must be text."
                                }
                            }
                        }
                        if (errors.size == before) params = value.map { (k, v) -> k to (v as JsonString).value }
                    }
                }

                else -> {
                    errors += "$INVALID: \"$key\" is not a known key. Use baseUrl, signals, headers or params."
                }
            }
        }
        return Env(baseUrl, signals, headers, params, errors)
    }

    private val PARAM_NAME = regex("""^[A-Za-z_][A-Za-z0-9_.-]*$""")

    /** Where [position] falls in [text], as an editor counts it: "at line 3, column 1". */
    internal fun lineAndColumn(
        text: String,
        position: Int,
    ): String {
        val (line, column) = sourcePosition(text, position)
        return "at line $line, column $column"
    }

    private val HTTP = regex("""^https?://""", RegexOption.IGNORE_CASE)

    /** The text of each value of the top-level object, by key as written; [text] is known to parse. */
    private fun topLevelValues(text: String): Map<String, String> =
        topLevelRanges(text).mapValues { (_, r) ->
            text.substring(
                r.first,
                r.last + 1,
            )
        }

    /** Where each value of the top-level object stands in [text], by key as written; [text] is known to parse. */
    private fun topLevelRanges(text: String): Map<String, IntRange> {
        val values = LinkedHashMap<String, IntRange>()
        var i = text.indexOf('{') + 1

        fun space() {
            while (i < text.length && text[i] in " \t\n\r") i++
        }
        while (i < text.length) {
            space()
            if (i >= text.length || text[i] != '"') break
            val keyEnd = valueEnd(text, i)
            val key = text.substring(i + 1, keyEnd - 1)
            i = keyEnd
            space()
            i++
            space()
            val end = valueEnd(text, i)
            values[key] = i until end
            i = end
            space()
            if (i < text.length && text[i] == ',') i++
        }
        return values
    }

    /** The end of the JSON value at [start]. */
    private fun valueEnd(
        text: String,
        start: Int,
    ): Int {
        var i = start
        if (text[i] == '"') {
            i++
            while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
            return i + 1
        }
        if (text[i] == '{' || text[i] == '[') {
            var depth = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '"') {
                    i = valueEnd(text, i) - 1
                } else if (c == '{' || c == '[') {
                    depth++
                } else if ((c == '}' || c == ']') && --depth == 0) {
                    return i + 1
                }
                i++
            }
            return text.length
        }
        while (i < text.length && text[i] !in ",}] \t\n\r") i++
        return i
    }

    /** Where a value came from: the settings, the env file, or the log of a server the editor started. */
    @InternalStreamlordApi
    public enum class VariableSource { DEFAULT, ENV, RUNNING }

    /** A variable that is set, as text, and where it was set, so the inspector can say both. */
    @InternalStreamlordApi
    public data class Variable(
        val name: String,
        val value: String,
        val source: VariableSource,
        /** For [VariableSource.RUNNING], the run configuration the server was started from. */
        val origin: String? = null,
    )

    /**
     * `baseUrl` from the env file, or else where [running] said it started, or else the default;
     * then `signals`, `headers` and each param when the file sets them. The file comes first
     * because it is what the user wrote down; a server's log only fills in what they did not.
     */
    internal fun mergeVariables(
        defaultUrl: String,
        env: Env,
        running: RunningServer? = null,
    ): List<Variable> {
        val out = ArrayList<Variable>()
        out +=
            when {
                env.baseUrl != null -> Variable("baseUrl", env.baseUrl, VariableSource.ENV)
                running != null -> Variable("baseUrl", running.url, VariableSource.RUNNING, running.name)
                else -> Variable("baseUrl", defaultUrl.trimEnd('/'), VariableSource.DEFAULT)
            }
        env.signals?.let { out += Variable("signals", it, VariableSource.ENV) }
        env.headers?.let { h -> out += Variable("headers", h.joinToString("\n") { (k, v) -> "$k: $v" }, VariableSource.ENV) }
        env.params?.forEach { (k, v) -> out += Variable(k, v, VariableSource.ENV) }
        return out
    }

    /** The variables a request may name, and what reading the env file found wrong. */
    @InternalStreamlordApi
    public data class Environment(
        val vars: List<Variable>,
        val errors: List<String>,
    )

    /**
     * The variables of the env file's [text], null where there is none, over [defaultUrl]; a server
     * the editor saw start, [running], gives `baseUrl` where the file sets none. A file with errors
     * sets nothing: a request is not sent half filled.
     */
    public fun environment(
        text: String?,
        defaultUrl: String,
        running: RunningServer?,
    ): Environment {
        val env = parseEnv(text ?: "{}")
        return Environment(mergeVariables(defaultUrl, if (env.errors.isEmpty()) env else parseEnv("{}"), running), env.errors)
    }

    /** The values by name, for substitution. */
    public fun variableValues(vars: List<Variable>): Map<String, String> = vars.associate { it.name to it.value }

    /** One line per variable; a value the env file does not set says where it came from instead. */
    public fun describeVariables(vars: List<Variable>): String =
        vars.joinToString("\n") {
            val value = if (it.value.isEmpty()) "(none)" else it.value.split("\n").joinToString("; ")
            "${it.name} = $value" +
                when (it.source) {
                    VariableSource.DEFAULT -> "   (default)"
                    VariableSource.RUNNING -> "   (from ${it.origin})"
                    VariableSource.ENV -> ""
                }
        }

    @InternalStreamlordApi
    public enum class Field(
        internal val label: String,
    ) {
        URL("URL"),
        SIGNALS("signals"),
        HEADERS("headers"),
    }

    /** The one field each of the three stands in. A param stands in the URL or the headers. */
    private val HOME = mapOf("baseUrl" to Field.URL, "signals" to Field.SIGNALS, "headers" to Field.HEADERS)

    private fun belongsIn(
        name: String,
        field: Field,
    ): Boolean = HOME[name]?.let { it == field } ?: (field != Field.SIGNALS)

    @InternalStreamlordApi
    public data class Resolved(
        val request: SavedRequest,
        val errors: List<String>,
        /** The keys the request needs that the env file does not set, for the inspector to add. */
        val unset: List<String>,
    )

    /** Fill the variables into a request; anything that cannot be filled is reported. */
    public fun resolveRequest(
        r: SavedRequest,
        vars: List<Variable>,
    ): Resolved {
        val values = variableValues(vars)
        val errors = LinkedHashSet<String>()
        val unset = LinkedHashSet<String>()

        fun fill(
            text: String,
            field: Field,
        ): String =
            VARIABLE.replace(text) { m ->
                val name = m.groupValues[1]
                val param = name !in ENV_KEYS
                val meant = ENV_KEYS.firstOrNull { it.equals(name, ignoreCase = true) }
                when {
                    param && meant != null -> {
                        errors += "{{$name}} is not a variable. Did you mean {{$meant}}?"
                        m.value
                    }

                    param && field == Field.SIGNALS -> {
                        errors += "{{$name}} cannot stand in the signals field. " +
                            "Use {{signals}} there; a param goes in the URL or the headers."
                        m.value
                    }

                    !belongsIn(name, field) -> {
                        errors += "{{$name}} belongs in the ${HOME.getValue(name).label} field."
                        m.value
                    }

                    name !in values -> {
                        val where = if (param) "it to $PARAMS in" else "\"$name\" to"
                        errors += "{{$name}} is not set. Add $where $ENV_FILE."
                        unset += name
                        m.value
                    }

                    // An empty param is one the inspector added for the user to fill in.
                    param && values.getValue(name).isEmpty() -> {
                        errors += "{{$name}} is empty. Fill it in under $PARAMS in $ENV_FILE."
                        unset += name
                        m.value
                    }

                    param && field == Field.URL -> {
                        encodeSegment(values.getValue(name))
                    }

                    else -> {
                        values.getValue(name)
                    }
                }
            }
        val url = fill(r.url, Field.URL)
        val signals = fill(r.signals, Field.SIGNALS)
        val headers = fill(r.headers, Field.HEADERS)
        val request = r.copy(url = url, signals = signals, headers = headers)
        return Resolved(request, errors.toList(), unset.toList())
    }

    /**
     * The URL as a request would send it, to show under the field while it is written: each variable
     * filled in as [resolveRequest] fills it, a param encoded, and one that cannot be filled left as
     * written. Empty for a URL without a variable, which shows itself.
     */
    public fun previewUrl(
        url: String,
        vars: List<Variable>,
    ): String = if ("{{" in url) resolveRequest(SavedRequest("", url), vars).request.url else ""

    /**
     * The text of `.streamlord/env.json` with [keys] added after what is there: `baseUrl` with its
     * current value, `signals` and `headers` as empty objects to fill in, and any other name as an
     * empty entry in `params`. A missing file is written with `baseUrl` first. The text is extended
     * rather than written anew, so the user's own layout and values stay as they were; null when it
     * is not a JSON object and cannot be extended safely.
     */
    public fun withEnvVariables(
        written: String?,
        keys: List<String>,
        baseUrl: String,
    ): String? {
        // An empty file is one to write, as a missing one is.
        val text = written?.takeUnless(::empty)
        val (own, params) = keys.distinct().partition { it in ENV_KEYS }
        val newParams = params.joinToString(",\n", "{\n", "\n  }") { "    ${JsonString(it).toJson()}: \"\"" }

        fun valueOf(key: String) =
            when (key) {
                "baseUrl" -> JsonString(baseUrl).toJson()
                PARAMS -> newParams
                else -> "{}"
            }
        val wanted = own + if (params.isEmpty()) emptyList() else listOf(PARAMS)
        if (text == null) {
            val entries = listOf("baseUrl") + wanted.filter { it != "baseUrl" }
            return entries.joinToString(",\n", "{\n", "\n}\n") { "  ${JsonString(it).toJson()}: ${valueOf(it)}" }
        }
        val raw =
            try {
                JsonParser.parse(text) as? JsonObject ?: return null
            } catch (_: Exception) {
                return null
            }
        val withParams = (raw[PARAMS] as? JsonObject)?.let { existing -> addParams(text, existing, params) } ?: text
        val missing = wanted.filter { it !in raw }
        if (missing.isEmpty()) return withParams
        val close = withParams.lastIndexOf('}')
        val before = withParams.substring(0, close).trimEnd(' ', '\t', '\n', '\r')
        val added = missing.joinToString(",\n") { "  ${JsonString(it).toJson()}: ${valueOf(it)}" }
        return before + (if (before.endsWith("{")) "\n" else ",\n") + added + "\n" + withParams.substring(close)
    }

    /** [text] with each of [names] that [existing], its `params` object, lacks added as an empty entry at its end. */
    private fun addParams(
        text: String,
        existing: JsonObject,
        names: List<String>,
    ): String {
        val missing = names.filter { it !in existing }
        val range = topLevelRanges(text)[PARAMS] ?: return text
        if (missing.isEmpty()) return text
        val close = range.last
        val before = text.substring(0, close).trimEnd(' ', '\t', '\n', '\r')
        val multiline = text.substring(range.first, close).contains('\n') || existing.isEmpty()
        val entries = missing.map { "${JsonString(it).toJson()}: \"\"" }
        val added =
            if (multiline) {
                (if (before.endsWith("{")) "\n" else ",\n") + entries.joinToString(",\n") { "    $it" } + "\n  "
            } else {
                (if (before.endsWith("{")) "" else ", ") + entries.joinToString(", ")
            }
        return before + added + text.substring(close)
    }

    private val BASE_URL_VARIABLE = regex("""\{\{\s*baseUrl\s*\}\}""")

    /**
     * Where the `{{baseUrl}}` of a URL came from, for a server that could not be reached: a value
     * left at its default is the usual reason, and nothing on screen said so.
     */
    public fun unreachableHint(
        url: String,
        vars: List<Variable>,
        running: RunningServer? = null,
    ): String? {
        val baseUrl = vars.firstOrNull { it.name == "baseUrl" } ?: return null
        if (!BASE_URL_VARIABLE.containsMatchIn(url)) return null
        return when (baseUrl.source) {
            VariableSource.DEFAULT -> {
                "{{baseUrl}} is ${baseUrl.value}, the default. Set baseUrl in $ENV_FILE if your server listens elsewhere."
            }

            VariableSource.RUNNING -> {
                "{{baseUrl}} is ${baseUrl.value}, where ${baseUrl.origin} said it started."
            }

            VariableSource.ENV -> {
                val elsewhere = baseUrlSuggestion(vars, running)
                "{{baseUrl}} is ${baseUrl.value}, from $ENV_FILE." +
                    if (elsewhere != null) " ${running?.name} started on $elsewhere." else ""
            }
        }
    }

    /**
     * The URL a running server announced when the env file sets another one, for the inspector to
     * offer as the file's new `baseUrl`; null when they agree or nothing is running. The file is
     * never changed without being asked.
     */
    public fun baseUrlSuggestion(
        vars: List<Variable>,
        running: RunningServer?,
    ): String? {
        val baseUrl = vars.firstOrNull { it.name == "baseUrl" } ?: return null
        if (running == null || baseUrl.source != VariableSource.ENV || baseUrl.value == running.url) return null
        return running.url
    }

    /**
     * The text of `.streamlord/env.json` with `baseUrl` set to [url]: its value replaced where it
     * stands and everything else as written, or added when the file has none. Null when the text
     * is not a JSON object and cannot be changed safely.
     */
    public fun withBaseUrl(
        written: String?,
        url: String,
    ): String? {
        val text = written?.takeUnless(::empty)
        val range = text?.let { t -> runCatching { JsonParser.parse(t) as? JsonObject }.getOrNull()?.let { topLevelRanges(t)["baseUrl"] } }
        if (text == null || range == null) return withEnvVariables(text, listOf("baseUrl"), url)
        return text.substring(0, range.first) + JsonString(url).toJson() + text.substring(range.last + 1)
    }

    /** What to offer after `{{`, and the range to replace with `{{name}}`, closing braces already typed included. */
    @InternalStreamlordApi
    public data class Completion(
        val from: Int,
        val to: Int,
        val items: List<Variable>,
    )

    private val OPEN_VARIABLE = regex("""\{\{\s*([A-Za-z]*)$""")

    /**
     * The variables to offer after `{{` at [caret]: those the [field] takes and the file sets; a field
     * none of the three, null, takes what the URL takes but `baseUrl`: the params.
     */
    public fun variableCompletions(
        text: String,
        caret: Int,
        field: Field?,
        vars: List<Variable>,
    ): Completion? {
        val m = OPEN_VARIABLE.find(text.substring(0, caret)) ?: return null
        val prefix = m.groupValues[1].lowercase()
        val items =
            vars.filter {
                (if (field == null) it.name != "baseUrl" && belongsIn(it.name, Field.URL) else belongsIn(it.name, field)) &&
                    it.name.lowercase().startsWith(prefix)
            }
        if (items.isEmpty()) return null
        return Completion(m.range.first, if (text.startsWith("}}", caret)) caret + 2 else caret, items)
    }

    /** The request as the Datastar client would send it, one identity for the recent list. */
    internal fun requestKey(r: SavedRequest): String = "${r.method} ${r.url}\n${r.signals.trim()}\n${r.headers.trim()}"

    public fun pushRecent(
        recent: List<SavedRequest>,
        r: SavedRequest,
    ): List<SavedRequest> {
        val key = requestKey(r)
        val entry = r.copy(name = r.name.ifEmpty { "${r.method} ${r.url}" })
        return (listOf(entry) + recent.filter { requestKey(it) != key }).take(RECENT_LIMIT)
    }

    /** Parse `Name: value` lines into a header map. */
    public fun parseHeaderLines(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in text.split("\n")) {
            val idx = line.indexOf(':')
            if (idx > 0) out[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
        return out
    }

    /**
     * The store after the client applies [patch], a `datastar-patch-signals` frame's `signals`, to
     * [store] (see [mergePatchAsClient]), with [onlyIfMissing] read as the client reads it: `"true"`
     * after JavaScript's trim (patchSignals.ts:16, text.ts:24 in 1.0.5). Null where the patch is no
     * JSON, which the frame shows as it is. The client nests as deep as a stream says and takes a
     * number however long; a patch past [FOLD_DEPTH] or the parser's number length leaves the store
     * as it was, since folding it would spend an editor's stack. [PatchedStore.message] says so, as it
     * says where the client throws or Streamlord refuses the patch.
     */
    public fun patchedStore(
        store: JsonObject,
        patch: String,
        onlyIfMissing: String?,
    ): PatchedStore? {
        val parsed =
            try {
                JsonParser.parse(patch, FOLD_DEPTH)
            } catch (e: JsonParseException) {
                if (!e.limit) return null
                return PatchedStore(
                    store,
                    "The inspector does not fold this patch, which the client takes: ${e.message}. The store shown is left as it was.",
                )
            }
        return try {
            PatchedStore(mergePatchAsClient(store, parsed, onlyIfMissing?.trim(::isJsSpace) == "true"), null)
        } catch (e: SignalPatchException) {
            // The client keeps the keys it set before the one it failed on, and so does the store. A throw also leaves its
            // update batch open (signals.ts:747-762), so the bindings on the page stop redrawing.
            val message =
                if (e.refused) {
                    "Streamlord refuses this signal patch on purpose: ${e.message}. The store shown keeps the keys before it."
                } else {
                    "The signal store cannot take this patch: ${e.message}. Datastar's client throws on it too, and the bindings " +
                        "already on the page then stop redrawing until it is reloaded, though the signals still change, element " +
                        "patches still land and new bindings show the current value."
                }
            PatchedStore(e.store, message)
        }
    }

    /** How deep a patch the inspector folds into its store, far deeper than any page's signals. */
    internal const val FOLD_DEPTH: Int = 1000

    /**
     * The signals as compact JSON; text that is not JSON is passed through trimmed.
     *
     * Valid JSON is compacted by dropping the whitespace between its tokens, not by writing it out
     * again: a second writer would spell numbers and escapes its own way, and the VS Code extension
     * has to arrive at the same text.
     */
    public fun compactSignals(signals: String): String {
        val text = signals.trim(' ', '\t', '\n', '\r')
        if (text.isEmpty()) return "{}"
        try {
            JsonParser.parse(text)
        } catch (_: Exception) {
            return text
        }
        val out = StringBuilder(text.length)
        var inString = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                out.append(c)
                if (c == '\\') out.append(text[++i])
                if (c == '"') inString = false
            } else if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                out.append(c)
                inString = c == '"'
            }
            i++
        }
        return out.toString()
    }

    /**
     * Why [signals] cannot be sent, judged on the compacted text that goes out by the reader the SDK
     * reads them with; null when they can. The client's signals are an object.
     */
    public fun signalsProblem(signals: String): String? {
        val read =
            try {
                JsonParser.parse(compactSignals(signals))
            } catch (e: Exception) {
                return "Signals are not valid JSON: ${e.message}"
            }
        return if (read is JsonObject) null else "Signals are a JSON object, as Datastar's client sends them."
    }

    /** What to send: the request Datastar's client would send, or the error that keeps it from being sent. */
    @InternalStreamlordApi
    public sealed interface StreamRequest {
        @InternalStreamlordApi
        public data class Sent(
            val url: String,
            val method: String,
            val headers: Map<String, String>,
            val body: String?,
        ) : StreamRequest

        @InternalStreamlordApi
        public data class Refused(
            val error: String,
        ) : StreamRequest
    }

    /**
     * The request Datastar's client would send: the signals in the query for a GET or a DELETE and
     * in the body otherwise, its own headers, and [headers], the user's, over them.
     */
    public fun streamRequest(
        url: String,
        method: String,
        signals: String,
        headers: Map<String, String>,
    ): StreamRequest {
        // Judged as written, so the message shows the user's URL and not the one with the signals added.
        sendableUrl(url).error?.let { return StreamRequest.Refused(it) }
        signalsProblem(signals)?.let { return StreamRequest.Refused(it) }
        headers.keys.firstOrNull { it.trim().lowercase() in CLIENT_HEADERS }?.let {
            return StreamRequest.Refused("The header ${it.trim()} is the HTTP client's own and cannot be set here.")
        }
        headers.firstNotNullOfOrNull { (name, value) -> headerError(name.trim(), value) }?.let { return StreamRequest.Refused(it) }
        val json = compactSignals(signals)
        val sendable = sendableUrl(requestUrl(url, method, json))
        val target = sendable.url ?: return StreamRequest.Refused(sendable.error!!)
        return StreamRequest.Sent(
            target,
            method.uppercase(),
            requestHeaders(method, headers),
            if (ClientRequest.bodyless(method)) null else json,
        )
    }

    /** The headers the HTTP client writes itself, which a browser refuses to take from a page too; both editors refuse them alike. */
    private val CLIENT_HEADERS = setOf("connection", "content-length", "expect", "host", "transfer-encoding", "upgrade")

    /** What a header name may hold besides letters and digits: RFC 9110's token, which fetch holds a name to. */
    private const val TOKEN_MARKS = "!#$%&'*+-.^_`|~"

    /**
     * Why a header cannot be sent, in the cases where fetch refuses it: a [name] that is no token, and a
     * [value] with a line break or a NUL, or with a character beyond ISO-8859-1, the one set a header's
     * bytes are read in. Any other value goes out one byte a character, as the browser sends it.
     */
    private fun headerError(
        name: String,
        value: String,
    ): String? {
        if (name.isEmpty() || name.any { !(it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in TOKEN_MARKS) }) {
            return "$name is not a header name: a name holds only letters, digits and $TOKEN_MARKS."
        }
        if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return "The header $name holds a line break or a NUL, which a header cannot carry."
        }
        val beyond = value.indexOfFirst { it.code > 0xff }
        if (beyond < 0) return null
        val cp = value.codePointFrom(beyond)
        // A surrogate without its partner is named as the replacement character, as the URL check names it.
        val char = if (cp in 0xd800..0xdfff) "\uFFFD" else codePointString(cp)
        return "The header $name holds $char, which a header cannot carry: " +
            "a header value is ISO-8859-1 (Latin-1) only, as the browser requires."
    }

    /** As many redirects as fetch follows; the next one fails the request. */
    public const val MAX_REDIRECTS: Int = 20

    private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

    /** The headers that describe a body, dropped with it when a redirect makes the request a GET: fetch's request-body-header names. */
    private val BODY_HEADERS = setOf("content-encoding", "content-language", "content-location", "content-type")

    /** The headers that stay with their origin when a redirect leaves it. */
    private val CREDENTIAL_HEADERS = setOf("authorization", "cookie", "proxy-authorization")

    /**
     * What comes after a response of [status] to [sent], as fetch follows redirects: null when the response
     * is the answer, the request to send next, or why the request fails. [location] is the response's
     * Location as it came, [next] is it resolved against [sent]'s URL by the editor's own URL parser, null
     * when that parser cannot read it, and [followed] is how many redirects came before this one.
     */
    public fun redirect(
        sent: StreamRequest.Sent,
        status: Int,
        location: String?,
        next: String?,
        followed: Int,
    ): StreamRequest? {
        if (status !in REDIRECT_STATUSES || location == null) return null
        val where = hostAndPort(sent.url).let { (host, port) -> "$host:$port" }
        val scheme = next?.let(::scheme)
        if (next == null || (scheme != "http" && scheme != "https") || authorityError(authority(next)) != null) {
            return StreamRequest.Refused("The server at $where redirects to $location, which is not a valid http:// or https:// URL.")
        }
        if (followed >= MAX_REDIRECTS) {
            return StreamRequest.Refused(
                "The request was redirected $MAX_REDIRECTS times, and the server at $where redirects it again. A browser follows no more.",
            )
        }
        val get = ((status == 301 || status == 302) && sent.method == "POST") || (status == 303 && sent.method !in setOf("GET", "HEAD"))
        val leaves = origin(next) != origin(sent.url)
        val headers =
            sent.headers.filterKeys {
                val name = it.lowercase()
                !(get && name in BODY_HEADERS) && !(leaves && name in CREDENTIAL_HEADERS)
            }
        return if (get) StreamRequest.Sent(next, "GET", headers, null) else StreamRequest.Sent(next, sent.method, headers, sent.body)
    }

    /** The authority of an absolute [url]: what stands between `://` and the path, the query or the fragment. */
    private fun authority(url: String): String {
        val start = url.indexOf("://") + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        return url.substring(start, end)
    }

    /** The scheme of [url] in lower case, or null when it names none. */
    private fun scheme(url: String): String? = ABSOLUTE.find(url)?.let { it.groupValues[1].lowercase() }

    /** The origin of an absolute [url] as fetch compares two: the scheme, the host and the port, the default one named. */
    private fun origin(url: String): String {
        val (host, port) = hostAndPort(url)
        return "${scheme(url)}://${host.lowercase()}:$port"
    }

    /** How to read a body: the content codings to undo, each by its one name and in the order to undo them, or why it cannot be read. */
    @InternalStreamlordApi
    public data class ContentDecoding(
        val undo: List<String>,
        val error: String?,
    )

    /**
     * How to read a body whose Content-Encoding says [contentEncoding], every value joined with commas, by
     * an editor that decodes [decodes]. The codings are undone last first, `identity` is none and
     * `x-gzip` is `gzip`, as RFC 9110 has it; a coding the editor cannot decode is said instead of being
     * shown as bytes.
     */
    public fun contentDecoding(
        contentEncoding: String?,
        decodes: List<String>,
    ): ContentDecoding {
        val codings =
            (contentEncoding ?: "")
                .split(',')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && it != "identity" }
                .map { if (it == "x-gzip") "gzip" else it }
        val unread =
            codings.firstOrNull { it !in decodes }
                ?: return ContentDecoding(codings.reversed(), null)
        val known = if (decodes.size < 2) decodes.joinToString("") else decodes.dropLast(1).joinToString(", ") + " and " + decodes.last()
        return ContentDecoding(emptyList(), "The response is encoded as $unread, which this inspector cannot decode. It decodes $known.")
    }

    /** The URL the Datastar client would open: GET and DELETE carry the signals in the query string. */
    internal fun requestUrl(
        url: String,
        method: String,
        signalsJson: String,
    ): String = if (ClientRequest.bodyless(method)) ClientRequest.withSignals(url, signalsJson) else url

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** The URL to send, or why it cannot be sent; exactly one of the two is set. */
    internal data class SendableUrl(
        val url: String?,
        val error: String?,
    )

    /**
     * The URL of the curl line as the inspector sends it, or why it cannot be sent as written. The
     * text goes out unchanged but for two things every client does alike: the fragment is dropped,
     * and a character beyond ASCII is sent as UTF-8 escapes. Anything curl refuses, globs away or
     * java.net.URI rejects is refused here, and the VS Code extension refuses the same URLs.
     */
    internal fun sendableUrl(url: String): SendableUrl {
        fun refuse(message: String) = SendableUrl(null, message)
        val scheme =
            ABSOLUTE.find(url)?.groupValues?.get(1)
                ?: return refuse("Not an absolute URL: $url. Start it with http:// or https://, or with {{baseUrl}}.")
        if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
            return refuse("Only http:// and https:// URLs can be sent: $url")
        }
        val target = url.substringBefore('#')
        val start = scheme.length + 3
        val authorityEnd = target.indexOfAny(charArrayOf('/', '?'), start).let { if (it < 0) target.length else it }
        if (authorityEnd == start) return refuse("No host in $url.")
        val out = StringBuilder(target.substring(0, start))
        var i = start
        while (i < target.length) {
            val c = target[i]
            when {
                c <= ' ' || c == '\u007f' -> {
                    return refuse("The URL holds a space or a control character, which cannot be sent. Write a space as %20.")
                }

                c == '{' || c == '}' -> {
                    val param = PATH_PARAM_TEXT.find(target)?.value ?: c.toString()
                    return refuse("The URL still holds $param. Fill in the path parameter before sending.")
                }

                // Brackets belong to an IPv6 host. Elsewhere curl reads them as a range to expand.
                c in NOT_SENDABLE || ((c == '[' || c == ']') && i >= authorityEnd) -> {
                    return refuse("The URL holds $c, which cannot be sent as written. Write it as ${escape(c.toString())}.")
                }

                c == '%' && !(i + 2 < target.length && target[i + 1].isHexDigit() && target[i + 2].isHexDigit()) -> {
                    return refuse("The URL holds a % that starts no escape. Write it as %25.")
                }

                c.code > 0x7f -> {
                    val pair = c.isHighSurrogate() && i + 1 < target.length && target[i + 1].isLowSurrogate()
                    val cp = if (pair) target.codePointFrom(i) else c.code
                    // A surrogate without its partner goes out as U+FFFD, as TextEncoder sends it.
                    val char = if (c.isSurrogate() && !pair) "\uFFFD" else codePointString(cp)
                    if (i < authorityEnd) {
                        return refuse("The host holds $char, which cannot be sent as written. Write the host in its xn-- form.")
                    }
                    out.append(escape(char))
                    i += charCount(cp)
                    continue
                }

                else -> {
                    out.append(c)
                }
            }
            i++
        }
        authorityError(target.substring(start, authorityEnd))?.let { return refuse(it) }
        return SendableUrl(out.toString(), null)
    }

    /**
     * What to say under an error response that came without a body, or null when there is a body
     * or no error. The reason is then only in the server's log.
     */
    public fun emptyBodyHint(
        status: Int,
        body: String,
    ): String? =
        if (status < 400 || body.isNotBlank()) {
            null
        } else {
            "The server sent no body with this $status, so the reason is in its log."
        }

    private val PORT = regex("""^:[0-9]*$""")
    private val IPV4 = regex("""^(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])){3}$""")
    private val LABEL = regex("""^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?$""")

    /**
     * Why java.net.URI would read no host in [authority], or null when it reads one.
     *
     * It does not fail; it gives up on the host and port, and the HTTP client then refuses the
     * request with "unsupported URI", which names the URL and not what is wrong with it. A route
     * whose path lost its slash gave `localhost:8080api`, and that message.
     */
    private fun authorityError(authority: String): String? {
        val hostPort = authority.substringAfterLast('@')
        val (host, port) = splitHostPort(hostPort)
        if (port.isNotEmpty() && PORT.matchEntire(port) == null) {
            return "The port in $hostPort is not a number. Is a / missing between the port and the path?"
        }
        // Past five digits the number is out of range, and an Int may not hold it.
        val number = port.drop(1).trimStart('0')
        if (number.length > 5 || (number.isNotEmpty() && number.toInt() > 65535)) {
            return "The port in $hostPort is out of range: a port is 65535 at most."
        }
        if (host.startsWith('[') || IPV4.matchEntire(host) != null) return null
        val labels = host.removeSuffix(".").split('.')
        if (labels.all { LABEL.matchEntire(it) != null } && (labels.size == 1 || labels.last()[0].isLetter())) return null
        return "The host $host cannot be sent: " +
            "a host name holds only letters, digits, hyphens and dots, and its last part starts with a letter."
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** UTF-8 escapes in capitals. */
    private fun escape(s: String): String = s.encodeToByteArray().joinToString("") { "%" + hex(it.toInt() and 0xff, 2).uppercase() }

    /**
     * The headers the inspector sends: the client's own (fetch.ts:81-88 in 1.0.5), then the user's,
     * which replace one of the same name. The client's `Object.assign` replaces only the same
     * spelling and `fetch` then joins the two values; the inspector sends the user's alone.
     */
    public fun requestHeaders(
        method: String,
        userHeaders: Map<String, String>,
    ): Map<String, String> {
        val out = LinkedHashMap(ClientRequest.headers(method))
        for ((k, v) in userHeaders) {
            out.keys.firstOrNull { it.equals(k, ignoreCase = true) }?.let { out.remove(it) }
            out[k] = v
        }
        return out
    }

    /**
     * A curl command equivalent to what the inspector sends. Variables must already be resolved.
     * The body goes as `--data-raw`: with `--data`, curl reads signals that start with `@` from the file they name.
     */
    public fun toCurl(r: SavedRequest): String {
        val noBody = ClientRequest.bodyless(r.method)
        val signalsJson = compactSignals(r.signals)
        val parts = mutableListOf("curl", "-N", "-X", r.method.uppercase())
        parts += shellQuote(requestUrl(r.url, r.method, signalsJson))
        for ((k, v) in requestHeaders(r.method, parseHeaderLines(r.headers))) parts += listOf("-H", shellQuote("$k: $v"))
        if (!noBody) parts += listOf("--data-raw", shellQuote(signalsJson))
        return parts.joinToString(" ")
    }

    /**
     * What is wrong with a configured requests-file path, or null: it has to stay inside the
     * project, since the setting may come from a checked-in file.
     */
    public fun requestsPathProblem(path: String): String? = requestsPathProblem(path, "project")

    /** The same, with [folder] as what the editor calls the folder the path starts from: a project, a workspace. */
    public fun requestsPathProblem(
        path: String,
        folder: String,
    ): String? =
        when {
            empty(path) -> {
                null
            }

            path.startsWith("/") || path.startsWith("\\") || DRIVE.containsMatchIn(path) -> {
                "The requests file $path is not inside the $folder: use a $folder-relative path."
            }

            path.split('/', '\\').any { it == ".." } -> {
                "The requests file $path leaves the $folder: use a path without .. in it."
            }

            '\\' in path -> {
                "The requests file $path holds a backslash: write the path with /."
            }

            path.endsWith("/") -> {
                "The requests file $path names a folder: add a file name, such as ${path}inspector.json."
            }

            path
                .trim(' ', '\t', '\r', '\n')
                .split('/')
                .filter { it.isNotEmpty() && it != "." }
                .joinToString("/")
                .lowercase() == ENV_FILE -> {
                "The requests file cannot be $ENV_FILE: that file holds the variables."
            }

            else -> {
                null
            }
        }

    private val DRIVE = regex("""^[A-Za-z]:""")

    /**
     * The source text of `requests[index].signals`, or null when the file is not shaped that way.
     * The last `requests` and the last `signals` count, as a JSON parser keeps the last duplicate.
     */
    private fun rawMember(
        text: String,
        index: Int,
    ): String? {
        val scan = JsonScan(text)
        var found: String? = null
        scan.members(scan.skipSpace(0)) { key, start, end ->
            if (key != "requests" || text[start] != '[') return@members
            var i = index
            scan.elements(start) { elementStart, elementEnd ->
                if (i-- == 0 && text[elementStart] == '{') {
                    scan.members(elementStart) { k, s, e -> if (k == "signals") found = text.substring(s, e) }
                }
                elementEnd
            }
        }
        return found
    }

    /**
     * The source text of each member of `requests[index].headers`; the last of a key counts, as with
     * the parser. A value that is not text is read as written: a writer of its own would spell `1.0`,
     * escapes and a second key of a name its own way.
     */
    private fun rawHeaders(
        text: String,
        index: Int,
    ): Map<String, String> {
        val scan = JsonScan(text)
        val found = HashMap<String, String>()
        scan.members(scan.skipSpace(0)) { key, start, _ ->
            if (key != "requests" || text[start] != '[') return@members
            var i = index
            scan.elements(start) { elementStart, elementEnd ->
                if (i-- == 0 && text[elementStart] == '{') {
                    scan.members(elementStart) { k, s, _ ->
                        if (k == "headers" && text[s] == '{') {
                            found.clear()
                            scan.members(s) { name, vs, ve -> found[name] = text.substring(vs, ve) }
                        }
                    }
                }
                elementEnd
            }
        }
        return found
    }

    /** JSON as written, less the white space between its parts. */
    private fun compactJson(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '"') {
                var end = i + 1
                while (end < text.length && text[end] != '"') end += if (text[end] == '\\') 2 else 1
                out.append(text, i, minOf(end + 1, text.length))
                i = end + 1
            } else {
                if (c !in " \t\n\r") out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** Just enough of a JSON scanner to find the span of a member of valid JSON; [text] must have parsed already. */
    private class JsonScan(
        private val text: String,
    ) {
        fun skipSpace(from: Int): Int {
            var i = from
            while (i < text.length && text[i] in " \t\n\r") i++
            return i
        }

        /** The offset just past the value starting at [from]. */
        fun skipValue(from: Int): Int =
            when (text[from]) {
                '"' -> {
                    skipString(from)
                }

                '{' -> {
                    var end = from
                    members(from) { _, _, e -> end = e }
                    skipSpace(end).let { if (it < text.length && text[it] == '}') it + 1 else close(from, '}') }
                }

                '[' -> {
                    elements(from) { _, e -> e }
                }

                else -> {
                    var i = from
                    while (i < text.length && text[i] !in ",]} \t\n\r") i++
                    i
                }
            }

        private fun close(
            from: Int,
            brace: Char,
        ): Int = text.indexOf(brace, from).let { if (it < 0) text.length else it + 1 }

        private fun skipString(from: Int): Int {
            var i = from + 1
            while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
            return minOf(i + 1, text.length)
        }

        /** Each member of the object at [from]: its key and the span of its value. */
        fun members(
            from: Int,
            each: (key: String, start: Int, end: Int) -> Unit,
        ) = membersAsWritten(from) { _, _, key, start, end -> each(key, start, end) }

        /** Each member of the object at [from]: the span of its key as written, the key, and the span of its value. */
        fun membersAsWritten(
            from: Int,
            each: (keyStart: Int, keyEnd: Int, key: String, start: Int, end: Int) -> Unit,
        ) {
            var i = skipSpace(from + 1)
            while (i < text.length && text[i] != '}') {
                if (text[i] != '"') return
                val keyStart = i
                val keyEnd = skipString(i)
                val key = JsonParser.parse(text.substring(i, keyEnd)).let { (it as JsonString).value }
                i = skipSpace(keyEnd)
                if (i >= text.length || text[i] != ':') return
                val start = skipSpace(i + 1)
                val end = skipValue(start)
                each(keyStart, keyEnd, key, start, end)
                i = skipSpace(end)
                if (i < text.length && text[i] == ',') i = skipSpace(i + 1)
            }
        }

        /** Each element of the array at [from]; [each] returns where to continue. Returns the offset just past the array. */
        fun elements(
            from: Int,
            each: (start: Int, end: Int) -> Int,
        ): Int {
            var i = skipSpace(from + 1)
            while (i < text.length && text[i] != ']') {
                val end = skipValue(i)
                i = skipSpace(each(i, end))
                if (i < text.length && text[i] == ',') i = skipSpace(i + 1)
            }
            return minOf(i + 1, text.length)
        }
    }

    /**
     * The URL "Open in Stream Inspector" writes for [route]: each path parameter and each required
     * query parameter as a `{{name}}`, filled from `params` in the env file. `{id}`, Spring's
     * `{id:\d+}` and Ktor's `{id}` are required; Ktor's optional `{id?}` segment is left out, and
     * [routeOptional] names it instead.
     */
    public fun routeUrl(route: Route): String {
        val path = PATH_VARIABLE.replace(OPTIONAL_SEGMENT.replace(route.path, "")) { "{{${it.groupValues[1]}}}" }
        val query =
            route.query
                .filter { it.required && PARAM_NAME.matchEntire(it.name) != null }
                .joinToString("&") { "${encodeSegment(it.name)}={{${it.name}}}" }
        return "{{baseUrl}}$path" + if (query.isEmpty()) "" else "?$query"
    }

    /** The headers field for [route]: one `Name: {{Name}}` line per header it requires. */
    public fun routeHeaders(route: Route): String =
        route.headers.filter { it.required && PARAM_NAME.matchEntire(it.name) != null }.joinToString("\n") { "${it.name}: {{${it.name}}}" }

    /** What [routeUrl] and [routeHeaders] leave out because the route can do without it, by name. */
    public fun routeOptional(route: Route): List<String> =
        OPTIONAL_SEGMENT.findAll(route.path).map { it.groupValues[1] }.toList() +
            route.query.filter { !it.required }.map { it.name } +
            route.headers.filter { !it.required }.map { it.name }

    /** `encodeURIComponent`: percent-encodes everything but the unreserved characters and `!'()*`. */
    private fun encodeSegment(s: String): String =
        formEncoded(ClientRequest.wellFormed(s))
            .replace("+", "%20")
            .replace("%21", "!")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%7E", "~")
}

/** A signal store after a patch: the [store] shown, and what the inspector says of the patch where it is not folded whole. */
@InternalStreamlordApi
public class PatchedStore internal constructor(
    public val store: JsonObject,
    public val message: String?,
)
