package no.sobernetics.streamlord.json.kotlinx

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.overwriteWith
import kotlinx.serialization.serializer
import no.sobernetics.streamlord.core.JsonParseException
import no.sobernetics.streamlord.core.SignalsCodecException
import no.sobernetics.streamlord.core.SignalsDecodeException
import no.sobernetics.streamlord.core.json.JsonArray
import no.sobernetics.streamlord.core.json.JsonBoolean
import no.sobernetics.streamlord.core.json.JsonNull
import no.sobernetics.streamlord.core.json.JsonNumber
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.core.json.JsonString
import no.sobernetics.streamlord.core.json.JsonValue
import no.sobernetics.streamlord.core.port.driven.SignalsCodec
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * A [SignalsCodec] backed by kotlinx.serialization.
 *
 * The default [Json] is tuned for signals: unknown keys are ignored (the browser sends its whole
 * store), defaults are encoded (a default is still a value the browser must learn) and nulls are
 * explicit (a `null` is how a signal is removed).
 *
 * ```kotlin
 * val streamlord = Streamlord(codec = KotlinxSignalsCodec())
 * ```
 *
 * In a GraalVM native image, name the serializers instead:
 *
 * ```kotlin
 * val streamlord = Streamlord(
 *     codec = KotlinxSignalsCodec(
 *         serializers = mapOf(typeOf<Signals>() to Signals.serializer()),
 *     ),
 * )
 * ```
 *
 * Pass `requireNamedSerializers = true` with them and a type that was left out fails here, on the
 * JVM, with the name of the class, rather than in the image, on the first request, as a decode
 * that cannot find a serializer it was never given: with Ktor's `kotlin-reflect` on the classpath,
 * `Unresolved class: class Signals (kind = CLASS)`. A `List<Signals>` is named whole, as
 * `typeOf<List<Signals>>() to ListSerializer(Signals.serializer())`: naming `Signals` alone does
 * not reach the list.
 *
 * It is about serializers and nothing else. Whether a body carrying signals the type does not
 * name is refused is [json]'s `ignoreUnknownKeys`, which defaults to ignoring them.
 *
 * A `NaN` or an infinity is refused, written or read, also with a [json] that sets
 * `allowSpecialFloatingPointValues`: JSON has neither, and the page would drop the whole patch.
 *
 * @param json the configuration to encode and decode with.
 * @param serializers serializers by the type they handle, consulted before the reflective lookup.
 * @param requireNamedSerializers refuse the reflective lookup, so a type missing from
 *   [serializers] fails at once. Nothing to do with unknown keys; that is [json]'s business.
 */
public class KotlinxSignalsCodec(
    json: Json = DefaultJson,
    private val serializers: Map<KType, KSerializer<*>> = emptyMap(),
    private val requireNamedSerializers: Boolean = false,
) : SignalsCodec {
    // With Streamlord's own JSON known to it; a serializer the caller gave for one of its classes wins.
    private val json: Json =
        Json(json) {
            serializersModule = OwnJson overwriteWith json.serializersModule
            // JSON has no NaN and no infinity: written bare, one would cost the page the whole patch.
            allowSpecialFloatingPointValues = false
        }

    override fun encode(
        value: Any?,
        type: KType,
    ): String =
        // Streamlord's own JSON, which readSignals() hands a handler, is JSON already and has no serializer.
        (value as? JsonValue)?.toJson() ?: serializerFor(type).let { serializer ->
            try {
                json.encodeToString(serializer, value)
            } catch (e: SerializationException) {
                throw SignalsCodecException("Could not encode $type as signals", e)
            }
        }

    override fun <T : Any> decode(
        json: String,
        type: KType,
    ): T =
        serializerFor(type).let { serializer ->
            if (type !in serializers) refusePrimitiveArrays(type, type)
            try {
                @Suppress("UNCHECKED_CAST")
                this.json.decodeFromString(serializer, json) as T
            } catch (e: SerializationException) {
                throw SignalsDecodeException("Could not decode signals into $type", e)
            } catch (e: IllegalArgumentException) {
                throw SignalsDecodeException("Could not decode signals into $type", e)
            } catch (e: StackOverflowError) {
                // A JsonElement is read by recursion. Streamlord.readSignals refuses such depth
                // first; this is for a caller that hands the codec a body itself, as on WebFlux.
                throw SignalsDecodeException("Could not decode signals into $type: nested too deep", e)
            }
        }

    /*
     * The one given for this type, or the one kotlinx.serialization finds by reading the class.
     *
     * The reflective lookup answers a KType with getDeclaredField("Companion") and serializer(),
     * none of which is in the bytecode, so a GraalVM native image drops it and the call fails at
     * runtime with "Unresolved class". A serializer named here is the plugin-generated one,
     * resolved at compile time and visible to the image.
     *
     * Map lookup and nothing more: KType equality compares the classifier and the arguments, and
     * reads no metadata to do it.
     */

    /**
     * Whether this type is one that has to be named.
     *
     * Not everything does, and a rule that refused everything would be refusing types
     * that work: `String`, `Int`, `List`, `Map` and the rest are answered from a table inside
     * kotlinx.serialization that is in the bytecode like any other code. What cannot survive a
     * native image is the lookup that reads *your* class to find the serializer the compiler
     * plugin generated beside it.
     *
     * So the rule is the boundary between the two: anything outside `kotlin`, `kotlinx` and
     * `java` has to be named, and a container has to be named if it holds such a type at any
     * depth, so a `List<Signals>` fails for the same reason `Signals` does. That holds when
     * `Signals` is named itself: the container is looked up whole, and the lookup reads the class
     * of what it holds without consulting [serializers].
     */
    private fun needsNaming(type: KType): Boolean = !serializers.containsKey(type) && readsOwnClass(type)

    private fun readsOwnClass(type: KType): Boolean {
        val own = (type.classifier as? KClass<*>)?.qualifiedName
        val ownIsRead =
            own == null ||
                !(own.startsWith("kotlin.") || own.startsWith("kotlinx.") || own.startsWith("java."))

        return ownIsRead || type.arguments.any { argument -> argument.type?.let { readsOwnClass(it) } == true }
    }

    /**
     * What to add to a failure for a type nobody named.
     *
     * The reflective lookup is the likeliest thing to have failed, and it is the one that fails
     * differently in different places: it works on a JVM and cannot work inside a GraalVM native
     * image, where the class metadata it reads is not there. A message that says only "could not
     * decode" sends the reader looking at their JSON. This one sends them to the fix.
     */
    @Suppress("UNCHECKED_CAST")
    private fun serializerFor(type: KType): KSerializer<Any?> {
        serializers[type]?.let { return it as KSerializer<Any?> }

        /*
         * The point of requiring them. An application that names its serializers has one list to
         * keep in step with its routes, and nothing notices a type added to the second and not
         * the first: the JVM resolves it reflectively in silence, and the image fails on the
         * first request that carries it. Here that silence breaks where a test can hear it.
         */
        if (requireNamedSerializers && needsNaming(type)) {
            throw SignalsCodecException(
                "No serializer was named for $type, and this codec requires named serializers. Add " +
                    "typeOf<$type>() to KotlinxSignalsCodec(serializers = ...), a reflective " +
                    "lookup would work here and fail in a GraalVM native image. A container is " +
                    "looked up whole, so naming what it holds is not enough.",
            )
        }

        // The hint belongs to this lookup alone. A body that does not fit the type is a different
        // failure, and telling its reader to name a serializer sends them the wrong way.
        return try {
            json.serializersModule.serializer(type)
        } catch (e: SerializationException) {
            throw SignalsCodecException(lookupFailed(type), e)
        } catch (e: IllegalArgumentException) {
            throw SignalsCodecException(lookupFailed(type), e)
        }
    }

    /*
     * The serializer kotlinx.serialization builds for an Array<Int> from its KType makes an int[]
     * and casts it to Array<Any?>, so every decode would end in a ClassCastException. One the
     * compiler plugin generates for a property is right, so this checks only the type looked up.
     */
    private fun refusePrimitiveArrays(
        type: KType,
        whole: KType,
    ) {
        val element = type.arguments.singleOrNull()?.type
        val elementClass = element?.classifier as? KClass<*>
        // Array::class is Array<Any>'s; an Array<Int> has a class of its own.
        val isArray = (type.classifier as? KClass<*>)?.java?.isArray == true
        if (isArray && elementClass != null && !element.isMarkedNullable && elementClass.javaPrimitiveType != null) {
            throw SignalsCodecException(
                "Could not decode signals into $whole: kotlinx.serialization cannot read an " +
                    "Array<${elementClass.simpleName}> looked up by type. Declare it " +
                    "${elementClass.simpleName}Array or List<${elementClass.simpleName}> instead.",
            )
        }
        type.arguments.forEach { argument -> argument.type?.let { refusePrimitiveArrays(it, whole) } }
    }

    private fun lookupFailed(type: KType): String =
        "No serializer could be found for $type. In a GraalVM native image, pass typeOf<$type>() to " +
            "KotlinxSignalsCodec(serializers = ...)."

    public companion object {
        /** The configuration used when none is given. */
        public val DefaultJson: Json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                explicitNulls = true
                isLenient = false
            }
    }
}

/*
 * Streamlord's own JSON inside what kotlinx.serialization writes and reads, a Map or a List of it:
 * the JSON it is. Found through the module, where a class with no serializer of its own is looked up.
 */
private class OwnJsonSerializer<T : JsonValue>(
    private val cast: (JsonValue) -> T?,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor get() = JsonElement.serializer().descriptor

    // The text as it stands: as an element of its own, a number would be written as the Long or Double kotlinx reads it as.
    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(
        encoder: Encoder,
        value: T,
    ) {
        val written = if (value is JsonNull) kotlinx.serialization.json.JsonNull else JsonUnquotedLiteral(value.toJson())
        (encoder as JsonEncoder).encodeJsonElement(written)
    }

    override fun deserialize(decoder: Decoder): T {
        val text = (decoder as JsonDecoder).decodeJsonElement().toString()
        // kotlinx takes a number of any length; the parser refuses one past its limit, and so does the read.
        val read =
            try {
                JsonParser.parse(text)
            } catch (e: JsonParseException) {
                throw SerializationException(e.message, e)
            }
        return cast(read) ?: throw SerializationException("Unexpected JSON value: ${read.toJson()}")
    }
}

private val OwnJson =
    SerializersModule {
        contextual(JsonValue::class, OwnJsonSerializer { it })
        contextual(JsonObject::class, OwnJsonSerializer { it as? JsonObject })
        contextual(JsonArray::class, OwnJsonSerializer { it as? JsonArray })
        contextual(JsonString::class, OwnJsonSerializer { it as? JsonString })
        contextual(JsonNumber::class, OwnJsonSerializer { it as? JsonNumber })
        contextual(JsonBoolean::class, OwnJsonSerializer { it as? JsonBoolean })
        contextual(JsonNull::class, OwnJsonSerializer { it as? JsonNull })
    }
