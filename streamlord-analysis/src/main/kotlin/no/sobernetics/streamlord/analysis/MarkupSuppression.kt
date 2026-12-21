package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * `<!--suppress InspectionName -->` in markup, read as IntelliJ's DefaultXmlSuppressionProvider reads it, so that VS Code and the
 * check in the build silence what IntelliJ does in an HTML file, and IntelliJ the same in a template it reads as text:
 *
 * - a comment counts where its text holds `<!--suppress ` (one space, as written) and, among its words, the name of the
 *   inspection IntelliJ shows the issue with, or `ALL`, spelt as IntelliJ spells it;
 * - it silences the issues of the tag after it, wherever it stands between that tag and the tag before it, or its parent's
 *   start tag, with text or template tags between; not the elements inside that tag. An end tag that holds an issue of its
 *   own, a `</template>` that ends Datastar's, is such a tag too: the platform reads the comment before the tag around an end
 *   tag that matches nothing, or none, so the plugin reads this one by this reading in an HTML tree as well;
 * - before the first tag of the file, after a doctype or text too, it silences the whole file.
 */

/** How IntelliJ marks a comment that silences, `<!--` and the word with one space after it. */
private const val MARK = "<!--suppress "

/** The word that silences every inspection. */
private const val ALL = "ALL"

private val COMMENT = regex("""<!--[\s\S]*?-->""")

/** A word as IntelliJ splits a comment into them (StringUtil.getWordsIn): a run of the characters a Java name holds. */
private val WORD = regex("""[\p{L}\p{Nd}_$]+""")

/** The suppress comments of a markup file [text], as a walk of [engine]'s reads its tags. */
private class MarkupSuppressions(
    private val text: String,
    engine: TemplateEngine?,
) {
    private val tags = walked(text, true, engine).tokens.tags

    /** The names of each suppress comment between [from] and [to]. */
    private fun names(
        from: Int,
        to: Int,
    ): Set<String> =
        COMMENT
            .findAll(text.substring(from, to))
            .filter { MARK in it.value }
            .flatMapTo(HashSet()) { c -> WORD.findAll(c.value).map { it.value } }

    /** What the comments before the first tag silence, in the whole file. */
    private val file: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        names(0, tags.firstOrNull { !it.closing }?.start ?: text.length)
    }

    /** Whether a comment silences [inspection] at [at]: one before the tag that holds it, or one before the first tag. */
    fun silences(
        at: Int,
        inspection: String,
    ): Boolean {
        fun silenced(names: Set<String>) = inspection in names || ALL in names
        if (silenced(file)) return true
        val tag = tags.firstOrNull { at >= it.start && at < it.end } ?: return false
        val before = tags.lastOrNull { it.end <= tag.start }?.end ?: 0
        return silenced(names(before, tag.start))
    }
}

/** Of [issues] of the markup [source], those no `<!--suppress ... -->` silences, by the name of the inspection IntelliJ shows each with. */
internal fun markupUnsuppressed(
    source: Source,
    issues: List<Issue>,
): List<Issue> {
    if (MARK !in source.text || issues.isEmpty()) return issues
    val suppressions = MarkupSuppressions(source.text, source.engine)
    return issues.filterNot { suppressions.silences(it.start, topicOf(it.code).inspection) }
}

/**
 * [markupUnsuppressed] for a host that has no reading of its own of a suppress comment in the file, IntelliJ's for a template it
 * reads as text: where it reads HTML, the platform's own does the same, but for an end tag that matches nothing.
 */
@InternalStreamlordApi
public fun withoutSuppressedInMarkup(
    source: Source,
    issues: List<Issue>,
): List<Issue> = markupUnsuppressed(source, issues)
