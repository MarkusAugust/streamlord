package no.sobernetics.streamlord.core.port.driven

import no.sobernetics.streamlord.core.JsonParseException
import no.sobernetics.streamlord.core.SignalsCodecException
import no.sobernetics.streamlord.core.SignalsDecodeException
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.core.json.JsonValue
import no.sobernetics.streamlord.core.json.JsonWriter
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Driven port: how signals become JSON and JSON becomes signals.
 *
 * Streamlord owns no JSON library. The [BuiltInSignalsCodec] handles maps, lists and
 * primitives without one; typed data classes need an adapter (`streamlord-json-kotlinx`
 * or `streamlord-json-jackson`), or your own implementation of this interface.
 *
 * Implementations must be thread-safe: one codec serves every request.
 *
 * Implement it for a JSON library Streamlord has no module for. Only [encode] and [decode] are
 * abstract, and a member added in 1.x always comes with a body, so such a class compiles and runs
 * with every 1.x as it is.
 */
public interface SignalsCodec {
    /**
     * Encode [value] (whose static type is [type]) as JSON text: an object for a page's signals,
     * any JSON value for one of them.
     */
    public fun encode(
        value: Any?,
        type: KType,
    ): String

    /** Decode a JSON object text into [type]. Must throw [SignalsCodecException] on failure. */
    public fun <T : Any> decode(
        json: String,
        type: KType,
    ): T
}

/** Encode with the static type inferred at the call site. */
public inline fun <reified T> SignalsCodec.encode(value: T): String = encode(value, typeOf<T>())

/** Decode with the target type inferred at the call site. */
public inline fun <reified T : Any> SignalsCodec.decode(json: String): T = decode(json, typeOf<T>())

/**
 * [value] encoded by this codec, as a [JsonValue] the HTML DSL writes as it stands: the same
 * names and shapes a handler's `readSignals` decodes and its `patchSignals` sends, so a page can
 * declare its signals from the class that reads them.
 *
 * ```kotlin
 * div { dataSignals(call.streamlord.codec.toJsonValue(Form(email = ""))) }
 * ```
 *
 * The codec decides the names: `@SerialName` with kotlinx.serialization, `@JsonProperty` with
 * Jackson. The built-in codec encodes maps, lists and primitives, and throws for a data class.
 * A field the codec leaves out declares nothing, as one at its default does with kotlinx's
 * `encodeDefaults = false` or Jackson's `NON_DEFAULT`.
 *
 * Pass the value to `dataSignals` whole. As the value of a pair, `"form" to ...`, its fields nest
 * under `form`, where `readSignalsOr` of the same class does not look.
 */
public fun SignalsCodec.toJsonValue(
    value: Any?,
    type: KType,
): JsonValue =
    try {
        JsonParser.parse(encode(value, type))
    } catch (e: JsonParseException) {
        throw SignalsCodecException("The codec wrote text that is no JSON for $type", e)
    }

/** [toJsonValue] with the static type inferred at the call site. */
public inline fun <reified T> SignalsCodec.toJsonValue(value: T): JsonValue = toJsonValue(value, typeOf<T>())

/**
 * The codec that ships inside the core: dependency-free, honest about its limits.
 *
 * Encodes anything [JsonWriter] understands. Decodes only into [JsonValue], [JsonObject],
 * `Map<String, Any?>` or `String` (the raw text). Ask it for a data class and it will tell
 * you, in plain words, which adapter to add.
 */
public object BuiltInSignalsCodec : SignalsCodec {
    override fun encode(
        value: Any?,
        type: KType,
    ): String = JsonWriter.write(value)

    override fun <T : Any> decode(
        json: String,
        type: KType,
    ): T {
        val result: Any =
            when (type.classifier) {
                String::class -> json

                JsonValue::class -> fromClient(type) { JsonParser.parse(json) }

                JsonObject::class -> fromClient(type) { JsonParser.parseObject(json) }

                Map::class -> fromClient(type) { JsonParser.parseObject(json) }.toKotlin()

                else -> throw SignalsCodecException(
                    "BuiltInSignalsCodec cannot decode into $type. " +
                        "Add streamlord-json-kotlinx or streamlord-json-jackson and configure Streamlord(codec = ...).",
                )
            }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** [read], with the parser's refusal of the text taken as the request's fault: the signals are no JSON, or past its limits. */
    private inline fun <T> fromClient(
        type: KType,
        read: () -> T,
    ): T =
        try {
            read()
        } catch (e: JsonParseException) {
            throw SignalsDecodeException("Could not decode signals into $type", e)
        }
}
