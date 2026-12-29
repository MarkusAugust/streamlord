package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.client.regex

/*
 * What a file's imports say: the declaration each name stands for, whether a name of core's is taken by another, and the edits
 * a fix makes to the imports.
 */

/**
 * Whether [name], one of core's SSE calls, means something else in [src], read once per file by [shadowedInFile]: an import
 * of it, by name or as an alias, or a declaration of it. A star import does not count, since nothing says the package has
 * the name.
 */
internal fun shadowsCore(
    src: String,
    name: String,
): Boolean {
    val facts = fileFacts(src)
    return facts.taken.getOrPut(name) { shadowedInFile(src, facts.code, facts.types, name) }
}

/**
 * Each name [src] imports one declaration by, read from the imports in its [code], with that declaration's name in full:
 * `BigDecimal` and `Money` of `import java.math.BigDecimal` and `import java.math.BigDecimal as Money`. Not a star import's,
 * over which a class of the file's own package wins.
 */
internal fun importsIn(
    src: String,
    code: BooleanArray,
): Map<String, String> =
    importTargets(src, code)
        .filterNot { it.endsWith("*") }
        .associate { t ->
            val parts = t.split(IMPORT_AS, limit = 2)
            (parts.getOrNull(1) ?: t.substringAfterLast('.')).trim() to parts[0].trim()
        }

/** The `as` of an import's alias, with any whitespace around it. */
private val IMPORT_AS = regex("""\s+as\s+""")

/**
 * [written], a type as a declaration writes it, with a bare name an import of it alone gives written in full: `BigDecimal` as
 * `java.math.BigDecimal`, and `Money?` of `import java.math.BigDecimal as Money` as `java.math.BigDecimal?`.
 */
internal fun importedType(
    src: String,
    written: String,
): String {
    val t = unticked(written).trim()
    val bare = t.removeSuffix("?").trim()
    return (fileFacts(src).imports[bare] ?: return t) + t.substring(bare.length)
}

/** [written] with its backticks dropped: `` `Page`? `` as `Page?`, the same name to Kotlin. */
internal fun unticked(written: String): String = written.replace("`", "")

/**
 * What each import of [src] names, without its keyword, its backticks or a closing `;`. Read from [code] itself, not the
 * file's facts: the facts' own reading of the declarations asks for the aliases among them.
 */
private fun importTargets(
    src: String,
    code: BooleanArray,
): List<String> = keywordLines(src, code, "import").map { importTarget(src, it) }

/** What the import on [line] names, as [importTargets] reads it. */
private fun importTarget(
    src: String,
    line: KeywordLine,
): String =
    src
        .substring(line.start, line.codeEnd)
        .trim()
        .removeSuffix(";")
        .trim()
        .let(::unticked)

/**
 * Whether something takes [name] in [src]: an import of it, by name or as an alias, or a `fun`, `class`, `object`, `interface`
 * or `typealias` of that name at the top of the file.
 */
private fun shadowedInFile(
    src: String,
    code: BooleanArray,
    types: IntArray,
    name: String,
): Boolean {
    if (name in importsIn(src, code)) return true
    val declaration = regex("""\b(?:fun|class|object|interface|typealias)\s+(?:<[^>]*>\s*)?(`?)${Regex.escape(name)}\1(?![\p{L}\p{Nd}_])""")
    for (m in declaration.findAll(src)) {
        if (!code[m.range.first]) continue
        // An extension's receiver, `fun String.then()` or `fun Row?.x()`, declares no type of its name, nor one with type
        // arguments, `fun <T> Row<T>.x()`.
        if (typeArgumentsAt(src, types, m.range.last + 1) == null && RECEIVER_DOT.matchAt(src, m.range.last + 1) != null) continue
        var depth = 0
        for (i in 0 until m.range.first) {
            if (!code[i]) continue
            if (src[i] == '{') {
                depth++
            } else if (src[i] == '}') {
                depth--
            }
        }
        if (depth == 0) return true
    }
    return false
}

/** A collection as a declaration reads its type: the name, without what the brackets after it hold. */
internal val COLLECTION_TYPE =
    regex(
        """(?:kotlin\.collections\.|java\.util\.)?(?:(?:Mutable)?(?:List|Set|Map|Collection|Iterable)|ArrayList|HashSet|""" +
            """LinkedHashSet|HashMap|LinkedHashMap|Sequence|(?:Int|Long|Short|Byte|Double|Float|Boolean|Char)?Array)\??""",
    )

/** Whether every value a placeholder can give is the result of a call, which may be markup the author built: `${badge(user)}`. */
internal fun callResult(value: String): Boolean = templateValues(value).all { lastCall(it.text) != null }

/** The package of streamlord-kotlinx-html, whose helpers the expression fixes write. */
internal const val HTML_PACKAGE = "no.sobernetics.streamlord.html"

/** Whether [src] sees [name] of [pkg] without its package: imported by name or with the whole package, or declared in [pkg]. */
internal fun imports(
    src: String,
    pkg: String,
    name: String,
): Boolean = imports(src, fileFacts(src).code, pkg, name)

/** As the other, where [code] says which characters are code. */
internal fun imports(
    src: String,
    code: BooleanArray,
    pkg: String,
    name: String,
): Boolean {
    val declaredIn =
        keywordLines(src, code, "package").firstOrNull()?.let {
            src
                .substring(it.start, it.codeEnd)
                .trim()
                .removeSuffix(";")
                .trim()
        }
    return declaredIn == pkg || importTargets(src, code).any { it == "$pkg.$name" || it == "$pkg.*" }
}

/**
 * The edit that imports [name] of [pkg]: after the last import, else after the package line, else
 * after what heads the file ([fileHeaderEnd]), in the file's own line break. None when the file has
 * the import, imports the whole package, or is in it. Only code counts, so an `import` line in a
 * raw string is not one.
 */
internal fun importEdits(
    src: String,
    pkg: String,
    name: String,
): List<Edit> {
    val facts = fileFacts(src)
    val fq = "$pkg.$name"
    return facts.importEdits.getOrPut(fq) {
        if (imports(src, pkg, name)) return@getOrPut emptyList()
        val imports = facts.importLines
        val pkgLine = keywordLines(src, facts.code, "package").firstOrNull()
        val nl = lineBreak(src)
        val last = imports.lastOrNull()
        if (last != null) return@getOrPut listOf(Edit(last.end, last.end, "${nl}import $fq"))
        if (pkgLine != null) return@getOrPut listOf(Edit(pkgLine.end, pkgLine.end, "$nl${nl}import $fq"))
        val head = fileHeaderEnd(src, facts.code, facts.types)
        if (head == 0) return@getOrPut listOf(Edit(0, 0, "import $fq$nl$nl"))
        // A blank line after the header and one before the code that follows, as Kotlin style has it.
        var k = head
        var breaks = 0
        while (k < src.length && isSpace(src[k])) if (src[k++] == '\n') breaks++
        listOf(Edit(head, head, "$nl${nl}import $fq" + if (breaks < 2 && k < src.length) nl else ""))
    }
}

/** The line break [src] writes: `\r\n` when its first line ends so, else `\n`. */
private fun lineBreak(src: String): String {
    val at = src.indexOf('\n')
    return if (at > 0 && src[at - 1] == '\r') "\r\n" else "\n"
}

/** Where a keyword's line goes on: just past the keyword, where its code ends before a comment, and where the line ends before its break. */
internal class KeywordLine(
    val start: Int,
    val codeEnd: Int,
    val end: Int,
)

/**
 * Each place [keyword], a hard keyword such as `import` or `package`, stands in the code of [src]
 * as a word, wherever on its line: after a block comment or a file annotation too. A line ends at `\n` alone,
 * as Kotlin reads it, and before the `\r` of a `\r\n`.
 */
internal fun keywordLines(
    src: String,
    code: BooleanArray,
    keyword: String,
): List<KeywordLine> {
    val out = ArrayList<KeywordLine>()
    var k = src.indexOf(keyword)
    while (k >= 0) {
        val after = k + keyword.length
        val before = src.getOrNull(k - 1)
        val word = before == null || !(before.isLetterOrDigit() || before == '_' || before == '.' || before == '`')
        if (code[k] && word && src.getOrNull(after)?.let(::isSpace) == true) {
            var end = src.indexOf('\n', after).let { if (it < 0) src.length else it }
            if (end > after && src[end - 1] == '\r') end--
            var codeEnd = after
            while (codeEnd < end && code[codeEnd]) codeEnd++
            out += KeywordLine(after, codeEnd, end)
        }
        k = src.indexOf(keyword, k + 1)
    }
    return out
}

/**
 * Where what heads a file with no package line and no import ends: a `#!` line, `@file:`
 * annotations, and comments with a blank line after them or more of the header, such as a
 * licence. Comments with no blank line between them are one, so a licence in `//` lines stays
 * whole; one right above code documents that code and is not part of it. 0 when there is none.
 */
private fun fileHeaderEnd(
    src: String,
    code: BooleanArray,
    types: IntArray,
): Int {
    var end = 0
    if (src.startsWith("#!")) {
        end = src.indexOf('\n').let { if (it < 0) src.length else it }
        if (end > 0 && src[end - 1] == '\r') end--
    }
    val comment = { at: Int -> !code[at] && (src.startsWith("//", at) || src.startsWith("/*", at)) }
    var k = end
    while (true) {
        while (k < src.length && isSpace(src[k])) k++
        if (k >= src.length) return end
        if (code[k] && src.startsWith("@file:", k)) {
            // Kotlin reads `@file:` before a modifier on a line below, `@file:\n\nprivate fun`, as an annotation of that name,
            // but it is one being typed: it ends past its colon, as one past which no annotation is read does.
            val past = annotationEnd(src, code, types, k)
            // Read in the code alone, a comment's line breaks kept: a comment between the colon and the name is no part of it.
            val written = (k + 6 until past).map { if (code[it] || src[it] == '\n') src[it] else ' ' }
            val name = written.joinToString("").substringBefore('(').trimEnd()
            k = if (past > k && (name.trim() !in MODIFIER_WORDS || '\n' !in name)) past else k + 6
            end = k
            continue
        }
        if (!comment(k)) return end
        var c = k
        var n: Int
        var breaks: Int
        while (true) {
            // A line comment's mask ends at its line break; a block comment's after its `*/`.
            while (c < src.length && !code[c]) c++
            while (c > k && isSpace(src[c - 1])) c--
            n = c
            breaks = 0
            while (n < src.length && isSpace(src[n])) if (src[n++] == '\n') breaks++
            if (n < src.length && breaks < 2 && comment(n)) {
                c = n
                continue
            }
            break
        }
        if (breaks < 2 && n < src.length && !src.startsWith("@file:", n)) return end
        end = c
        k = c
    }
}

/** The spaces and line breaks the head of a file is read past: ASCII only. */
private fun isSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C'
