package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.regex

/*
 * The rewrite of an HTML string to a call of `interpolate`, and the edits it brings: the core names
 * the file may use, the imports, and the per cent signs.
 */

internal const val DOMAIN = "io.github.markusaugust.streamlord.core.domain"

/**
 * Whether [name] in [src] means something other than core's own, read once per file by
 * [shadowedInFile]: an import of it from elsewhere, by name or as an alias, or a declaration of it.
 * A star import from elsewhere does not count, since nothing says the package has the name.
 */
internal fun shadowsCore(
    src: String,
    name: String,
): Boolean {
    val facts = fileFacts(src)
    return facts.taken.getOrPut(name) { shadowedInFile(src, facts.code, facts.types, name, stars = false) }
}

/**
 * The names [src] imports names of core's domain under, each with the name it stands for:
 * `import io.github.markusaugust.streamlord.core.domain.Html as Page` gives `Page` to `Html`, one without `as` `Html` to itself.
 */
internal fun coreAliases(src: String): Map<String, String> = coreAliasesOf(fileFacts(src).imports)

/** Those of [imports], as [importsIn] reads them, that name one of core's domain, each with its name there. */
internal fun coreAliasesOf(imports: Map<String, String>): Map<String, String> =
    imports.filterValues { it.substringBeforeLast('.') == DOMAIN }.mapValues { it.value.substringAfterLast('.') }

/**
 * Core's [name] and each alias the file imports it under that no function of the file is declared by, which a call may
 * mean instead: `page` of `import ...interpolate as page`. Whether a call by one of them is core's is [coreCallAt]'s.
 */
internal fun coreNames(
    src: String,
    name: String,
): Set<String> {
    val facts = fileFacts(src)
    val aliases = coreAliases(src).filter { (alias, of) -> of == name && facts.functions[alias].isNullOrEmpty() }.keys
    return aliases + name
}

/**
 * Whether the call of [name] written [written] at [at] is core's [name]: after core's package ([qualified]), bare where the
 * file takes the name from nowhere else, or by one of [coreNames] that no value of the same name in sight at [at] hides.
 */
internal fun coreCallAt(
    src: String,
    name: String,
    written: String,
    at: Int,
    qualified: Boolean = false,
): Boolean =
    when {
        qualified -> true
        written == name -> !shadowsCore(src, name)
        else -> written in coreNames(src, name) && declarationOf(src, written, at) == null
    }

/** Whether [src] declares [name] anywhere, a member or a local too, which takes the name from an import where it is seen. */
internal fun declaredInFile(
    src: String,
    name: String,
): Boolean {
    val facts = fileFacts(src)
    return name in facts.names || !facts.functions[name].isNullOrEmpty()
}

/**
 * The calls in [src] of [names], as [findCallSites] finds them, with a call of `interpolate` by an alias among them, named
 * `interpolate`: `page(...)` of `import ...interpolate as page`.
 */
internal fun interpolateCallSites(
    src: String,
    names: Set<String>,
    lex: KotlinLex,
): List<CallSite> {
    val aliases = if ("interpolate" in names) coreNames(src, "interpolate") - "interpolate" else emptySet()
    if (aliases.isEmpty()) return findCallSites(src, names, lex)
    return findCallSites(src, names + aliases, lex).map { site -> if (site.name in aliases) site.copy(name = "interpolate") else site }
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
 * `java.math.BigDecimal`, and `Page?` of an alias of core's `Html` as `io.github.markusaugust.streamlord.core.domain.Html?`.
 */
internal fun coreType(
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
 * [text] written with core's [name] where it starts with a call to it, under that name or an alias
 * the file imports it by: `T(x)` as `Trusted(x)`. Null where [text] starts with no call to core's [name].
 */
internal fun asCoreCall(
    src: String,
    text: String,
    name: String,
): String? {
    // Written with core's package, the name is core's whatever the file imports.
    val qualified = text.trimStart().removePrefix("$DOMAIN.").takeIf { it.length < text.trimStart().length }
    val m = CALLEE.find(qualified ?: text) ?: return null
    val callee = m.groupValues[2]
    val rest = (qualified ?: text).substring(CALLEE.groupRange(qualified ?: text, m, 2)!!.last + 1 + m.groupValues[1].length)
    return when {
        qualified != null -> if (callee == name) name + rest else null
        callee == name -> if (shadowsCore(src, name)) null else name + rest
        coreAliases(src)[callee] == name -> name + rest
        else -> null
    }
}

private val CALLEE = regex("""^(`?)([\p{L}_][\p{L}\p{Nd}_]*)\1\s*\(""")

/** Whether [text] is one call to core's [name], under that name or an alias: `Trusted(x)`, `T(x)`. */
internal fun coreCall(
    src: String,
    text: String,
    name: String,
): Boolean = asCoreCall(src, text, name)?.let { wholeCall(it, name) } == true

/** Whether [d] is set to a call to core's `interpolate` or `Trusted`: by an alias, or by a name nothing else in [src] takes. */
internal fun setToCore(
    src: String,
    d: Declaration,
): Boolean = d.markup && (d.aliased || !shadowsCore(src, if (d.trusted) "Trusted" else "interpolate"))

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
 * Whether something other than core's domain takes [name] in [src]: an import of it from elsewhere,
 * by name or as an alias, or a `fun`, `class`, `object`, `interface` or `typealias` of that name at
 * the top of the file. An import of core's own name settles it, since an explicit import wins.
 * With [stars], as a fix asks it, a star import from outside Streamlord counts where the file
 * already uses the name: an explicit import the fix adds wins over a star import, so the one risk is
 * that it takes the name from uses that meant the star import's. With no use there is nothing to
 * take, and the import is unambiguous.
 */
private fun shadowedInFile(
    src: String,
    code: BooleanArray,
    types: IntArray,
    name: String,
    stars: Boolean = true,
): Boolean {
    importsIn(src, code)[name]?.let { return it != "$DOMAIN.$name" }
    if (stars && importTargets(src, code).any { it.endsWith(".*") && !it.startsWith("io.github.markusaugust.streamlord.") } &&
        usedInCode(src, code, name)
    ) {
        return true
    }
    val declaration = regex("""\b(?:fun|class|object|interface|typealias)\s+(?:<[^>]*>\s*)?(`?)${Regex.escape(name)}\1(?![\p{L}\p{Nd}_])""")
    for (m in declaration.findAll(src)) {
        if (!code[m.range.first]) continue
        // An extension's receiver, `fun String.then()` or `fun Html?.x()`, declares no type of its name. One with type
        // arguments, `fun <T> Html<T>.x()`, is of another type than core's, which takes none.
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

/**
 * Whether the code of [src] uses [name] as a bare name, templates included: a call of
 * `interpolate`, or `Trusted` called or named as a type. A qualified name, an import's among them,
 * is not one.
 */
private fun usedInCode(
    src: String,
    code: BooleanArray,
    name: String,
    except: IntRange = IntRange.EMPTY,
): Boolean {
    val call = name == "interpolate"
    var k = src.indexOf(name)
    while (k >= 0) {
        val before = src.getOrNull(k - 1)
        val after = k + name.length
        val word =
            code[k] &&
                (before == null || !(before.isLetterOrDigit() || before == '_' || before == '.')) &&
                src.getOrNull(after)?.let { it.isLetterOrDigit() || it == '_' } != true
        if (word && k !in except && (!call || src.substring(after).trimStart().startsWith("("))) return true
        k = src.indexOf(name, k + 1)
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

/** The package of streamlord-html, whose helpers the expression fixes write. */
internal const val HTML_PACKAGE = "io.github.markusaugust.streamlord.html"

/** Whether [src] sees [name] of [pkg] without its package: imported by name or with the whole package, or declared in [pkg]. */
internal fun imports(
    src: String,
    pkg: String,
    name: String,
): Boolean {
    val code = fileFacts(src).code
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
