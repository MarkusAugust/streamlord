package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.fixtures.assertGrowsLinearly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the highlighting of both editors reads: every part of an expression gets the kind the VS Code grammar gives it. */
class ExpressionKindsTest {
    private fun tokens(
        text: String,
        opaque: List<IntRange> = emptyList(),
    ) = tokenizeExpression(text, opaque).map { text.substring(it.start, it.end) to it.kind }

    @Test
    fun `every part of plain JavaScript has a kind`() {
        assertEquals(
            listOf(
                "foo" to TokenKind.IDENTIFIER,
                "=" to TokenKind.OPERATOR,
                "a" to TokenKind.OBJECT_KEY,
                "Math" to TokenKind.GLOBAL,
                "max" to TokenKind.METHOD,
                "x" to TokenKind.IDENTIFIER,
                "length" to TokenKind.PROPERTY,
                "b" to TokenKind.OBJECT_KEY,
                "go" to TokenKind.METHOD,
                "=>" to TokenKind.KEYWORD,
                "typeof" to TokenKind.KEYWORD,
                "y" to TokenKind.IDENTIFIER,
                "===" to TokenKind.OPERATOR,
                "'s'" to TokenKind.STRING,
                "?" to TokenKind.OPERATOR,
                "c" to TokenKind.IDENTIFIER,
                ":" to TokenKind.OPERATOR,
                "d" to TokenKind.IDENTIFIER,
            ),
            tokens("foo = {a: Math.max(x.length), b: go(() => typeof y === 's' ? c : d)}"),
        )
    }

    @Test
    fun `numbers as JavaScript writes them, and its operators`() {
        assertEquals(
            listOf(
                ".5" to TokenKind.NUMBER,
                "+" to TokenKind.OPERATOR,
                "10n" to TokenKind.NUMBER,
                "~" to TokenKind.OPERATOR,
                "1_000" to TokenKind.NUMBER,
                "^" to TokenKind.OPERATOR,
                "0xFF" to TokenKind.NUMBER,
                "|" to TokenKind.OPERATOR,
                "1e3" to TokenKind.NUMBER,
                "&" to TokenKind.OPERATOR,
                "2" to TokenKind.NUMBER,
                "**" to TokenKind.OPERATOR,
                "500ms" to TokenKind.DURATION,
            ),
            tokens(".5 + 10n ~ 1_000 ^ 0xFF | 1e3 & 2 ** 500ms"),
        )
        assertEquals(listOf("..." to TokenKind.OPERATOR, "\$g" to TokenKind.SIGNAL), tokens("...\$g"))
    }

    @Test
    fun `a slash after a value divides, and comments are comments`() {
        assertEquals(
            listOf(
                "\$a" to TokenKind.SIGNAL,
                "/" to TokenKind.OPERATOR,
                "2" to TokenKind.NUMBER,
                "/" to TokenKind.OPERATOR,
                "\$b" to TokenKind.SIGNAL,
                "/* \$c */" to TokenKind.COMMENT,
                "// \$d @post('/x')" to TokenKind.COMMENT,
            ),
            tokens("\$a / 2 / \$b /* \$c */ // \$d @post('/x')"),
        )
        assertEquals(listOf("// x" to TokenKind.COMMENT, "\$y" to TokenKind.SIGNAL), tokens("// x\n\$y"))
    }

    @Test
    fun `a template literal holds an expression`() {
        assertEquals(
            listOf(
                "`a" to TokenKind.STRING,
                "\${" to TokenKind.TEMPLATE_PUNCTUATION,
                "\$user" to TokenKind.SIGNAL,
                ".name" to TokenKind.SIGNAL_PATH,
                "}" to TokenKind.TEMPLATE_PUNCTUATION,
                "b`" to TokenKind.STRING,
            ),
            tokens("`a\${\$user.name}b`"),
        )
        // A brace of the expression's own does not end it.
        assertEquals(
            listOf(
                "`" to TokenKind.STRING,
                "\${" to TokenKind.TEMPLATE_PUNCTUATION,
                "f" to TokenKind.METHOD,
                "a" to TokenKind.OBJECT_KEY,
                "1" to TokenKind.NUMBER,
                "}" to TokenKind.TEMPLATE_PUNCTUATION,
                "`" to TokenKind.STRING,
            ),
            tokens("`\${f({a: 1})}`"),
        )
    }

    @Test
    fun `a string in HTML's entities is a string`() {
        assertEquals(
            listOf("&quot;x&quot;" to TokenKind.STRING, "+" to TokenKind.OPERATOR, "&#39;y&#39;" to TokenKind.STRING),
            tokens("&quot;x&quot; + &#39;y&#39;"),
        )
    }

    @Test
    fun `a Kotlin template is Kotlin's, and the escaped dollar is a signal`() {
        // "$count + \$total": the first is a template the opaque range covers.
        val text = "\$count + \\\$total + \${'\$'}n"
        assertEquals(
            listOf(
                "+" to TokenKind.OPERATOR,
                "\$total" to TokenKind.SIGNAL,
                "+" to TokenKind.OPERATOR,
                "\${'\$'}" to TokenKind.KOTLIN_DOLLAR_ESCAPE,
                "n" to TokenKind.SIGNAL,
            ),
            tokens(text, listOf(0 until 6)),
        )
        // $$"$a + $${id}": the second is the template.
        assertEquals(listOf("\$a" to TokenKind.SIGNAL, "+" to TokenKind.OPERATOR), tokens("\$a + \$\${id}", listOf(5 until 11)))
    }

    @Test
    fun `a template placeholder is the engine's, and the rest is coloured`() {
        val value = "\${user.name} + \$count + {{ n }}"
        assertEquals(listOf(0 until 12, 24 until 31), templatePlaceholders(value))
        assertEquals(
            listOf("+" to TokenKind.OPERATOR, "\$count" to TokenKind.SIGNAL, "+" to TokenKind.OPERATOR),
            tokens(value, templatePlaceholders(value)),
        )
        // JavaScript's own template literal holds no placeholder.
        assertEquals(emptyList(), templatePlaceholders("`a\${b}`"))
        // Nor does one nested in the code of its `${ }`; a `${` in a string there is no template literal's.
        assertEquals(emptyList(), templatePlaceholders("`a\${`b\${c}`}`"))
        assertEquals(listOf(5 until 9), templatePlaceholders("`a\${'\${b}'}`"))
    }

    // The code of a template literal's `${ }` is code, with strings and braces of its own; its text is quoted.
    @Test
    fun `the code of a template literal's dollar braces is outside the quotes`() {
        val text = "`a\${\$b ? '}' : \"{\"} c\${`d\${e}`}` 'f\${g}'"
        val quotes = QuoteScan(text)
        val at = { s: String -> quotes.at(text.indexOf(s)) }
        assertEquals('`', at("a"))
        assertEquals(null, at("\$b"))
        assertEquals('\'', at("}'"))
        assertEquals('"', at("{\""))
        assertEquals('`', at(" c"))
        assertEquals('`', at("d"))
        assertEquals(null, at("e"))
        assertEquals(null, at(" '"))
        assertEquals('\'', at("g"))
    }

    // An object's colon is punctuation, as the VS Code grammar scopes it; a ternary's is an operator. A quoted key is a key.
    @Test
    fun `the colon after a key is no operator`() {
        assertEquals(
            listOf(
                "a" to TokenKind.OBJECT_KEY,
                "1" to TokenKind.NUMBER,
                "'b'" to TokenKind.OBJECT_KEY,
                "\$c" to TokenKind.SIGNAL,
                "?" to TokenKind.OPERATOR,
                "2" to TokenKind.NUMBER,
                ":" to TokenKind.OPERATOR,
                "3" to TokenKind.NUMBER,
            ),
            tokens("{a: 1, 'b': \$c ? 2 : 3}"),
        )
    }

    // data-signals='{\"count\": 0}' in a plain Kotlin string: each \" is a quote, as the browser reads the value.
    @Test
    fun `a string in escaped quotes ends at the next escaped quote`() {
        assertEquals(
            listOf(
                "\\\"count\\\"" to TokenKind.OBJECT_KEY,
                "0" to TokenKind.NUMBER,
                "\\\"name\\\"" to TokenKind.OBJECT_KEY,
                "\\\"x\\\"" to TokenKind.STRING,
            ),
            tokens("{\\\"count\\\": 0, \\\"name\\\": \\\"x\\\"}"),
        )
    }

    // `${'$'}{` is how a Kotlin raw string writes a JavaScript template's `${`.
    @Test
    fun `an escaped dollar opens a JavaScript template's expression`() {
        assertEquals(
            listOf(
                "`x " to TokenKind.STRING,
                "\${'\$'}{" to TokenKind.TEMPLATE_PUNCTUATION,
                "\${'\$'}" to TokenKind.KOTLIN_DOLLAR_ESCAPE,
                "b" to TokenKind.SIGNAL,
                "}" to TokenKind.TEMPLATE_PUNCTUATION,
                "`" to TokenKind.STRING,
            ),
            tokens("`x \${'\$'}{\${'\$'}b}`"),
        )
    }

    @Test
    fun `a placeholder next to a signal leaves the signal whole`() {
        val value = "{{#flag}}\$a{{/flag}}"
        assertEquals(listOf("\$a" to TokenKind.SIGNAL), tokens(value, templatePlaceholders(value)))
        val after = "\$a{{x}} / 2"
        assertEquals(
            listOf("\$a" to TokenKind.SIGNAL, "/" to TokenKind.OPERATOR, "2" to TokenKind.NUMBER),
            tokens(after, templatePlaceholders(after)),
        )
    }

    // jte, kte, FreeMarker and Velocity write ${...} before the browser reads the value, inside a JavaScript template too.
    @Test
    fun `an engine that writes dollar braces owns them inside a JavaScript template`() {
        val value = "`Hi \${user.name!'x'}` + \$a"
        assertEquals(emptyList(), templatePlaceholders(value))
        assertEquals(listOf(4 until 20), templatePlaceholders(value, TemplateEngine.FREEMARKER))
        assertEquals(
            listOf("`Hi " to TokenKind.STRING, "`" to TokenKind.STRING, "+" to TokenKind.OPERATOR, "\$a" to TokenKind.SIGNAL),
            tokens(value, templatePlaceholders(value, TemplateEngine.JTE)),
        )
        assertEquals(emptyList(), templatePlaceholders(value, TemplateEngine.RAZOR).filter { it.first == 4 })
    }

    @Test
    fun `a signal name is a signal and its path`() {
        assertEquals(
            listOf("user" to TokenKind.SIGNAL, ".name" to TokenKind.SIGNAL_PATH),
            "user.name".let { t ->
                tokenizeSignalName(t).map {
                    t.substring(it.start, it.end) to
                        it.kind
                }
            },
        )
        assertEquals(
            listOf("is-open" to TokenKind.SIGNAL),
            "is-open".let { t ->
                tokenizeSignalName(t).map {
                    t.substring(it.start, it.end) to
                        it.kind
                }
            },
        )
        assertEquals(emptyList(), tokenizeSignalName("not a name"))
    }

    @Test
    fun `a modifier's argument is a number, a duration or a word`() {
        val name = "data-on-intersect__threshold.50__delay.500ms__case.kebab__window"
        val parts = tokenizeAttributeName(name, "data-")!!.map { name.substring(it.start, it.end) to it.part }
        assertEquals(
            listOf(
                "data-" to NamePart.PREFIX,
                "on-intersect" to NamePart.PLUGIN,
                "__" to NamePart.MODIFIER_SIGIL,
                "threshold" to NamePart.MODIFIER,
                "." to NamePart.MODIFIER_ARG_DOT,
                "50" to NamePart.MODIFIER_ARG_NUMBER,
                "__" to NamePart.MODIFIER_SIGIL,
                "delay" to NamePart.MODIFIER,
                "." to NamePart.MODIFIER_ARG_DOT,
                "500ms" to NamePart.MODIFIER_ARG_DURATION,
                "__" to NamePart.MODIFIER_SIGIL,
                "case" to NamePart.MODIFIER,
                "." to NamePart.MODIFIER_ARG_DOT,
                "kebab" to NamePart.MODIFIER_ARG,
                "__" to NamePart.MODIFIER_SIGIL,
                "window" to NamePart.MODIFIER,
            ),
            parts,
        )
        // As the browser lowercases a name, so does the prefix's match.
        assertEquals(NamePart.PLUGIN, tokenizeAttributeName("DATA-SHOW", "data-")!![1].part)
    }

    @Test
    fun `a long line is read in time that grows with it`() {
        val line = { terms: Int -> (1..terms).joinToString(" + ") { "\$a / 2 / \$b + {k: {n: [(\$c)]}}" } }
        assertTrue(tokenizeExpression(line(8)).isNotEmpty())
        assertGrowsLinearly("terms of an expression", 20, line) { tokenizeExpression(it) }
    }
}
