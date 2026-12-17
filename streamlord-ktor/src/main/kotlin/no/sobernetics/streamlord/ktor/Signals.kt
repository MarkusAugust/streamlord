package no.sobernetics.streamlord.ktor

import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.RequestAlreadyConsumedException
import io.ktor.server.request.contentCharset
import io.ktor.server.request.contentLength
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.SignalsTooLargeException
import no.sobernetics.streamlord.core.application.Signals
import no.sobernetics.streamlord.core.port.driven.IncomingRequest
import no.sobernetics.streamlord.core.port.driven.isDatastarRequest
import no.sobernetics.streamlord.core.port.driven.rejectDeclaredLengthAbove
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * The [IncomingRequest] port implemented over a Ktor call.
 *
 * The body is read straight from the receive channel with a ceiling: a declared
 * `Content-Length` above the limit is rejected before a byte is read, and a chunked body is cut
 * off one byte past the limit. Nothing larger than the limit ever sits in memory.
 */
internal class KtorIncomingRequest(
    private val call: ApplicationCall,
) : IncomingRequest {
    override val method: String get() = call.request.httpMethod.value

    override fun queryParameter(name: String): String? = call.request.queryParameters[name]

    override fun header(name: String): String? = call.request.header(name)

    override suspend fun bodyText(maxBytes: Int): String {
        rejectDeclaredLengthAbove(maxBytes, call.request.contentLength())
        // receiveNullable and readRemaining, which every Ktor 3 has. 3.6.0 deprecates both for a
        // receive(TypeInfo) member and a readBuffer(Long) it added, which an older Ktor lacks.
        @Suppress("DEPRECATION")
        val channel =
            try {
                checkNotNull(call.receiveNullable<ByteReadChannel>(portableTypeInfo<ByteReadChannel>()))
            } catch (e: RequestAlreadyConsumedException) {
                // As on Spring: a body read before is not a request without signals, and Ktor's own
                // exception says nothing of where they went.
                throw IllegalStateException(
                    "The request body was already read, by call.receive, a plugin or an earlier read, so the signals in it are gone",
                    e,
                )
            }

        @Suppress("DEPRECATION")
        val bytes = channel.readRemaining(maxBytes.toLong() + 1).readByteArray()
        if (bytes.size > maxBytes) throw SignalsTooLargeException(bytes.size.toLong(), maxBytes)
        // As on Spring: the charset the request declares, and UTF-8 for none or one the JVM does not know.
        return String(bytes, runCatching { call.request.contentCharset() }.getOrNull() ?: Charsets.UTF_8)
    }
}

/** This call as the core's [IncomingRequest] port. */
@InternalStreamlordApi
public fun ApplicationCall.asIncomingRequest(): IncomingRequest = KtorIncomingRequest(this)

/** `true` when the request came from a Datastar fetch action. */
public val ApplicationCall.isDatastarRequest: Boolean get() = asIncomingRequest().isDatastarRequest

/** The raw JSON text of the signals, or `null` when the request carried none. */
public suspend fun ApplicationCall.readSignalsJson(): String? = streamlord.readSignalsJson(asIncomingRequest())

/**
 * The signals as a dependency-free [Signals] object; empty when the request carried none.
 *
 * ```kotlin
 * val query = call.readSignals().string("search") ?: ""
 * ```
 */
public suspend fun ApplicationCall.readSignals(): Signals = streamlord.readSignals(asIncomingRequest())

/**
 * The signals decoded into [T] by the configured codec, or `null` when the request carried none.
 *
 * ```kotlin
 * val signals = call.readSignals<SearchSignals>() ?: SearchSignals()
 * ```
 */
@JvmName("readSignalsTyped")
public suspend inline fun <reified T : Any> ApplicationCall.readSignals(): T? = readSignalsOf(typeOf<T>())

// The inline reader above is copied into the caller's code; this is what it calls, so the port behind it can change.
@PublishedApi
internal suspend fun <T : Any> ApplicationCall.readSignalsOf(type: KType): T? = streamlord.readSignals(asIncomingRequest(), type)

/** The signals decoded into [T], or [default] when the request carried none. */
public suspend inline fun <reified T : Any> ApplicationCall.readSignalsOr(default: T): T = readSignals<T>() ?: default
