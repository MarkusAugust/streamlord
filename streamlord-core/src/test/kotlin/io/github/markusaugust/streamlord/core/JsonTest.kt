package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.json.JsonArray
import io.github.markusaugust.streamlord.core.json.JsonBoolean
import io.github.markusaugust.streamlord.core.json.JsonNull
import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonObject
import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.core.json.JsonString
import io.github.markusaugust.streamlord.core.json.JsonWriter
import io.github.markusaugust.streamlord.core.json.toPrettyJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class JsonTest {
    @Test
    fun `parses the shapes signals take`() {
        val obj =
            JsonParser.parseObject(
                """{"search":"ash","count":3,"ratio":0.5,"big":12345678901234,"on":true,"gone":null,
               "user":{"name":"Gorvek","tags":["a","b"]},"esc":"q\"\\\/\n\u00e6\ud83d\ude00"}""",
            )
        assertEquals("ash", obj.string("search"))
        assertEquals(3, obj.int("count"))
        assertEquals(0.5, obj.double("ratio"))
        assertEquals(12345678901234L, obj.long("big"))
        assertNull(obj.int("big"))
        assertEquals(true, obj.boolean("on"))
        assertEquals(JsonNull, obj["gone"])
        assertNull(obj.string("gone"))
        assertEquals("Gorvek", obj.obj("user")?.string("name"))
        assertEquals(listOf("a", "b"), obj.obj("user")?.array("tags")?.strings())
        assertEquals(JsonString("Gorvek"), obj.path("user", "name"))
        assertNull(obj.path("user", "missing", "deeper"))
        assertEquals("q\"\\/\n\u00e6\uD83D\uDE00", obj.string("esc"))
        assertNull(obj.string("count"))
    }

    @Test
    fun `parses scalars and whitespace`() {
        assertEquals(JsonNumber("-1.5e3"), JsonParser.parse(" -1.5e3 "))
        assertEquals(JsonBoolean.FALSE, JsonParser.parse("false"))
        assertEquals(JsonArray(emptyList()), JsonParser.parse("[ ]"))
        assertEquals(JsonObject.EMPTY, JsonParser.parse("{ }"))
    }

    @Test
    fun `rejects what the standard rejects`() {
        listOf(
            "{'a':1}",
            "{a:1}",
            "[1,]",
            "{\"a\":1,}",
            "01",
            "1.",
            ".5",
            "NaN",
            "[1] x",
            "\"unterminated",
            "\"tab\tinside\"",
            "{\"a\":1}}",
            "",
            "tru",
            "[1 2]",
            "\"\\x41\"",
            "\"\\u12\"",
        ).forEach { bad ->
            assertFailsWith<JsonParseException>("should reject: $bad") { JsonParser.parse(bad) }
        }
        assertFailsWith<JsonParseException> { JsonParser.parseObject("[1]") }
    }

    @Test
    fun `nesting depth is capped`() {
        val deep = "[".repeat(100) + "]".repeat(100)
        assertFailsWith<JsonParseException> { JsonParser.parse(deep) }
        JsonParser.parse(deep, maxDepth = 100)
    }

    @Test
    fun `last duplicate key wins as in JSON parse`() {
        assertEquals(2, JsonParser.parseObject("""{"a":1,"a":2}""").int("a"))
    }

    @Test
    fun `writes plain kotlin values`() {
        val json =
            JsonWriter.write(
                linkedMapOf(
                    "s" to "x",
                    "i" to 1,
                    "l" to 2L,
                    "d" to 1.5,
                    "b" to true,
                    "n" to null,
                    "list" to listOf(1, "two"),
                    "arr" to intArrayOf(3),
                    "map" to mapOf("k" to "v"),
                    "enum" to RegexOption.MULTILINE,
                    "c" to 'c',
                ),
            )
        assertEquals(
            """{"s":"x","i":1,"l":2,"d":1.5,"b":true,"n":null,"list":[1,"two"],"arr":[3],"map":{"k":"v"},"enum":"MULTILINE","c":"c"}""",
            json,
        )
    }

    @Test
    fun `writes an array of any primitive type as a list`() {
        val json =
            JsonWriter.write(
                linkedMapOf("f" to floatArrayOf(0.5f), "s" to shortArrayOf(1), "b" to byteArrayOf(2), "c" to charArrayOf('a')),
            )
        assertEquals("""{"f":[0.5],"s":[1],"b":[2],"c":["a"]}""", json)
    }

    @Test
    fun `escapes for JSON and for JavaScript contexts`() {
        assertEquals(""""a\"b\\c\nd\u0001e\u2028f<\/script>"""", JsonWriter.writeString("a\"b\\c\nd\u0001e\u2028f</script>"))
        assertEquals("\"http://x/y\"", JsonWriter.writeString("http://x/y"))
    }

    // Only the escaped backslashes change; the escaped quote after them stays one.
    @Test
    fun `an expression writes every backslash as u005c`() {
        val value = mapOf("a" to "C:\\", "b" to "\\\"x\\\\", "c" to "\n")
        val expression = JsonWriter.writeExpression(value)
        assertEquals("{\"a\":\"C:\\u005c\",\"b\":\"\\u005c\\\"x\\u005c\\u005c\",\"c\":\"\\n\"}", expression)
        assertEquals(JsonParser.parse(JsonWriter.write(value)), JsonParser.parse(expression))
    }

    @Test
    fun `round trips through the value tree`() {
        val text = """{"a":[1,2.5,"s",null,true,{"b":{}}],"c":-0.0,"d":1e10}"""
        assertEquals(text, JsonParser.parse(text).toJson())
    }

    @Test
    fun `refuses arbitrary objects and non-finite numbers`() {
        class Sorcerer(
            val name: String,
        )
        assertFailsWith<SignalsCodecException> { JsonWriter.write(Sorcerer("x")) }
        assertFailsWith<SignalsCodecException> { JsonWriter.write(Double.NaN) }
    }

    // As node's JSON.parse reads them: 2^53 + 1 comes back as 2^53, which is itself exact.
    @Test
    fun `refuses an integer past 2^53, which the browser reads as another`() {
        assertEquals("[9007199254740992,-9007199254740992]", JsonWriter.write(listOf(9007199254740992L, -9007199254740992L)))
        val refused =
            mapOf(
                9007199254740993L to "9007199254740993 is past 2^53; the browser reads it as 9007199254740992. Send it as a String.",
                -9007199254740993L to "-9007199254740993 is past 2^53; the browser reads it as -9007199254740992. Send it as a String.",
                Long.MAX_VALUE to "9223372036854775807 is past 2^53; the browser reads it as 9223372036854775808. Send it as a String.",
                9007199254740994L to
                    "9007199254740994 is past 2^53, where the browser holds only some integers exactly. Send it as a String.",
            )
        for ((value, message) in refused) {
            assertEquals(message, assertFailsWith<SignalsCodecException>("$value") { JsonWriter.write(mapOf("id" to value)) }.message)
        }
        // A ULong is no Number, and the writer holds none.
        assertFailsWith<SignalsCodecException> { JsonWriter.write(ULong.MAX_VALUE) }
        // A Double is what the browser reads already.
        val read = JsonParser.parse(JsonWriter.write(9007199254740994.0))
        assertEquals(9007199254740994.0, (read as JsonNumber).toDouble())
    }

    // dataSignals writes a JsonValue as it stands, so a number parsed or built past 2^53 is refused there.
    @Test
    fun `an expression refuses a JSON number past 2^53, as the signals of a patch do`() {
        val parsed = JsonParser.parse("""{"id":9007199254740993}""")
        assertEquals(
            "9007199254740993 is past 2^53; the browser reads it as 9007199254740992. Send it as a String.",
            assertFailsWith<SignalsCodecException> { JsonWriter.writeExpression(parsed) }.message,
        )
        val past = listOf("9007199254740993.0", "9007199254740993.5", "-12345678901234567890.5", "123456789012345678901234567890e-10")
        for (number in past) {
            assertFailsWith<SignalsCodecException>(number) { JsonWriter.writeExpression(listOf(JsonNumber(number))) }
        }
        val below = "[0.1000000000000000055,1234567890.1234567890]"
        assertEquals(below, JsonWriter.writeExpression(JsonParser.parse(below)))
        assertEquals("""{"id":9007199254740993}""", JsonWriter.write(parsed))
        assertEquals("[1e300]", JsonWriter.writeExpression(listOf(JsonNumber("1e300"))))
    }

    /** The class is named alike on every platform, a local one too, where the JVM has no qualified name. */
    @Test
    fun `the refusal names the class it cannot hold by its simple name`() {
        class Sorcerer(
            val name: String,
        )
        val instead = "Use a Map, or configure a SignalsCodec adapter (streamlord-json-kotlinx or streamlord-json-jackson)."
        assertEquals(
            "JSON cannot hold Sorcerer. $instead",
            assertFailsWith<SignalsCodecException> { JsonWriter.write(Sorcerer("x")) }.message,
        )
        assertEquals("JSON cannot hold Pair. $instead", assertFailsWith<SignalsCodecException> { JsonWriter.write(1 to 2) }.message)
    }

    @Test
    fun `cycles are cut off by the depth limit`() {
        val cyclic = mutableListOf<Any?>()
        cyclic.add(cyclic)
        assertFailsWith<SignalsCodecException> { JsonWriter.write(cyclic) }
    }

    @Test
    fun `toKotlin yields plain collections`() {
        val k = JsonParser.parseObject("""{"a":1,"b":[true,null],"c":{"d":"e"},"f":1.5}""").toKotlin()
        assertEquals(mapOf("a" to 1L, "b" to listOf(true, null), "c" to mapOf("d" to "e"), "f" to 1.5), k)
    }

    @Test
    fun `toPrettyJson indents two spaces a level and writes an empty object or array as compact`() {
        val v = JsonParser.parseObject("""{"a":1,"b":[true,null],"c":{},"d":[],"e":{"f":"g"}}""")
        val expected =
            listOf(
                "{",
                "  \"a\": 1,",
                "  \"b\": [",
                "    true,",
                "    null",
                "  ],",
                "  \"c\": {},",
                "  \"d\": [],",
                "  \"e\": {",
                "    \"f\": \"g\"",
                "  }",
                "}",
            ).joinToString("\n")
        assertEquals(expected, v.toPrettyJson())
        assertEquals("\"x\"", JsonString("x").toPrettyJson())
    }
}
