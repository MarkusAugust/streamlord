package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.analysis.Fix
import no.sobernetics.streamlord.analysis.ProjectIssue
import no.sobernetics.streamlord.core.json.JsonWriter

/** A finding as the check writes it: the issue, the file by the name it is shown with, and the text it was found in. */
internal class Finding(
    val found: ProjectIssue,
    /** The file, from where the build runs, with `/` between its folders. */
    val file: String,
    /** The text the issue's offsets count in, as the analysis read it. */
    val text: String,
) {
    /** The fix `--fix` may make: the issue's one fix, where it is the one right answer. Where there are several, the choice is the author's. */
    val certain: Fix? get() =
        found.issue.fixes
            .singleOrNull()
            ?.takeIf { it.certain }

    /** The line, as compilers write it and as the report has it. */
    fun line(): String = found.copy(path = file).format()

    /** The line of the fix that was made, in the same form: where, what the fix did, and the code. */
    fun fixedLine(): String = "$file:${found.line}:${found.column}: fixed: ${certain?.title} [${found.issue.code.id}]"

    /**
     * The finding as one JSON object, on one line: what the report of every finding holds, one finding to a line. [fixed] is
     * whether `--fix` made its fix.
     */
    fun json(fixed: Boolean): String {
        val issue = found.issue
        val (endLine, endColumn) = position(text, issue.end)
        return JsonWriter.write(
            linkedMapOf(
                "code" to issue.code.id,
                "severity" to issue.severity.name.lowercase(),
                "fails" to found.fails,
                "file" to file,
                "line" to found.line,
                "column" to found.column,
                "endLine" to endLine,
                "endColumn" to endColumn,
                "message" to issue.message,
                "link" to issue.link,
                "fixed" to fixed,
                "fixes" to
                    issue.fixes.map { fix ->
                        linkedMapOf(
                            "title" to fix.title,
                            "certain" to (fix.certain && issue.fixes.size == 1),
                            "edits" to fix.replacements.sortedBy { it.start }.map { edit -> edit(edit.start, edit.end, edit.text) },
                        )
                    },
            ),
        )
    }

    private fun edit(
        start: Int,
        end: Int,
        text: String,
    ): Map<String, Any> {
        val (line, column) = position(this.text, start)
        val (endLine, endColumn) = position(this.text, end)
        return linkedMapOf("line" to line, "column" to column, "endLine" to endLine, "endColumn" to endColumn, "text" to text)
    }
}

/** Where [offset] falls in [text], as the analysis counts: lines and columns from 1, a column in UTF-16 characters. */
internal fun position(
    text: String,
    offset: Int,
): Pair<Int, Int> {
    val at = offset.coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', at - 1) + 1
    return (1 + (0 until lineStart).count { text[it] == '\n' }) to (at - lineStart + 1)
}
