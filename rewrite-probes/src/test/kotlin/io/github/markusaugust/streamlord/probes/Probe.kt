package io.github.markusaugust.streamlord.probes

import io.github.markusaugust.streamlord.core.domain.Trusted

/** One function as written, and as each fix of the analysis leaves it; the generator fills these in. */
class Probe(
    val name: String,
    val source: String,
    /** The type of each parameter, as written. */
    val types: List<String>,
    /** What the case says of the rewrite: `preferred`, `offered`, `none`, or null where it says nothing. */
    val rewrite: String?,
    /** What some message of the case must hold. */
    val says: List<String>,
    /** What the issues mark, each as written and in order: no more and no less. Null where the case does not say. */
    val marks: List<String>?,
    val issues: List<Said>,
    val before: (List<Any?>) -> Any?,
    val variants: List<Variant>,
)

class Said(
    val text: String,
    val message: String,
)

class Variant(
    val title: String,
    val preferred: Boolean,
    /** Whether it is the context action and not the fix of an issue. */
    val context: Boolean,
    val source: String,
    val run: (List<Any?>) -> Any?,
)

/** What the probes' parameters are typed as, beside Kotlin's own and core's. */
class Widget(
    val text: String,
) {
    override fun toString(): String = text
}

class User(
    val name: String,
    val tags: List<String>,
    val badge: Trusted,
)

class LayoutContext(
    val pageId: String,
    val sectionId: String,
    val streamId: String,
)

/** A Trusted the text of a probe does not show to be one. */
typealias Badge = Trusted

/** A map, named so that a probe's parameters, split at their commas, keep its type whole. */
typealias Counts = Map<String, Int>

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
