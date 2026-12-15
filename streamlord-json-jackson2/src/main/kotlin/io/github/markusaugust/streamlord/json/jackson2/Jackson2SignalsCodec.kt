package io.github.markusaugust.streamlord.json.jackson2

import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import com.fasterxml.jackson.core.JsonGenerationException
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.core.util.JsonGeneratorDelegate
import com.fasterxml.jackson.databind.AnnotationIntrospector
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.deser.std.StdDeserializer
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException
import com.fasterxml.jackson.databind.introspect.Annotated
import com.fasterxml.jackson.databind.introspect.AnnotatedParameter
import com.fasterxml.jackson.databind.introspect.NopAnnotationIntrospector
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.ser.std.StdSerializer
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
import java.io.IOException
import java.io.StringWriter
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.valueParameters
import kotlin.reflect.javaType
import kotlin.reflect.jvm.javaConstructor
import kotlin.reflect.jvm.kotlinFunction

/**
 * A [SignalsCodec] backed by Jackson 2 (`com.fasterxml.jackson`).
 *
 * Hand it the `ObjectMapper` your application already owns so signals obey the same rules as
 * every other JSON in the realm. [default] builds a mapper with every module on the classpath
 * registered, including `jackson-module-kotlin` when present.
 *
 * Five rules hold whatever the mapper says, because the type is what a request may send. A
 * `null` for a primitive, such as `val id: Long`, is refused rather than read as `0`, which is
 * what Jackson 2 and Spring Boot's mapper do by default; this holds when the parameter has a
 * default and when the mapper has the Kotlin module's `NullIsSameAsDefault` on, so declare it
 * `Int?` if the page may send `null`. A `null` inside a Kotlin constructor parameter's
 * `List<Int>`, `Set<Item>`, `Array<String>` or `Map<String, Int>` is refused too, as the Kotlin
 * module's `StrictNullChecks` refuses it, and so is one inside a `List<Int>` or
 * `Map<String, List<Int>>` read whole, at any depth; declare the element `Int?` if it may be
 * `null`. Like `StrictNullChecks`, this ignores a mapper whose default setter info skips `null`
 * in collections; put `@JsonSetter(contentNulls = Nulls.SKIP)` on the parameter instead. A
 * parameter's `List<T>` keeps taking `null`, since what `T` stands for is not known there, and so
 * do a `var` in the class body, a value class holding a list, and a Java class's collections. A
 * Kotlin parameter must be sent unless it has a default or, unlike with kotlinx, takes `null`; a
 * Java creator keeps the mapper's rule. A key the type does not name is ignored, as the other
 * codecs ignore it, where Jackson 2's own default refuses it. And nothing may follow the JSON
 * value.
 *
 * Jackson coerces where kotlinx refuses: `"NaN"` and `"Infinity"` reach a `Double`, so check
 * `isFinite()`, `3.7` reaches an `Int` as `3`, and `5` a `String` as `"5"`. Encoding one throws
 * [SignalsCodecException], as with the other codecs: JSON has no such number.
 *
 * The codec reads through a copy of the mapper, made once, so the mapper you hand it is never
 * changed. A mapper of a subclass that does not override `copy()` cannot be used.
 *
 * A Kotlin class or interface in the type needs `jackson-module-kotlin` on the mapper, even one
 * Jackson could build without it, such as a class with `var` properties. Without the module
 * Jackson reads a Kotlin class past its constructor, puts `null` into a property that cannot hold
 * one and refuses a class without defaults, so decoding throws [SignalsCodecException] instead.
 *
 * ```kotlin
 * @Bean fun streamlord(mapper: ObjectMapper) = Streamlord(codec = Jackson2SignalsCodec(mapper))
 * ```
 */
public class Jackson2SignalsCodec(
    mapper: ObjectMapper,
) : SignalsCodec {
    /*
     * A copy, so the caller's mapper keeps its own rules and its own cache of deserializers: one
     * built with the rule below would otherwise be cached for every other read it makes.
     */
    private val mapper: ObjectMapper =
        mapper.copy().also { copy ->
            copy.registerModule(OwnJson)
            if (hasKotlinModule(copy)) {
                copy.setAnnotationIntrospectors(
                    copy.serializationConfig.annotationIntrospector,
                    AnnotationIntrospector.pair(copy.deserializationConfig.annotationIntrospector, ContentNulls),
                )
            }
        }

    override fun encode(
        value: Any?,
        type: KType,
    ): String =
        try {
            StringWriter().also { out -> FiniteNumbers(mapper.createGenerator(out)).use { mapper.writeValue(it, value) } }.toString()
        } catch (e: IOException) {
            // Jackson's own failures, and what a serializer of the application's own throws.
            throw SignalsCodecException("Could not encode $type as signals", e)
        }

    @OptIn(ExperimentalStdlibApi::class)
    override fun <T : Any> decode(
        json: String,
        type: KType,
    ): T =
        try {
            val kotlin = kotlinClassIn(type)
            if (kotlin != null && !hasKotlinModule(mapper)) throw noKotlinModule(type, kotlin)
            val javaType = mapper.typeFactory.constructType(type.javaType)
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
        } catch (e: JsonProcessingException) {
            throw SignalsDecodeException("Could not decode signals into $type", e)
        }

    public companion object {
        private const val KOTLIN_MODULE = "com.fasterxml.jackson.module.kotlin.KotlinModule"

        /*
         * The module id is recorded only while IGNORE_DUPLICATE_MODULE_REGISTRATIONS is on, its
         * default; the introspector it adds is there either way.
         */
        private fun hasKotlinModule(mapper: ObjectMapper): Boolean =
            KOTLIN_MODULE in mapper.registeredModuleIds ||
                mapper.deserializationConfig.annotationIntrospector
                    .allIntrospectors()
                    .any { it.javaClass.name.startsWith("com.fasterxml.jackson.module.kotlin.") }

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
                "jackson-module-kotlin, without which Jackson reads it past its constructor",
        )

        /** A codec over a fresh mapper with every module on the classpath registered. */
        public fun default(): Jackson2SignalsCodec = Jackson2SignalsCodec(ObjectMapper().findAndRegisterModules())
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
                    provider: SerializerProvider,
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
            JsonToken.VALUE_STRING -> JsonString(p.text)
            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> JsonNumber(p.text)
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

/*
 * The Kotlin module's StrictNullChecks, for a mapper that has it off, as it is by default in
 * Jackson 2: a Kotlin creator parameter whose collection, array or map holds a type that cannot
 * be null fails on a null in it, the way @JsonSetter(contentNulls = FAIL) would. It runs after
 * the mapper's own introspectors, so an annotation on the parameter still decides. Installed only
 * beside the Kotlin module, which brings kotlin-reflect with it.
 */
private object ContentNulls : NopAnnotationIntrospector() {
    private fun readResolve(): Any = ContentNulls

    override fun findSetterInfo(ann: Annotated): JsonSetter.Value {
        val parameter = ann as? AnnotatedParameter ?: return JsonSetter.Value.empty()
        val content =
            when {
                parameter.type.isArrayType || parameter.type.isCollectionLikeType -> 0
                parameter.type.isMapLikeType -> 1
                else -> return JsonSetter.Value.empty()
            }
        val owner = parameter.owner.member
        // A Java parameter's platform type is not marked nullable, yet takes null.
        if (!owner.declaringClass.isAnnotationPresent(Metadata::class.java)) return JsonSetter.Value.empty()
        val function =
            when (owner) {
                is Constructor<*> -> owner.kotlinFunction ?: owner.behindSynthetic()
                is Method -> owner.kotlinFunction
                else -> null
            }
        val item =
            function
                ?.valueParameters
                ?.getOrNull(parameter.index)
                ?.type
                ?.arguments
                ?.getOrNull(content)
                ?.type
        // A type parameter, as in List<T>, is never marked nullable, yet Box<Int?> fills it with one that is.
        val nonNull = item != null && item.classifier !is KTypeParameter && !item.isMarkedNullable
        return if (nonNull) JsonSetter.Value.forContentNulls(Nulls.FAIL) else JsonSetter.Value.empty()
    }
}

/*
 * A constructor that takes a value class is private, and Jackson reads it, while kotlin-reflect
 * knows it only as the synthetic one beside it, which takes a DefaultConstructorMarker last.
 */
private fun Constructor<*>.behindSynthetic(): KFunction<*>? =
    declaringClass.kotlin.constructors.firstOrNull { constructor ->
        val types = constructor.javaConstructor?.parameterTypes ?: return@firstOrNull false
        types.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker" &&
            types.copyOfRange(0, types.size - 1).contentEquals(parameterTypes)
    }

private fun isJsonNumber(text: String): Boolean = runCatching { JsonNumber(text) }.isSuccess

// JSON has no NaN and no infinity; Jackson would write each as a string, which the page takes for text.
private class FiniteNumbers(
    generator: JsonGenerator,
) : JsonGeneratorDelegate(generator, false) {
    override fun writeNumber(v: Double) {
        if (!v.isFinite()) throw JsonGenerationException("JSON cannot represent $v", this)
        super.writeNumber(v)
    }

    override fun writeNumber(v: Float) {
        if (!v.isFinite()) throw JsonGenerationException("JSON cannot represent $v", this)
        super.writeNumber(v)
    }

    // A Number Jackson has no writer for goes by its own text, as a DoubleAdder's "NaN" does.
    override fun writeNumber(encodedValue: String) {
        if (!isJsonNumber(encodedValue)) throw JsonGenerationException("JSON cannot represent $encodedValue", this)
        super.writeNumber(encodedValue)
    }

    // Jackson hands a DoubleArray over whole, past writeNumber.
    override fun writeArray(
        array: DoubleArray,
        offset: Int,
        length: Int,
    ) {
        writeStartArray(array, length)
        for (i in offset until offset + length) writeNumber(array[i])
        writeEndArray()
    }
}
