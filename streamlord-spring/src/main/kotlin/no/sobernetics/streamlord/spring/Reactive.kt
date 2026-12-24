package no.sobernetics.streamlord.spring

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.SignalsTooLargeException
import no.sobernetics.streamlord.core.application.Signals
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.application.TRAILING_COMMENT
import no.sobernetics.streamlord.core.application.trailingComments
import no.sobernetics.streamlord.core.domain.DatastarEvent
import no.sobernetics.streamlord.core.port.driven.IncomingRequest
import no.sobernetics.streamlord.core.port.driven.isDatastarRequest
import no.sobernetics.streamlord.core.port.driven.rejectDeclaredLengthAbove
import no.sobernetics.streamlord.core.protocol.DatastarProtocol
import no.sobernetics.streamlord.core.protocol.SseEncoder
import org.springframework.core.io.buffer.DataBufferLimitException
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.server.ServerWebExchange
import java.nio.charset.StandardCharsets
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

/*
 * Spring WebFlux integration through Spring's own ServerSentEvent type, which lives in spring-web
 * and therefore costs nothing extra. A coroutine controller returns Flow<ServerSentEvent<String>>
 * and WebFlux writes the stream; Spring splits multi-line data into one `data:` line each, which
 * is exactly the Datastar wire format.
 */

/**
 * This event as a Spring [ServerSentEvent].
 *
 * @param streamlord The configured instance; with `guardElements` on, an element patch passes
 *   [no.sobernetics.streamlord.core.domain.ElementsGuard] first. Spring has no
 *   auto-configuration, so pass your bean; [Streamlord.Default] has the guard off.
 */
public fun DatastarEvent.toServerSentEvent(streamlord: Streamlord = Streamlord.Default): ServerSentEvent<String> {
    val frame = SseEncoder.frame(streamlord.guard(this))
    val builder = ServerSentEvent.builder(frame.data).event(frame.event)
    frame.id?.let { builder.id(it) }
    // The protocol default is left off the wire, as SseFrame.render leaves it off.
    frame.retry?.takeIf { it != DatastarProtocol.DEFAULT_RETRY }?.let { builder.retry(JavaDuration.ofMillis(it.inWholeMilliseconds)) }
    return builder.build()
}

/**
 * Map a flow of Datastar events to Spring server-sent events, ready to be returned from a
 * WebFlux controller.
 *
 * ```kotlin
 * @GetMapping("/feed", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
 * fun feed(): Flow<ServerSentEvent<String>> = ticker().asServerSentEvents()
 * ```
 *
 * @param streamlord The configured instance; with `guardElements` on, every element patch
 *   passes [no.sobernetics.streamlord.core.domain.ElementsGuard] before it is encoded. Its
 *   `heartbeat` applies as on the other adapters: a `keep-alive` comment whenever the flow has
 *   been quiet that long, the first within five seconds, and none once the flow has ended. So
 *   does its `trailingComment`: a short comment a moment after the last event of a burst, which
 *   resets the heartbeat's wait as any frame does. Its `compress` does not: WebFlux writes the body.
 */
public fun Flow<DatastarEvent>.asServerSentEvents(streamlord: Streamlord = Streamlord.Default): Flow<ServerSentEvent<String>> {
    val events = map { it.toServerSentEvent(streamlord) }
    val interval = streamlord.heartbeat
    val trailing = streamlord.trailingComment
    if (interval == null && trailing == null) return events
    return channelFlow {
        // Any frame, for the heartbeat; and events alone, for the trailing comment.
        val sent = Channel<Unit>(Channel.CONFLATED)
        val evented = Channel<Unit>(Channel.CONFLATED)
        val pulse =
            interval?.let {
                launch {
                    // As the core's stream: some servers, Netty among them, send no headers before a first byte.
                    var wait = minOf(it, FIRST_PULSE)
                    while (true) {
                        if (withTimeoutOrNull(wait) { sent.receive() } == null) send(KEEP_ALIVE)
                        wait = it
                    }
                }
            }
        val trail =
            trailing?.let {
                launch {
                    trailingComments(it, evented) {
                        send(TRAILING)
                        sent.trySend(Unit)
                    }
                }
            }
        events.collect {
            send(it)
            sent.trySend(Unit)
            evented.trySend(Unit)
        }
        pulse?.cancel()
        trail?.cancel()
    }.buffer(Channel.RENDEZVOUS) // As the map it replaces: the flow waits for the client, and an event is sent before the next.
}

private val FIRST_PULSE = 5.seconds

private val KEEP_ALIVE: ServerSentEvent<String> = ServerSentEvent.builder<String>().comment("keep-alive").build()

private val TRAILING: ServerSentEvent<String> = ServerSentEvent.builder<String>().comment(TRAILING_COMMENT).build()

/**
 * The whole WebFlux response for a flow of Datastar events: the stream, and the headers a
 * stream needs to get through a proxy. When the client leaves, WebFlux cancels the flow, so a
 * `finally` or `onCompletion` in it runs.
 *
 * A WebMVC controller can return it too, but there it gets no timeout or gzip, and
 * after its first suspension the flow runs on a shared coroutine thread: move blocking work off
 * with `flowOn(Dispatchers.IO)`, or use `datastarStream`.
 *
 * ```kotlin
 * @GetMapping("/feed")
 * fun feed(): ResponseEntity<Flow<ServerSentEvent<String>>> = ticker().asDatastarResponse(streamlord)
 * ```
 *
 * A controller that returns the bare flow from [asServerSentEvents] gets the content type from
 * Spring and nothing else. This adds `Cache-Control: no-cache`, which the SDK specification
 * requires, and `X-Accel-Buffering: no`, without which nginx holds the events back until the
 * stream ends.
 *
 * @param streamlord The configured instance; see [asServerSentEvents].
 */
public fun Flow<DatastarEvent>.asDatastarResponse(
    streamlord: Streamlord = Streamlord.Default,
): ResponseEntity<Flow<ServerSentEvent<String>>> {
    val builder = ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
    for ((name, value) in DatastarProtocol.SSE_RESPONSE_HEADERS) builder.header(name, value)
    return builder.body(asServerSentEvents(streamlord))
}

/**
 * The [IncomingRequest] port implemented over a WebFlux exchange, as [ServletIncomingRequest] is
 * over a servlet request.
 *
 * The body is joined with a ceiling: a declared `Content-Length` above the limit is rejected
 * before a byte is read, and a body that runs past it is refused at the limit.
 */
internal class WebFluxIncomingRequest(
    private val exchange: ServerWebExchange,
) : IncomingRequest {
    override val method: String get() = exchange.request.method.name()

    override fun queryParameter(name: String): String? = exchange.request.queryParams.getFirst(name)

    override fun header(name: String): String? = exchange.request.headers.getFirst(name)

    override suspend fun bodyText(maxBytes: Int): String {
        val headers = exchange.request.headers
        rejectDeclaredLengthAbove(maxBytes, headers.contentLength.takeIf { it >= 0 })
        val buffer =
            try {
                DataBufferUtils.join(exchange.request.body, maxBytes).toFuture().await() ?: return ""
            } catch (_: DataBufferLimitException) {
                throw SignalsTooLargeException(maxBytes.toLong() + 1, maxBytes)
            }
        return try {
            // As on WebMVC: a Content-Type Spring cannot parse, or a charset the JVM does not know, reads as UTF-8.
            buffer.toString(runCatching { headers.contentType?.charset }.getOrNull() ?: StandardCharsets.UTF_8)
        } finally {
            DataBufferUtils.release(buffer)
        }
    }
}

/** This exchange as the core's [IncomingRequest] port. */
@InternalStreamlordApi
public fun ServerWebExchange.asIncomingRequest(): IncomingRequest = WebFluxIncomingRequest(this)

/** `true` when the request came from a Datastar fetch action. */
public val ServerWebExchange.isDatastarRequest: Boolean get() = asIncomingRequest().isDatastarRequest

/** The raw JSON text of the signals, or `null` when the request carried none. */
public suspend fun ServerWebExchange.readSignalsJson(streamlord: Streamlord = Streamlord.Default): String? =
    streamlord.readSignalsJson(asIncomingRequest())

/**
 * The signals as a dependency-free [Signals] object; empty when the request carried none.
 *
 * ```kotlin
 * @PostMapping("/search")
 * suspend fun search(exchange: ServerWebExchange): ResponseEntity<Flow<ServerSentEvent<String>>> {
 *     val query = exchange.readSignals().string("query") ?: ""
 *     return flowOf(PatchElements(results(query))).asDatastarResponse()
 * }
 * ```
 */
public suspend fun ServerWebExchange.readSignals(streamlord: Streamlord = Streamlord.Default): Signals =
    streamlord.readSignals(asIncomingRequest())

/** The signals decoded into [T] by the codec, or `null` when the request carried none. */
@JvmName("readSignalsTyped")
public suspend inline fun <reified T : Any> ServerWebExchange.readSignals(streamlord: Streamlord = Streamlord.Default): T? =
    readSignalsOf(streamlord, typeOf<T>())

// The inline reader above is copied into the caller's code; this is what it calls, so the port behind it can change.
@PublishedApi
internal suspend fun <T : Any> ServerWebExchange.readSignalsOf(
    streamlord: Streamlord,
    type: KType,
): T? = streamlord.readSignals(asIncomingRequest(), type)

/** The signals decoded into [T], or [default] when the request carried none. */
public suspend inline fun <reified T : Any> ServerWebExchange.readSignalsOr(
    default: T,
    streamlord: Streamlord = Streamlord.Default,
): T = readSignals<T>(streamlord) ?: default
