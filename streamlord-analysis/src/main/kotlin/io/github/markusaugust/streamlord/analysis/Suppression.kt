package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.regex

/**
 * Every `@Suppress` of the Kotlin text [src] and what it silences, as far as the text shows it for certain: a host that reads
 * Kotlin's tree answers through [Source.suppressed] first. Where the text leaves the element in doubt, the annotation is
 * read as silencing nothing, so a message stays that Kotlin would silence, and none goes that it keeps.
 */
internal fun suppressions(src: String): List<Suppression> {
    if ("Suppress" !in src) return emptyList()
    return SuppressionReader(src, lexKotlin(src)).read()
}

/**
 * What a `@Suppress` silences: the inspections it [names], in what it stands on, from its `@` at [start] to just past the end of
 * that declaration, parameter, statement or expression, [end]. `@file:Suppress` stands on the whole file, from 0 to its length.
 */
internal class Suppression(
    val start: Int,
    val end: Int,
    val names: List<String>,
)

private val SUPPRESS =
    regex("""@(?:(file:)|(?:field|get|set|param|property|setparam|receiver|delegate|all):)?(?:kotlin\.)?Suppress(?![\w$])""")

/** The words that make what follows them a declaration, past its modifiers. */
private val DECLARES = setOf("fun", "val", "var", "class", "interface", "object", "typealias", "constructor", "init")

private val MODIFIERS =
    setOf(
        "public",
        "private",
        "internal",
        "protected",
        "open",
        "final",
        "abstract",
        "sealed",
        "data",
        "enum",
        "annotation",
        "inner",
        "value",
        "inline",
        "override",
        "suspend",
        "tailrec",
        "operator",
        "infix",
        "external",
        "const",
        "lateinit",
        "vararg",
        "noinline",
        "crossinline",
        "expect",
        "actual",
        "companion",
    )

/** Words that begin an expression this reader does not follow to its end. */
private val UNFOLLOWED = setOf("if", "when", "try", "object", "fun", "return", "throw", "break", "continue", "do", "while", "for")

/** The head of an enum class, up to the brace of its body. */
private val ENUM_HEAD = regex("""\benum\s+class\b[^{}]*$""")

/** The text before a loop's parentheses. */
private val FOR_HEAD = regex("""\bfor\s*$""")

/** The text before the parentheses of a condition or a catch, whose body is no statement start. */
private val CONDITION_HEAD = regex("""\b(?:if|while|for|when|catch)\s*$""")

/** The `in` after a loop's variable. */
private val LOOP_IN = regex("""\s+in\b""")

/** A keyword that declares, ending the text before a name: `fun`, `class` or `interface`, a type parameter list, a receiver. */
private val DECLARING_KEYWORD = regex("""(?:fun|class|interface)(?:\s+<[^()]*>)?\s*(?:[\w.`]+\.)?$""")

/** The same, before the name's own start. */
private val DECLARED_NAME = regex("""\b(?:fun|class|interface)\s+(?:<[^()]*>\s*)?(?:[\w`]+\.)*$""")

/** What a line ending in one of these goes on with on the next. */
private const val OPEN_AT_LINE_END = "=([{,.+-*/%&|!?:"

private class SuppressionReader(
    val src: String,
    val lex: KotlinLex,
) {
    val n = src.length

    /** The innermost bracket open at each offset of code, or -1. */
    val opener = IntArray(n) { -1 }

    init {
        val stack = ArrayList<Int>()
        for (k in 0 until n) {
            opener[k] = stack.lastOrNull() ?: -1
            if (!lex.mask[k]) continue
            when (src[k]) {
                '(', '[', '{' -> stack += k
                ')', ']', '}' -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            }
        }
    }

    fun code(k: Int) = k in 0 until n && lex.mask[k]

    /** Whether the line break at [k] ends a line of code: not one inside a string or a block comment. */
    fun lineBreak(k: Int): Boolean {
        if (src[k] != '\n') return false
        if (lex.mask[k]) return true
        if (!lex.comments[k]) return false
        var c = k
        while (c > 0 && lex.comments[c - 1]) c--
        return src.startsWith("//", c)
    }

    /** The first code at or after [k], past white space and comments; [n] at the end. */
    fun next(k: Int): Int {
        var i = k
        while (i < n && (src[i].isWhitespace() || (!lex.mask[i] && lex.comments[i]))) i++
        return i
    }

    /** The last code before [k], past white space and comments; -1 at the start. */
    fun previous(k: Int): Int {
        var i = k - 1
        while (i >= 0 && (src[i].isWhitespace() || (!lex.mask[i] && lex.comments[i]))) i--
        return i
    }

    fun breaksBetween(
        from: Int,
        to: Int,
    ) = (from until to).any { lineBreak(it) }

    /** Just past the bracket that closes the one at [k], or -1 where none does. */
    fun closing(k: Int): Int {
        var depth = 0
        for (i in k until n) {
            if (!lex.mask[i]) continue
            when (src[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (--depth == 0) return i + 1
            }
        }
        return -1
    }

    fun word(k: Int): String {
        var e = k
        while (e < n && (src[e].isLetterOrDigit() || src[e] == '_')) e++
        return src.substring(k, e)
    }

    /** Whether the `@` at [k] opens an annotation, and not a label's `this@Outer` or `return@forEach`. */
    fun annotationAt(k: Int) = code(k) && src[k] == '@' && (k == 0 || !(src[k - 1].isLetterOrDigit() || src[k - 1] == '_'))

    /** Just past the annotation at [k]: its use-site target, its name, and its arguments where they follow the name at once. */
    fun annotationEnd(k: Int): Int {
        var i = k + 1
        if (i < n && src[i] == '[') return closing(i)
        val target = word(i)
        if (target.isNotEmpty() && src.startsWith(":", i + target.length) && !src.startsWith("::", i + target.length)) {
            i += target.length + 1
        }
        while (i < n) {
            val w = word(i)
            if (w.isEmpty()) return -1
            i += w.length
            if (i < n && src[i] == '.' && i + 1 < n && src[i + 1].isLetter()) i++ else break
        }
        if (i < n && src[i] == '<') {
            var depth = 0
            while (i < n) {
                if (src[i] == '<') depth++
                if (src[i] == '>' && --depth == 0) break
                if (src[i] in "(){};=\n") return -1
                i++
            }
            i++
        }
        if (i < n && src[i] == '(') return closing(i)
        return i
    }

    fun read(): List<Suppression> {
        val out = ArrayList<Suppression>()
        for (m in SUPPRESS.findAll(src)) {
            val at = m.range.first
            if (!annotationAt(at)) continue
            val end = annotationEnd(at)
            if (end < 0) continue
            val names =
                lex.strings
                    .filter { it.start > m.range.last && it.end <= end }
                    .map { it.text }
            if (m.groups[1] != null) {
                if (inFileHead(at)) out += Suppression(0, n, names)
                continue
            }
            val reach = reach(at, end) ?: continue
            out += Suppression(at, reach, names)
        }
        return out
    }

    /** Whether nothing but other file annotations stands before [at], where Kotlin takes a `@file:` one. */
    fun inFileHead(at: Int): Boolean {
        var k = next(0)
        if (src.startsWith("#!", k)) k = next(src.indexOf('\n', k).let { if (it < 0) n else it })
        while (k < at) {
            if (!annotationAt(k) || !src.startsWith("file:", k + 1)) return false
            k = next(annotationEnd(k).takeIf { it > k } ?: return false)
        }
        return k == at
    }

    /** Where the element the annotation from [at] to [end] stands on ends, or null where the text leaves it in doubt. */
    fun reach(
        at: Int,
        end: Int,
    ): Int? {
        // Past the other annotations and the modifiers to the element itself.
        var k = next(end)
        while (annotationAt(k)) k = next(annotationEnd(k).takeIf { it > k } ?: return null)
        val element = k
        while (word(k) in MODIFIERS) k = next(k + word(k).length)
        val declares = word(k)
        val open = opener[at]
        val bracket = if (open < 0) '{' else src[open]
        if (bracket == '(') {
            val before = previous(open)
            val head = src.substring(maxOf(0, before - 40), before + 1)
            return when {
                FOR_HEAD.containsMatchIn(head) -> {
                    if (next(open + 1) == at) loopVariableEnd(element) else expressionEnd(element)
                }

                parameterList(open) -> {
                    itemEnd(element)
                }

                else -> {
                    expressionEnd(element)
                }
            }
        }
        if (bracket == '[') return expressionEnd(element)
        // An enum's entries are a list, each ended by its comma.
        if (open >= 0 && declares !in DECLARES &&
            ENUM_HEAD.containsMatchIn(src.substring(maxOf(0, open - 200), open))
        ) {
            return itemEnd(element)
        }
        val starts = statementStart(at)
        // A primary constructor's annotation stands in its class's head: the body after it is the class's.
        if (declares == "constructor" && !starts) {
            val params = next(k + declares.length)
            return if (params < n && src[params] == '(') trimmed(closing(params)) else null
        }
        if (declares in DECLARES) return statementEnd(element, declares)
        if (!starts) return expressionEnd(element)
        if (breaksBetween(end, element)) return statementEnd(element, null)
        return expressionEnd(element)
    }

    /** Whether the bracket at [open] holds the parameters of a function, a constructor or a class. */
    fun parameterList(open: Int): Boolean {
        val before = previous(open)
        if (before < 0) return false
        var s = before
        if (src[s] == '>') {
            var depth = 0
            while (s >= 0) {
                if (src[s] == '>') depth++
                if (src[s] == '<' && --depth == 0) break
                s--
            }
            s = previous(s)
        }
        if (s < 0 || !(src[s].isLetterOrDigit() || src[s] == '_' || src[s] == '`')) return false
        var w = s
        while (w > 0 && (src[w - 1].isLetterOrDigit() || src[w - 1] == '_' || src[w - 1] == '`')) w--
        val name = src.substring(w, s + 1)
        if (name == "constructor") return true
        val ahead = previous(w)
        return DECLARING_KEYWORD.containsMatchIn(src.substring(maxOf(0, ahead - 60), ahead + 1) + " ") ||
            DECLARED_NAME.containsMatchIn(src.substring(maxOf(0, w - 80), w))
    }

    /** Whether the annotation at [at] begins a statement or a declaration of its block, its class or the file. */
    fun statementStart(at: Int): Boolean {
        val p = previous(at)
        if (p < 0) return true
        val c = src[p]
        if (c == '{' || c == '}' || c == ';') return true
        if (!breaksBetween(p, at)) return false
        if (c == ')') {
            val open = opener[p]
            val head = if (open > 0) src.substring(maxOf(0, open - 12), open) else ""
            if (CONDITION_HEAD.containsMatchIn(head)) return false
            return true
        }
        // A `when` branch's or a lambda's body on the lines after its arrow is a statement of its own.
        if (src.startsWith("->", p - 1)) return true
        return !endsOpen(p)
    }

    /** The end of an entry of a list in brackets: at its comma or at the closing bracket. */
    fun itemEnd(k: Int): Int? {
        var i = k
        while (i < n) {
            if (code(i)) {
                when (src[i]) {
                    '(', '[', '{' -> i = closing(i).takeIf { it > 0 }?.let { it - 1 } ?: return null
                    ',', ';', ')', ']', '}' -> return trimmed(i)
                    '<' -> i = typeArgumentsEnd(i) ?: i
                }
            }
            i++
        }
        return null
    }

    /** The end of a loop's variable, before its `in`. */
    fun loopVariableEnd(k: Int): Int? {
        val m = LOOP_IN.find(src, k) ?: return null
        return trimmed(m.range.first)
    }

    /** Just past `<...>` at [k] where it holds a type's arguments, or null. */
    fun typeArgumentsEnd(k: Int): Int? {
        var depth = 0
        for (i in k until minOf(n, k + 200)) {
            when (src[i]) {
                '<' -> depth++
                '>' -> if (--depth == 0) return i
                '(', ')', '{', '}', ';', '=', '\n', '&', '|' -> return null
            }
        }
        return null
    }

    /**
     * The end of the statement or declaration from [k]: at the bracket that closes its block, a `;`, or a line break the next
     * line does not go on from. A property's getter and setter on the lines after it are its own.
     */
    fun statementEnd(
        k: Int,
        declares: String?,
    ): Int? {
        var i = k
        while (i < n) {
            if (lineBreak(i)) {
                if (!goesOn(i, declares)) return trimmed(i)
            } else if (code(i)) {
                when (src[i]) {
                    '(', '[', '{' -> i = closing(i).takeIf { it > 0 }?.let { it - 1 } ?: return null
                    ')', ']', '}', ';' -> return trimmed(i)
                }
            }
            i++
        }
        return trimmed(n)
    }

    /** Whether a line whose code ends at [p] needs the next to go on: it ends in an operator, `x++` and `x--` aside, or a bracket. */
    fun endsOpen(p: Int): Boolean {
        val c = src[p]
        return c in OPEN_AT_LINE_END && !((c == '+' || c == '-') && p > 0 && src[p - 1] == c)
    }

    /** Whether the code after the line break at [k] goes on with the statement before it. */
    fun goesOn(
        k: Int,
        declares: String?,
    ): Boolean {
        val p = previous(k)
        val after = next(k)
        if (p < 0 || after >= n) return false
        if (endsOpen(p) || src.startsWith("->", p - 1)) return true
        val rest = src.substring(after, minOf(n, after + 12))
        if (rest.startsWith("..")) return false
        if (rest.startsWith(".") || rest.startsWith("?.") || rest.startsWith("?:") || rest.startsWith("&&") || rest.startsWith("||")) {
            return true
        }
        if (rest.startsWith("=") && !rest.startsWith("==")) return true
        if (rest.startsWith(":") && declares != null) return true
        if (rest.startsWith("{") && declares in setOf("fun", "class", "interface", "object", "constructor", "init")) return true
        val w = word(after)
        if (w in setOf("else", "catch", "finally")) return true
        if (w in setOf("where", "by") && declares != null) return true
        if (declares == "val" || declares == "var") {
            var a = after
            while (word(a) in MODIFIERS || annotationAt(a)) a = next(if (annotationAt(a)) annotationEnd(a) else a + word(a).length)
            val accessor = word(a)
            val past = next(a + 3)
            if ((accessor == "get" || accessor == "set") && ((past < n && src[past] in "(={\n") || breaksBetween(a + 3, past))) {
                return true
            }
        }
        return false
    }

    /**
     * The end of the one postfix expression from [k] that an annotation on its line stands on, as Kotlin reads an annotation
     * there: a prefix of that expression alone, whatever operator follows. Null where it is a construct this reader does not follow.
     */
    fun expressionEnd(k: Int): Int? = postfixEnd(k)?.let(::trimmed)

    /** Just past the postfix expression from [k]: a primary and its calls, indexes, member accesses and `!!`. */
    fun postfixEnd(k: Int): Int? {
        var i = k
        while (i < n && src[i] in "!+-") i = next(i + 1)
        i = primaryEnd(i) ?: return null
        while (i < n) {
            // A call's arguments and a trailing lambda may stand after spaces on the same line.
            var s = i
            while (s < n && (src[s] == ' ' || src[s] == '\t')) s++
            if (s < n && code(s) && src[s] in "([{") i = s
            val c = src[i]
            when {
                c == '(' || c == '[' || c == '{' -> {
                    i = closing(i).takeIf { it > 0 } ?: return null
                }

                src.startsWith("!!", i) || src.startsWith("++", i) || src.startsWith("--", i) -> {
                    i += 2
                }

                src.startsWith("::", i) -> {
                    i = (i + 2).let { it + word(it).length }
                }

                c == '<' -> {
                    val t = typeArgumentsEnd(i) ?: break
                    if (t + 1 < n && (src[t + 1] == '(' || src.startsWith("::", t + 1))) i = t + 1 else break
                }

                else -> {
                    // A member access may stand on the next line; a range `..` is no member access.
                    val d = next(i)
                    val dot =
                        if (src.startsWith("?.", d)) {
                            2
                        } else if (src[d] == '.' && !src.startsWith("..", d)) {
                            1
                        } else {
                            0
                        }
                    if (d >= n || dot == 0 || (d > i && !src[i].isWhitespace() && !lex.comments[i])) break
                    val name = next(d + dot)
                    val w = word(name)
                    if (w.isEmpty()) return null
                    i = name + w.length
                }
            }
        }
        return i
    }

    fun primaryEnd(k: Int): Int? {
        if (k >= n) return null
        val c = src[k]
        if (!lex.mask[k]) {
            lex.stringAt(k + 1)?.let { if (it.start == k) return it.end }
            if (c == '\'') {
                var i = k + 1
                while (i < n && !lex.mask[i]) i++
                return i
            }
            return null
        }
        if (c == '(' || c == '[' || c == '{') return closing(k).takeIf { it > 0 }
        if (c == '`') return src.indexOf('`', k + 1).takeIf { it > 0 }?.plus(1)
        if (src.startsWith("::", k)) return (k + 2).let { it + word(it).length }
        val w = word(k)
        if (w.isEmpty() || w in UNFOLLOWED) return null
        var i = k + w.length
        // A label, `this@Outer`, and a number's fraction and exponent.
        if (i < n && src[i] == '@') i += 1 + word(i + 1).length
        if (c.isDigit()) {
            while (i < n && (src[i].isLetterOrDigit() || src[i] == '_' || (src[i] == '.' && i + 1 < n && src[i + 1].isDigit()))) i++
        }
        return i
    }

    /** [k] moved back past white space, comments and a trailing comma. */
    fun trimmed(k: Int): Int {
        var i = k.coerceAtMost(n)
        while (i > 0 && (src[i - 1].isWhitespace() || (!lex.mask[i - 1] && lex.comments[i - 1]) || src[i - 1] == ',')) i--
        return i
    }
}
