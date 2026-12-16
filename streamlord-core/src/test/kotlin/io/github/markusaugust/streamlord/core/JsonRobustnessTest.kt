package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.core.json.JsonValue
import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Hostile input for the built-in parser. The only acceptable outcomes are a [JsonValue] or a
 * [JsonParseException]; anything else (stack overflow, other exceptions, runaway time) is a wound.
 */
class JsonRobustnessTest {
    @Test
    fun `random garbage never escapes as anything but JsonParseException`() {
        val random = Random(1337)
        val alphabet = "{}[]\":,\\/ \n\t0123456789.-+eEtrufalsn\u0000\u2028ø😀"
        repeat(20_000) {
            val text = buildString { repeat(random.nextInt(0, 40)) { append(alphabet[random.nextInt(alphabet.length)]) } }
            try {
                JsonParser.parse(text)
            } catch (_: JsonParseException) {
                // expected
            }
        }
    }

    @Test
    fun `mutated valid documents never escape as anything but JsonParseException`() {
        val random = Random(42)
        val seed = """{"user":{"name":"Gorvek","tags":["a","b",{"x":null}],"n":-12.5e3,"ok":true},"list":[1,2,3],"s":"\u00e6\n"}"""
        repeat(20_000) {
            val chars = seed.toCharArray()
            repeat(random.nextInt(1, 4)) {
                chars[random.nextInt(chars.size)] = "{}[]\":,\\0e- \u0000".random(random)
            }
            try {
                JsonParser.parse(chars.concatToString())
            } catch (_: JsonParseException) {
                // expected
            }
        }
    }

    @Test
    fun `deep nesting is refused long before the stack ends`() {
        for (open in listOf("[", "{\"a\":")) {
            val close = if (open == "[") "]" else "}"
            val deep = open.repeat(100_000) + close.repeat(100_000)
            assertFailsWith<JsonParseException> { JsonParser.parse(deep) }
        }
    }

    @Test
    fun `one mebibyte parses in linear time`() {
        assertGrowsLinearly("parsing an object of many keys", 16_000, ::manyKeys) { text ->
            assertTrue((JsonParser.parse(text) as JsonObject).size > text.length / 100)
        }
    }

    private fun manyKeys(length: Int) =
        buildString {
            append('{')
            var i = 0
            while (this.length < length - 120) {
                if (i > 0) append(',')
                append("\"k$i\":\"${"v".repeat(50)}\"")
                i++
            }
            // The last value takes what is left, so each length from ten on gives a text of its own.
            if (i > 0) append(',')
            append("\"k$i\":\"")
            append("v".repeat(maxOf(0, length - this.length - 2)))
            append("\"}")
        }

    @Test
    fun `pathological numbers do not throw from accessors`() {
        val obj = JsonParser.parseObject("""{"a":1e2147483648,"b":1e999999999,"c":-0,"d":123456789012345678901234567890,"e":1E400}""")
        assertNull(obj.int("a"))
        assertNull(obj.long("a"))
        assertEquals(Double.POSITIVE_INFINITY, obj.double("a"))
        assertNull(obj.long("b"))
        assertEquals(0L, obj.long("c"))
        assertNull(obj.long("d"))
        assertEquals(Double.POSITIVE_INFINITY, obj.double("e"))
        assertNull(JsonNumber("1e99999999999").toLongOrNull())
        // A whole number however written is a Long, on the JVM and in JavaScript alike.
        assertEquals(1000L, JsonNumber("1e3").toKotlin())
        assertEquals(1L, JsonNumber("1.0").toKotlin())
        // An exponent no decimal can carry has no whole number, even under a zero.
        assertNull(JsonNumber("0e99999999999").toLongOrNull())
        assertNull(JsonNumber("0e-99999999999").toLongOrNull())
        assertNull(JsonNumber("0.0e-2147483647").toLongOrNull())
        assertEquals(0L, JsonNumber("0e2147483647").toLongOrNull())
        assertEquals(0L, JsonNumber("0e2147483648").toLongOrNull())
        assertEquals(0L, JsonNumber("0.00e-5").toLongOrNull())
        assertEquals(100L, JsonNumber("1e2").toLongOrNull())
        obj.toKotlin()
    }

    @Test
    fun `long strings and unicode escapes are handled`() {
        val s = "\"" + "\\u0041".repeat(200_000) + "\""
        assertEquals("A".repeat(200_000), (JsonParser.parse(s) as io.github.markusaugust.streamlord.core.json.JsonString).value)
        assertFailsWith<JsonParseException> { JsonParser.parse("\"\\uD83D\"".dropLast(1)) }
    }
}
