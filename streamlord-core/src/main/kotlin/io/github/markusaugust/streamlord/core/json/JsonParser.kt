package io.github.markusaugust.streamlord.core.json

import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.JsonParseException

/**
 * A strict RFC 8259 parser with no dependencies and no mercy.
 *
 * It exists so that reading signals never requires a JSON library. It rejects everything the
 * standard rejects (trailing commas, comments, single quotes, leading zeros, unescaped control
 * characters, `NaN`) and additionally caps nesting depth so hostile input cannot blow the stack.
 */
@InternalStreamlordApi
public object JsonParser {
    /** Nesting deeper than this is treated as an attack, not as data. */
    public const val DEFAULT_MAX_DEPTH: Int = 64

    /**
     * A number written with more characters than this is refused. RFC 8259 lets a parser set
     * limits on range and precision, and this one has to: turning a million digits into a
     * `BigDecimal` takes tens of seconds, and a million digits fit inside the default signal
     * size limit. No honest signal comes near it.
     */
    public const val MAX_NUMBER_LENGTH: Int = 1000

    /** Parse any JSON value. */
    public fun parse(
        text: String,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): JsonValue = Cursor(text, maxDepth).parseDocument()

    /** Parse text that must be a JSON object, as signals always are. */
    public fun parseObject(
        text: String,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): JsonObject = parse(text, maxDepth) as? JsonObject ?: throw JsonParseException("Expected a JSON object", 0)

    /**
     * Text that must be a JavaScript object literal of plain values, as a `data-signals` value is
     * written: JSON, and also a key that is a name, a string in single quotes and a comma before a
     * closing bracket. Anything that would be computed, a call, an operator, `undefined`, is refused.
     */
    internal fun parseObjectLiteral(text: String): JsonObject =
        Cursor(text, DEFAULT_MAX_DEPTH, javascript = true).parseDocument() as? JsonObject
            ?: throw JsonParseException("Expected an object", 0)

    /**
     * Whether [text] opens objects and arrays more than [maxDepth] deep, counted as [parse] counts
     * them and with strings skipped. It reads the text once and builds nothing, so a codec that
     * recurses can be spared input that would blow its stack. Text that is not JSON is the
     * parser's to refuse.
     */
    internal fun nestsDeeperThan(
        text: String,
        maxDepth: Int,
    ): Boolean {
        var depth = 0
        var inString = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                when (c) {
                    '\\' -> i++
                    '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> if (++depth > maxDepth) return true
                    '}', ']' -> depth--
                }
            }
            i++
        }
        return false
    }

    private class Cursor(
        private val s: String,
        private val maxDepth: Int,
        private val javascript: Boolean = false,
    ) {
        private var i = 0

        fun parseDocument(): JsonValue {
            skipWhitespace()
            val value = parseValue(0)
            skipWhitespace()
            if (i != s.length) fail("Unexpected trailing content")
            return value
        }

        private fun parseValue(depth: Int): JsonValue {
            if (i >= s.length) fail("Unexpected end of input")
            return when (val c = s[i]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> JsonString(parseString())
                '\'' -> if (javascript) JsonString(parseString()) else fail("Unexpected character '$c'")
                't' -> literal("true", JsonBoolean.TRUE)
                'f' -> literal("false", JsonBoolean.FALSE)
                'n' -> literal("null", JsonNull)
                '-', in '0'..'9' -> parseNumber()
                else -> fail("Unexpected character '$c'")
            }
        }

        private fun parseObject(depth: Int): JsonObject {
            if (depth > maxDepth) fail("Nesting deeper than $maxDepth levels", limit = true)
            expect('{')
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                i++
                return JsonObject(fields)
            }
            while (true) {
                skipWhitespace()
                if (javascript && peek() == '}') {
                    i++
                    return JsonObject(fields)
                }
                val key =
                    when {
                        peek() == '"' -> parseString()
                        javascript && peek() == '\'' -> parseString()
                        javascript && peek()?.startsName() == true -> name()
                        else -> fail("Expected a string key")
                    }
                skipWhitespace()
                expect(':')
                skipWhitespace()
                fields[key] = parseValue(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        i++
                    }

                    '}' -> {
                        i++
                        return JsonObject(fields)
                    }

                    else -> {
                        fail("Expected ',' or '}'")
                    }
                }
            }
        }

        private fun parseArray(depth: Int): JsonArray {
            if (depth > maxDepth) fail("Nesting deeper than $maxDepth levels", limit = true)
            expect('[')
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                i++
                return JsonArray(items)
            }
            while (true) {
                skipWhitespace()
                if (javascript && peek() == ']') {
                    i++
                    return JsonArray(items)
                }
                items += parseValue(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        i++
                    }

                    ']' -> {
                        i++
                        return JsonArray(items)
                    }

                    else -> {
                        fail("Expected ',' or ']'")
                    }
                }
            }
        }

        private fun parseString(): String {
            val quote = s[i++]
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("Unterminated string")
                val c = s[i++]
                when {
                    c == quote -> return sb.toString()
                    c == '\\' -> sb.append(parseEscape())
                    c < ' ' -> fail("Unescaped control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun parseEscape(): Char {
            if (i >= s.length) fail("Unterminated escape sequence")
            return when (val c = s[i++]) {
                '"' -> '"'
                '\'' -> if (javascript) '\'' else fail("Invalid escape '\\$c'")
                '\\' -> '\\'
                '/' -> '/'
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> parseUnicodeEscape()
                else -> fail("Invalid escape '\\$c'")
            }
        }

        private fun parseUnicodeEscape(): Char {
            if (i + 4 > s.length) fail("Truncated unicode escape")
            var code = 0
            repeat(4) {
                // Character.digit also accepts the digits of other scripts, which RFC 8259 does not.
                val c = s[i++]
                val d = if (c < '\u0080') c.digitToIntOrNull(16) ?: -1 else -1
                if (d < 0) fail("Invalid hex digit in unicode escape")
                code = (code shl 4) or d
            }
            return code.toChar()
        }

        private fun parseNumber(): JsonNumber {
            val start = i
            if (peek() == '-') i++
            when (peek()) {
                '0' -> i++
                in '1'..'9' -> while (peek()?.isAsciiDigit() == true) i++
                else -> fail("Invalid number")
            }
            if (peek() == '.') {
                i++
                if (peek()?.isAsciiDigit() != true) fail("Invalid number: digit expected after '.'")
                while (peek()?.isAsciiDigit() == true) i++
            }
            if (peek() == 'e' || peek() == 'E') {
                i++
                if (peek() == '+' || peek() == '-') i++
                if (peek()?.isAsciiDigit() != true) fail("Invalid number: digit expected in exponent")
                while (peek()?.isAsciiDigit() == true) i++
            }
            if (i - start > MAX_NUMBER_LENGTH) {
                i = start
                fail("Number longer than $MAX_NUMBER_LENGTH characters", limit = true)
            }
            return JsonNumber(s.substring(start, i))
        }

        private fun literal(
            word: String,
            value: JsonValue,
        ): JsonValue {
            if (!s.startsWith(word, i)) fail("Invalid literal")
            i += word.length
            return value
        }

        private fun skipWhitespace() {
            while (i < s.length) {
                when (s[i]) {
                    ' ', '\t', '\n', '\r' -> i++
                    else -> return
                }
            }
        }

        private fun peek(): Char? = if (i < s.length) s[i] else null

        private fun expect(c: Char) {
            if (peek() != c) fail("Expected '$c'")
            i++
        }

        private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

        private fun Char.startsName(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this == '_' || this == '$'

        // A key written as a name, as JavaScript reads one: ASCII alone, which is all signals are named with.
        private fun name(): String {
            val start = i
            while (peek()?.let { it.startsName() || it.isAsciiDigit() } == true) i++
            return s.substring(start, i)
        }

        private fun fail(
            message: String,
            limit: Boolean = false,
        ): Nothing = throw JsonParseException(message, i, limit)
    }
}
