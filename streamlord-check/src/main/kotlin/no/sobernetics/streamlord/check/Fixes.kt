package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.analysis.Edit
import java.io.File

/**
 * Makes the fix of each finding in [findings] that is the one right answer, in the files they are in, and gives back those it
 * made. A fix whose edits would overlap one made before it in the same file is left for the next run, which finds what it was
 * for again. The analysis counts in the text without a byte order mark and with `\n` alone, so each edit is placed in the file
 * as it is, which keeps its line breaks.
 */
internal fun fix(
    findings: List<Finding>,
    fileOf: (Finding) -> File,
): Set<Finding> {
    val made = HashSet<Finding>()
    for ((file, inFile) in findings.filter { it.certain != null }.groupBy(fileOf)) {
        val taken = ArrayList<Edit>()
        for (finding in inFile) {
            val edits = finding.certain!!.replacements
            if (edits.any { edit -> taken.any { it.overlaps(edit) } }) continue
            taken += edits
            made += finding
        }
        val raw = file.readText()
        val at = rawOffsets(raw)
        val written =
            taken.sortedByDescending { it.start }.fold(raw) { out, edit ->
                out.substring(0, at[edit.start]) + edit.text + out.substring(at[edit.end])
            }
        file.writeText(written)
    }
    return made
}

/** Whether the two replace text in common, or meet, so that what one writes could run into what the other does. */
private fun Edit.overlaps(other: Edit): Boolean = start <= other.end && other.start <= end

/** For each offset of the text the analysis read, [raw] as Kotlin's parser has it, the offset in [raw] itself. */
private fun rawOffsets(raw: String): IntArray {
    val offsets = ArrayList<Int>(raw.length + 1)
    var i = if (raw.startsWith('﻿')) 1 else 0
    while (i < raw.length) {
        offsets += i
        i += if (raw[i] == '\r' && raw.getOrNull(i + 1) == '\n') 2 else 1
    }
    offsets += raw.length
    return offsets.toIntArray()
}
