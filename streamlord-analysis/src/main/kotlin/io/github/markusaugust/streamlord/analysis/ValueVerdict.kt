package io.github.markusaugust.streamlord.analysis

/*
 * What a value's fact says of it, written into a Datastar expression: the one place the analysis asks which fact a value
 * has, so a rule is given once and named. A fact of null is a value of unknown type.
 */

/**
 * Whether the value is the author's own or cannot carry code: a constant, a number, a boolean or
 * an unsigned number, whose digits Kotlin writes.
 */
internal fun ValueFact?.writesItself(): Boolean =
    this == ValueFact.CONSTANT || this == ValueFact.NUMBER || this == ValueFact.BOOLEAN || this == ValueFact.UNSIGNED

/** A fact as the judgement reads it: a `String?` is a String and a `Trusted` markup, whose difference only the fixes ask about. */
internal fun ValueFact?.plain(): ValueFact? =
    when (this) {
        ValueFact.NULLABLE_STRING -> ValueFact.STRING
        ValueFact.TRUSTED -> ValueFact.MARKUP
        ValueFact.OPEN_NUMBER -> ValueFact.NUMBER
        else -> this
    }

/** Digits, true, false or null: safe wherever escaping is enough. */
internal fun ValueFact?.scalar(): Boolean =
    this == ValueFact.NUMBER || this == ValueFact.BOOLEAN || this == ValueFact.NULLABLE || this == ValueFact.UNSIGNED

/** A number or a boolean, which may be null: no markup, marked as HTML or not (#438). */
internal fun ValueFact?.noMarkup(): Boolean = scalar() || this == ValueFact.OPEN_NUMBER

/** Digits, true or false: never null and never markup. */
internal fun ValueFact?.digitsOrBoolean(): Boolean = this == ValueFact.NUMBER || this == ValueFact.BOOLEAN || this == ValueFact.UNSIGNED

/** How a message names a value of [digitsOrBoolean]: "a number", "a boolean", "an unsigned number". */
internal fun ValueFact.described(): String = if (this == ValueFact.UNSIGNED) "an unsigned number" else "a ${name.lowercase()}"

/** The kind of interpolate's argument a value of this fact is, if the fact says. */
internal fun ValueFact?.argKind(): ArgKind? =
    when (this) {
        ValueFact.STRING, ValueFact.NULLABLE_STRING -> ArgKind.STRING
        ValueFact.NUMBER, ValueFact.OPEN_NUMBER -> ArgKind.NUMBER
        ValueFact.UNSIGNED -> ArgKind.UNSIGNED
        ValueFact.BOOLEAN -> ArgKind.BOOLEAN
        ValueFact.MARKUP -> ArgKind.MARKUP
        ValueFact.TRUSTED -> ArgKind.TRUSTED
        else -> null
    }

/** Written by the author: a literal, a constant, or text made from them alone. */
internal fun ValueFact?.isConstant(): Boolean = this == ValueFact.CONSTANT

/** A String, which is what may come from outside. */
internal fun ValueFact?.isString(): Boolean = this == ValueFact.STRING

/** An `Html` or a `Trusted` the editor resolved to another package, which no reading of the text makes markup. */
internal fun ValueFact?.isOther(): Boolean = this == ValueFact.OTHER

/** Html or Trusted: markup, whose values have been through interpolate or which the author vouched for. */
internal fun ValueFact?.isMarkup(): Boolean = this == ValueFact.MARKUP || this == ValueFact.TRUSTED

/** Each kind from the one safe in the fewest places to the one safe everywhere. */
private val WEAKEST_FIRST =
    listOf(
        ValueFact.NULLABLE_STRING,
        ValueFact.STRING,
        null,
        ValueFact.COLLECTION,
        ValueFact.OTHER,
        ValueFact.MARKUP,
        ValueFact.TRUSTED,
        ValueFact.NULLABLE,
        ValueFact.UNSIGNED,
        ValueFact.OPEN_NUMBER,
        ValueFact.BOOLEAN,
        ValueFact.NUMBER,
        ValueFact.CONSTANT,
    )

/** Of the kinds a placeholder's values have, the one safe in the fewest places; one not known stands between a String and markup. */
internal fun weakest(kinds: List<ValueFact?>): ValueFact? {
    val worst = kinds.minOfOrNull { WEAKEST_FIRST.indexOf(it) } ?: WEAKEST_FIRST.lastIndex
    return WEAKEST_FIRST[worst]
}
