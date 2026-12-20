package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.analysis.IssueCode

/** The site whose page of editor messages the entries are taken from. */
private const val SITE = "https://streamlord.sobernetics.no"

/**
 * The entry for each code on the documentation page of editor messages, which the build puts in the jar as it is: what the code
 * means, how serious it is, its fix, and a wrong and a right form. What `explain <code>` prints.
 */
internal object Explanations {
    private val page: List<String> by lazy {
        val resource = Explanations::class.java.getResourceAsStream("messages.md") ?: error("the jar has no messages.md")
        resource.bufferedReader().use { it.readLines() }
    }

    /** The entry for [code] as plain text, its links whole addresses, or null where the page has none. */
    fun of(code: String): String? {
        val heading = page.indexOf("### `$code`").takeIf { it >= 0 } ?: return null
        val body = page.drop(heading + 1).takeWhile { !it.startsWith("## ") && !it.startsWith("### ") }
        val text = body.joinToString("\n") { plain(it) }.trim()
        return "$code\n$SITE/messages/#$code\n\n$text\n"
    }

    /** A line of the page as a reader outside the site needs it: a fence without the marks only the site's build reads. */
    private fun plain(line: String): String =
        if (line.startsWith("```")) {
            line.substringBefore(' ')
        } else {
            LINK.replace(line) { "](" + SITE + it.groupValues[1] + ")" }
        }

    /** A link within the site. */
    private val LINK = Regex("""]\((/[^)\s]*)\)""")
}

/** What `explain` prints for [code], or why it cannot, and the exit it ends with. */
internal fun explain(code: String?): Pair<String, Boolean> {
    val codes = IssueCode.entries.map { it.id }
    if (code == null || code !in codes) {
        val asked = if (code == null) "explain is given no code" else "$code is no code of the check"
        return "streamlord-check: $asked. The codes: ${codes.joinToString(", ")}" to false
    }
    return (Explanations.of(code) ?: "$code\n$SITE/messages/#$code\n") to true
}
