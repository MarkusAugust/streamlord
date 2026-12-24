package no.sobernetics.streamlord.spring.test

import jakarta.servlet.AsyncEvent
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.Cookie
import no.sobernetics.streamlord.core.client.ClientRequest
import no.sobernetics.streamlord.core.protocol.DatastarProtocol
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.http.client.ClientHttpResponse
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.mock.http.client.MockClientHttpResponse
import org.springframework.mock.web.MockAsyncContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.RequestBuilder
import org.springframework.test.web.servlet.assertj.MockMvcTester
import org.springframework.test.web.servlet.assertj.MvcTestResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/*
 * A stream runs in an async cycle of its own, and a `suspend` controller adds one before it. MockMvc
 * leaves each cycle to the test: RestTestClient bound to MockMvc runs none of them and answers 200
 * with what the stream had written by then, most often nothing, and WebTestClient runs one. These
 * run them all.
 */

/**
 * A [ClientHttpRequestFactory] over this MockMvc that answers once every async cycle has run, so a
 * `datastarStream` comes back whole:
 *
 * ```kotlin
 * val client = RestTestClient.bindToServer(mockMvc.datastarRequestFactory()).build()
 * ```
 *
 * It sends what the test writes and nothing more. A request that leaves an exception unresolved,
 * a failure after a stream's first event among them, answers 500 with it as the body, as Spring's
 * own MockMvc binding does. An answer that has not ended after [timeout], all its cycles
 * together, is stopped and throws: a stream that stays open needs a real server, and
 * `LiveDatastarStream` from streamlord-test. A thread interrupted before the call, or while it
 * waits for a cycle, stops the stream too, and gets an [InterruptedException] with the thread still
 * interrupted. Spring itself clears an interrupt that lands while it writes an answer on the
 * test's thread, as a Flow, an `SseEmitter` or a `DeferredResult` answer is written, and that one
 * is not seen.
 *
 * Both helpers are for Kotlin: the `Duration` parameter gives them JVM names Java cannot call.
 */
public fun MockMvc.datastarRequestFactory(timeout: Duration = 10.seconds): ClientHttpRequestFactory {
    checkTimeout(timeout)
    return ClientHttpRequestFactory { uri, method -> DispatchingRequest(this, timeout, method, uri) }
}

/**
 * Sends a request the way Datastar's client does, with its headers, `Accept`, `Datastar-Request`
 * and `Content-Type: application/json` for a method with a body, and [signals] where it puts them:
 * in the query string for GET and DELETE, in place of a `datastar` parameter [uri] already has,
 * and in the body otherwise. Returns once every async cycle has run, with the status, the headers
 * and the events in the result:
 *
 * ```kotlin
 * val events = datastarEvents(mvc.datastar(HttpMethod.GET, "/feed", """{"heads":13}""").response.contentAsString)
 * ```
 *
 * [signals] are `{}` unless given, which is what a page with no signals sends: the client always
 * sends them, so a handler that reads signals sees an object. Pass `null` to send none, as no
 * Datastar client does. An answer that has not ended after [timeout] is stopped and throws, as
 * with [datastarRequestFactory], and so does an interrupt. The parameters stand in the order
 * `LiveDatastarStream.open` in streamlord-test takes them: where to, the signals, and how long to
 * wait last.
 *
 * A bad request's status comes from `StreamlordExceptionHandler`: give a Boot test
 * `@Import(StreamlordExceptionHandler::class)` unless the application imports it, or the result
 * is an unresolved exception. Signals read before `datastarStream`, or inside its block before the
 * first event, give the `413`, `400` or `415`; a failure after the first event has no status, and
 * `assertThat(result).hasFailed()` passes.
 */
public fun MockMvcTester.datastar(
    method: HttpMethod,
    uri: String,
    signals: String? = "{}",
    timeout: Duration = 10.seconds,
): MvcTestResult {
    val deadline = Deadline(timeout)
    throwIfInterrupted()
    val name = method.name()
    val inQuery = signals != null && ClientRequest.bodyless(name)
    val target =
        if (inQuery) {
            UriComponentsBuilder
                .fromUriString(uri)
                .replaceQueryParam(DatastarProtocol.SIGNALS_PARAMETER)
                .build()
                .toUriString()
        } else {
            uri
        }
    var result =
        method(method)
            .uri(target)
            .apply {
                for ((header, value) in ClientRequest.headers(name)) header(header, value)
                when {
                    signals == null -> Unit
                    inQuery -> queryParam(DatastarProtocol.SIGNALS_PARAMETER, signals)
                    else -> content(signals)
                }
            }.asyncExchange()
    while (result.unresolvedException == null && result.request.isAsyncStarted) {
        if (!deadline.await(result.mvcResult)) break
        result = perform(dispatchOf(result.mvcResult))
    }
    return result
}

private fun throwIfInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException("Interrupted before the request was sent")
}

/*
 * The async dispatch of a cycle that has dispatched, as MockMvcRequestBuilders.asyncDispatch
 * builds it, without its wait for the result: that wait swallows an interrupt and clears the flag.
 */
private fun dispatchOf(started: MvcResult) =
    RequestBuilder {
        started.request.apply {
            dispatcherType = DispatcherType.ASYNC
            setAsyncStarted(false)
        }
    }

private fun checkTimeout(timeout: Duration) = require(timeout.isPositive()) { "timeout must be positive, was $timeout" }

/** The time an answer has, all its cycles together, from when it was sent. */
private class Deadline(
    private val timeout: Duration,
) {
    private val end = TimeSource.Monotonic.markNow() + timeout.also(::checkTimeout)

    /**
     * Waits for [started]'s cycle to end, and says whether it ended in a dispatch, which the caller
     * then performs, or in a `complete()`, after which the response stands as it is. Past the
     * deadline, or on an interrupt, it stops the stream and throws. Not through `getAsyncResult`,
     * which swallows an interrupt and clears the flag, and waits out its own timeout for a cycle
     * that completes without a dispatch. A dispatch wakes it at once; a `complete()` is seen at the
     * next slice, since a listener added from here could race the application's `complete()`,
     * which walks the listeners without a lock.
     */
    fun await(started: MvcResult): Boolean {
        val request = started.request
        val context = request.asyncContext as MockAsyncContext
        val dispatched = CountDownLatch(1)
        // Runs at once, under the context's lock, when the cycle has dispatched already.
        context.addDispatchHandler { dispatched.countDown() }
        while (true) {
            val left = -end.elapsedNow()
            if (!left.isPositive()) {
                stop(context)
                throw StreamDidNotEnd(timeout)
            }
            val done =
                try {
                    // await throws on an interrupt even when the count is already down.
                    dispatched.await(minOf(left, SLICE).inWholeNanoseconds, TimeUnit.NANOSECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    stop(context)
                    throw e
                }
            if (done) return true
            if (!request.isAsyncStarted) return false
        }
    }

    /*
     * What a server does on its async timeout: Spring hears of it and interrupts the stream's
     * thread, and the request completes, after which a write to the response throws. The interrupt
     * alone can be lost in a write under way; the failed write is not.
     */
    private fun stop(context: MockAsyncContext) {
        for (listener in context.listeners) listener.onTimeout(AsyncEvent(context))
        context.complete()
    }

    private companion object {
        val SLICE = 10.milliseconds
    }
}

private class StreamDidNotEnd(
    timeout: Duration,
) : IllegalStateException(
        "The answer had not ended after $timeout. A stream that stays open needs a real server; " +
            "read it with LiveDatastarStream from streamlord-test.",
    )

private class DispatchingRequest(
    private val mvc: MockMvc,
    private val timeout: Duration,
    method: HttpMethod,
    uri: URI,
) : MockClientHttpRequest(method, uri) {
    override fun executeInternal(): ClientHttpResponse {
        val deadline = Deadline(timeout)
        throwIfInterrupted()
        val result =
            try {
                val request = MockMvcRequestBuilders.request(method, uri).headers(headers).content(bodyAsBytes)
                // One Cookie header, `a=1; b=2`, as RestClient writes it; MockMvc does not read it.
                for (cookie in headers[HttpHeaders.COOKIE].orEmpty().flatMap { it.split(';') }) {
                    val (name, value) = cookie.trim().split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    if (name.isNotEmpty()) request.cookie(Cookie(name, value))
                }
                var result = mvc.perform(request).andReturn()
                while (result.request.isAsyncStarted) {
                    if (!deadline.await(result)) break
                    result = mvc.perform(dispatchOf(result)).andReturn()
                }
                result
            } catch (e: Exception) {
                if (e is StreamDidNotEnd || e is InterruptedException) throw e
                return MockClientHttpResponse(e.toString().toByteArray(), HttpStatus.INTERNAL_SERVER_ERROR)
            }
        val servlet = result.response
        val body = servlet.contentAsByteArray.takeIf { it.isNotEmpty() } ?: servlet.errorMessage.orEmpty().toByteArray()
        return MockClientHttpResponse(body, HttpStatusCode.valueOf(servlet.status)).also { response ->
            for (name in servlet.headerNames) servlet.getHeaders(name).forEach { response.headers.add(name, it) }
        }
    }
}
