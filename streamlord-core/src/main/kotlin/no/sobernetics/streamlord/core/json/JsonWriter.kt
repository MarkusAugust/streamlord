package no.sobernetics.streamlord.core.json

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.SignalsCodecException
import no.sobernetics.streamlord.core.bigNumberText
import no.sobernetics.streamlord.core.client.hex

/**
 * Writes plain Kotlin values as compact JSON, with no dependencies.
 *
 * Understands `null`, `Boolean`, `Number`, `String`, `Char`, `Enum` (by name), `Map` (keys via
 * `toString`), `Iterable`, `Sequence`, arrays and [JsonValue]. It does **not** reflect over data
 * classes; that is what the codec adapters (`streamlord-json-kotlinx`, `streamlord-json-jackson`)
 * are for. Attempting it raises [SignalsCodecException] with a clear message rather than a
 * silent `toString()`.
 *
 * The output is safe to embed in a JavaScript context: U+2028, U+2029, `</` and `<!` are
 * escaped, which matters because a script runs it as JavaScript, and a string inside a
 * `<script>` that holds `<!--` and then `<script` keeps the element open. Datastar's client reads
 * `data-signals` as an expression, not as JSON: write it with the DSL's `dataSignals`.
 */
public object JsonWriter {
    /**
     * How deep [write] nests objects and arrays unless told otherwise: 64. A limit, and no `const`, so a
     * release that changes it reaches the code built against it.
     */
    public val DEFAULT_MAX_DEPTH: Int = 64

    /**
     * How a value is spelled, for a writer that walks values as this one does, with its guards,
     * and writes them another way: `JsLiteral` in streamlord-kotlinx-html writes JavaScript literals.
     */
    @InternalStreamlordApi
    public interface Style {
        /** What the output is called in an error, `JSON`. */
        public val name: String

        /** What to do instead, in the error for a value it cannot hold. */
        public val instead: String

        /** Between two members or elements, `,`. */
        public val comma: String

        /** Between a key and its value, `:`. */
        public val colon: String

        /** A string value. */
        public fun appendString(
            sb: StringBuilder,
            s: String,
        )

        /** The key of a member. */
        public fun appendKey(
            sb: StringBuilder,
            key: String,
        )
    }

    private object Json : Style {
        override val name = "JSON"
        override val instead = "Use a Map, or configure a SignalsCodec adapter (streamlord-json-kotlinx or streamlord-json-jackson)."
        override val comma = ","
        override val colon = ":"

        override fun appendString(
            sb: StringBuilder,
            s: String,
        ) = JsonWriter.appendString(sb, s)

        override fun appendKey(
            sb: StringBuilder,
            key: String,
        ) = JsonWriter.appendString(sb, key)
    }

    /**
     * Encode [value] as JSON text. A number past 2^53 throws [SignalsCodecException], as the browser may
     * read it as another, but a `Double`, a `Float` or a `DoubleAdder` passes; a [JsonNumber] is written as it is.
     */
    public fun write(
        value: Any?,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): String = StringBuilder().also { Walk(it, Json, maxDepth, numbersAsWritten = true).value(value, 0) }.toString()

    /** [value] spelled in [style], walked and refused as [write] does, and a [JsonNumber] the browser may read as another too. */
    @InternalStreamlordApi
    public fun write(
        value: Any?,
        style: Style,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): String = StringBuilder().also { Walk(it, style, maxDepth, numbersAsWritten = false).value(value, 0) }.toString()

    /**
     * [write], for JSON that Datastar's client reads as an expression, such as the value of
     * `data-signals`: `\` is written as `\u005c`. The client cuts an expression into statements
     * at each `;` outside a string and reads a quote after a `\` as escaped, so `{"a": "C:\\", "b":
     * ";"}` would be cut inside the second value and lose every signal in it.
     */
    @InternalStreamlordApi
    public fun writeExpression(
        value: Any?,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): String =
        // Every `\` in the output begins an escape, and the pairs are read from the left, so this
        // replaces exactly the escaped backslashes.
        write(value, Json, maxDepth).replace("\\\\", "\\u005c")

    /** Encode a JSON string literal, quotes included. Also a valid JavaScript string literal. */
    public fun writeString(value: String): String = StringBuilder(value.length + 2).also { appendString(it, value) }.toString()

    /** [numbersAsWritten]: a [JsonNumber] past 2^53 is written, as a store the editors show and save holds it. */
    private class Walk(
        val sb: StringBuilder,
        val style: Style,
        val maxDepth: Int,
        val numbersAsWritten: Boolean,
    ) {
        fun value(
            value: Any?,
            depth: Int,
        ) {
            if (depth >= maxDepth && isContainer(value)) {
                throw SignalsCodecException("${style.name} nests deeper than $maxDepth levels (cyclic structure?)")
            }
            when (value) {
                null, JsonNull -> sb.append("null")
                is JsonValue -> jsonValue(value, depth)
                is Boolean -> sb.append(value)
                is String -> style.appendString(sb, value)
                is Char -> style.appendString(sb, value.toString())
                is Number -> appendNumber(sb, value)
                is Enum<*> -> style.appendString(sb, value.name)
                is Map<*, *> -> map(value, depth)
                else -> all(elements(value) ?: cannotHold(value), depth)
            }
        }

        private fun cannotHold(value: Any): Nothing =
            throw SignalsCodecException("${style.name} cannot hold ${value::class.simpleName}. ${style.instead}")

        private fun jsonValue(
            value: JsonValue,
            depth: Int,
        ) {
            when (value) {
                is JsonObject -> map(value, depth)

                is JsonArray -> all(value, depth)

                is JsonString -> style.appendString(sb, value.value)

                // As written, since a Double would round 0.1000000000000000055; a page gets none past 2^53 it would read as another.
                is JsonNumber -> sb.append(value.text.also { if (!numbersAsWritten) refusePastSafeInteger(it) })

                is JsonBoolean -> sb.append(value.value)

                JsonNull -> sb.append("null")
            }
        }

        private fun map(
            map: Map<*, *>,
            depth: Int,
        ) {
            sb.append('{')
            var first = true
            // Only a map with keys that are not strings can repeat one once they are written as text.
            val written = if (map.keys.all { it is String }) null else HashSet<String>()
            for ((key, v) in map) {
                if (!first) sb.append(style.comma)
                first = false
                val name = key.toString()
                if (written != null && !written.add(name)) throw SignalsCodecException("Two keys of the map are written as \"$name\"")
                style.appendKey(sb, name)
                sb.append(style.colon)
                value(v, depth + 1)
            }
            sb.append('}')
        }

        private fun all(
            items: Iterable<*>,
            depth: Int,
        ) {
            sb.append('[')
            var first = true
            for (item in items) {
                if (!first) sb.append(style.comma)
                first = false
                value(item, depth + 1)
            }
            sb.append(']')
        }
    }

    private const val PLAIN_SCALE = 100

    private fun isContainer(value: Any?): Boolean = value is Map<*, *> || elements(value) != null

    /** What a list is written from, an array of any type among them, or null for a value that is none. */
    private fun elements(value: Any?): Iterable<*>? =
        when (value) {
            is Iterable<*> -> value
            is Sequence<*> -> value.asIterable()
            is Array<*> -> value.asIterable()
            is IntArray -> value.asIterable()
            is LongArray -> value.asIterable()
            is ShortArray -> value.asIterable()
            is ByteArray -> value.asIterable()
            is DoubleArray -> value.asIterable()
            is FloatArray -> value.asIterable()
            is BooleanArray -> value.asIterable()
            is CharArray -> value.asIterable()
            else -> null
        }

    private fun appendNumber(
        sb: StringBuilder,
        n: Number,
    ) {
        // A Double or a Float is the number the browser reads; JavaScript writes 2^53 + 2 as digits.
        var whole = true
        val text =
            bigNumberText(n, PLAIN_SCALE) ?: when (n) {
                // First: in JavaScript every number is a Double, and NaN passes for a Short.
                is Double -> finite(n).also { whole = false }

                is Int, is Long, is Short, is Byte -> n.toString()

                // Its own shortest form: widened to a Double, 0.1f is written as 0.10000000149011612.
                is Float -> finite(n.toDouble()).let { n.toString() }.also { whole = false }

                // Whole when its own text says so: an AtomicLong by its Long, which its Double rounds past 2^53.
                else -> n.toLong().toString().takeIf { it == n.toString() } ?: finite(n.toDouble()).also { whole = false }
            }
        if (whole) refusePastSafeInteger(text, wholeTyped = true)
        sb.append(text)
    }

    private fun refusePastSafeInteger(
        text: String,
        wholeTyped: Boolean = false,
    ) {
        pastSafeInteger(text, wholeTyped)?.let { throw SignalsCodecException(it) }
    }

    private fun finite(d: Double): String {
        if (d.isNaN() || d.isInfinite()) throw SignalsCodecException("JSON cannot represent $d")
        return d.toString()
    }

    private fun appendString(
        sb: StringBuilder,
        s: String,
    ) {
        sb.append('"')
        var previous = ' '
        for ((i, c) in s.withIndex()) {
            when (c) {
                '"' -> {
                    sb.append("\\\"")
                }

                '\\' -> {
                    sb.append("\\\\")
                }

                '\n' -> {
                    sb.append("\\n")
                }

                '\r' -> {
                    sb.append("\\r")
                }

                '\t' -> {
                    sb.append("\\t")
                }

                '\b' -> {
                    sb.append("\\b")
                }

                '\u000C' -> {
                    sb.append("\\f")
                }

                '\u2028' -> {
                    sb.append("\\u2028")
                }

                '\u2029' -> {
                    sb.append("\\u2029")
                }

                '/' -> {
                    if (previous == '<') sb.append("\\/") else sb.append('/')
                }

                '<' -> {
                    if (s.getOrNull(i + 1) == '!') sb.append("\\u003c") else sb.append('<')
                }

                // A surrogate without its other half is no character UTF-8 can carry: escaped, as
                // JSON.stringify does, it arrives as itself rather than as a replacement character.
                in '\uD800'..'\uDBFF' -> {
                    if (s.getOrNull(i + 1)?.isLowSurrogate() ==
                        true
                    ) {
                        sb.append(c)
                    } else {
                        sb.append("\\u").append(hex(c.code, 4))
                    }
                }

                in '\uDC00'..'\uDFFF' -> {
                    if (s.getOrNull(i - 1)?.isHighSurrogate() ==
                        true
                    ) {
                        sb.append(c)
                    } else {
                        sb.append("\\u").append(hex(c.code, 4))
                    }
                }

                else -> {
                    if (c < ' ') sb.append("\\u").append(hex(c.code, 4)) else sb.append(c)
                }
            }
            previous = c
        }
        sb.append('"')
    }
}

private const val SAFE_INTEGER = "9007199254740992"

/**
 * Why the browser cannot take [text], a JSON number, as written: a number past 2^53, of which
 * `JSON.parse` keeps only some integers exactly and no fraction. Such a number is refused when it is
 * written as digits or comes from a whole Kotlin type ([wholeTyped]), and, written with a fraction
 * or an exponent, when the browser shows another number back, so a Double a codec writes as
 * `1.0E300` passes. Null for any other number.
 */
internal fun pastSafeInteger(
    text: String,
    wholeTyped: Boolean = false,
): String? {
    val value = plainPastSafe(text) ?: return null
    val d = text.toDouble()
    val digits = text.removePrefix("-").all { it in '0'..'9' }
    // What this platform's codecs write for the Double, or what the browser shows: before JDK 19 not always the same.
    val shownBack = d.isFinite() && (value == plainPastSafe(d.toString()) || value == shortest(d))
    if (!digits && !wholeTyped && shownBack) return null
    val read = exactText(d)
    return if (read == value) {
        "$text is past 2^53, where the browser holds only some integers exactly. Send it as a String."
    } else {
        "$text is past 2^53; the browser reads it as $read. Send it as a String."
    }
}

/**
 * The number [text], a JSON number, is, as signed plain digits, where it is past 2^53; [text]
 * itself where it has more digits than any Double holds. Null for any other number, or no number.
 */
private fun plainPastSafe(text: String): String? {
    val negative = text.startsWith('-')
    val body = text.removePrefix("-")
    val e = body.indexOfFirst { it == 'e' || it == 'E' }
    val mantissa = if (e < 0) body else body.substring(0, e)
    val integer = mantissa.substringBefore('.')
    val fraction = mantissa.substringAfter('.', "")
    val exponentText = if (e < 0) "0" else body.substring(e + 1)
    val exponentDigits = exponentText.removePrefix("+").removePrefix("-")
    if (integer.isEmpty() || (integer + fraction + exponentDigits).any { it !in '0'..'9' } || exponentDigits.isEmpty()) return null
    // Past nine digits an exponent is far outside any Double either way.
    val exponent =
        (if (exponentDigits.length > 9) 1_000_000_000L else exponentDigits.toLong()) * (if (exponentText.startsWith('-')) -1 else 1)
    val significant = (integer + fraction).trimStart('0').ifEmpty { return null }
    val trimmed = significant.trimEnd('0')
    val zeros = exponent - fraction.length + (significant.length - trimmed.length)
    // Digits before the point.
    val length = trimmed.length + zeros
    if (length < SAFE_INTEGER.length.toLong()) return null
    if (length > MAX_DOUBLE_DIGITS) return text
    val plain = if (zeros < 0) "${trimmed.take(length.toInt())}.${trimmed.drop(length.toInt())}" else trimmed + "0".repeat(zeros.toInt())
    // With the same digits before the point, a fraction past 2^53 sorts after it.
    if (length == SAFE_INTEGER.length.toLong() && plain <= SAFE_INTEGER) return null
    return if (negative) "-$plain" else plain
}

/** A whole [d] past 2^53 as the browser shows it: the fewest leading digits that read back as [d], the nearer of two. */
private fun shortest(d: Double): String {
    val exact = exactText(d)
    val sign = if (d < 0) "-" else ""
    val digits = exact.removePrefix("-")
    // Seventeen digits read back as any Double.
    for (k in 1..minOf(17, digits.length)) {
        val zeros = "0".repeat(digits.length - k)
        val lower = digits.substring(0, k)
        val upper = (lower.toLong() + 1).toString()
        val rest = digits.substring(k)
        val half = "5" + zeros.drop(1)
        val upperFirst = rest > half || (rest == half && (lower.last() - '0') % 2 == 1)
        for (c in if (upperFirst) listOf(upper, lower) else listOf(lower, upper)) {
            if ("$sign$c$zeros".toDouble() == d) return sign + c + zeros
        }
    }
    return exact
}

// Digits in the largest Double, 1.8e308, and some to spare.
private const val MAX_DOUBLE_DIGITS = 400

/** A whole [d] past 2^53 in every digit it has, where JavaScript writes `9223372036854776000`. */
private fun exactText(d: Double): String {
    if (d.isInfinite()) return if (d > 0) "Infinity" else "-Infinity"
    val bits = d.toRawBits()
    // Past 2^53 a Double is its 53-bit significand doubled some times over.
    val significand = (bits and 0xFFFFFFFFFFFFFL) or (1L shl 52)
    val doublings = ((bits ushr 52) and 0x7FF).toInt() - 1075
    val digits = significand.toString().reversed().mapTo(ArrayList()) { it - '0' }
    repeat(doublings) {
        var carry = 0
        for (i in digits.indices) {
            val v = digits[i] * 2 + carry
            digits[i] = v % 10
            carry = v / 10
        }
        if (carry > 0) digits.add(carry)
    }
    return (if (d < 0) "-" else "") + digits.reversed().joinToString("")
}

/** This value as JSON indented two spaces a level, an empty object or array written compact: how the editors show a store and save it. */
@InternalStreamlordApi
public fun JsonValue.toPrettyJson(): String = prettyJson(this, "")

private fun prettyJson(
    v: JsonValue,
    indent: String,
): String =
    when {
        v is JsonObject && v.isNotEmpty() -> {
            v.entries.joinToString(
                ",\n",
                "{\n",
                "\n$indent}",
            ) { (k, x) -> "$indent  ${JsonString(k).toJson()}: ${prettyJson(x, "$indent  ")}" }
        }

        v is JsonArray && v.isNotEmpty() -> {
            v.joinToString(",\n", "[\n", "\n$indent]") { "$indent  ${prettyJson(it, "$indent  ")}" }
        }

        else -> {
            v.toJson()
        }
    }
