package io.github.markusaugust.streamlord.probes

/** A value of nullable-values.json, as the generator writes it. */
class NullableValue(
    /** The value as written. */
    val value: String,
    /** Whether the table says it may be null. */
    val said: Boolean,
    /** Whether the compiler types it as one that may be null. */
    val typed: Boolean,
)

/** A call of call-resolution.json. */
class CallRow(
    /** The file as written. */
    val source: String,
    /** What the table says the function Kotlin calls returns. */
    val said: String,
    /** What it returned. */
    val ran: String,
)
