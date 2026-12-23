package no.sobernetics.streamlord.ktor

import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.util.AttributeKey
import no.sobernetics.streamlord.core.application.Streamlord
import no.sobernetics.streamlord.core.domain.ElementsGuard
import no.sobernetics.streamlord.core.port.driven.SignalsCodec
import kotlin.time.Duration

/**
 * Configuration for the [StreamlordPlugin]. Either hand over a fully built [streamlord], or set
 * [codec] and [maxSignalsSize] and let the plugin build one.
 */
public class StreamlordPluginConfig {
    /** A pre-built instance. Takes precedence over the other properties when set. */
    public var streamlord: Streamlord? = null

    /** Codec for typed signals. Defaults to the dependency-free built-in codec. */
    public var codec: SignalsCodec? = null

    /**
     * Upper bound for incoming signal payloads: bytes for bodies, characters for the query
     * parameter. The engine refuses a request line long before the query parameter gets near
     * it: about 4 KiB on Netty and 8 KiB on CIO, Tomcat and Jetty. Large signals go in a `@post`.
     */
    public var maxSignalsSize: Int = Streamlord.DEFAULT_MAX_SIGNALS_SIZE

    /**
     * Run [ElementsGuard] over every element patch and elements response, for HTML written as
     * strings or rendered by a template engine. It throws `InterpolatedExpressionException` for
     * an eaten expression and `MistypedAttributeException` for a `data-*` name one letter from a
     * Datastar one; both are `StreamlordException`s.
     */
    public var guardElements: Boolean = false

    /** The `data-*` prefixes the guard recognises; `data-` and `data-star-` unless you alias the bundle. */
    public var attributePrefixes: List<String> = ElementsGuard.DEFAULT_PREFIXES

    /**
     * Write an SSE comment whenever a stream has been silent this long, so an idle proxy keeps the
     * connection open. Any frame resets the wait. [Streamlord.DEFAULT_HEARTBEAT] unless set; null
     * turns it off. One stream can take its own, or none, through the `heartbeat` parameter of
     * `respondDatastar`.
     */
    public var heartbeat: Duration? = Streamlord.DEFAULT_HEARTBEAT

    /**
     * Write a short comment this long after the last event of a burst on an open stream, and again
     * at four and sixteen times it, so Safari 26.4 to 27.2 lets go of a piece of the stream it holds
     * back; see [Streamlord.trailingComment]. [Streamlord.DEFAULT_TRAILING_COMMENT] unless set; null
     * turns it off. It applies to every stream alike.
     */
    public var trailingComment: Duration? = Streamlord.DEFAULT_TRAILING_COMMENT

    /**
     * Gzip, and only gzip, every stream whose request takes it, flushed event by event so nothing waits. Leave
     * Ktor's own Compression plugin to the other responses; a stream compressed here carries a
     * `Content-Encoding` that keeps the plugin off it. Off by default, and ignored when
     * [streamlord] is set, as the other settings are.
     */
    public var compress: Boolean = false

    /**
     * Refuse signals in a request body that is not declared `application/json`, as Datastar's
     * client always declares it, so a form on another site cannot post them. On by default; see
     * [Streamlord.requireJsonContentType].
     */
    public var requireJsonContentType: Boolean = true

    internal fun build(): Streamlord =
        streamlord ?: Streamlord(
            codec = codec ?: Streamlord.Default.codec,
            maxSignalsSize = maxSignalsSize,
            guardElements = guardElements,
            attributePrefixes = attributePrefixes,
            heartbeat = heartbeat,
            trailingComment = trailingComment,
            compress = compress,
            requireJsonContentType = requireJsonContentType,
        )
}

internal val StreamlordKey: AttributeKey<Streamlord> = AttributeKey("Streamlord", portableTypeInfo<Streamlord>())

/**
 * Installs a configured [Streamlord] into the application, so every `call.respondDatastar { }`
 * and `call.readSignals()` in the realm speaks with the same codec and limits.
 *
 * ```kotlin
 * install(StreamlordPlugin) {
 *     codec = KotlinxSignalsCodec()
 * }
 * ```
 *
 * The plugin is optional. Without it, the extension functions fall back to [Streamlord.Default].
 */
public val StreamlordPlugin: io.ktor.server.application.ApplicationPlugin<StreamlordPluginConfig> =
    createApplicationPlugin("Streamlord", ::StreamlordPluginConfig) {
        application.attributes.put(StreamlordKey, pluginConfig.build())
    }

/** The [Streamlord] installed on this application, or [Streamlord.Default]. */
public val ApplicationCall.streamlord: Streamlord
    get() = application.attributes.getOrNull(StreamlordKey) ?: Streamlord.Default
