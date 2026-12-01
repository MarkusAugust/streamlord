package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.domain.ExecuteScript
import io.github.markusaugust.streamlord.core.domain.PatchSignals
import io.github.markusaugust.streamlord.core.domain.SignalsResponse
import io.github.markusaugust.streamlord.core.domain.Wire
import io.github.markusaugust.streamlord.core.json.JsonNumber
import io.github.markusaugust.streamlord.core.json.JsonWriter
import io.github.markusaugust.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What Streamlord writes where the browser runs it. Datastar's client reads signals with
 * JSON.parse and runs anything JSON.parse refuses as JavaScript, and a script element holding
 * `<!--` and then `<script` runs past its own end tag.
 */
class ScriptAndSignalsContextTest {
    @Test
    fun `signals that are not one JSON object are refused`() {
        for (text in listOf("{a: (window.pwned = 1)}", "[1, 2]", "\"x\"", "{\"a\": 1} {}", "{\"a\": 1", "{\"a\": 01}", "")) {
            assertFailsWith<DatastarEventValidationException>(text) { PatchSignals(text) }
            assertFailsWith<DatastarEventValidationException>(text) { SignalsResponse(text) }
        }
        val deep = "{\"a\":" + "[".repeat(5000) + "]".repeat(5000) + "}"
        assertEquals(deep, PatchSignals(deep).signals)
        assertEquals(
            " {\"a\": [1, -2.5e3, true, null, \"\\u00e9\\n\"], \"b\": {}} ",
            PatchSignals(" {\"a\": [1, -2.5e3, true, null, \"\\u00e9\\n\"], \"b\": {}} ").signals,
        )
    }

    // Measured against the 1.0.5 client: JSON.parse takes these, and mergePatch walks them with for-in.
    @Test
    fun `JSON that is no object is refused for what the client makes of it, not as JavaScript`() {
        val said =
            mapOf(
                "[1,2]" to "signals must be one JSON object, not an array: the client patches its items as signals named 0, 1 and on",
                "\"ab\"" to "signals must be one JSON object, not a string: the client patches its characters as signals named 0, 1 and on",
                "1" to "signals must be one JSON object, not a number: the client patches nothing from it",
                "true" to "signals must be one JSON object, not a boolean: the client patches nothing from it",
                " null " to "signals must be one JSON object, not null: the client patches nothing from it",
            )
        for ((text, message) in said) {
            assertEquals(message, assertFailsWith<DatastarEventValidationException>(text) { PatchSignals(text) }.message)
            assertEquals(message, assertFailsWith<DatastarEventValidationException>(text) { SignalsResponse(text) }.message)
        }
        assertEquals(
            "signals must be one JSON object: Datastar's client runs signals that are not JSON as JavaScript",
            assertFailsWith<DatastarEventValidationException> { PatchSignals("[1,") }.message,
        )
    }

    // What a codec's text holds, which Jackson and kotlinx write a Long into as digits.
    @Test
    fun `signals holding an integer past 2^53 are refused`() {
        // A Double a codec writes, 1.0E23 or 9.223372036854776E18, is shown back as written.
        val text =
            """{"a": {"id": -9007199254740993}, "b": "9007199254740993", "c": 9007199254740992, """ +
                """"d": 9.007199254740994e15, "e": 1.0E23, "f": 9.223372036854776E18}"""
        assertEquals(
            "-9007199254740993 is past 2^53; the browser reads it as -9007199254740992. Send it as a String.",
            assertFailsWith<DatastarEventValidationException> { PatchSignals(text) }.message,
        )
        assertFailsWith<DatastarEventValidationException> { SignalsResponse(text) }
        assertEquals(text.replace("-9007199254740993", "1"), PatchSignals(text.replace("-9007199254740993", "1")).signals)
        // Below 2^53 a fraction passes as written, though the browser rounds it.
        for (number in listOf("0.1000000000000000055", "1234567890.1234567890", "-9007199254740991.5")) {
            assertEquals("""{"a":$number}""", PatchSignals("""{"a":$number}""").signals)
        }
        // Spelled with a fraction or an exponent, refused where the browser shows another number back.
        for ((number, read) in listOf(
            "9007199254740993.0" to "9007199254740992",
            "9.007199254740993e15" to "9007199254740992",
            "1e400" to "Infinity",
            "12345678901234567890.5" to "12345678901234567168",
            "-12345678901234567890.5" to "-12345678901234567168",
            "9007199254740993.5" to "9007199254740994",
            "9007199254740992.5" to "9007199254740992",
            "123456789012345678901234567890e-10" to "12345678901234567168",
        )) {
            assertEquals(
                "$number is past 2^53; the browser reads it as $read. Send it as a String.",
                assertFailsWith<DatastarEventValidationException>(number) { PatchSignals("""{"a":$number}""") }.message,
            )
        }
    }

    // Measured against the 1.0.5 store: __proto__ throws midway through a batch it never closes,
    // constructor with an object under it reaches Object.prototype, and a dotted key is one key
    // that $a.b does not reach and a request drops.
    @Test
    fun `signals holding a key the client cannot hold are refused`() {
        val escapedProto = "{\"__pro" + "\\" + "u0074o__\": {}}"
        val escapedDot = "{\"a" + "\\" + "u002eb\": 1}"
        val refused =
            listOf(
                "{\"__proto__\": {\"x\": 1}}",
                "{\"__proto__\": 1}",
                "{\"constructor\": {\"prototype\": {\"x\": 1}}}",
                "{\"toString\": {\"name\": 1}}",
                "{\"a\": [{\"b\": {\"valueOf\": {}}}]}",
                "{\"a.b\": 1}",
                "{\"a\": {\"b.c\": 1}}",
                escapedProto,
                escapedDot,
            )
        for (text in refused) {
            assertFailsWith<DatastarEventValidationException>(text) { PatchSignals(text) }
            assertFailsWith<DatastarEventValidationException>(text) { SignalsResponse(text) }
        }
        // A plain value or an array under a name every object has is held as the client holds it.
        val fine =
            "{\"constructor\": 1, \"team\": {\"constructor\": \"Ferrari\"}, " +
                "\"toString\": [{}], \"valueOf\": 2, \"prototype\": {\"x\": 1}}"
        assertEquals(fine, PatchSignals(fine).signals)
        // Text that is not JSON is told so, before any of its keys.
        val broken = assertFailsWith<DatastarEventValidationException> { PatchSignals("{\"a.b\": {\"constructor\": {}}") }
        assertTrue("one JSON object" in broken.message.orEmpty(), broken.message)
    }

    // Each key is read once. Read in proportion to the rest of the text, 200 000 keys took nine
    // seconds; read once, ten milliseconds.
    @Test
    fun `checking the keys takes time in proportion to the text`() {
        val keys = { n: Int -> (1..n).joinToString(",", "{", "}") { "\"k$it\":\"${"x".repeat(200)}\"" } }
        assertGrowsLinearly("checking the keys", 150, keys) { text -> assertEquals(text, PatchSignals(text).signals) }
    }

    @Test
    fun `a JsonNumber holds a JSON number`() {
        for (text in listOf("(window.pwned = 1)", "1e", "01", "+1", ".5", "NaN", "Infinity", "1_000", "")) {
            assertFailsWith<SignalsCodecException>(text) { JsonNumber(text) }
        }
        for (text in listOf("0", "-0", "12", "-1.5", "1e400", "2E-3")) assertEquals(text, JsonNumber(text).text)
    }

    @Test
    fun `a JSON string never opens a script comment`() {
        val written = JsonWriter.writeString("/search?q=<!--<script>")
        assertFalse("<!" in written, written)
        assertEquals("\"/search?q=\\u003c!--<script>\"", written)
    }

    @Test
    fun `a script body neither ends early nor runs past its end`() {
        assertEquals("a = '<\\/script>'", Wire.escapeScriptBody("a = '</script>'"))
        assertEquals("a = '<\\/SCRIPT>'", Wire.escapeScriptBody("a = '</SCRIPT>'"))
        for (tag in listOf("body", "head", "html")) {
            assertFalse("</$tag" in Wire.escapeScriptBody("a = '</$tag>'"), tag)
        }
        val commented = Wire.escapeScriptBody("a = '<!--<script>'; b = '</script>'")
        assertFalse(Regex("<script[\\s/>]", RegexOption.IGNORE_CASE).containsMatchIn(commented.substringAfter("<!--")), commented)
        assertEquals("a = '<!--<\\x53CRIPT>'", Wire.escapeScriptBody("a = '<!--<SCRIPT>'"))
        // Without <!--, a <script inside a string is harmless and stays as written.
        assertEquals("a = '<script>'", Wire.escapeScriptBody("a = '<script>'"))
        assertTrue(
            "<\\/body>" in
                ExecuteScript("x = '</body>'").let {
                    io.github.markusaugust.streamlord.core.protocol.SseEncoder
                        .encode(it)
                },
        )
    }

    /**
     * Each escape is one JavaScript reads back as the text that was written: `'<\/SCRIPT>'` is
     * `</SCRIPT>`, `'<\x53CRIPT>'` is `<SCRIPT>`. The client's test for a whole document is
     * `/<\/body>/` without the `i` flag (patchElements.ts), so `</BODY>` needs no escape and
     * keeps its letters.
     */
    @Test
    fun `an escape keeps the letters the script was written with`() {
        fun readBack(escaped: String) =
            escaped
                .replace("\\/", "/")
                .replace(Regex("\\\\x([0-9a-fA-F]{2})")) {
                    it.groupValues[1]
                        .toInt(16)
                        .toChar()
                        .toString()
                }
        for (literal in listOf("</SCRIPT>", "</Script>", "<!--<SCRIPT>", "<!--<Script>", "</BODY>", "</Head>")) {
            assertEquals(literal, readBack(Wire.escapeScriptBody(literal)), literal)
        }
        assertEquals("x = '</BODY>'", Wire.escapeScriptBody("x = '</BODY>'"))
    }
}
