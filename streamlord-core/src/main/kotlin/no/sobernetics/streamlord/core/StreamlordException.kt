package no.sobernetics.streamlord.core

import kotlin.jvm.JvmOverloads

/**
 * The root of every curse Streamlord may lay upon you.
 *
 * Every failure a value or a client brings down descends from this exception, so a single `catch`
 * suffices for those who wish to contain the darkness in one place: an event that cannot be sent,
 * signals that cannot be read or written, a signal patch the client fails on, a stream refused.
 *
 * A wrong argument to a constructor or a setting, a mistake in your own setup code, throws
 * `IllegalArgumentException` instead, as Kotlin's `require` does: a `maxSignalsSize` or a heartbeat
 * that is not positive, a `heartbeatContext` that carries a `Job`, a `StreamAuthorization` whose
 * `every` is not positive, a `minInterval` of `sendLatest` that is negative or infinite, and a
 * nonce from your own generator that is not a CSP base64-value.
 */
public open class StreamlordException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Raised when an event is malformed before it ever reaches the wire: a selector carrying a
 * line break, a remove without a target, a script without a body. Streamlord refuses to
 * forge a weapon it knows will shatter.
 */
public class DatastarEventValidationException(
    message: String,
) : StreamlordException(message)

/**
 * Raised when signals cannot be turned into JSON, or JSON cannot be turned back into signals.
 * The [cause], when present, comes from the codec adapter that failed.
 *
 * Thrown as itself, it is the server's fault: a value JSON cannot hold, a type no codec is set
 * up for. When the request's signals are what failed, it is a [SignalsDecodeException].
 */
public open class SignalsCodecException(
    message: String,
    cause: Throwable? = null,
) : StreamlordException(message, cause)

/**
 * Raised when the signals a request carried cannot be read into the type asked for: a field
 * missing or of the wrong kind, or JSON that is no object at all. The client sent them, so it is
 * a `400`, where a [SignalsCodecException] of any other kind is a `500`.
 */
public open class SignalsDecodeException(
    message: String,
    cause: Throwable? = null,
) : SignalsCodecException(message, cause)

/**
 * Raised when a request body carrying signals is not declared `application/json`, as every body
 * Datastar's client sends signals in is. A form on another site can post `text/plain` that reads
 * as JSON without the browser asking this server first; JSON it cannot send that way. The answer
 * is a `415`, and a handler that knows only [SignalsDecodeException] still answers a `400`.
 *
 * Datastar's `contentType: 'form'` sends a form that way, as the form's own fields and no signals;
 * the message says so, and a handler reads such a request's fields as form parameters
 * (`call.receiveParameters()` on Ktor, a `@ModelAttribute` object on Spring WebMVC and WebFlux,
 * or a `@RequestParam` on WebMVC alone, since WebFlux reads one from the query string only).
 *
 * [contentType] is the header as the request had it, or `null` when it had none.
 */
public class SignalsMediaTypeException(
    public val contentType: String?,
) : SignalsDecodeException(
        "Signals in a request body must be sent as application/json; this one is " +
            (contentType?.let { "'$it'" } ?: "without a Content-Type") +
            if (contentType != null && isForm(contentType)) {
                ". Datastar sends a form with contentType: 'form' as the form's own fields and no signals: " +
                    "read them as form parameters, as your framework reads any form"
            } else {
                ""
            },
    )

private fun isForm(contentType: String): Boolean =
    contentType
        .substringBefore(';')
        .trim()
        .lowercase()
        .let { it == "application/x-www-form-urlencoded" || it == "multipart/form-data" }

/**
 * Raised when an incoming signal payload exceeds the limit configured on
 * [no.sobernetics.streamlord.core.application.Streamlord].
 * Unbounded input is how sieges begin; the wall holds.
 */
public class SignalsTooLargeException(
    public val actualSize: Long,
    public val maxSize: Int,
) : StreamlordException("Incoming signals are $actualSize in size; the limit is $maxSize")

/**
 * Raised by the built-in JSON parser when the text is not valid JSON, or is JSON past one of its
 * limits, a nesting depth or a number's length, which [limit] says. [position] is the zero-based
 * character offset at which the parser lost faith. Signals a request carried that the parser
 * refuses throw [SignalsDecodeException] instead, with this as its cause.
 */
@InternalStreamlordApi
public class JsonParseException
    @JvmOverloads
    constructor(
        message: String,
        public val position: Int,
        public val limit: Boolean = false,
    ) : StreamlordException("$message (at position $position)")

/**
 * Raised inside a stream when a [no.sobernetics.streamlord.core.application.StreamAuthorization]
 * answered no. It ends the response rather than letting the stream go quiet, so the client sees a
 * finished stream instead of an idle server.
 *
 * It is thrown in your stream's block, from the write that met the refusal and from every write
 * after it, so nothing more reaches the reader. The adapters catch it where they opened the stream:
 * a block that catches exceptions of its own lets this one through, with
 * `catch (e: StreamRefusedException) { throw e }` before a broader `catch`.
 */
public class StreamRefusedException : StreamlordException("The stream was refused by its authorization check")
