package no.sobernetics.streamlord.core.domain

/**
 * The comments a template engine removes from [html], as that engine reads the text around them: an opener in
 * one of its strings, or in text it passes through unread, opens nothing, and a comment ends where the engine
 * ends it. The engine is named by its comment's [opener]: `@*` Razor, `{{--` Blade, `#*` Velocity, `{{/* */}}` Go,
 * `<%#` ERB and EJS. Where the engine's code or comment never closes, the engine fails the page or reads the rest
 * as that code, so no opener after it is a comment here. Each reading was held to the engine run on the same text.
 */
internal class EngineComments(
    private val html: String,
    private val opener: String,
) {
    private val starts = ArrayList<Int>()
    private val ends = ArrayList<Int>()

    init {
        // ERB's and EJS's tags hold no strings of their own: each ends at the first `%>`, a comment too.
        when (opener) {
            "@*" -> razor()
            "{{--" -> blade()
            "#*" -> velocity()
            "{{/*" -> go()
            else -> byOpener("%>")
        }
    }

    /**
     * Where the comment that starts at [at] ends, or the one that holds the opener standing at [at], which the
     * engine reads as the comment's text; or -1.
     */
    fun endAt(at: Int): Int {
        val k = starts.binarySearch(at).let { if (it >= 0) it else -it - 2 }
        if (k < 0 || at >= ends[k]) return -1
        return if (starts[k] == at || html.startsWith(opener, at)) ends[k] else -1
    }

    /** Records the comment from [start] to [end], and gives where the reading goes on: the end of the text for one that never closes. */
    private fun comment(
        start: Int,
        end: Int,
    ): Int {
        if (end < 0) return html.length
        starts += start
        ends += end
        return end
    }

    /** Past [close] from [from], or -1. */
    private fun past(
        close: String,
        from: Int,
    ): Int = html.indexOf(close, from).let { if (it < 0) -1 else it + close.length }

    private fun lineEnd(at: Int): Int = html.indexOf('\n', at).let { if (it < 0) html.length else it }

    private fun byOpener(close: String) {
        var i = html.indexOf(opener)
        while (i >= 0) i = html.indexOf(opener, comment(i, past(close, i + opener.length)))
    }

    /**
     * What Razor reads at a point: markup, the page's or a tag's in code, or C# code in brackets. Kept on a stack,
     * not in calls, as markup and code may nest as deep as a page goes.
     */
    private class RazorFrame(
        val code: Boolean,
        /** For code: what goes on after its closing bracket, [CHAIN] or [EXPRESSION], or 0. */
        val after: Int = 0,
        /** For markup in code: the tag that opened it, or empty for a `@:` line. */
        val tag: String = "",
    ) {
        val brackets = StringBuilder()
        var statement = false
        var depth = 0
        var first = true
    }

    /**
     * Razor: `@@` writes an `@`, and C# code, `@{ }`, `@( )`, `@if (...) { } else { }` or `@a.b("x")` where no letter
     * stands before the `@`, holds strings and comments of its own. Where a statement starts in a block, a tag or `@:`
     * starts markup again, as `@<p>` does anywhere. A `@*` in markup or in code is a comment. An implicit expression,
     * `@a.b("x")`, holds no space but the one after `await`, and ends before a `<`, which starts a tag: Razor reads
     * `@Foo<T>("x")` as `@Foo`, a `<T>` tag and text, so a generic call is C# only in `@( )` or a block
     * (https://learn.microsoft.com/aspnet/core/mvc/views/razor#implicit-razor-expressions).
     */
    private fun razor() {
        val frames = ArrayList<RazorFrame>()
        var i = 0
        while (i < html.length) {
            val frame = frames.lastOrNull()
            i = if (frame?.code == true) razorCode(frames, frame, i) else razorMarkup(frames, frame, i)
        }
    }

    private fun razorMarkup(
        frames: ArrayList<RazorFrame>,
        frame: RazorFrame?,
        i: Int,
    ): Int {
        val c = html[i]
        if (c == '@') return razorAt(frames, i)
        if (frame == null) return i + 1
        val tag = frame.tag
        when {
            tag.isEmpty() -> {
                if (c == '\n') frames.removeAt(frames.size - 1)
            }

            c == '<' && html.startsWith(tag, i + 1) && !html.getOrNull(i + 1 + tag.length).isNameChar() -> {
                frame.depth++
                return i + 1 + tag.length
            }

            c == '<' && html.getOrNull(i + 1) == '/' && html.startsWith(tag, i + 2) &&
                !html.getOrNull(i + 2 + tag.length).isNameChar() && --frame.depth == 0 -> {
                frames.removeAt(frames.size - 1)
                return past(">", i).takeIf { it >= 0 } ?: html.length
            }

            frame.first && c == '>' -> {
                frame.first = false
                if (tag.lowercase() in VOID_ELEMENTS || html[i - 1] == '/') frames.removeAt(frames.size - 1)
            }
        }
        return i + 1
    }

    private fun razorAt(
        frames: ArrayList<RazorFrame>,
        at: Int,
    ): Int {
        when (html.getOrNull(at + 1)) {
            '@' -> return at + 2
            '*' -> return comment(at, past("*@", at + 2))
            '{', '(' -> return code(frames, at + 1, 0)
        }
        // After a letter or a digit, as in an e-mail address, a name is text.
        if (html.getOrNull(at - 1)?.isLetterOrDigit() == true) return at + 1
        var k = identifierEnd(at + 1)
        if (k == at + 1) return at + 1
        val word = html.substring(at + 1, k)
        if (word == "await") {
            // The one space an implicit expression holds: `@await Html.PartialAsync("x")` is one expression.
            var j = k
            while (html.getOrNull(j) == ' ' || html.getOrNull(j) == '\t') j++
            if (j > k) identifierEnd(j).takeIf { it > j }?.let { k = it }
        }
        return goOn(frames, k, if (word in RAZOR_BLOCKS) CHAIN else EXPRESSION)
    }

    /**
     * Past what goes on from [from] after a keyword or a closing bracket: a condition or a block, and `else`, `catch`,
     * `finally` or `while` after it, for [CHAIN]; `.name`, `(...)` or `[...]` with no space, for [EXPRESSION].
     */
    private fun goOn(
        frames: ArrayList<RazorFrame>,
        from: Int,
        after: Int,
    ): Int {
        var k = from
        while (true) {
            if (after == CHAIN) {
                var j = k
                while (j < html.length && html[j].isWhitespace()) j++
                val word = html.substring(j, identifierEnd(j))
                when {
                    html.getOrNull(j) == '(' || html.getOrNull(j) == '{' -> return code(frames, j, CHAIN)
                    word in RAZOR_CHAIN -> k = j + word.length
                    else -> return k
                }
            } else {
                when (html.getOrNull(k)) {
                    '(', '[' -> return code(frames, k, EXPRESSION)
                    '.' -> k = identifierEnd(k + 1).takeIf { it > k + 1 } ?: return k
                    else -> return k
                }
            }
        }
    }

    private fun code(
        frames: ArrayList<RazorFrame>,
        open: Int,
        after: Int,
    ): Int {
        frames += RazorFrame(code = true, after = after)
        return open
    }

    /**
     * One step of C# as Razor reads it: `"..."`, `@"..."`, a character, `//` and `/* */` hold no bracket and no
     * comment of Razor's, and Razor reads `$"{"@*"}"` as two strings too.
     */
    private fun razorCode(
        frames: ArrayList<RazorFrame>,
        frame: RazorFrame,
        i: Int,
    ): Int {
        val c = html[i]
        val brackets = frame.brackets
        val markup =
            html.startsWith("@<", i) ||
                (
                    frame.statement && brackets.last() == '{' &&
                        (html.startsWith("@:", i) || (c == '<' && html.getOrNull(i + 1)?.isLetter() == true))
                )
        frame.statement = markup || c == '{' || c == '}' || c == ';' || (frame.statement && c.isWhitespace())
        if (markup) {
            val at = if (c == '@' && html[i + 1] == '<') i + 1 else i
            val line = html.startsWith("@:", at)
            var nameEnd = at + 1
            while (!line && html.getOrNull(nameEnd).isNameChar()) nameEnd++
            frames += RazorFrame(code = false, tag = if (line) "" else html.substring(at + 1, nameEnd))
            return if (line) at + 2 else at
        }
        return when {
            c == '(' || c == '[' || c == '{' -> {
                brackets.append(c).let { i + 1 }
            }

            c == ')' || c == ']' || c == '}' -> {
                brackets.setLength(brackets.length - 1)
                if (brackets.isNotEmpty()) return i + 1
                frames.removeAt(frames.size - 1)
                if (frame.after == 0) i + 1 else goOn(frames, i + 1, frame.after)
            }

            html.startsWith("@*", i) -> {
                comment(i, past("*@", i + 2))
            }

            html.startsWith("@\"", i) -> {
                verbatimEnd(i + 2)
            }

            c == '"' -> {
                quotedEnd(i + 1, '"', lines = false).takeIf { it >= 0 } ?: lineEnd(i)
            }

            c == '\'' -> {
                charEnd(i).takeIf { it > i } ?: (i + 1)
            }

            html.startsWith("//", i) -> {
                lineEnd(i)
            }

            html.startsWith("/*", i) -> {
                past("*/", i + 2).takeIf { it >= 0 } ?: html.length
            }

            else -> {
                i + 1
            }
        }
    }

    private fun Char?.isNameChar(): Boolean = this != null && (isLetterOrDigit() || this == '-' || this == ':')

    /** Past a C# verbatim string's closing quote, where `""` is a quote inside it. */
    private fun verbatimEnd(from: Int): Int {
        var i = from
        while (i < html.length) {
            if (html[i] == '"') {
                if (html.getOrNull(i + 1) != '"') return i + 1
                i++
            }
            i++
        }
        return html.length
    }

    /** Past a C# character, `'a'` or `'\n'`; or [at] where the quote opens none. */
    private fun charEnd(at: Int): Int {
        val close = if (html.getOrNull(at + 1) == '\\') html.indexOf('\'', at + 3) else at + 2
        return if (close in at + 2..at + 8 && html.getOrNull(close) == '\'' && '\n' !in html.substring(at, close)) close + 1 else at
    }

    /** Past the [quote] that closes a string from [from], or -1 where the text, or without [lines] the line, ends first. */
    private fun quotedEnd(
        from: Int,
        quote: Char,
        lines: Boolean,
        escapes: Boolean = true,
    ): Int {
        var i = from
        while (i < html.length) {
            val c = html[i]
            if (c == quote) return i + 1
            if (c == '\n' && !lines) return -1
            i += if (c == '\\' && escapes) 2 else 1
        }
        return -1
    }

    private fun identifierEnd(from: Int): Int {
        var i = from
        while (i < html.length && (html[i].isLetterOrDigit() || html[i] == '_' || (html[i] == '-' && opener == "#*"))) i++
        return if (i > from && html[from].isDigit()) from else i
    }

    /**
     * Blade sets `@verbatim` and then `@php` blocks aside before it removes comments, each the shortest from an
     * opener no `@` stands before (BladeCompiler::storeUncompiledBlocks). A comment may hold such a block.
     */
    private fun blade() {
        val verbatim = bladeBlocks(null, "@verbatim", "@endverbatim")
        val aside = bladeBlocks(verbatim, "@php", "@endphp") ?: verbatim
        var i = 0
        while (true) {
            val start = outside(aside, "{{--", i) ?: return
            val end = outside(aside, "--}}", start + 4) ?: return
            i = comment(start, end + 4)
        }
    }

    /**
     * Where the blocks from [open] to [close] that Blade finds, with the blocks of [aside] set aside, and those, end,
     * by each index they hold; or null where there are none. A block set aside leaves a placeholder that ends in an `@`.
     */
    private fun bladeBlocks(
        aside: IntArray?,
        open: String,
        close: String,
    ): IntArray? {
        var blocks = aside
        var i = 0
        while (true) {
            val start = outside(aside, open, i) { it > 0 && (html[it - 1] == '@' || aside?.get(it - 1) == it) } ?: return blocks
            val end = outside(aside, close, start + open.length)?.plus(close.length) ?: return blocks
            if (blocks == null) blocks = aside?.copyOf() ?: IntArray(html.length) { -1 }
            for (k in start until end) blocks[k] = maxOf(blocks[k], end)
            i = end
        }
    }

    /** Where [text] first stands from [from], outside the blocks set aside and not where [skip] says; or null. */
    private fun outside(
        aside: IntArray?,
        text: String,
        from: Int,
        skip: (Int) -> Boolean = { false },
    ): Int? {
        var i = html.indexOf(text, from)
        while (i >= 0) {
            val end = aside?.get(i) ?: -1
            if (end < 0 && !skip(i)) return i
            i = html.indexOf(text, maxOf(i + 1, end))
        }
        return null
    }

    /**
     * Velocity: `##` comments out the rest of its line, `#[[ ]]#` is written unread, and the arguments of a
     * directive, `#set(...)`, or a method, `$a.b(...)`, hold strings. A comment ends at the first `*#` that is
     * not the star of a `#*` in it, so `#*#### x ####*#` does not end on its line.
     */
    private fun velocity() {
        var i = 0
        while (i < html.length) {
            i =
                when {
                    html.startsWith("##", i) -> lineEnd(i)
                    html.startsWith("#*", i) -> comment(i, velocityCommentEnd(i + 2))
                    html.startsWith("#[[", i) -> past("]]#", i + 3).takeIf { it >= 0 } ?: html.length
                    html[i] == '#' -> velocityDirective(i)
                    html[i] == '$' -> velocityReference(i)
                    else -> i + 1
                }
        }
    }

    private fun velocityCommentEnd(from: Int): Int {
        var i = from
        while (i < html.length - 1) {
            when {
                html[i] == '#' && html[i + 1] == '*' -> i += 2
                html[i] == '*' && html[i + 1] == '#' -> return i + 2
                else -> i++
            }
        }
        return -1
    }

    /** Past `#name(...)` or `#{name}(...)`, the arguments after any space; or past the `#`. `#end` and `#else` take none. */
    private fun velocityDirective(at: Int): Int {
        val braced = html.getOrNull(at + 1) == '{'
        val name = at + if (braced) 2 else 1
        var k = identifierEnd(name)
        if (k == name || html.substring(name, k).let { it == "end" || it == "else" }) return at + 1
        if (braced && html.getOrNull(k++) != '}') return at + 1
        while (k < html.length && html[k].isWhitespace()) k++
        return if (html.getOrNull(k) == '(') velocityArguments(k) else at + 1
    }

    /** Past `$a.b("x")[0]`, `$!a` or `${a.b()}`: a `(` opens arguments only after a method's name, with no space. */
    private fun velocityReference(at: Int): Int {
        var k = at + 1
        if (html.getOrNull(k) == '!') k++
        if (html.getOrNull(k) == '{') k++
        k = identifierEnd(k).takeIf { it > k } ?: return at + 1
        var method = false
        while (true) {
            k =
                when (html.getOrNull(k)) {
                    '.' -> identifierEnd(k + 1).takeIf { it > k + 1 }?.also { method = true } ?: return k
                    '(' -> if (method) velocityArguments(k).also { method = false } else return k
                    '[' -> velocityArguments(k).also { method = false }
                    else -> return maxOf(k, at + 1)
                }
        }
    }

    /** Past the bracket that closes the one at [open], over strings in either quote, which may span lines; or the end of the text. */
    private fun velocityArguments(open: Int): Int {
        var depth = 0
        var i = open
        while (i < html.length) {
            val c = html[i]
            if (c == '(' || c == '[' || c == '{') depth++
            if ((c == ')' || c == ']' || c == '}') && --depth == 0) return i + 1
            i =
                if (c == '"' ||
                    c == '\''
                ) {
                    quotedEnd(i + 1, c, lines = true, escapes = false).takeIf { it >= 0 } ?: return html.length
                } else {
                    i + 1
                }
        }
        return html.length
    }

    /**
     * Go: a comment `/* */` follows `{{` or `{{- ` at once and ends at its first closer, which the braces must follow;
     * an action ends at the first `}}` outside its strings. Go fails a template where either is not so.
     */
    private fun go() {
        var i = html.indexOf("{{")
        while (i >= 0) {
            var k = i + 2
            if (html.getOrNull(k) == '-' && html.getOrNull(k + 1)?.let { it in GO_SPACE } == true) k += 2
            if (!html.startsWith("/*", k)) {
                i = html.indexOf("{{", goActionEnd(k) ?: return)
                continue
            }
            val close = html.indexOf("*/", k + 2)
            val end =
                when {
                    close < 0 -> return
                    html.startsWith("}}", close + 2) -> close + 4
                    html.getOrNull(close + 2)?.let { it in GO_SPACE } == true && html.startsWith("-}}", close + 3) -> close + 6
                    else -> return
                }
            i = html.indexOf("{{", comment(i, end))
        }
    }

    /** Past the `}}` that ends an action from [from], over its strings; or null where Go fails the template first. */
    private fun goActionEnd(from: Int): Int? {
        var i = from
        while (i < html.length) {
            i =
                when (html[i]) {
                    '"', '\'' -> quotedEnd(i + 1, html[i], lines = false).takeIf { it >= 0 } ?: return null
                    '`' -> html.indexOf('`', i + 1).takeIf { it >= 0 }?.plus(1) ?: return null
                    '}' -> if (html.getOrNull(i + 1) == '}') return i + 2 else i + 1
                    else -> i + 1
                }
        }
        return null
    }

    private companion object {
        /** Razor's keywords that C# follows: a condition and a block, `@if (x) { }`, or a block alone, `@functions { }`. */
        val RAZOR_BLOCKS = setOf("if", "for", "foreach", "while", "switch", "using", "lock", "try", "do", "functions", "code")

        /** The words that go on with a block after it closes: `} else if (y) {`, `} catch (e) {`, `} while (x);`. */
        val RAZOR_CHAIN = setOf("else", "if", "catch", "finally", "while")

        /** What goes on after Razor code closes: a keyword's chain of blocks, or an expression's members. */
        const val CHAIN = 1
        const val EXPRESSION = 2

        /** The elements Razor ends markup in code after, with no end tag: `@if (x) { <br> }`. */
        val VOID_ELEMENTS =
            setOf(
                "area",
                "base",
                "br",
                "col",
                "command",
                "embed",
                "hr",
                "img",
                "input",
                "keygen",
                "link",
                "meta",
                "param",
                "source",
                "track",
                "wbr",
            )

        /** The space Go's trim marker takes beside its `-`. */
        const val GO_SPACE = " \t\r\n"
    }
}
