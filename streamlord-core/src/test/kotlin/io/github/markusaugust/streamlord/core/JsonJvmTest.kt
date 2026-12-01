package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.json.JsonWriter
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.DoubleAdder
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
        // Below 2^53 a fraction passes as written.
        val below = listOf(BigDecimal("0.1000000000000000055"), BigDecimal("1234567890.1234567890"))
        assertEquals("[0.1000000000000000055,1234567890.1234567890]", JsonWriter.write(below))
        assertEquals("[5,2.5]", JsonWriter.write(listOf(AtomicInteger(5), DoubleAdder().apply { add(2.5) })))
        // A DoubleAdder is a Double: past 2^53 it passes as the Double does.
        val adder = DoubleAdder().apply { add(9007199254740994.0) }
        assertEquals(JsonWriter.write(9007199254740994.0), JsonWriter.write(adder))
        val refused =
            mapOf<Number, String>(
                BigInteger("12345678901234567890") to "12345678901234567890 is past 2^53; the browser reads it as 12345678901234567168.",
                BigDecimal("9007199254740993") to "9007199254740993 is past 2^53; the browser reads it as 9007199254740992.",
                BigInteger("1" + "0".repeat(400)) to "1${"0".repeat(400)} is past 2^53; the browser reads it as Infinity.",
                BigDecimal("9007199254740993.0") to "9007199254740993.0 is past 2^53; the browser reads it as 9007199254740992.",
                BigDecimal("9007199254740994.0") to "9007199254740994.0 is past 2^53, where the browser holds only some integers exactly.",
                BigDecimal("1E+200") to "1E+200 is past 2^53; the browser reads it as ${BigDecimal(1e200).toPlainString()}.",
                BigDecimal("1.5E+150") to "1.5E+150 is past 2^53; the browser reads it as ${BigDecimal(1.5e150).toPlainString()}.",
                BigDecimal("12345678901234567890.5") to
                    "12345678901234567890.5 is past 2^53; the browser reads it as 12345678901234567168.",
                BigDecimal("9007199254740993.5") to "9007199254740993.5 is past 2^53; the browser reads it as 9007199254740994.",
                AtomicLong(9007199254740993) to "9007199254740993 is past 2^53; the browser reads it as 9007199254740992.",
            )
        for ((value, message) in refused) {
            assertEquals(
                "$message Send it as a String.",
                assertFailsWith<SignalsCodecException>("$value") { JsonWriter.write(value) }.message,
            )
        }
    }
}
