package io.github.markusaugust.streamlord.json.jackson

import io.github.markusaugust.streamlord.core.SignalsCodecException
import io.github.markusaugust.streamlord.core.SignalsDecodeException
import io.github.markusaugust.streamlord.core.json.JsonArray
import io.github.markusaugust.streamlord.core.json.JsonBoolean
import io.github.markusaugust.streamlord.core.json.JsonNull
import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonString
import io.github.markusaugust.streamlord.core.json.JsonValue
import io.github.markusaugust.streamlord.core.port.driven.SignalsCodec
import tools.jackson.core.JacksonException
import tools.jackson.core.JsonGenerator
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.core.exc.StreamWriteException
import tools.jackson.core.util.JsonGeneratorDelegate
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.cfg.MapperBuilder
import tools.jackson.databind.deser.std.StdDeserializer
import tools.jackson.databind.exc.InvalidDefinitionException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.std.StdSerializer
import java.io.IOException
import java.io.StringWriter
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.javaType

/**
 * A [SignalsCodec] backed by Jackson 3 (`tools.jackson`).
 *
 * Hand it the `ObjectMapper` your application already owns (in Spring Boot, the auto-configured
 * bean) so signals obey the same rules as every other JSON in the realm. [default] builds a
 * mapper that discovers registered modules, including `jackson-module-kotlin` when present.
 *
 * Four rules hold whatever the mapper says, because the type is what a request may send. A
 * `null` for a primitive is refused, also when the parameter has a default and when the mapper
 * has the Kotlin module's `NullIsSameAsDefault` on, so declare it `Int?` if the page may send
 * `null`. A Kotlin parameter must be sent unless it has a default or, unlike with kotlinx, takes
 * `null`, even when the mapper turns off `FAIL_ON_NULL_FOR_PRIMITIVES`, which otherwise lets a
 * missing `val id: Long` arrive as `0`; a Java creator keeps the mapper's rule. A key the type
 * does not name is ignored, as the other codecs ignore it, even when the mapper turns on
 * `FAIL_ON_UNKNOWN_PROPERTIES`. And nothing may follow the JSON value.
 *
 * A `null` inside a Kotlin constructor parameter's `List<Int>` or `Map<String, Int>` is refused
 * by the Kotlin module's `StrictNullChecks`, on by default in Jackson 3; a mapper that turns it
 * off lets one through. It does not reach a `var` in the class body or a value class holding a
 * list. One inside a `List<Int>` or `Map<String, List<Int>>` read whole is refused by the codec,
 * at any depth, whatever the mapper says. `@JsonSetter(contentNulls = Nulls.SKIP)` on the
 * parameter drops them instead.
 *
 * Jackson coerces where kotlinx refuses: `"NaN"` and `"Infinity"` reach a `Double`, so check
 * `isFinite()`, `3.7` reaches an `Int` as `3`, and `5` a `String` as `"5"`. Encoding one throws
 * [SignalsCodecException], as with the other codecs: JSON has no such number.
 *
 * A Kotlin class or interface in the type needs `jackson-module-kotlin` on the mapper, even one
 * Jackson could build without it, such as a class with `var` properties. Without the module
 * Jackson reads a Kotlin class past its constructor, builds it from its defaults and drops what
 * the browser sent, or refuses a class without defaults, so decoding throws
 * [SignalsCodecException] instead.
 *
 * The codec works through a mapper rebuilt from yours, made once, so the mapper you hand it is
 * never changed. A mapper of a subclass that does not override `rebuild()` cannot be used.
 *
 * ```kotlin
 * val streamlord = Streamlord(codec = JacksonSignalsCodec(objectMapper))
 * ```
 */
public class JacksonSignalsCodec(
    mapper: ObjectMapper,
) : SignalsCodec {
    // A mapper of its own, so the one handed over keeps its rules.
    private val mapper: ObjectMapper = withOwnJson<JsonMapper, JsonMapper.Builder>(mapper)

    override fun encode(
        value: Any?,
        type: KType,
    ): String =
        try {
            StringWriter().also { out -> FiniteNumbers(mapper.createGenerator(out)).use { mapper.writeValue(it, value) } }.toString()
        } catch (e: JacksonException) {
            throw SignalsCodecException("Could not encode $type as signals", e)
        } catch (e: IOException) {
            // A serializer of the application's own may throw one, which writeValueAsString would wrap.
            throw SignalsCodecException("Could not encode $type as signals", e)
        }

    @OptIn(ExperimentalStdlibApi::class)
    override fun <T : Any> decode(
        json: String,
        type: KType,
    ): T =
        try {
            val kotlin = kotlinClassIn(type)
            if (kotlin != null && !hasKotlinModule()) throw noKotlinModule(type, kotlin)
            val javaType = mapper.constructType(type.javaType)
            mapper
                .readerFor(javaType)
                .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                // A Kotlin parameter with no default must be sent, as kotlinx has it; the Kotlin module
                // still lets one that takes null go missing. A Java creator keeps the mapper's rule.
                .let { if (kotlin != null) it.with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES) else it }
                .readValue<T>(json)
                ?.also { refuseNullValues(it, type) }
                ?: throw SignalsDecodeException("Signals decoded to null for $type")
        } catch (e: InvalidDefinitionException) {
            // The type itself cannot be built, whatever the request sends: the server's to fix.
            throw SignalsCodecException("Could not decode signals into $type", e)
        } catch (e: JacksonException) {
            throw SignalsDecodeException("Could not decode signals into $type", e)
        }

    private fun hasKotlinModule(): Boolean = mapper.registeredModules().any { it.registrationId == KOTLIN_MODULE }

    public companion object {
        private const val KOTLIN_MODULE = "tools.jackson.module.kotlin.KotlinModule"

        /*
         * The Kotlin module checks what a constructor holds, not the type asked for, so a
         * List<Int> or Map<String, List<Int>> read whole is checked here, through every list,
         * set, array and map it nests.
         */
        private fun refuseNullValues(
            value: Any?,
            type: KType,
            whole: KType = type,
        ) {
            val (items, item) =
                when (value) {
                    is Map<*, *> -> value.values to type.arguments.getOrNull(1)?.type
                    is Collection<*> -> value to type.arguments.getOrNull(0)?.type
                    is Array<*> -> value.asList() to type.arguments.getOrNull(0)?.type
                    else -> return
                }
            if (item == null) return
            for (each in items) {
                if (each == null && !item.isMarkedNullable) {
                    throw SignalsDecodeException("Signals held null where $whole takes none")
                }
                refuseNullValues(each, item, whole)
            }
        }

        /**
         * The first Kotlin class or interface in [type] or its arguments. An enum Jackson reads by name either way, and
         * Streamlord's own JSON the codec reads itself.
         */
        private fun kotlinClassIn(type: KType): KClass<*>? {
            val klass = type.classifier as? KClass<*>
            val java = klass?.java
            val read = java != null && java.isAnnotationPresent(Metadata::class.java) && !java.isEnum
            if (read && !JsonValue::class.java.isAssignableFrom(java)) return klass
            return type.arguments.firstNotNullOfOrNull { argument -> argument.type?.let { kotlinClassIn(it) } }
        }

        private fun noKotlinModule(
            type: KType,
            klass: KClass<*>,
        ) = SignalsCodecException(
            "Could not decode signals into $type: ${klass.qualifiedName} is a Kotlin class and the mapper has no " +
                "jackson-module-kotlin, without which Jackson drops what the browser sent",
        )

        /** A codec over a fresh mapper with every module on the classpath registered. */
        public fun default(): JacksonSignalsCodec = JacksonSignalsCodec(JsonMapper.builder().findAndAddModules().build())
    }
}

/*
 * Streamlord's own JSON, which readSignals() hands a handler, written as the JSON it is, and read
 * as it where a type holds it. Jackson would read the classes behind it as beans, and send their
 * properties to the page as signals.
 */
private val OwnJson =
    SimpleModule("streamlord-json").apply {
        addSerializer(
            JsonValue::class.java,
            object : StdSerializer<JsonValue>(JsonValue::class.java) {
                override fun serialize(
                    value: JsonValue,
                    gen: JsonGenerator,
                    provider: SerializationContext,
                ) {
                    gen.writeRawValue(value.toJson())
                }
            },
        )
        read(JsonValue::class.java)
        read(JsonObject::class.java)
        read(JsonArray::class.java)
        read(JsonString::class.java)
        read(JsonNumber::class.java)
        read(JsonBoolean::class.java)
        read(JsonNull::class.java)
    }

private fun <T : JsonValue> SimpleModule.read(type: Class<T>) = addDeserializer(type, OwnJsonDeserializer(type))

// Read from the tokens, so that a number keeps the text it came with, as in what readSignals() hands a handler.
private class OwnJsonDeserializer<T : JsonValue>(
    private val type: Class<T>,
) : StdDeserializer<T>(type) {
    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): T {
        val read = read(p, ctxt)
        return if (type.isInstance(read)) type.cast(read) else ctxt.reportInputMismatch(type, "The value is no ${type.simpleName}")
    }

    // A null is a value of JsonValue and of JsonNull, and of none of the others.
    override fun getNullValue(ctxt: DeserializationContext): T? = if (type.isInstance(JsonNull)) type.cast(JsonNull) else null

    private fun read(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonValue =
        when (p.currentToken()) {
            JsonToken.START_OBJECT -> JsonObject(fields(p, ctxt))
            JsonToken.START_ARRAY -> JsonArray(buildList { while (p.nextToken() != JsonToken.END_ARRAY) add(read(p, ctxt)) })
            JsonToken.VALUE_STRING -> JsonString(p.string)
            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> JsonNumber(p.string)
            JsonToken.VALUE_TRUE -> JsonBoolean.TRUE
            JsonToken.VALUE_FALSE -> JsonBoolean.FALSE
            JsonToken.VALUE_NULL -> JsonNull
            else -> ctxt.handleUnexpectedToken(type, p) as JsonValue
        }

    private fun fields(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): Map<String, JsonValue> =
        buildMap {
            while (p.nextToken() != JsonToken.END_OBJECT) {
                val name = p.currentName()
                p.nextToken()
                put(name, read(p, ctxt))
            }
        }
}

// Kotlin cannot infer a builder's type from rebuild(); the ones named at the call are erased, so any mapper passes.
private fun <M : ObjectMapper, B : MapperBuilder<M, B>> withOwnJson(mapper: ObjectMapper): ObjectMapper =
    mapper.rebuild<M, B>().addModule(OwnJson).build()

private fun isJsonNumber(text: String): Boolean = runCatching { JsonNumber(text) }.isSuccess

// JSON has no NaN and no infinity; Jackson would write each as a string, which the page takes for text.
private class FiniteNumbers(
    generator: JsonGenerator,
) : JsonGeneratorDelegate(generator, false) {
    override fun writeNumber(v: Double): JsonGenerator =
        if (v.isFinite()) super.writeNumber(v) else throw StreamWriteException(this, "JSON cannot represent $v")

    override fun writeNumber(v: Float): JsonGenerator =
        if (v.isFinite()) super.writeNumber(v) else throw StreamWriteException(this, "JSON cannot represent $v")

    // A Number Jackson has no writer for goes by its own text, as a DoubleAdder's "NaN" does.
    override fun writeNumber(encodedValue: String): JsonGenerator =
        if (isJsonNumber(encodedValue)) {
            super.writeNumber(encodedValue)
        } else {
            throw StreamWriteException(this, "JSON cannot represent $encodedValue")
        }

    // Jackson hands a DoubleArray over whole, past writeNumber.
    override fun writeArray(
        array: DoubleArray,
        offset: Int,
        length: Int,
    ): JsonGenerator {
        writeStartArray(array, length)
        for (i in offset until offset + length) writeNumber(array[i])
        return writeEndArray()
    }
}
