package io.github.markusaugust.streamlord.core.domain

import io.github.markusaugust.streamlord.core.InternalStreamlordApi

/**
 * Where one placeholder in a piece of markup lands, as the browser parses the markup as a patch. The editors read
 * completion, hover and parameter info at the caret by it.
 *
 * @property attribute The attribute it landed in, when it landed in a quoted one.
 * @property valueStart Where that attribute's value starts in the markup, or -1.
 * @property tagStart Where the tag it landed in starts in the markup, at its `<`, when it landed
 *   in a tag, on an attribute's name or in its value; or -1. A tag over several lines starts on the
 *   first, and raw text, a comment or a quoted value holds no tag.
 * @property nameStart Where the attribute name it landed on starts in the markup, when it landed on
 *   one; or -1. The name is the browser's: an `=` first in it is part of it, a value after an `=`
 *   and white space is no name.
 */
@InternalStreamlordApi
public class ValueLanding(
    public val attribute: String?,
    public val valueStart: Int,
    public val tagStart: Int = -1,
    public val nameStart: Int = -1,
)

/**
 * Where [placeholder] lands in [markup] as the browser parses it as a patch: the reading that follows the browser's
 * element stack from HTML, with scripting off. It is [walkMarkup]'s, which the editors' checks read by as well, and with
 * [templates] it skips the comments and tags of a template language as that does, and the [comments] of the file's
 * own engine.
 */
@InternalStreamlordApi
public fun landingAsParsed(
    markup: String,
    placeholder: IntRange,
    templates: Boolean = false,
    comments: Set<String> = emptySet(),
): ValueLanding {
    val spans = Spans()
    scanMarkup(shadow(markup, placeholder), spans, tracked = true, templates = templates, comments = comments)
    val at = placeholder.first
    val attribute = indexOfSpan(at, spans.attributeStarts, spans.attributeEnds)
    val tag = indexOfSpan(at, spans.tagStarts, spans.tagEnds)
    val name = indexOfSpan(at, spans.nameStarts, spans.nameEnds)
    return ValueLanding(
        if (attribute >= 0) spans.attributeNames[attribute] else null,
        if (attribute >= 0) spans.attributeStarts[attribute] else -1,
        if (tag >= 0) spans.tagStarts[tag] else -1,
        if (name >= 0) spans.nameStarts[name] else -1,
    )
}

/**
 * [markup] with [placeholder] replaced by letters, which keeps every offset where it was. `<%s>` is not a tag to a
 * scanner that wants a letter after the `<`; with a name in its place the span is a tag.
 */
private fun shadow(
    markup: String,
    placeholder: IntRange,
): String {
    val chars = markup.toCharArray()
    for (i in placeholder) chars[i] = if (i == placeholder.first) 'd' else 's'
    return chars.concatToString()
}

/** The spans of the quoted attribute values, the attribute names and the tags of the markup, in order. */
private class Spans : MarkupVisitor {
    val attributeNames = ArrayList<String>()
    val attributeStarts = ArrayList<Int>()
    val attributeEnds = ArrayList<Int>()
    val tagStarts = ArrayList<Int>()
    val tagEnds = ArrayList<Int>()
    val nameStarts = ArrayList<Int>()
    val nameEnds = ArrayList<Int>()

    override fun attribute(
        tag: String,
        name: String,
        nameStart: Int,
        valueStart: Int,
        valueEnd: Int,
        quoted: Boolean,
    ) {
        nameStarts += nameStart
        nameEnds += nameStart + name.length
        if (!quoted || valueStart < 0) return
        attributeNames += name
        attributeStarts += valueStart
        attributeEnds += valueEnd
    }

    override fun tag(
        start: Int,
        end: Int,
    ) {
        tagStarts += start
        tagEnds += end
    }
}

/** The span [at] is in, or -1. Spans are found in order and never overlap, so the last to start at or before it is the one. */
private fun indexOfSpan(
    at: Int,
    starts: List<Int>,
    ends: List<Int>,
): Int {
    var low = 0
    var high = starts.size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (starts[mid] <= at) low = mid + 1 else high = mid - 1
    }
    return if (high >= 0 && at < ends[high]) high else -1
}
