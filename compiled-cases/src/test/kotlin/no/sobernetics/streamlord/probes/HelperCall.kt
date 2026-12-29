package no.sobernetics.streamlord.probes

/** A file of helper-calls.json, as the generator writes it. */
class HelperCall(
    /** The file as written. */
    val source: String,
    /** What the table says Kotlin calls: `dsl`, or what the function of the file that it calls returns. */
    val said: String,
    /** What the file's `run()` gave. */
    val ran: String,
) {
    /** What Kotlin called, as the table names it: the DSL's helper writes an expression that starts with `$` or `!`. */
    val called: String get() = if (ran.startsWith("$") || ran.startsWith("!")) "dsl" else ran
}
