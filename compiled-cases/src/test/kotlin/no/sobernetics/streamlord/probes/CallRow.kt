package no.sobernetics.streamlord.probes

/** A call of call-resolution.json, as the generator writes it. */
class CallRow(
    /** The file as written. */
    val source: String,
    /** What the table says the function Kotlin calls returns. */
    val said: String,
    /** What the file's `run()` gave. */
    val ran: String,
)
