package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * What a Kotlin type or string literal, as the source writes it, tells of a value joined into
 * HTML. The analysis reads declarations with these, and the types an editor resolved, so each rule is
 * written once. The cases are in cases/value-types.json.
 */

private val NUMBER_TYPE = regex("""(?:kotlin\.)?(?:Int|Long|Short|Byte|Double|Float)""")

/**
 * A Number of no closed type, whose class may write anything, Java's `BigDecimal` and `BigInteger` among them; one that may
 * be null is not known.
 */
private val OPEN_NUMBER_TYPE = regex("""(?:kotlin\.)?Number|java\.math\.Big(?:Decimal|Integer)""")

/** Digits, but not a `kotlin.Number`. */
private val UNSIGNED_TYPE = regex("""(?:kotlin\.)?(?:UInt|ULong|UShort|UByte)""")
private val BOOLEAN_TYPE = regex("""(?:kotlin\.)?Boolean""")
private val STRING_TYPE = regex("""(?:kotlin\.|java\.lang\.)?(?:String|CharSequence)""")

/** The collections and arrays the analysis knows, by qualified name: Kotlin's, by its own names and by Java's that they stand for. */
private val COLLECTIONS: Set<String> =
    (
        listOf(
            "List",
            "Set",
            "Map",
            "Collection",
            "Iterable",
        ).flatMap { listOf("kotlin.collections.$it", "kotlin.collections.Mutable$it") } +
            listOf("ArrayList", "HashSet", "LinkedHashSet", "HashMap", "LinkedHashMap", "ArrayDeque").flatMap {
                listOf("kotlin.collections.$it", "java.util.$it")
            } +
            listOf("TreeMap", "TreeSet", "LinkedList").map { "java.util.$it" } +
            listOf("", "Int", "Long", "Short", "Byte", "Double", "Float", "Boolean", "Char").map { "kotlin.${it}Array" } +
            "kotlin.sequences.Sequence"
    ).toSet()

/** The fact of what an editor answered of a value: a constant is one whatever its type, and any other value is what its type says. */
internal fun ValueAnswer.fact(): ValueFact? = if (constant) ValueFact.CONSTANT else type?.let(::resolvedFact)

/**
 * The fact of a type an editor resolved, [ValueAnswer.type]: as [ofTypeName] reads one a declaration writes, and a
 * collection by its class.
 */
private fun resolvedFact(type: String): ValueFact? {
    val qualified = type.substringBefore('<').removeSuffix("?")
    val name = qualified.substringAfterLast('.')
    return when {
        qualified in TIME_TYPES -> ValueFact.FIXED_FORM

        // A class of no package is none of Kotlin's, whatever it is named.
        '.' !in qualified -> null

        qualified in COLLECTIONS -> ValueFact.COLLECTION

        else -> ValueFact.ofTypeName(type)
    }
}

/** The classes of a date, a time or a UUID whose text has a fixed form: final, or an enum without bodies, so nothing writes another. */
internal val TIME_TYPES =
    listOf(
        "LocalDate",
        "LocalTime",
        "LocalDateTime",
        "Instant",
        "OffsetDateTime",
        "OffsetTime",
        "ZonedDateTime",
        "ZoneOffset",
        "Year",
        "YearMonth",
        "MonthDay",
        "Duration",
        "Period",
        "DayOfWeek",
        "Month",
    ).mapTo(HashSet()) { "java.time.$it" } +
        listOf("java.util.UUID", "kotlin.uuid.Uuid", "kotlin.time.Instant", "kotlin.time.Duration") +
        listOf("Instant", "LocalDate", "LocalTime", "LocalDateTime").map { "kotlinx.datetime.$it" }

/**
 * Whether a resolved [type], by its name in full as [ValueAnswer.type] has it, is one of Kotlin's numbers or its Boolean, which
 * write digits, a sign, a point, an exponent, `true` or `false`, or `null` where it may be null.
 */
@InternalStreamlordApi
public fun scalarType(type: String): Boolean = resolvedFact(type).scalar()

/**
 * The fact a type gives, as a declaration writes it, the whitespace in it ignored: `Int`
 * [ValueFact.NUMBER] and `Int?` [ValueFact.NULLABLE], `String?` [ValueFact.NULLABLE_STRING]. Null for any other type.
 */
internal fun ValueFact.Companion.ofTypeName(written: String): ValueFact? {
    val type = written.filterNot { it.isWhitespace() }
    val bare = type.removeSuffix("?")
    val nullable = bare != type
    return when {
        NUMBER_TYPE.matchEntire(bare) != null -> if (nullable) ValueFact.NULLABLE else ValueFact.NUMBER
        OPEN_NUMBER_TYPE.matchEntire(bare) != null -> if (nullable) null else ValueFact.OPEN_NUMBER
        UNSIGNED_TYPE.matchEntire(bare) != null -> if (nullable) ValueFact.NULLABLE else ValueFact.UNSIGNED
        BOOLEAN_TYPE.matchEntire(bare) != null -> if (nullable) ValueFact.NULLABLE else ValueFact.BOOLEAN
        STRING_TYPE.matchEntire(bare) != null -> if (nullable) ValueFact.NULLABLE_STRING else ValueFact.STRING
        else -> null
    }
}

/** The fact a declaration of the type [written] gives its value: [nonNull] reads it as the left side of `?:` does. */
internal fun declaredFact(
    written: String,
    nonNull: Boolean,
): ValueFact? =
    when (val fact = ValueFact.ofTypeName(written)) {
        // Digits, true or false, or null: what a template writes of it can end no string and run no code.
        ValueFact.NULLABLE -> if (nonNull) ValueFact.ofTypeName(written.filterNot { it.isWhitespace() }.removeSuffix("?")) else fact

        // A template writes `null` for it, which the analysis judges as the string it may also be.
        ValueFact.NULLABLE_STRING -> ValueFact.STRING

        else -> fact
    }
