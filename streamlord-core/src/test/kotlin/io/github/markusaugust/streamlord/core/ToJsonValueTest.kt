package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonWriter
import io.github.markusaugust.streamlord.core.port.driven.BuiltInSignalsCodec
import io.github.markusaugust.streamlord.core.port.driven.SignalsCodec
import io.github.markusaugust.streamlord.core.port.driven.toJsonValue
import kotlin.reflect.KType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ToJsonValueTest {
    data class Form(
        val email: String = "",
    )

    @Test
    fun `the value comes back as the codec wrote it`() {
        val json = BuiltInSignalsCodec.toJsonValue(mapOf("first-name" to "", "big" to java.math.BigDecimal("0.10000000000000000555")))
        assertIs<JsonObject>(json)
        assertEquals(setOf("first-name", "big"), json.keys)
        assertEquals(JsonNumber("0.10000000000000000555"), json["big"])
    }

    // Jackson and kotlinx write a Long themselves, as digits; dataSignals refuses it as it writes it.
    @Test
    fun `an integer past 2^53 a codec writes is refused`() {
        val codec =
            object : SignalsCodec by BuiltInSignalsCodec {
                override fun encode(
                    value: Any?,
                    type: KType,
                ) = """{"ids":[9007199254740992,9007199254740993]}"""
            }
        assertEquals(
            "9007199254740993 is past 2^53; the browser reads it as 9007199254740992. Send it as a String.",
            assertFailsWith<SignalsCodecException> { JsonWriter.writeExpression(codec.toJsonValue(Form())) }.message,
        )
    }

    @Test
    fun `the built-in codec still refuses a data class`() {
        assertFailsWith<SignalsCodecException> { BuiltInSignalsCodec.toJsonValue(Form()) }
    }
}
