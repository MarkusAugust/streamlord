package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.json.JsonWriter
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonJvmTest {
    @Test
    fun `writes a decimal with the digits it has`() {
        assertEquals("""{"dec":1.10}""", JsonWriter.write(mapOf("dec" to BigDecimal("1.10"))))
    }

    @Test
    fun `refuses a big integer past 2^53 as it refuses a Long`() {
        assertEquals("9007199254740992", JsonWriter.write(BigInteger("9007199254740992")))
        val refused =
            mapOf(
                BigInteger("12345678901234567890") to "12345678901234567890 is past 2^53; the browser reads it as 12345678901234567168.",
                BigDecimal("9007199254740993") to "9007199254740993 is past 2^53; the browser reads it as 9007199254740992.",
                BigInteger("1" + "0".repeat(400)) to "1${"0".repeat(400)} is past 2^53; the browser reads it as Infinity.",
            )
        for ((value, message) in refused) {
            assertEquals("$message Send it as a String.", assertFailsWith<SignalsCodecException> { JsonWriter.write(value) }.message)
        }
    }
}
