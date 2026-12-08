package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.client.ClientCasing
import io.github.markusaugust.streamlord.core.client.asciiLowercase
import io.github.markusaugust.streamlord.core.client.indexOfAsciiIgnoreCase
import io.github.markusaugust.streamlord.core.client.regex
import io.github.markusaugust.streamlord.core.domain.AttributeKeys
import io.github.markusaugust.streamlord.core.domain.CspNonce
import io.github.markusaugust.streamlord.core.domain.ElementNamespace
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.ModifierRules
import kotlin.concurrent.Volatile
import kotlin.time.Duration

/*
 * Editor-independent analysis: Kotlin or HTML source in, issues with source offsets out.
 */

/** The setting as the IntelliJ plugin's settings page shows it. */
internal const val PREFIX_SETTING: String = "the Streamlord attribute prefix setting"

/** A file as the rules read it: its [source], and its [modules] settled once for all of them. */
internal class Reading(
    val source: Source,
    val modules: FileModules,
    /** Where each value the editor is asked about is noted, when the questions themselves are what is wanted. */
    private val asked: MutableMap<Pair<Int, Int>, ValueQuestion>? = null,
) {
    val prefix: String get() = source.prefix
    val prefixSetting: String get() = source.prefixSetting
    val constants: Set<String> get() = source.constants

    /**
     * Whether a host with types answers the values: without one the text alone reads them, and an unknown type is a hint. The
     * reading that gathers the questions is a host's too, so it takes the branches the reading with answers takes. While IntelliJ
     * indexes a host is there with no answers yet, and an unknown type is then a warning.
     */
    val typed: Boolean get() = source.valueAnswer != null || asked != null

    /**
     * What the editor knows of the value at [start] to [end]. Of one handed to `interpolate(...)`, an [argument], only that
     * its class is somebody else's or that it is Streamlord's Html itself is taken, not a list of Html, which interpolate escapes,
     * and by [Editor.marksOnly] its mark: the rest is read from the text (#438). Asked whatever the answers to the others are,
     * so a reading with no answers notes every value one with answers asks about.
     */
    fun fact(
        start: Int,
        end: Int,
        argument: Boolean = false,
    ): ValueFact? {
        val answer = answer(start, end) ?: return null
        return answer.fact()?.takeIf { !argument || it == ValueFact.OTHER || (it == ValueFact.MARKUP && answer.type == CORE_HTML) }
    }

    /** Whether the value at [start] to [end] is a Map, or null where the editor knows no type of it. */
    fun map(
        start: Int,
        end: Int,
    ): Boolean? = answer(start, end)?.let { if (it.map || it.type != null) it.map else null }

    /** All the editor answered of the value at [start] to [end], which is noted as asked about. */
    fun answer(
        start: Int,
        end: Int,
    ): ValueAnswer? {
        asked?.getOrPut(start to end) { ValueQuestion(start, end) }
        return source.valueAnswer?.invoke(start, end)
    }

    /**
     * The editor's answers of the parts of what is written at [start] to [end], a value or what a declaration is set to,
     * each found by its text between the two, wherever it is written there as code and as a whole: not after a dot, where
     * it is a member of something, nor before `->`, where a lambda names it. One written twice is answered for only where
     * the editor says the same of both, as `it` of two lambdas may be two things. A template is asked about by its own range.
     */
    fun parts(
        start: Int,
        end: Int,
    ): Editor {
        val text = source.text
        val template = text[start] == '$'
        val region = text.substring(start, end)
        val whole = region.trimStart('$').removeSurrounding("{", "}").trim()
        // A part is written as the readings see it, each comment a blank: where it is in the file runs from its first character to its last.
        val (seen, offsets) = uncommentedAt(region)

        fun ranges(part: String): List<Pair<Int, Int>> {
            if (template && part.trim() == whole) return listOf(start to end)
            val code = fileFacts(text).code
            val out = LinkedHashSet<Pair<Int, Int>>()

            // Where [t] is written in what the readings see, not as the letters of a longer name, `it` of `items`, nor the text of a literal, `n` of `"n"`.
            fun find(t: String) {
                if (t.isEmpty()) return
                val name = isWordPart(t.first())

                fun elsewhere(
                    at: Int,
                    from: Int,
                    to: Int,
                ): Boolean {
                    if (!code[from] && t.first() != '"') return true
                    if (name && isWordPart(text.getOrNull(from - 1))) return true
                    if (isWordPart(t.last()) && isWordPart(text.getOrNull(to))) return true
                    val before = codeBefore(text, code, from).takeIf { it >= start }?.let { text[it] }
                    var after = at + t.length
                    while (after < seen.length && seen[after].isWhitespace()) after++
                    return name && (before == '.' || before == ':' || seen.startsWith("->", after))
                }
                var at = seen.indexOf(t)
                while (at >= 0) {
                    val from = start + offsets[at]
                    val to = start + offsets[at + t.length - 1] + 1
                    if (!elsewhere(at, from, to)) out += from to to
                    at = seen.indexOf(t, at + 1)
                }
            }
            // A part of a template's code is written with its comments, which the readings see as blanks outside a literal and
            // as they are inside one, a literal of the value being passed over whole.
            val written = part.trim()
            val blanked = uncommented(written).trim()
            find(blanked)
            if (written != blanked) find(written)
            return out.sortedBy { it.first }
        }

        fun <T> agreed(
            part: String,
            answer: (Int, Int) -> T?,
        ): T? = ranges(part).map { answer(it.first, it.second) }.distinct().singleOrNull()
        return Editor(
            { part -> agreed(part) { from, to -> fact(from, to) } },
            { part -> agreed(part) { from, to -> answer(from, to) } },
            { from, to -> parts(from, to) },
            typed,
        )
    }
}

/**
 * A value of a Kotlin file the analysis asks the editor about, by where it stands: a template of an HTML string, an
 * operand of a `+` chain, a value marked with `+` in `interpolate { }`, an argument of `interpolate(...)`, or a part of
 * one of these whose type decides how the whole is read, as `rows` of `rows.joinToString("")`, or of what a `val` or a
 * function of the file that such a value names is set to.
 */
public class ValueQuestion internal constructor(
    public val start: Int,
    public val end: Int,
)

/**
 * What is known of a value, from the text or from what an editor answered ([ValueAnswer]): its type, or that it
 * is a constant or markup. [NULLABLE] is a
 * number or a boolean that may be null (`Int?`): digits, true, false or null. [NULLABLE_STRING] is
 * a `String?`, which a Kotlin template writes as `null` and `interpolate` as nothing. [UNSIGNED] is
 * a `UInt`, `ULong`, `UShort` or `UByte`: digits, but not a `kotlin.Number`, so `interpolate`
 * refuses it where only a number is let in. [TRUSTED] is core's `Trusted`, judged as [MARKUP] is,
 * which `interpolate` writes as it stands wherever it lands, so a rewrite escapes nothing of it.
 * [OTHER] is a class the editor resolved whose name the
 * text alone would take for Streamlord's markup, an `Html` or a `Trusted` of another package:
 * nothing about it is known, and no reading of the text makes it markup. Only
 * IntelliJ gives it; VS Code has no resolver.
 */
internal enum class ValueFact {
    STRING,
    NULLABLE_STRING,
    NUMBER,
    BOOLEAN,
    NULLABLE,
    CONSTANT,
    MARKUP,
    TRUSTED,
    UNSIGNED,
    OTHER,

    /** A List, a Set, a Map or an array, which a template writes in brackets: no CSS, nor anything to vouch for. */
    COLLECTION,

    /**
     * A date, a time or a duration of java.time, or one of its months or weekdays: words, digits and punctuation of a fixed
     * form, which need no escaping, but are no number where a script, a style or a Datastar expression reads them.
     */
    FIXED_FORM,

    /** A `kotlin.Number` of no closed type: a number to interpolate, but a class of it may write any text in code. */
    OPEN_NUMBER,
    ;

    /** What [ofTypeName] in ValueTypes.kt hangs on. */
    companion object
}

/** The name of Trusted's argument written before it, `html = `. */
private val NAMED_HTML = regex("""^\s*html\s*=""")

/**
 * A call of the placeholder form, [site], in [block], whose Html the block reads: its markup is its format, at [format],
 * and the text of each Trusted handed to it, at [trusted]. It judged its values with the block's marks unread, so a value
 * marked there may stand in element text alone. [marks] are those its markup holds, a call's handed to it among them;
 * [givenAt] where a template of the block's markup is the call whole, which writes the Html there; [handedOn] where it is
 * a value of a second call, which may escape it where it lands there, marks and all.
 */
private class PlaceholderHtml(
    val site: CallSite,
    val block: InterpolateBlock,
    val format: IntRange?,
    val trusted: List<IntRange>,
    val marks: List<Interpolation>,
    val givenAt: Int?,
    val handedOn: Boolean,
    /** Whether its markup writes a quote, which may end the attribute it lands in and put a mark in element text. */
    val quotes: Boolean,
    /** Where each literal starts that the call reads in place, a Trusted's of marks alone, judging its marks itself. */
    val inPlace: Set<Int>,
) {
    /** Whether a literal standing in the argument of a `Trusted(...)` at [inTrusted] is of this Html's markup. */
    fun holds(inTrusted: IntRange?): Boolean =
        inTrusted != null && !handedOn &&
            (
                trusted.any { inTrusted.first > it.first && inTrusted.last < it.last } ||
                    format?.let { inTrusted.first > it.first && inTrusted.last < it.last } == true
            )
}

/** What the placeholder form reads of an Html's format: a per cent sign written twice, or a placeholder. */
private val HELD_PERCENT = regex("""%%|%s""")

/** The name written just before [at], past blanks: the name of a call whose bracket is at [at]. */
internal fun nameBefore(
    src: String,
    at: Int,
): String? = NAME_BEFORE.find(src.substring(maxOf(0, at - 40), at).trimEnd())?.value

/** The name a lambda's brace follows, as [Analyzer.runsLater] reads it. */
private val NAME_BEFORE = regex("""[\p{L}_][\p{L}\p{Nd}_]*$""")

/** A call of a name, `f()` or `f.invoke()`, that is no member of anything. */
private val CALLED_BY_NAME = regex("""(?<![\p{L}\p{Nd}_.])([\p{L}_][\p{L}\p{Nd}_]*)\s*(?:\(|\.\s*invoke\s*\()""")

/** Calls whose trailing lambda runs after the call returns, if at all. */
private val KEPT_FOR_LATER = setOf("lazy", "thread", "launch", "async", "sequence", "flow", "Runnable", "Thread")

private val CONSTANT_NAME = regex("""(?:^|\.)([A-Z]+)\s*$""")

/** The constant [arg] names, `APPEND` of `ElementPatchMode.APPEND` or of an imported `APPEND`; null for a value the code computes. */
private fun constantName(arg: Arg): String? = CONSTANT_NAME.find(arg.text)?.groupValues?.get(1)

private val CASE_ARG = regex("""^\s*Case\.[A-Z]+\s*$""")
private val CASE_VALUE = regex("""Case\.([A-Z]+)""")
private val CASE_IN_LAMBDA = regex("""\bcase\s*=\s*Case\.([A-Z]+)""")
internal val OPENS_OBJECT_OR_ARRAY = regex("""^\s*[{\[]""")
internal val HAS_CAPITAL = regex("""[A-Z]""")

// A property set in a lambda of modifiers, `{ once = true }`, and its value; `==` is a comparison and
// `val once = 1` a variable of the lambda's own.
private val LAMBDA_ASSIGNMENT = regex("""(?<!\b(?:val|var)\s)\b([A-Za-z]+)\s*=(?!=)\s*([^;\n}]*)""")
private val KOTLIN_STRING = regex(""""(?:[^"\\]|\\.)*"""")

// No time at all, `0.seconds` or `Duration.ZERO`, which an interval refuses.
private val ZERO_DURATION =
    regex("""(?:0+(?:\.0+)?\.(?:nanoseconds|microseconds|milliseconds|seconds|minutes|hours|days)|(?:Duration\.)?ZERO)""")

// The parameter a DSL helper takes its key by, when it is passed by name.
private val KEY_PARAMETERS = listOf("name", "event", "key", "property", "attribute", "signal")

/** The length of the `=` and the white space around it that end [src] before [end], or 0: read back from [end], not from the start. */
private fun assignBefore(
    src: String,
    end: Int,
): Int {
    var k = end
    while (k > 0 && src[k - 1] in JAVA_SPACE) k--
    if (k == 0 || src[k - 1] != '=') return 0
    k--
    while (k > 0 && src[k - 1] in JAVA_SPACE) k--
    return end - k
}

/** How many declarations deep [Analyzer.answered] follows what an answer places in the file. */
private const val FOLLOWED = 3

/** What `\s` matches in java.util.regex. */
private const val JAVA_SPACE = " \t\n\u000B\u000C\r"

/**
 * `interpolate {`, `interpolate(prefixes) {`, or the block in the parentheses, `interpolate({` and
 * `interpolate(prefixes, {`, by its name `block =` too: a call of its own and no member of anything.
 */
private val INTERPOLATE_BLOCK = interpolateBlock("interpolate")

/** [INTERPOLATE_BLOCK] called by [names], a pattern of names, each standing for core's `interpolate`. */
private fun interpolateBlock(names: String): Regex =
    regex(
        // Each piece is a pattern of its own: the name, the parenthesis that holds the block, the prefixes before it.
        """(?<![\p{L}\p{Nd}_.`])(?:${Regex.escape(DOMAIN)}\.)?($names)\s*""" +
            """(?:\(\s*(?:([^(){}]*(?:\([^()]*\)[^(){}]*)*),\s*)?(?:block\s*=\s*)?(?=\{))?""" +
            """(?:\(([^()]*(?:\([^()]*\)[^()]*)*)\)\s*)?\{""",
    )

internal class InterpolateBlock(
    val site: CallSite,
    val braces: IntRange,
    val prefixes: List<String>?,
)

/** [INTERPOLATE_BLOCK], called by each of [coreNames] of `interpolate`: `import ...interpolate as page`. */
internal fun blockCalls(src: String): Regex {
    val names = coreNames(src, "interpolate")
    return if (names.size == 1) INTERPOLATE_BLOCK else interpolateBlock(names.joinToString("|") { Regex.escape(it) })
}

/** The braces of each `interpolate { ... }` and `interpolate(prefixes) { ... }` of the file, with the prefixes written as plain literals. */
internal fun interpolateBlocks(
    src: String,
    code: BooleanArray,
): List<InterpolateBlock> =
    blockCalls(src).findAll(src).filter { code[it.range.first] }.mapNotNullTo(ArrayList()) { m ->
        // Past core's package, where the call names it: Kotlin/JS gives no range of a group.
        val qualified = m.value.startsWith("$DOMAIN.")
        val name = m.range.first + if (qualified) DOMAIN.length + 1 else 0
        if (!coreCallAt(src, "interpolate", m.groupValues[1], name, qualified)) return@mapNotNullTo null
        // A function declared by the name is no call of it.
        val before = codeBefore(src, code, m.range.first)
        if (before >= 2 && src.startsWith("fun", before - 2) && !isWordPart(src.getOrNull(before - 3))) {
            return@mapNotNullTo null
        }
        // The braces of code, a template's code among it: a block may stand in a template of another's markup.
        val close = matching(src, code, m.range.last, alone = true).takeIf { it >= 0 } ?: return@mapNotNullTo null
        InterpolateBlock(
            CallSite(
                "interpolate",
                name,
                m.range.last,
                close,
                emptyList(),
                trailingLambda = true,
                nameEnd = name + m.groupValues[1].length,
            ),
            m.range.last..close,
            (m.groups[2] ?: m.groups[3])?.let { plainPrefixes(it.value) },
        )
    }

/** A value Streamlord writes as JSON. */
private val WRITES_JSON = regex("""^(?:[\w.]+\.)?JsonWriter\.writeString\(""")

private const val RUNS_SCRIPT = "The browser runs the script, so text in"

/** The calls of the official SDK that are judged as Streamlord's of the same names, by what the client does. */
private val OFFICIAL_CALLS = setOf("patchElements", "executeScript")

private const val OFFICIAL_STREAM = "ServerSentEventGenerator"

/** The codes of what is wrong with markup only as a patch. */
private val OF_A_PATCH = setOf(IssueCode.MISSING_ID, IssueCode.UNCLOSED, IssueCode.STRAY_CLOSE, IssueCode.TOP_LEVEL_TEXT)

private val INDICATOR_ORDER_CALLS = setOf("dataInit", "dataIndicator")

/** The codes of what Kotlin writes into a string, whatever the client then makes of it. */
private val KOTLIN_OWN =
    setOf(
        IssueCode.KOTLIN_INTERPOLATION,
        IssueCode.UNESCAPED_INTERPOLATION,
        IssueCode.UNSAFE_INTERPOLATION,
        IssueCode.INTERPOLATE_TEMPLATE,
        IssueCode.INTERPOLATE_PLACEHOLDERS,
        IssueCode.TRUSTED_OUTSIDE_TEXT,
    )

/** The words every message of a refusal of the DSL's as the page renders has. */
private val STREAMLORD_REFUSES = regex("""Streamlord (?:refuses|throws)|as the page renders""")

/** kotlinx.html's own way to write any attribute: `attributes["data-on:click"] = "..."`. */
private val ATTRIBUTES_KEY = regex("""\battributes\s*\[\s*"(data-[^"\\]*)"\s*]""")
private val ATTRIBUTES_INDEX = regex("""\battributes\s*\[\s*"(data-[^"\\]*)"\s*]\s*=\s*""")

/** What may follow the value of an assignment: the end of the statement, nothing more of an expression. */
private val STATEMENT_END = regex("""[ \t]*(?:[;}\n\r]|$)""")

/** A declaration of the name that follows, `val payloadExpr = `, which sets no option. */
private val DECLARED_BEFORE = regex("""\bva[lr]\s+\z""")

/** The `to` before a value in a map an option is set to, `headerExprs = mapOf(...)`. */
private val TO_BEFORE = regex("""\bto\s*\z""")

/**
 * The analysis of Kotlin source and HTML documents against one catalog. Stateless apart from a
 * one-entry cache of the last Kotlin file lexed, so that completion or hover right after a
 * diagnostics pass does not lex the file again.
 *
 * It lexes and parses on the calling thread, so a server that runs it on a request calls it from
 * `Dispatchers.Default`, leaving the request threads to the connections.
 */
public class Analyzer(
    public val catalog: Catalog = Catalog.default,
) {
    private val expressions = ExpressionValidator(catalog)
    private val markup = MarkupValidator(catalog)

    /** Helpers that write the signal name in the value (the catalog's `valueKind` signal), which its call sites do not list. */
    private val valueNameHelpers =
        catalog.attributes
            .filter { it.valueKind == ValueKind.SIGNAL }
            .flatMap { it.kotlin }
            .toSet()

    /** Keyed helpers that take a key but no expression, so the catalog's expression sites do not list them. */
    private val keyOnlyHelpers =
        catalog.attributes
            .filter { it.keyed }
            .flatMap { it.kotlin }
            .toSet() - catalog.expressionCallSites.keys - valueNameHelpers

    // The helpers whose key is an HTML attribute's name, in which the DSL refuses a capital.
    private val attributeNameHelpers =
        catalog.attributes
            .filter { it.keyIsAttributeName }
            .flatMap { it.kotlin }
            .toSet()

    private val allSiteNames: Set<String> = catalog.allCallSiteNames + keyOnlyHelpers + valueNameHelpers
    private val htmlSiteNames: Set<String> = catalog.htmlCallSites.keys

    /** The SSE calls and answers whose arguments core judges, of those [allSiteNames] leaves out. */
    private val eventOnlyNames: Set<String> = eventCallNames - allSiteNames

    /**
     * The calls streamlord-html alone defines, which are somebody else's in a project without it:
     * the attributes' helpers, the expression call sites and the expression helpers.
     */
    internal val dslNames: Set<String> =
        catalog.attributes.flatMap { it.kotlin }.toSet() + catalog.expressionCallSites.keys + catalog.signalNameHelpers.keys +
            catalog.expressionOptions.keys + "statements"

    /** Whether the call named [name] at [nameStart] is not Streamlord's, as [opts] says: then its strings are free strings. */
    private fun foreignCalls(opts: Reading): (name: String, nameStart: Int) -> Boolean {
        val modules = opts.modules
        // Every call the analysis looks for is core's or the DSL's, so without core none is Streamlord's.
        return { name, at -> !modules.core || modules.foreign(name, at) || (modules.htmlDsl == false && name in dslNames) }
    }

    /** `payloadExpr = ` and the other options that take an expression, set: what [expressionOptions] looks for. */
    private val optionAssigned: Regex? =
        catalog.expressionOptions.keys
            .takeIf { it.isNotEmpty() }
            ?.let { regex("""\b(""" + it.joinToString("|") + """)\s*=(?!=)\s*""") }

    /** Names of all DSL functions the analysis recognises in Kotlin source. */
    internal val callSiteNames: Set<String> get() = allSiteNames

    // A file's lexing takes some 31 bytes a character, so one only this long is kept between questions. Set lower by the
    // tests, to read a file past it without one of millions of characters.
    internal var lexCacheCap = 4 * 1024 * 1024

    @Volatile
    private var lastLex: Pair<String, KotlinLex>? = null

    /** The lexed form of a Kotlin file, cached for the last file seen; a very long file only while the whole of it is read. */
    public fun lex(src: String): KotlinLex {
        val cached = lastLex
        if (cached != null && cached.first == src) return cached.second
        val lex = lexKotlin(src)
        if (src.length <= lexCacheCap) lastLex = src to lex
        return lex
    }

    /**
     * [read] with the lexing of [src] kept whatever its length, as a reading of the whole file asks for it at each call site or
     * string. Past [lexCacheCap] it is let go when [read] is done, and the literals read from it with it.
     */
    internal fun <T> holding(
        src: String,
        read: () -> T,
    ): T {
        if (src.length <= lexCacheCap) return read()
        val held = src to lex(src)
        lastLex = held
        try {
            return read()
        } finally {
            if (lastLex === held) lastLex = null
            lastNested?.takeIf { it.first === held.second }?.let { nested ->
                if (lastStarts?.first === nested.second) lastStarts = null
                lastNested = null
            }
        }
    }

    @Volatile
    private var lastNested: Pair<KotlinLex, List<KotlinString>>? = null

    /** Every literal of [src], those in a template's code among them, each before the ones inside it: read once per text. */
    internal fun nested(src: String): List<KotlinString> {
        val lex = lex(src)
        lastNested?.let { if (it.first === lex) return it.second }
        return withNested(lex.strings).also { lastNested = lex to it }
    }

    @Volatile
    private var lastStarts: Pair<List<KotlinString>, Map<Int, KotlinString>>? = null

    /** The literal of [src] that starts at [start], one in a template's code among them, or null. */
    internal fun literalAt(
        src: String,
        start: Int,
    ): KotlinString? {
        val all = nested(src)
        lastStarts?.let { if (it.first === all) return it.second[start] }
        return all.associateBy { it.start }.also { lastStarts = all to it }[start]
    }

    /** The issues of a Kotlin file of which nothing more is known than its text. */
    public fun analyzeKotlin(src: String): List<Issue> = analyzeKotlin(Source(src, SourceLanguage.KOTLIN))

    public fun analyzeKotlin(source: Source): List<Issue> = analyzeKotlinSites(source).flatMap { it.issues }

    /** The issues of a Kotlin file grouped by the string or call they belong to. */
    public fun analyzeKotlinSites(source: Source): List<SiteIssues> = holding(source.text) { kotlinSites(Reading(source, settle(source))) }

    /**
     * The values of the Kotlin file [source] the analysis asks the editor about through [Source.valueAnswer], in the order it
     * asks: an editor answers for each of these and for nothing else, by the very range it is asked by. An answer that
     * places a declaration in the file ([ValueAnswer.declaredAt]) leads on to what that declaration is set to, so an
     * editor that gave one asks again with its answers in [source], until nothing new is listed: [answered] does so.
     * The file is read as [analyzeKotlinSites] reads it, and costs as much.
     */
    public fun valueQuestions(source: Source): List<ValueQuestion> {
        val asked = LinkedHashMap<Pair<Int, Int>, ValueQuestion>()
        holding(source.text) { kotlinSites(Reading(source, settle(source), asked)) }
        return asked.values.toList()
    }

    /**
     * Every answer the analysis wants of the Kotlin file [source], gathered from an editor that answers through [answer]: it
     * is asked about the values of [asked], then about what those answers lead on to
     * ([ValueAnswer.declaredAt]), round by round until nothing new is listed, a few declarations deep at most; a value is
     * asked about once, whether the editor answered it or not. [asked] is what [valueQuestions] lists of [source], given
     * where the editor has it already. The answers are what [Source.valueAnswer] gives back, by the range each was asked
     * by; an editor answers only what it can.
     */
    public fun answered(
        source: Source,
        asked: List<ValueQuestion> = valueQuestions(source),
        answer: (List<ValueQuestion>) -> Map<Pair<Int, Int>, ValueAnswer>,
    ): Map<Pair<Int, Int>, ValueAnswer> {
        var answers = emptyMap<Pair<Int, Int>, ValueAnswer>()
        // What was asked once is not asked again, answered or not.
        val done = HashSet<Pair<Int, Int>>()
        var open = asked
        for (round in 0..FOLLOWED) {
            if (open.isNotEmpty()) {
                open.mapTo(done) { it.start to it.end }
                answers = answers + answer(open)
            }
            if (round == FOLLOWED || answers.values.none { it.declaredAt != null }) break
            val so = answers
            open = valueQuestions(source.copy(valueAnswer = { start, end -> so[start to end] })).filter { (it.start to it.end) !in done }
            if (open.isEmpty()) break
        }
        return answers
    }

    /**
     * The calls that only share a name with one that declares signals or ignores an element. One named `patchSignals` or
     * `dataSignals` is taken to send what it is given whoever's it is, and a `dataIgnore` to ignore its element where the file
     * may call the DSL. Other APIs have a `set`, a `toggle` and a `signal` of their own.
     */
    private fun namesakes(opts: Reading): (name: String, nameStart: Int) -> Boolean {
        val foreign = foreignCalls(opts)
        return { name, at -> if (name == "dataIgnore") !opts.modules.dsl else name in catalog.signalNameHelpers && foreign(name, at) }
    }

    private fun kotlinSites(opts: Reading): List<SiteIssues> {
        val source = opts.source
        val src = source.text
        val out = ArrayList<SiteIssues>()
        val claimed = HashSet<Int>()
        val lex = lex(src)
        val facts = fileFacts(src, lex)
        val foreign = foreignCalls(opts)
        val hyphenated = hyphenatedSignals(src, SourceLanguage.KOTLIN, opts.prefix, namesakes(opts), lex)
        val dsl = opts.modules.htmlDsl
        val eventCalls = EventCalls(src, lex.mask)
        // At a DSL call the DSL is there; an import from elsewhere may still take a helper's name.
        val siteHelpers by lazy(LazyThreadSafetyMode.NONE) { unshadowed(src, EXPRESSION_HELPERS) }

        // Other libraries have an executeScript too, a browser's driver and a database's among them, and a host says nothing of a
        // call it cannot resolve. So the file imports the library, and the text goes by the receiver where no host resolves.
        val resolved = opts.modules.hosted

        // What the host resolved to Streamlord's is; one it could not resolve the file must import Streamlord for.
        fun sends(site: CallSite) =
            if (resolved) opts.modules.streamlord(site.name, site.nameStart) || eventCalls.named(site) else eventCalls.ours(site)

        fun officialSends(site: CallSite) =
            importsOfficialSdk(src) && (resolved || eventCalls.receiverType(site).let { it == null || it == OFFICIAL_STREAM })

        fun claim(judged: KotlinString) {
            for (x in lex.stringsIn(judged.start, judged.end)) claimed += x.start
        }
        for (site in interpolateCallSites(src, allSiteNames, lex)) {
            // The official SDK's: the same client takes its markup, whose values are judged as any HTML string's, below.
            if (site.name in OFFICIAL_CALLS && opts.modules.officialSdk && (site.name == "patchElements" || officialSends(site))) {
                val own = opts.modules.foreign(site.name, site.nameStart) || callsFileFunction(src, site.name, site.nameStart)
                val issues =
                    when {
                        own -> emptyList()
                        site.name == "patchElements" -> patchIssues(site, opts, src, lex)
                        else -> scriptValues(site, opts, src, lex)
                    }
                if (!own && site.name == "executeScript") judgedStrings(site, src, lex).forEach { claim(it) }
                if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
                continue
            }
            // Somebody else's call: its strings are judged as any string handed to an unknown function.
            if (foreign(site.name, site.nameStart)) continue
            val issues = ArrayList<Issue>()
            catalog.expressionCallSites[site.name]?.let { issues += checkExpressionSite(site, it, src, lex, hyphenated, opts, siteHelpers) }
            val html = catalog.htmlCallSites[site.name]?.let { checkHtmlSite(site, it, opts, src, lex, hyphenated, eventCalls) }
            html?.let { issues += it.issues }
            if (site.name in catalog.scriptCallSites && sends(site)) issues += scriptValues(site, opts, src, lex)
            // An answer sends its script as it is, and the client sets it as the element's text: only a stream escapes a script end.
            if (catalog.eventCalls[site.name]?.response !=
                true
            ) {
                catalog.scriptCallSites[site.name]?.let { issues += checkScriptSite(site, it) }
            }
            if (site.name in eventCallNames &&
                site.name !in htmlSiteNames
            ) {
                issues += eventArgumentIssues(site, null, eventCalls, opts.prefix)
            }
            issues += checkKeyCaseSite(site, src, lex, opts.prefix)
            issues += modifierLambdaIssues(site, src, lex)
            // The literals of a `+` chain handed to the site are judged there, as one string; the arguments it does not read are free.
            judgedStrings(site, src, lex).forEach { claim(it) }
            if (issues.isNotEmpty() || html?.rewrite != null) out += SiteIssues(site, null, issues, html?.rewrite)
        }
        // The calls whose arguments core alone judges, those the loop above has not read.
        for (site in findCallSites(src, eventOnlyNames, lex)) {
            if (foreign(site.name, site.nameStart)) continue
            val issues = eventArgumentIssues(site, null, eventCalls, opts.prefix)
            if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
        }
        // The block form: every literal in the braces is markup interpolate reads, its marked values taken where they stand.
        val blocks = interpolateBlocks(src, facts.code).filter { !foreign(it.site.name, it.site.nameStart) }
        // The placeholder form's calls, in a template's code too: `"<p>${interpolate("<b>%s</b>", name)}</p>"`.
        val placeholderSites = placeholderCallSites(src, KotlinLex(lex.strings, facts.code, lex.comments))
        // The innermost block an offset is in, and the literal each literal stands in a template of, by where it starts: those
        // around a literal are its chain of these.
        val innermost = Innermost(blocks) { it.braces }
        val strings = nested(src)
        val outerOf = HashMap<Int, KotlinString>()
        for (o in strings) {
            for (n in o.nested) outerOf[n.start] = o
        }
        val htmls = if (blocks.isEmpty()) emptyList() else placeholderHtmls(src, facts.code, placeholderSites, innermost, outerOf)
        // The Html of the call whose opening bracket is at an offset, where it holds a mark of a block: an Html handed on is
        // escaped outside element text, marks, quotes and all.
        val byBracket = htmls.associateBy { it.site.openParen }
        val heldHtml = HashMap<Int, HeldMark?>()
        val htmlAt = { at: Int ->
            // Not getOrPut, which takes a stored null for none.
            if (at in heldHtml) {
                heldHtml[at]
            } else {
                byBracket[at]
                    ?.let { h ->
                        marksHeld(src, opts, h)?.let {
                            val call = src.substring(h.site.nameStart, h.site.closeParen + 1)
                            HeldMark(call, h.site.nameStart, it, Holding.HTML, text = heldText(src, facts.code, h))
                        }
                    }.also { heldHtml[at] = it }
            }
        }
        for (site in placeholderSites) {
            if (foreign(site.name, site.nameStart)) continue
            val format = interpolateFormat(site, src, facts.code) ?: continue
            claimed += format.second.start
            for (x in format.second.literals) claimed += x.start
            val inHtml = byBracket[site.openParen]?.let { MarksInHtml(it.givenAt != null) }
            val issues = checkInterpolateSite(site, format.first, format.second, src, opts, hyphenated, inHtml, htmlAt)
            if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
        }
        out += indicatorOrderIssues(src, lex, foreign)
        for (site in findCallSites(src, nonceCalls, lex)) {
            if (foreign(site.name, site.nameStart)) continue
            val issues = checkNonceSite(site)
            if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
        }
        // The helpers the file can call, read from its imports once for all its calls and assignments.
        val helpers = dslHelpers(src, EXPRESSION_HELPERS, dsl)
        val hyphenSites = signalNameHyphenSites(src, lex, helpers, allSiteNames + "statements", foreign)
        for ((site, issues) in hyphenSites) {
            out += SiteIssues(site, null, issues)
        }
        for (m in ATTRIBUTES_INDEX.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            val value = attributesIndexValue(src, m, lex)
            value?.let { claimed += it.start }
            val issues = checkAttributesIndex(m, value, opts, src, hyphenated, helpers)
            if (issues.isNotEmpty()) out += SiteIssues(null, value, issues)
        }
        for (o in expressionOptions(src, lex)) {
            if (foreign(o.name, o.nameStart)) continue
            claimed += o.value.start
            // FetchOptions writes each expression option in parentheses.
            val issues = expressionIssues(o.value, src, opts, hyphenated, siteHelpers, "the expression of ${o.name}", null, null, o.name)
            if (issues.isNotEmpty()) out += SiteIssues(null, o.value, issues)
        }

        // The literals each block gives, read once a literal asks.
        fun innermostAt(at: Int) = innermost.around(at)
        val reached = HashMap<InterpolateBlock, Set<Int>>()
        // A literal joined to values with `+` is read as one string with a placeholder for each value.
        val chained = HashSet<Int>()
        val topLevel = lex.strings.mapTo(HashSet()) { it.start }
        // The lists joined with literals by joinToString, by where each of their literals starts.
        val joinedBy by lazy(LazyThreadSafetyMode.NONE) {
            if ("joinToString" !in
                src
            ) {
                emptyMap()
            } else {
                joinedStrings(src, facts.code).flatMap { j -> j.literals.map { it.start to j } }.toMap()
            }
        }

        fun joinedAround(s: KotlinString) = joinedBy[s.start]
        for (s in strings) {
            if (s.start in claimed || s.start in chained || s.unterminated) continue
            val innermost = innermostAt(s.start)
            val mask = if (s.start in topLevel) lex.mask else facts.code
            val read = Operands(src, mask)

            // A call after a string may change its text, marks and all: a list joined in it is then not read. A trim of its
            // edges moves no mark within the markup.
            fun keepsText(k: KotlinString) =
                !k.called && read.postfixEnd(k.end, false).let { it == k.end || EDGE_TRIMS.matchEntire(src.substring(k.end, it)) != null }

            // In a block, a literal handed to joinToString is read with the list it joins, and a list joined in a template
            // or a sum is written out where it stands: in a template the string around it reads it, where it is known.
            // What the block gives, its markup for certain: a list joined anywhere else may not reach it.
            fun given(at: Int) = innermost != null && at in reached.getOrPut(innermost) { markupLiterals(src, innermost.braces) }
            val joins = innermost != null && s.start in topLevel
            val list = if (joins) joinedAround(s)?.takeIf { given(it.start) } else null
            val listChain = list?.let { chainFrom(src, it, mask) }
            val first = if (list != null && keepsText(listChain ?: list)) list else s
            // A literal inside a template is joined to its neighbours in the template's code.
            val chain = if (first === list) listChain else chainFrom(src, s, mask)
            val whole = (chain ?: first).let { if (joins && given(s.start) && keepsText(it)) withJoined(src, it, facts.code) else it }
            // The chain's own literals are read with it; one in a value it joins, or in a template, is a string of its own.
            if (whole !== s) for (l in whole.literals) chained += l.start
            // The innermost block a literal stands in reads it, where it is markup or marks a value: its call is the
            // issues' site.
            val trusted = facts.trustedAt(s.start)
            val html = innermost?.let { b -> htmls.firstOrNull { it.block === b && it.holds(trusted) } }
            val block = innermost?.takeUnless { html == null && inMarkedValue(src, outerOf, s, it.braces, trusted) }
            val asHtml = isHtmlString(src, s, source.markedHtml)
            // A `val` that cannot reach the block's markup is a string as anywhere else, its marks aside.
            val markup = block != null && (asHtml || '<' in whole.text) && !facts.offMarkup(s.start, block.braces)
            if (block != null && (markup || whole.interpolations.any { markedValue(it) != null })) {
                // The literal of the chain an offset is written in; a list joined with literals is one string, read whole.
                fun literalOf(at: Int) = whole.literals.firstOrNull { at in it.start until it.end && joinedAround(it) == null } ?: first
                // A quote of the Html's own markup may end the attribute it lands in and put its mark in element text.
                val held = { at: Int ->
                    val h = htmls.firstOrNull { it.givenAt == at }
                    h?.let { marksHeld(src, opts, it) }?.let { it && !h.quotes }
                }
                // A separator a joined list writes between each two values stands once in the source, said of once.
                val issues =
                    checkInterpolateBlock(
                        whole,
                        block.prefixes,
                        src,
                        opts,
                        hyphenated,
                        facts.inBlockValue(s.start, block.braces),
                        // A Trusted's literal of marks alone the call judges where it lands, its marks among its own values.
                        html?.let { MarksInHtml(it.givenAt != null, judgedHere = whole.start !in it.inPlace) },
                        held = held,
                        htmlAt = htmlAt,
                        own = { at -> innermostAt(at) === block },
                        around = { at -> innermostAt(at)?.let { it !== block && block.braces.first in it.braces } == true },
                        reaches = { at -> literalOf(at).start in reached.getOrPut(block) { markupLiterals(src, block.braces) } },
                        discarded = { at -> discarded(src, facts, literalOf(at), block.braces) },
                        later = { at -> runsLater(src, facts.code, at, block.braces.first) },
                    ).distinct()
                if (issues.isNotEmpty()) out += SiteIssues(block.site, whole, issues)
                continue
            }
            if (!asHtml && !(chain != null && textOpensWithTag(chain.text))) continue
            val judged = checkFreeHtmlString(whole, opts, src, hyphenated, s.start !in topLevel)
            if (judged.issues.isNotEmpty() || judged.rewrite != null) out += SiteIssues(null, whole, judged.issues, judged.rewrite)
        }
        resiteTrusted(src, opts, facts, blocks, foreign, out)
        val ignored = dslIgnored(src, lex, namesakes(opts), opts.prefix)
        return out.mapNotNull { s ->
            val kept = s.issues.filter { !ignored(it.start) || ownIssue(it) }
            if (kept.size == s.issues.size) s else s.copy(issues = kept).takeIf { kept.isNotEmpty() || it.rewrite != null }
        }
    }

    /**
     * A `Trusted` of text from outside is said by the string it is a value of, where it lands, or else on its own: each issue
     * under the call as its site.
     */
    private fun resiteTrusted(
        src: String,
        opts: Reading,
        facts: FileFacts,
        blocks: List<InterpolateBlock>,
        foreign: (name: String, nameStart: Int) -> Boolean,
        out: ArrayList<SiteIssues>,
    ) {
        if (facts.trustedCalls.isEmpty()) return
        val sites = facts.trustedCalls.associate { it.first.nameStart to it.first }
        val said = out.flatMap { s -> s.issues.filter { it.code == IssueCode.TRUSTED_OUTSIDE_TEXT } }
        val all = said + trustedOutsideText(src, opts, blocks)
        if (all.isEmpty()) return
        for (k in out.indices) out[k] = out[k].copy(issues = out[k].issues.filter { it.code != IssueCode.TRUSTED_OUTSIDE_TEXT })
        out.removeAll { it.issues.isEmpty() && it.rewrite == null }
        for (issue in all.distinctBy { it.start }) {
            val site = sites[issue.start] ?: continue
            if (!foreign(site.name, site.nameStart)) out += SiteIssues(site, null, listOf(issue))
        }
    }

    /**
     * What Kotlin and Streamlord do with a call or a string, which `dataIgnore` does not change: a
     * template Kotlin writes into the text, and what the DSL refuses as the page renders.
     */
    private fun ownIssue(issue: Issue): Boolean = issue.code in KOTLIN_OWN || STREAMLORD_REFUSES.containsMatchIn(issue.message)

    /**
     * The strings [site] judges: the markup, the expression, the script or the selector it is handed,
     * a `+` chain whole, and the key or the name of a helper that takes only that.
     */
    private fun judgedStrings(
        site: CallSite,
        src: String,
        lex: KotlinLex,
    ): List<KotlinString> {
        val out = ArrayList<KotlinString>(1)
        catalog.htmlCallSites[site.name]?.let { spec -> markupString(site, spec, src, lex)?.let { out += it } }
        catalog.expressionCallSites[site.name]?.let { spec ->
            if (!(spec.onlyIfStringArgs && site.args.any { it.named == null && it.string == null })) {
                expressionString(site, spec, src, lex)?.let { out += it }
                out += site.moreStrings(spec)
            }
        }
        catalog.scriptCallSites[site.name]?.let { spec -> markupString(site, spec, src, lex)?.let { out += it } }
        catalog.selectorCallSites[site.name]?.let { spec -> site.selectString(spec)?.let { out += it } }
        if (site.name in keyOnlyHelpers) {
            (KEY_PARAMETERS.firstNotNullOfOrNull { site.named(it) } ?: site.positional.firstOrNull())?.string?.let { out += it }
        }
        if (site.name in valueNameHelpers) {
            (site.named("signal") ?: site.named("name") ?: site.positional.firstOrNull())?.string?.let { out += it }
        }
        return out
    }

    /** The DSL helpers that write `data-nonce`: `dataNonce`. */
    private val nonceCalls: Set<String> = catalog.attributesByName["nonce"]?.kotlin?.toSet() ?: emptySet()

    /** The DSL helper of a backend action, `get("/x")`, which a `dataInit` handed it sends at once. */
    private val backendHelper by lazy(LazyThreadSafetyMode.NONE) {
        regex("""\s*(?:""" + catalog.actions.filter { it.kind == "backend" }.joinToString("|") { Regex.escape(it.kotlin) } + """)\s*\(""")
    }

    /**
     * `dataIndicator` called after a `dataInit` that sends at once, in the same element's block:
     * the DSL writes the attributes in the order of the calls, and the indicator then comes too
     * late, as the indicator-order check says of HTML. A dataInit with a lambda of modifiers may
     * wait, and is left alone.
     */
    private fun indicatorOrderIssues(
        src: String,
        lex: KotlinLex,
        foreign: (name: String, nameStart: Int) -> Boolean,
    ): List<SiteIssues> {
        val sites = findCallSites(src, INDICATOR_ORDER_CALLS, lex).filter { !foreign(it.name, it.nameStart) }
        if (sites.none { it.name == "dataInit" } || sites.none { it.name == "dataIndicator" }) return emptyList()

        val blocks = Innermost(lex.blocks(src)) { it }

        fun blockOf(at: Int) = blocks.around(at)

        fun sendsAtOnce(init: CallSite): Boolean {
            if (init.trailingLambda) return false
            val arg = init.positional.firstOrNull() ?: init.named("expression") ?: return false
            val s = arg.string
            if (s != null) return !s.unterminated && s.interpolations.isEmpty() && markup.sendsAtOnce(s.text)
            return backendHelper.matchAt(arg.text, 0) != null
        }
        val sending = sites.filter { it.name == "dataInit" && sendsAtOnce(it) }.map { blockOf(it.nameStart) to it.nameStart }
        return sites
            .filter { it.name == "dataIndicator" }
            .filter { ind -> blockOf(ind.nameStart).let { b -> b != null && sending.any { it.first == b && it.second < ind.nameStart } } }
            .map { ind ->
                SiteIssues(
                    ind,
                    null,
                    listOf(
                        Issue(
                            ind.nameStart,
                            ind.nameStart + ind.name.length,
                            "dataIndicator comes after dataInit, which starts its request as Datastar applies it, " +
                                "before the indicator exists, so the signal stays false. Call dataIndicator first.",
                            Severity.WARNING,
                            IssueCode.INDICATOR_ORDER,
                        ),
                    ),
                )
            }
    }

    /** `dataNonce("...")` of a literal it refuses as the page renders, through [CspNonce.checked]: empty, or no base64 value. */
    private fun checkNonceSite(site: CallSite): List<Issue> {
        val s = (site.named("nonce") ?: site.positional.firstOrNull())?.string ?: return emptyList()
        if (s.unterminated || s.interpolations.isNotEmpty()) return emptyList()
        val problem = CspNonce.problem(s.text) ?: return emptyList()
        val empty = s.text.isEmpty()
        return listOf(
            Issue(
                start = if (empty) s.start else s.contentStart,
                end = if (empty) s.end else s.contentEnd,
                message = problem.removeSuffix(".") + ". ${site.name} refuses it as the page renders.",
                severity = Severity.ERROR,
                code = if (empty) IssueCode.MISSING_NONCE else IssueCode.INVALID_NONCE,
            ),
        )
    }

    /**
     * Each `attributes["data-..."] = "..."` in [src], kotlinx.html's own way to write an attribute, for completion and colouring:
     * the name, where it starts, and the literal that follows the `=`, unterminated while it is typed.
     */
    internal fun attributesIndexes(src: String): List<AttributesIndex> {
        lastIndexes?.takeIf { it.first == src }?.let { return it.second }
        return readAttributesIndexes(src).also { lastIndexes = src to it }
    }

    // Completion and hover ask for the same file's several times in one question.
    @Volatile
    private var lastIndexes: Pair<String, List<AttributesIndex>>? = null

    private fun readAttributesIndexes(src: String): List<AttributesIndex> {
        val lex = lex(src)
        val out = ArrayList<AttributesIndex>()
        for (m in ATTRIBUTES_KEY.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            val nameStart = m.range.first + m.value.indexOf('"') + 1
            // While the assignment is still being typed the key stands alone, with no value.
            val assigned =
                ATTRIBUTES_INDEX.matchAt(src, m.range.first) ?: run {
                    out += AttributesIndex(m.groupValues[1], nameStart, null, false)
                    continue
                }
            val value = lex.stringAt(assigned.range.last + 2)?.takeIf { it.start == assigned.range.last + 1 }
            out += AttributesIndex(m.groupValues[1], nameStart, value, attributesIndexValue(src, assigned, lex) != null)
        }
        return out
    }

    /**
     * Each option of a backend action's FetchOptions in [src] set to an expression, for the checks,
     * completion and colouring: `payloadExpr = "..."`, a literal that is the whole value, unterminated
     * while it is typed, and each value of a map option, `headerExprs = mapOf("X-Id" to "...")`.
     */
    internal fun expressionOptions(
        src: String,
        lex: KotlinLex = lex(src),
    ): List<ExpressionOption> {
        val assigned = optionAssigned ?: return emptyList()
        val out = ArrayList<ExpressionOption>()
        val maps by lazy(LazyThreadSafetyMode.NONE) { findCallSites(src, MAP_CALLS, lex) }
        val lambdas by lazy(LazyThreadSafetyMode.NONE) { optionLambdas(src, lex) }
        for (m in assigned.findAll(src)) {
            val at = m.range.first
            if (!lex.mask[at] || DECLARED_BEFORE.containsMatchIn(src.substring(maxOf(0, at - 16), at))) continue
            // Set in the lambda of a backend action's options, and on nothing else: `form.payloadExpr` is another's.
            if (src.getOrNull(codeBefore(src, lex.mask, at)) == '.' || lambdas.none { at in it }) continue
            val name = m.groupValues[1]
            val after = m.range.last + 1
            if ("map" !in catalog.expressionOptions.getValue(name)) {
                val value = lex.stringAt(after + 1)?.takeIf { it.start == after } ?: continue
                if (value.unterminated || STATEMENT_END.matchesAt(src, value.end)) out += ExpressionOption(name, at, value)
                continue
            }
            val call = maps.firstOrNull { it.nameStart == after } ?: continue
            for (arg in call.args) {
                val value = lex.stringsIn(arg.start, arg.end).lastOrNull() ?: continue
                if (uncommented(src, arg).end == value.end && TO_BEFORE.containsMatchIn(src.substring(arg.start, value.start))) {
                    out += ExpressionOption(name, at, value)
                }
            }
        }
        return out
    }

    /**
     * The braces of each lambda that sets a backend action's options: the one after `post("/x")`, or
     * the one passed as an argument, `options = { ... }`, of the DSL's backend helpers.
     */
    private fun optionLambdas(
        src: String,
        lex: KotlinLex,
    ): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (site in findCallSites(src, backendHelpers, lex)) {
            for (arg in site.args) if (src.getOrNull(arg.start) == '{') out += arg.start until arg.end
            trailingLambda(site, src, lex)?.let { out += it }
        }
        return out
    }

    /** The braces of [site]'s trailing lambda, matched in code by braces alone, to the end of the file where it never closes. */
    private fun trailingLambda(
        site: CallSite,
        src: String,
        lex: KotlinLex,
    ): IntRange? {
        if (!site.trailingLambda) return null
        val open = src.indexOf('{', site.closeParen + 1).takeIf { it >= 0 } ?: return null
        return open..matching(src, lex.mask, open, alone = true).let { if (it < 0) src.length - 1 else it }
    }

    /**
     * Whether [s] stands in a template of a literal of the block at [braces] that marks its value with `+`: it is that value's
     * then. Not where it stands in [trusted], the argument of a `Trusted(...)` the marked value gives as its markup: the
     * Trusted itself or a value it may result in, or one handed to the placeholder form, `interpolate("%s", Trusted(...))`,
     * whose Html holds its text. The block reads such markup as its own, marks and all. [outerOf] gives the literal each one
     * stands in a template of, by where it starts.
     */
    private fun inMarkedValue(
        src: String,
        outerOf: Map<Int, KotlinString>,
        s: KotlinString,
        braces: IntRange,
        trusted: IntRange?,
    ): Boolean {
        val argument = trusted?.let { src.substring(it.first, it.last + 1).trim() }

        // Whether [value] gives the Trusted at [argument] as markup, itself or handed to the placeholder form; not through a
        // second placeholder form, which may escape the Html where it lands, marks and all.
        fun givesTrusted(
            value: String,
            throughInterpolate: Boolean = true,
        ): Boolean {
            fun handedOn(argument: String) = givesTrusted(argument, throughInterpolate = false)
            return templateValues(value).any { v ->
                val call = lastCall(v.text)
                when {
                    call == null || call.receiver != null || call.lambda != null -> false
                    coreCall(src, v.text, "Trusted") -> call.args.replace(NAMED_HTML, "").trim() == argument
                    throughInterpolate && coreCall(src, v.text, "interpolate") -> splitTop(call.args, ",").drop(1).any(::handedOn)
                    else -> false
                }
            }
        }
        return generateSequence(outerOf[s.start]) { outerOf[it.start] }.any { outer ->
            outer.start in braces &&
                outer.interpolations.any { ip ->
                    val marked = markedValue(ip)
                    ip.start <= s.start && s.end <= ip.end && marked != null && (argument == null || !givesTrusted(marked))
                }
        }
    }

    /** Whether the marks [html]'s markup holds are a value of the block: true where one is no number, false where each may be, null for none. */
    private fun marksHeld(
        src: String,
        opts: Reading,
        html: PlaceholderHtml,
    ): Boolean? {
        var held: Boolean? = null
        for (m in html.marks) {
            when (markKind(src, opts, m.start, markedValue(m)!!, m.start)) {
                ArgKind.NUMBER -> {}

                null -> {
                    if (held == null) held = false
                }

                else -> {
                    return true
                }
            }
        }
        return held
    }

    /**
     * Whether the block that starts at [block] may run after the block whose mark is written at [mark] is built:
     * where a lambda opened between them is a value kept for later, set to a name, handed in brackets, or given to a call
     * that runs it later.
     */
    private fun runsLater(
        src: String,
        code: BooleanArray,
        mark: Int,
        block: Int,
    ): Boolean {
        val open = ArrayDeque<Int>()
        for (i in mark until block) {
            if (!code[i]) continue
            if (src[i] == '{') {
                open.addLast(i)
            } else if (src[i] == '}') {
                open.removeLastOrNull()
            }
        }
        return open.any { brace ->
            var k = brace - 1
            while (k >= 0 && src[k].isWhitespace()) k--
            // `thread(start = true) { }`: the name is the one before the call's brackets.
            if (src.getOrNull(k) == ')') {
                var depth = 0
                while (k >= 0) {
                    if (code[k] && src[k] == ')') depth++
                    if (code[k] && src[k] == '(' && --depth == 0) break
                    k--
                }
                k--
                while (k >= 0 && src[k].isWhitespace()) k--
                return@any k >= 0 && nameBefore(src, k + 1) in KEPT_FOR_LATER
            }
            val before = src.getOrNull(k)
            (before == '=' && !calledAtOnce(src, brace)) || before == '(' || before == ',' ||
                nameBefore(src, k + 1) in KEPT_FOR_LATER
        }
    }

    /**
     * Whether the lambda at [brace], what a `val` is set to, is called by the `val`'s name, `f()` or `f.invoke()`, in a
     * statement of the block the `val` is declared in that always runs: so it runs where the call stands, before the block
     * goes on.
     */
    private fun calledAtOnce(
        src: String,
        brace: Int,
    ): Boolean {
        val facts = fileFacts(src)
        val (name, d) =
            facts.names.firstNotNullOfOrNull { (name, list) ->
                list.firstOrNull { !it.mutable && it.value?.start == brace }?.let { name to it }
            } ?: return false
        val block = facts.blockAround(d.at)
        val close = matching(src, facts.code, brace).takeIf { it > 0 } ?: return false
        val operands = Operands(src, facts.code)
        // A call in a template is no statement of the block, whatever statement the template stands in: the literal the
        // call stands in is the one the `val` does, if any.
        val literal = lex(src).stringAt(d.at)
        return CALLED_BY_NAME.findAll(src, close).takeWhile { block == null || it.range.first < block.last }.any { m ->
            val at = m.range.first
            m.groupValues[1] == name && facts.code[at] && facts.blockAround(at) == block && lex(src).stringAt(at) === literal &&
                operands.startsStatement(at)
        }
    }

    /**
     * The text of [html] as the code writes it, each value and mark standing as text and each Trusted as the markup its
     * literal writes: null where a Trusted whose text the source does not show, or a template that marks nothing, may
     * write markup into it.
     */
    private fun heldText(
        src: String,
        code: BooleanArray,
        html: PlaceholderHtml,
    ): String? {
        val (formatArg, format) = interpolateFormat(html.site, src, code) ?: return null
        // A template of a literal writes the literal's text into the format, markup and all.
        val written = format.interpolations.associateWith { plainText(it.text.trim()) }
        if (format.interpolations.any { markedValue(it) == null && written[it] == null }) return null
        val values = html.site.positional.filter { it.start >= formatArg.end }
        // The markup each Trusted value writes, null for any other value.
        val markup =
            values.map { v ->
                if ((v.start until v.end) in html.trusted) trustedLiteral(src, v.text, v.start) ?: return null else null
            }
        val text =
            buildString {
                var cut = 0
                for (ip in format.interpolations.sortedBy { it.decodedStart }) {
                    append(format.text, cut, ip.decodedStart).append(written[ip] ?: "x")
                    cut = ip.decodedStart + PLACEHOLDER.length
                }
                append(format.text, cut, format.text.length)
            }
        var k = 0
        return HELD_PERCENT.replace(text) { if (it.value == "%%") "%" else markup.getOrNull(k++) ?: "x" }
    }

    private fun placeholderHtmls(
        src: String,
        code: BooleanArray,
        sites: List<CallSite>,
        blocks: Innermost<InterpolateBlock>,
        outerOf: Map<Int, KotlinString>,
    ): List<PlaceholderHtml> {
        val calls = sites.filter { !it.trailingLambda }
        val strings = nested(src)
        // The calls by where their brackets open, those that open between two offsets found by binary search, and the innermost
        // literal around an offset; [blocks] and [outerOf] are the block around one and the literal each one stands in a
        // template of.
        val byOpen = calls.sortedBy { it.openParen }

        fun openingIn(
            after: Int,
            before: Int,
        ): List<CallSite> {
            fun from(at: Int) = byOpen.binarySearch { if (it.openParen <= at) -1 else 1 }.let { -it - 1 }
            return byOpen.subList(from(after), from(before - 1))
        }
        val literalAround = Innermost(strings) { it.start until it.end }
        return calls.mapNotNull { site ->
            val block = blocks.around(site.nameStart) ?: return@mapNotNull null
            val handedOn = openingIn(block.braces.first, site.nameStart).any { site.closeParen < it.closeParen }
            val call = src.substring(site.nameStart, site.closeParen + 1)
            val format = interpolateFormat(site, src, code)?.second
            val trusted = site.positional.filter { coreCall(src, it.text, "Trusted") }.map { it.start until it.end }
            // Its markup's marks, and those of a call handed to it, whose Html its own then holds.
            val inside = openingIn(site.openParen, site.closeParen)
            val markup =
                literalsIn(strings, site.openParen + 1, site.closeParen).filter { l ->
                    format?.let { l.start >= it.start && l.end <= it.end } == true ||
                        trusted.any { l.start > it.first && l.end <= it.last + 1 } ||
                        inside.any { l.start > it.openParen && l.end <= it.closeParen }
                }
            PlaceholderHtml(
                site,
                block,
                format?.let { it.start until it.end },
                trusted,
                markup.flatMap { l -> l.interpolations.filter { markedValue(it) != null } },
                // The whole of a template of the block's markup, marked or not, rather than kept, measured or handed elsewhere.
                generateSequence(literalAround.around(site.nameStart)) { outerOf[it.start] }
                    .toList()
                    .asReversed()
                    .firstNotNullOfOrNull { l ->
                        l.interpolations.firstOrNull { ip ->
                            site.nameStart in ip.start until ip.end && (markedValue(ip) ?: ip.text.trim()) == call
                        }
                    }?.start,
                handedOn,
                markup.any { l -> '"' in l.text || '\'' in l.text },
                // Read only where the call is judged, which a format the text cannot read rules out.
                if (format == null) emptySet() else site.positional.mapNotNullTo(HashSet()) { markedTrustedLiteral(src, it)?.start },
            )
        }
    }

    /** The DSL's backend helpers, `get` and `getExpr` and the rest, which take a lambda of FetchOptions. */
    private val backendHelpers: Set<String> =
        catalog.actions
            .filter { it.kind == "backend" && it.kotlin.isNotEmpty() }
            .flatMap { listOf(it.kotlin, it.kotlin + "Expr") }
            .toSet()

    /** The string literal assigned in an `attributes["..."] =` match, when it is the whole value: not the first half of a concatenation. */
    private fun attributesIndexValue(
        src: String,
        m: MatchResult,
        lex: KotlinLex,
    ): KotlinString? {
        val s = lex.stringAt(m.range.last + 2)?.takeIf { it.start == m.range.last + 1 && !it.unterminated } ?: return null
        return s.takeIf { STATEMENT_END.matchesAt(src, it.end) }
    }

    /**
     * The signals with a hyphen [src] declares as the client stores them, so `$my-value` is not a slip
     * there: `data-signals:my-value__case.kebab`, `data-bind="my-value"`, `{'my-value': 1}`, or
     * `data-signals:a-1`, which camel casing leaves as it is.
     */
    private fun hyphenatedSignals(
        src: String,
        language: SourceLanguage,
        prefix: String,
        foreign: (String, Int) -> Boolean = { _, _ -> false },
        lex: KotlinLex? = null,
    ): Set<String> =
        collectSignalDefinitions(src, language, foreign, lex, prefix).filter { '-' in it }.mapTo(HashSet()) { it.removePrefix(REFUSED) }

    /**
     * `attributes["data-on:click"] = "$count++"` judged as the attribute it writes: the name as in
     * markup, the value as the expression a DSL call takes, with Kotlin's interpolation trap. A
     * value that is not a literal is taken for a template, so only the name is judged.
     */
    private fun checkAttributesIndex(
        m: MatchResult,
        value: KotlinString?,
        opts: Reading,
        src: String,
        hyphenated: Set<String>,
        helpers: Set<String>,
    ): List<Issue> {
        val name = m.groupValues[1]
        val nameStart = m.range.first + m.value.indexOf('"') + 1
        // The attribute in a space of its own, `name="value"`: the name at 0, the value after the `="`.
        val valueStart = name.length + 2
        val text = value?.text ?: PLACEHOLDER
        val tag = Tag("div", 0, valueStart + text.length + 1, false, false, listOf(Attribute(name, 0, text, valueStart, true)))
        val issues = ArrayList<Issue>()
        val kind = catalog.parseAttributeName(name.asciiLowercase(), opts.prefix)?.spec?.valueKind
        if (value != null && kind == ValueKind.EXPRESSION) {
            // kotlinx.html's own form: a helper is offered only where the file can call it.
            issues += expressionTemplates(value, src, opts, name, helpers)
        }
        if (value != null && kind == ValueKind.SIGNAL) issues += signalNameTemplates(value, src, opts, name)

        // A range in the value maps through the literal as a whole, so an error at its end keeps a width.
        fun range(
            start: Int,
            end: Int,
        ): IntRange =
            if (end <=
                name.length
            ) {
                nameStart + start until nameStart + end
            } else {
                value!!.toSource(start - valueStart, end - valueStart)
            }
        for (i in markup.validateAttributes(tag, opts.prefix, null, hyphenated, kotlin = true, prefixSetting = opts.prefixSetting)) {
            val inName = i.end <= name.length
            if (!inName && value == null) continue
            val r = range(i.start, i.end)
            val fixes =
                i.fixes.filter { (it.end <= name.length) == inName }.mapNotNull { f ->
                    if (inName) {
                        f.copy(start = nameStart + f.start, end = nameStart + f.end)
                    } else {
                        // In the literal's own coordinates, so a `\$` the source wrote is written back.
                        val inValue = f.copy(start = f.start - valueStart, end = f.end - valueStart)
                        val at = value!!.toSource(inValue.start, maxOf(inValue.end, inValue.start + 1))
                        val fixEnd = if (f.start == f.end) at.first else at.last + 1
                        val text = inLiteral(value, src, inValue.start, inValue.end, inValue.text) ?: return@mapNotNull null
                        f.copy(start = at.first, end = fixEnd, text = text)
                    }
                }
            issues += i.copy(start = r.first, end = r.last + 1, fixes = fixes)
        }
        return issues
    }

    /**
     * The templates in the value of an attribute that takes a signal's name, `data-bind`: `$count`
     * there is a Kotlin value, and the name is written without the dollar. Any other template
     * writes a Kotlin value into the signal path, as in markup.
     */
    private fun signalNameTemplates(
        s: KotlinString,
        src: String,
        opts: Reading,
        attribute: String,
    ): List<Issue> {
        val out = ArrayList<Issue>()
        for (ip in s.interpolations) {
            // A constant or a number the author wrote is the name, as it is in markup.
            val fact = factOf(s, src, opts, ip).plain()
            if (fact.writesItself()) continue
            if (ip.kind == InterpolationKind.SIMPLE && ip.dollars == 1) {
                // The literal without the dollar, as written: what the fix writes and the message shows.
                val written = src.substring(s.contentStart, ip.start) + src.substring(ip.start + 1, s.contentEnd)
                out +=
                    Issue(
                        start = ip.start,
                        end = ip.end,
                        message =
                            "Kotlin interpolates \$${ip.text} here, and $attribute takes a signal name, not an expression. Write $written.",
                        severity = Severity.ERROR,
                        code = IssueCode.KOTLIN_INTERPOLATION,
                        fixes = listOf(Fix("Write $written", s.contentStart, s.contentEnd, written)),
                    )
                continue
            }
            out += datastarIssue(ip, attribute, hintOrWarning(src, opts, ip, fact))
        }
        return out
    }

    /**
     * The string literal at an offset when it holds HTML: the argument of an HTML call site, the
     * format of core's `interpolate`, however it opens, or a free-standing literal that looks like
     * HTML (see [isHtmlString]). Completion, hover and colours use it to give Kotlin the HTML side.
     */
    internal fun htmlStringAt(
        src: String,
        offset: Int,
        marked: (literalStart: Int) -> Boolean? = NO_MARK_TOLD,
    ): KotlinString? {
        val lex = lex(src)
        return lex.stringAt(offset)?.takeIf(htmlStrings(src, lex, marked))
    }

    /** Whether a string literal of [src] holds HTML, as [htmlStringAt] has it, with the calls of the file found once for them all. */
    internal fun htmlStrings(
        src: String,
        lex: KotlinLex,
        marked: (literalStart: Int) -> Boolean?,
    ): (KotlinString) -> Boolean {
        val formats by lazy(LazyThreadSafetyMode.NONE) {
            outermost(placeholderCallSites(src, lex))
        }
        val calls by lazy(LazyThreadSafetyMode.NONE) { outermost(interpolateCallSites(src, htmlSiteNames, lex)) }
        return { s ->
            isHtmlString(src, s, marked) ||
                around(formats, s)?.let { interpolateFormat(it, src) }?.second?.start == s.start ||
                around(calls, s)?.let { site -> catalog.htmlCallSites[site.name]?.let { markupString(site, it) } }?.start == s.start
        }
    }

    /** Those of [sites], in the order of the file, that none before them holds. */
    private fun outermost(sites: List<CallSite>): List<CallSite> {
        var end = -1
        return sites.filter { site -> (site.openParen > end).also { if (it) end = site.closeParen } }
    }

    /** The one of [outermost] calls that holds [s] between its parentheses. */
    private fun around(
        outermost: List<CallSite>,
        s: KotlinString,
    ): CallSite? {
        val before = outermost.binarySearch { if (it.openParen < s.start) -1 else 1 }.let { -it - 2 }
        return outermost.getOrNull(before)?.takeIf { s.end <= it.closeParen + 1 }
    }

    /**
     * The markup handed to an HTML call site, or null when the markup is a trailing lambda: in the
     * kotlinx.html form, `patchElements(selector, mode, ...) { li { } }`, the first string is the selector.
     * With [src], a `+` chain is the markup too.
     */
    private fun markupString(
        site: CallSite,
        spec: CallSiteSpec,
        src: String? = null,
        lex: KotlinLex? = null,
    ): KotlinString? {
        if (site.trailingLambda) return null
        val s = site.selectString(spec)
        if (s != null || src == null || lex == null) return s
        return chainArg(site, spec, src, lex)
    }

    /** The argument a call site takes its string from, when it is a `+` chain that starts with a literal: `patchElements("<p>" + name + "</p>")`. */
    private fun chainArg(
        site: CallSite,
        spec: CallSiteSpec,
        src: String,
        lex: KotlinLex,
    ): KotlinString? {
        val positional = site.positional
        val arg =
            spec.named?.let { site.named(it) }
                ?: (if (spec.arg == null) positional.lastOrNull() else positional.getOrNull(spec.arg))
                ?: return null
        // The strings come in the order of the file, so the one the argument starts with is looked up, not searched for.
        val first = lex.strings.getOrNull(lex.strings.binarySearchBy(arg.start) { it.start }) ?: return null
        return chainFrom(src, first, lex.mask)?.takeIf { it.end == arg.end }
    }

    /** Analyse an HTML document (a template): attributes and expressions only, no id or completeness rules. */
    public fun analyzeHtml(src: String): List<Issue> = analyzeHtml(Source(src, SourceLanguage.HTML))

    /** As [analyzeHtml], for markup the host knows more of: its prefix, and how it names the prefix setting. */
    public fun analyzeHtml(source: Source): List<Issue> =
        analyzeHtml(source.text, Reading(source, settle(source)), hyphenatedSignals(source.text, SourceLanguage.HTML, source.prefix))

    internal fun analyzeHtml(
        src: String,
        opts: Reading,
        hyphenated: Set<String>,
        templates: Boolean = true,
    ): List<Issue> {
        val issues = ArrayList<Issue>()
        val tags = tokenize(src, templates).tags
        val parents = parents(tags)
        val applied = appliedTags(tags, opts.prefix, parents)
        for (tag in applied) {
            issues +=
                markup.validateAttributes(
                    tag,
                    opts.prefix,
                    src.substring(tag.start, tag.end),
                    hyphenated,
                    prefixSetting = opts.prefixSetting,
                    movable = templates,
                    engine = opts.source.engine,
                )
        }
        issues += markup.documentIssues(src, tags, applied, parents, opts.prefix, movable = templates)
        return issues
    }

    /**
     * Every signal the Datastar expressions of a file read. In markup, those of its attributes; in
     * Kotlin, those in the expression handed to a DSL call, in the name handed to a helper such as
     * `signal("count")`, and in the attributes of HTML strings, handed to a call or free-standing. A
     * Kotlin template (`$count` in a plain literal) is not a signal and is left out; the
     * interpolation check speaks for it.
     */
    public fun signalReferences(source: Source): List<SignalReference> {
        val src = source.text
        if (source.language == SourceLanguage.SETTINGS) return emptyList()
        if (source.language != SourceLanguage.KOTLIN) return markupSignalReferences(src, catalog, source.prefix, engine = source.engine)
        val out = ArrayList<SignalReference>()
        val claimed = HashSet<Int>()
        val lex = lex(src)
        val opts = Reading(source, settle(source))
        val foreign = foreignCalls(opts)

        fun add(
            s: KotlinString,
            refs: List<SignalReference>,
            site: CallSite?,
        ) {
            for (ref in refs) {
                val range = s.toSource(ref.start, ref.end)
                out += ref.copy(start = range.first, end = range.last + 1, site = site)
            }
        }
        for (site in interpolateCallSites(src, allSiteNames, lex)) {
            if (foreign(site.name, site.nameStart)) continue
            // The literals the analysis judges at the site are the site's; a `+` chain's are read as free strings, as ever.
            for (judged in judgedStrings(site, src, lex)) {
                if (site.args.any { it.string?.start == judged.start && it.string.end == judged.end }) claimed += judged.start
            }
            catalog.expressionCallSites[site.name]?.let { spec ->
                if (spec.onlyIfStringArgs && site.args.any { it.named == null && it.string == null }) return@let
                for (s in site.expressionStrings(spec)) if (!s.unterminated) add(s, expressionSignalReferences(s.text), site)
            }
            catalog.htmlCallSites[site.name]?.let { spec ->
                val s = markupString(site, spec)?.takeUnless { it.unterminated } ?: return@let
                add(s, markupSignalReferences(s.text, catalog, opts.prefix, templates = false), site)
            }
        }
        // A helper in a template's code is a call too, `"${signal("shown")}"`, as the readings of signals take it.
        val code by lazy(LazyThreadSafetyMode.NONE) { codeMask(src, lex).first }
        val helpers =
            dslHelpers(src, HELPER_READ_CALLS, opts.modules.htmlDsl)
                .takeIf { it.isNotEmpty() }
                ?.let { findCallSites(src, it, KotlinLex(lex.strings, code, lex.comments)) }
                ?: emptyList()
        for (site in helpers) {
            // A call on a receiver, `filter.not("x")`, is not the top-level helper.
            if (src.getOrNull(codeBefore(src, code, site.nameStart)) == '.' || foreign(site.name, site.nameStart)) continue
            val arg = site.positional.firstOrNull() ?: site.named("name")
            val s = arg?.string?.takeUnless { it.unterminated } ?: continue
            add(s, listOfNotNull(helperSignalReference(s.text)), site)
        }
        for (m in ATTRIBUTES_INDEX.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            val s = attributesIndexValue(src, m, lex) ?: continue
            claimed += s.start
            if (catalog.parseAttributeName(m.groupValues[1].asciiLowercase(), opts.prefix)?.spec?.valueKind == ValueKind.EXPRESSION) {
                add(s, expressionSignalReferences(s.text), null)
            }
        }
        for (o in expressionOptions(src, lex)) {
            if (foreign(o.name, o.nameStart)) continue
            claimed += o.value.start
            if (!o.value.unterminated) add(o.value, expressionSignalReferences(o.value.text), null)
        }
        for (s in lex.strings) {
            if (s.start in claimed || s.unterminated || !isHtmlString(src, s, source.markedHtml)) continue
            add(s, markupSignalReferences(s.text, catalog, opts.prefix, templates = false), null)
        }
        val ignored = dslIgnored(src, lex, namesakes(opts), opts.prefix)
        return out.filter { !ignored(it.start) }
    }

    /** The markup rules of one HTML string handed to a patch, with the id rule on or off. */
    public fun validateMarkup(
        html: String,
        opts: MarkupOptions,
    ): List<Issue> = markup.validateMarkup(html, opts)

    internal fun validateExpression(text: String): List<Issue> = expressions.validate(text)

    internal fun mapIssues(
        s: KotlinString,
        src: String,
        issues: List<Issue>,
    ): List<Issue> =
        issues.map { i ->
            val r = s.toSource(i.start, i.end)
            val fixes =
                i.fixes.mapNotNull { f ->
                    val text = inLiteral(s, src, f.start, f.end, f.text) ?: return@mapNotNull null
                    val at = s.toSource(f.start, f.start + 1).first
                    if (f.start == f.end) {
                        f.copy(start = at, end = at, text = text)
                    } else {
                        val fr = s.toSource(f.start, f.end)
                        f.copy(start = fr.first, end = fr.last + 1, text = text)
                    }
                }
            i.copy(start = r.first, end = r.last + 1, fixes = fixes)
        }

    /**
     * [text], markup a fix writes over [start] to [end] of [s], as the literal there must write it, or null where it cannot.
     * An ordinary literal escapes a quote and a backslash, which a raw one writes as they are, and either escapes a dollar
     * that would open a template. A dollar the source wrote escaped where the text starts (`\$`, `${'$'}`) is written
     * back as it was, and a Kotlin template the text carries over from what it replaces as the source wrote it.
     */
    private fun inLiteral(
        s: KotlinString,
        src: String,
        start: Int,
        end: Int,
        text: String,
    ): String? {
        val at = s.map[minOf(start, s.map.size - 1)]
        val literal = s.literals.firstOrNull { at in it.contentStart..it.contentEnd } ?: s
        val kept =
            if (end > start && s.text[start] == '$' && text.startsWith("$")) {
                src.substring(at, s.map[start + 1]).takeIf { it.length > 1 }
            } else {
                null
            }
        val pieces = (if (kept != null) text.substring(1) else text).split(PLACEHOLDER)
        val carried = s.interpolations.filter { it.decodedStart in start until end }
        if (pieces.size > 1 && (pieces.size - 1 != carried.size || carried.any { it.kind == InterpolationKind.OPERAND })) return null
        val one = if (literal.raw) "$".repeat(literal.dollars) + "{'$'}" else "\\$"
        val out = StringBuilder(kept.orEmpty())
        for ((n, piece) in pieces.withIndex()) {
            val written = if (literal.raw) piece else piece.replace("\\", "\\\\").replace("\"", "\\\"")
            var i = 0
            while (i < written.length) {
                var after = i
                while (after < written.length && written[after] == '$') after++
                val next = written.getOrNull(after)
                // As many dollars as the literal opens a template with, before a name or a brace.
                val opens = after - i >= literal.dollars && next != null && (next.isLetter() || next in "_{`")
                if (opens) repeat(after - i) { out.append(one) } else out.append(written, i, after)
                if (next != null) out.append(next)
                i = after + 1
            }
            if (n < pieces.lastIndex) out.append(src, carried[n].start, carried[n].end)
        }
        return out.toString()
    }

    /** The expression a DSL call is handed: a literal, or a `+` chain that starts with one, `"@get('/x/" + id + "')"`. */
    private fun expressionString(
        site: CallSite,
        spec: CallSiteSpec,
        src: String,
        lex: KotlinLex,
    ): KotlinString? = site.selectString(spec) ?: chainArg(site, spec, src, lex)

    private fun checkExpressionSite(
        site: CallSite,
        spec: CallSiteSpec,
        src: String,
        lex: KotlinLex,
        hyphenated: Set<String>,
        opts: Reading,
        helpers: Set<String>,
    ): List<Issue> {
        if (spec.onlyIfStringArgs && site.args.any { it.named == null && it.string == null }) return emptyList()
        val attribute = catalog.attributesByKotlin[site.name]
        val named = attribute?.let { opts.prefix + it.name } ?: "the expression of ${site.name}"
        val strings = listOfNotNull(expressionString(site, spec, src, lex)) + site.moreStrings(spec)
        val oneValue = site.name.takeIf { spec.oneValue }
        return strings.flatMap { s ->
            // An attribute's expression passes ExpressionGuard as the page renders, which refuses an empty one.
            if (attribute != null && !s.unterminated && s.interpolations.isEmpty() && s.text.isBlank()) {
                listOf(
                    Issue(
                        s.start,
                        s.end,
                        "${site.name} throws as the page renders: Streamlord refuses an empty expression.",
                        Severity.ERROR,
                        IssueCode.EMPTY_EXPRESSION,
                    ),
                )
            } else {
                expressionIssues(s, src, opts, hyphenated, helpers, named, attribute, dslEvent(site), oneValue)
            }
        }
    }

    /**
     * The first comma at the top of [s], which [function] writes in parentheses as one value: there it
     * is JavaScript's comma operator, and the value is what follows it. `postExpr("'/a', {retry: 'never'}")`
     * sends to no address.
     */
    private fun commaOperatorIssue(
        s: KotlinString,
        function: String,
    ): Issue? {
        val at = Brackets(s.text, jsRegions(s.text)).topCommas.firstOrNull() ?: return null
        val backend = catalog.actions.any { it.kind == "backend" && it.kotlin + "Expr" == function }
        val r = s.toSource(at, at + 1)
        return Issue(
            r.first,
            r.last + 1,
            "$function writes the expression in parentheses, as one value, so JavaScript reads this comma as its comma " +
                "operator and keeps only what follows it." +
                if (backend) " The options go in the lambda after the call." else "",
            Severity.WARNING,
            IssueCode.ONE_VALUE,
        )
    }

    /** The issues of [s], a literal Datastar runs as an expression: its Kotlin templates, and the expression itself. */
    private fun expressionIssues(
        s: KotlinString,
        src: String,
        opts: Reading,
        hyphenated: Set<String>,
        helpers: Set<String>,
        named: String,
        attribute: AttributeSpec?,
        event: String?,
        oneValue: String? = null,
    ): List<Issue> {
        if (s.unterminated) return emptyList()
        // An import from elsewhere, Hamcrest's not, takes a helper's name here too.
        val issues = ArrayList(expressionTemplates(s, src, opts, named, helpers))
        oneValue?.let { commaOperatorIssue(s, it) }?.let { issues += it }
        val judged =
            expressions.validate(
                s.text,
                hyphenatedSignals = hyphenated,
                attribute = attribute,
                event = event,
                prefix = opts.prefix,
            )
        val simple = s.interpolations.filter { it.kind == InterpolationKind.SIMPLE }.mapTo(HashSet()) { it.decodedStart }
        issues += mapIssues(s, src, aroundPlaceholders(s.text, judged) { it in simple })
        return issues
    }

    /**
     * The templates of a literal Datastar runs as an expression, and the values joined to it with
     * `+`. `$name` where a signal could stand is the trap. Any other template, `${expr}`, one inside
     * a JavaScript string (`@post('/x/$id')`, where Datastar leaves a `$` alone, engine.ts:546 in
     * 1.0.5), or one in a `$$` literal, writes the Kotlin value into code Datastar runs: a `'` in text
     * from outside ends the string and the rest runs. A number or a boolean is safe there, as
     * `interpolate` lets in.
     */
    private fun expressionTemplates(
        s: KotlinString,
        src: String,
        opts: Reading,
        attribute: String,
        helpers: Set<String>? = null,
    ): List<Issue> {
        val trapOf = traps(s, src, helpers)
        val out = ArrayList<Issue>()
        val quotes = QuoteScan(s.text)
        for (ip in s.interpolations) {
            val trap = trapOf(ip)
            if (trap != null && quotes.at(ip.decodedStart) == null) {
                out += trap
                continue
            }
            val fact = factOf(s, src, opts, ip).plain()
            // Kotlin writes the digits of an unsigned number; it is interpolate that would refuse it.
            if (fact.writesItself()) continue
            out += datastarIssue(ip, attribute, hintOrWarning(src, opts, ip, fact))
        }
        return out
    }

    /**
     * What the client passes over or closes wrongly in the markup [site] hands the official SDK's `patchElements`, which sends it as it
     * is. With options beside it, a selector may be among them, and an element then needs no id.
     */
    private fun patchIssues(
        site: CallSite,
        opts: Reading,
        src: String,
        lex: KotlinLex,
    ): List<Issue> {
        val s =
            markupString(site, catalog.htmlCallSites.getValue(site.name), src, lex)?.takeUnless { it.unterminated } ?: return emptyList()
        val options =
            MarkupOptions(site.args.size == 1, opts.prefix, true, emptySet(), templates = false, prefixSetting = opts.prefixSetting)
        return mapIssues(s, src, markup.validateMarkup(markupView(src, s), options).filter { it.code in OF_A_PATCH })
    }

    private fun checkHtmlSite(
        site: CallSite,
        spec: CallSiteSpec,
        opts: Reading,
        src: String,
        lex: KotlinLex,
        hyphenated: Set<String>,
        eventCalls: EventCalls,
    ): Judged {
        val s = markupString(site, spec, src, lex)
        if (s == null && !site.trailingLambda) return Judged()
        if (s != null && s.unterminated) return Judged()
        // In every signature the selector and the mode follow the elements, so they may be given by
        // position. A trailing lambda holds the elements, so the selector comes first.
        val elements =
            if (s == null) -1 else (spec.arg ?: 0).takeIf { spec.named == null || site.named(spec.named) == null }

        fun argument(
            name: String,
            place: Int,
        ) = site.named(name) ?: elements?.let { site.positional.getOrNull(it + place) }
        val selectorArg = argument("selector", 1)
        val selector = selectorArg?.text?.takeIf { it != "null" }
        val modeArg = argument("mode", 2)
        val mode =
            modeArg
                ?.let(::constantName)
                ?.lowercase()
                ?.let {
                    if (it ==
                        "default"
                    ) {
                        "outer"
                    } else {
                        it
                    }
                }?.takeIf { it in catalog.patchModes }
        val view = s?.let { markupView(src, it) } ?: ""
        val judged = s?.let { judgeValues(it, src, opts, view) }
        val issues = ArrayList(judged?.issues.orEmpty())
        val modeKnown = if (modeArg == null) ElementPatchMode.DEFAULT else mode?.let { ElementPatchMode.fromWire(it) }
        // A mode without a selector is judged on a receiver of any name, as it always was.
        val unselected = modeArg != null && selector == null && eventCalls.named(site)
        val needsSelector = modeKnown?.takeIf { unselected }?.let { modeWithoutSelector(site, eventCalls, it) }
        if (modeArg != null && needsSelector != null) {
            val assign = assignBefore(src, modeArg.start)
            val at = modeArg.start - (modeArg.named?.length ?: 0) - assign
            issues +=
                Issue(
                    start = site.nameStart,
                    end = site.openParen,
                    message = needsSelector,
                    severity = Severity.ERROR,
                    code = IssueCode.MODE_NEEDS_SELECTOR,
                    fixes = if (modeArg.named != null) listOf(Fix("Add selector = \"\"", at, at, "selector = \"\", ")) else emptyList(),
                )
        }
        issues += eventArgumentIssues(site, selectorArg, eventCalls, opts.prefix)
        if (s != null && modeKnown != null && eventCalls.ours(site)) {
            // A namespace the code computes is not known here.
            val namespaceArg = argument("namespace", 3)
            val named = namespaceArg?.let(::constantName)?.let { n -> if (n == "DEFAULT") ElementNamespace.DEFAULT.name else n }
            val namespace =
                if (namespaceArg ==
                    null
                ) {
                    ElementNamespace.DEFAULT
                } else {
                    ElementNamespace.entries.firstOrNull { it.name == named }
                }
            elementsIssue(site, eventCalls, s, modeKnown, selectorArg, namespace)?.let { issues += it }
        }
        // The modes that work without a selector match top-level elements by id. A mode read from a variable is not
        // known, so it asks for none.
        val requireIds = selector == null && modeKnown?.requiresSelector == false
        if (s != null) {
            issues +=
                mapIssues(
                    s,
                    src,
                    markup.validateMarkup(
                        view,
                        MarkupOptions(
                            requireIds,
                            opts.prefix,
                            true,
                            hyphenated,
                            templates = false,
                            prefixSetting = opts.prefixSetting,
                        ),
                    ),
                )
        }
        return Judged(issues, judged?.rewrite)
    }

    /**
     * The DSL writes a camelCase key as the kebab-case key Datastar reads back as that name, with
     * `__case` where Datastar's default is not camel. That is handled, but not hidden: a hint on
     * the call says what goes on the wire, because in HTML and templates the author writes it
     * that way themselves.
     */
    private fun checkKeyCaseSite(
        site: CallSite,
        src: String,
        lex: KotlinLex,
        prefix: String,
    ): List<Issue> {
        val spec = catalog.attributesByKotlin[site.name] ?: return emptyList()
        if (site.name in valueNameHelpers) return valueNameIssues(site, spec)
        if (!spec.keyed || spec.keyCase == null) return emptyList()
        // Only helpers whose first parameter is a key: those whose expression is a later argument
        // (dataOn, dataSignals, dataClass, ...) and the two Pro helpers that take a key and no
        // expression. dataOnClick("expr") passes an expression, never a key.
        val expr = catalog.expressionCallSites[site.name]
        if (site.name in attributeNameHelpers) return attributeNameIssues(site, spec, src, lex)
        if (if (expr != null) expr.arg == 0 else site.name !in keyOnlyHelpers) return emptyList()
        val positional = site.positional
        val namedKey = KEY_PARAMETERS.firstNotNullOfOrNull { site.named(it) }?.string
        val key = namedKey ?: positional.firstOrNull()?.string ?: return emptyList()
        // With an expression helper, one positional string is the object form (dataClass("{...}")); the key form has two.
        val objectForm = namedKey == null && expr != null && positional.size < 2 && site.named("expression") == null
        if (key.interpolations.isNotEmpty() || objectForm) return emptyList()
        val name = key.text
        // dataSignals("{fooBar: 1}", ...) is the object form: an expression, not a key.
        if (OPENS_OBJECT_OR_ARRAY.containsMatchIn(name)) return emptyList()
        // A key that names a signal goes through Casing.signalName, which refuses more than a key.
        val signalKey = spec.keyCase == KeyCase.CAMEL
        (
            if (signalKey) {
                signalNameRefusal(
                    name,
                )
            } else {
                AttributeKeys.nameProblem(name)
            }
        )?.let { return listOf(refusedKey(spec, key, name, it)) }
        // A hyphen it refuses before the modifiers are joined on, which signalNameHyphenIssues says.
        if (signalKey && '-' in name) return emptyList()
        // `case = Case.X`, a positional `Case.X` (dataClass("name", "x", Case.CAMEL)) or `case = Case.X` in the trailing lambda.
        val named = site.args.firstOrNull { it.named == "case" || (it.named == null && CASE_ARG.matchEntire(it.text) != null) }?.text
        val explicit = if (named != null) CASE_VALUE.find(named) else CASE_IN_LAMBDA.find(modifiersLambda(site, src, lex))
        val explicitCase = explicit?.groupValues?.get(1)?.lowercase()
        val capital = HAS_CAPITAL.containsMatchIn(name)
        val wire = if (capital) wireKey(name, spec.keyCase, explicitCase) else name + (explicitCase?.let { "__case.$it" } ?: "")
        // What the DSL writes after the key, as Casing.withModifiers is handed it: the case, then the rest.
        if (wire != null) {
            // The key itself, not what comes before the first __: in b___case.pascal that is b.
            val keyPart = if (capital) ClientCasing.kebab(name) else name
            val modifiers = wire.removePrefix(keyPart) + if (addsModifiers(site, spec, src, lex)) "__" else ""
            AttributeKeys.runsIntoModifiers(keyPart, modifiers)?.let { return listOf(refusedKey(spec, key, name, it)) }
        }
        val mixed = if (spec.name == "on" && explicitCase == null && !capital) catalog.mixedCaseDomEvent(name) else null
        if (mixed != null) {
            return listOf(
                Issue(
                    start = key.start,
                    end = key.end,
                    message = "${site.name}(\"$name\") listens for $name, which no browser fires: the event is $mixed.",
                    severity = Severity.WARNING,
                    code = IssueCode.KEY_CASE_WIRE,
                    fixes = listOf(Fix("Change to $mixed", key.contentStart, key.contentEnd, mixed)),
                ),
            )
        }
        if (!capital) return emptyList()
        val dom = if (spec.name == "on" && explicitCase == null) catalog.lowercaseDomEvent(name) else null
        if (dom != null) {
            return listOf(
                Issue(
                    start = key.start,
                    end = key.end,
                    message = "${site.name}(\"$name\") listens for $name, which no browser fires: the DOM event is $dom.",
                    severity = Severity.WARNING,
                    code = IssueCode.KEY_CASE_WIRE,
                    fixes = listOf(Fix("Change to $dom", key.contentStart, key.contentEnd, dom)),
                ),
            )
        }
        if (wire == null) {
            return listOf(
                Issue(
                    start = key.start,
                    end = key.end,
                    message =
                        "No key gives $name back: the browser lowercases attribute names, and with __case.camel or __case.pascal " +
                            "Datastar turns every hyphen before a lower-case letter into a capital and reads ${ClientCasing.readsAs(
                                name,
                            )}. " +
                            "Write it in one case.",
                    severity = Severity.HINT,
                    code = IssueCode.KEY_CASE_WIRE,
                ),
            )
        }
        val what = if (explicitCase != null) "a $explicitCase-cased name" else keyReading(spec, ClientCasing.readKey(wire), wire)
        return listOf(
            Issue(
                start = key.start,
                end = key.end,
                message =
                    "Written on the wire as $prefix${spec.name}:$wire, which Datastar reads back as $what: " +
                        "the browser lowercases attribute names, so a key is kebab-case. " +
                        "In HTML or a template you write it that way yourself." +
                        rawKeyNote(spec, prefix, name),
                severity = Severity.HINT,
                code = IssueCode.KEY_CASE_WIRE,
            ),
        )
    }

    /**
     * Whether the DSL writes a modifier besides `__case` after the key of [site], as far as its text
     * shows: `ifMissing` of `dataSignals` and `session` of `dataPersist` set to true, or a modifier of
     * the attribute set in the lambda of modifiers, to anything but false or null. What it writes
     * does not matter, only that the key would run into it.
     */
    private fun addsModifiers(
        site: CallSite,
        spec: AttributeSpec,
        src: String,
        lex: KotlinLex,
    ): Boolean {
        fun on(parameter: String) = (site.named(parameter) ?: site.positional.getOrNull(2))?.text?.trim() == "true"
        if (site.name == KEYED_OR_OBJECT && on("ifMissing")) return true
        if (site.name == "dataPersist" && on("session")) return true
        val names = spec.modifiers.map { it.name.lowercase() }.filter { it != "case" }
        return LAMBDA_ASSIGNMENT.findAll(modifiersLambda(site, src, lex).replace(KOTLIN_STRING, "\"\"")).any { m ->
            val property = m.groupValues[1].lowercase()
            val value = m.groupValues[2].trim()
            value != "false" && value != "null" && names.any { property.startsWith(it) }
        }
    }

    /** The lambda of modifiers of [site]: the trailing one, or one passed as an argument, by name or not. */
    private fun modifiersLambda(
        site: CallSite,
        src: String,
        lex: KotlinLex,
    ): String = modifiersLambdaAt(site, src, lex).second

    /** [modifiersLambda] and where it starts in [src]. */
    private fun modifiersLambdaAt(
        site: CallSite,
        src: String,
        lex: KotlinLex,
    ): Pair<Int, String> {
        trailingLambda(site, src, lex)?.let { return it.first to src.substring(it.first, it.last + 1) }
        val arg = site.named("modifiers") ?: site.positional.firstOrNull { it.text.trimStart().startsWith("{") } ?: return 0 to ""
        return arg.start to arg.text
    }

    /**
     * What the DSL refuses as it renders, from the literals the lambda of modifiers of [site] sets:
     * a flag of a duration that is not set, `half`, `full` and `threshold` together, a threshold
     * out of 0 to 100, an interval of no time. A value the code computes is not judged.
     */
    private fun modifierLambdaIssues(
        site: CallSite,
        src: String,
        lex: KotlinLex,
    ): List<Issue> {
        if (site.name !in catalog.attributesByKotlin) return emptyList()
        val (start, lambda) = modifiersLambdaAt(site, src, lex)
        if (lambda.isEmpty()) return emptyList()
        // Strings and comments blanked where they stand, so an offset in the lambda is one in the source.
        val code = CharArray(lambda.length) { i -> if (lex.mask[start + i] || lambda[i] == '\n') lambda[i] else ' ' }.concatToString()
        // The value of each property set to a literal, by its name, and where it is set.
        val set = LAMBDA_ASSIGNMENT.findAll(code).associateBy({ it.groupValues[1] }, { it })

        fun value(name: String) = set[name]?.groupValues?.get(2)?.trim()

        val out = ArrayList<Issue>()

        fun refuse(
            m: MatchResult,
            why: String,
        ) {
            val end = m.range.first + m.value.trimEnd().length
            out += Issue(start + m.range.first, start + end, "Streamlord throws at render: $why.", Severity.ERROR, IssueCode.MODIFIER_ARGS)
        }

        fun on(name: String) = set[name]?.takeIf { value(name) == "true" }
        for ((duration, flags) in ModifierRules.durationFlags) {
            if (value(duration) != null && value(duration) != "null") continue
            flags.firstNotNullOfOrNull(::on)?.let { refuse(it, ModifierRules.flagWithoutDuration(it.groupValues[1], duration)) }
        }
        val threshold = set["threshold"]?.takeIf { value("threshold") != "null" }
        val alternatives = listOfNotNull(on("half"), on("full"), threshold).sortedBy { it.range.first }
        if (alternatives.size > 1) refuse(alternatives[1], ModifierRules.ALTERNATIVES)
        val percent = value("threshold")?.toIntOrNull()
        if (threshold != null && percent != null && percent !in ModifierRules.thresholds) refuse(threshold, ModifierRules.THRESHOLD_RANGE)
        val interval = set["duration"]
        if (site.name == "dataOnInterval" && interval != null && ZERO_DURATION.matchEntire(value("duration")!!) != null) {
            refuse(interval, ModifierRules.intervalNotPositive(Duration.ZERO.toString()))
        }
        return out
    }

    /** A name `dataBind`, `dataRef` or `dataIndicator` writes in the value that `Casing.signalName` refuses, as it does in a key ([signalNameRefusal]). */
    private fun valueNameIssues(
        site: CallSite,
        spec: AttributeSpec,
    ): List<Issue> {
        val name = (site.named("signal") ?: site.named("name") ?: site.positional.firstOrNull())?.string ?: return emptyList()
        if (name.interpolations.isNotEmpty()) return emptyList()
        return listOfNotNull(signalNameRefusal(name.text)?.let { refusedKey(spec, name, name.text, it) })
    }

    /** A key the DSL refuses at runtime, as `Casing` refuses it, where a hint would say what it writes. */
    private fun refusedKey(
        spec: AttributeSpec,
        key: KotlinString,
        name: String,
        reason: String,
    ): Issue =
        Issue(
            start = key.start,
            end = key.end,
            message = "Streamlord refuses \"$name\" at runtime: it $reason.",
            severity = Severity.ERROR,
            code = IssueCode.KEY_REFUSED,
        )

    /**
     * A capital in the key of `dataAttr` or `dataAnimate`, which the DSL refuses at runtime: the
     * browser lowercases an attribute name, so `viewBox` could only reach `view-box`. The fixes are
     * the spellings HTML may have, lowercased for a name with a hyphen already (`aria-Label`), else
     * kebab-case or one word, which only the attribute tells apart (`aria-label`, `tabindex`); one
     * that really has capitals, such as SVG's `viewBox`, the message sends to the object form.
     */
    private fun attributeNameIssues(
        site: CallSite,
        spec: AttributeSpec,
        src: String,
        lex: KotlinLex,
    ): List<Issue> {
        // The key form takes the name and an expression; one positional string is the object form.
        // A name given by name is the name, literal or not: no positional argument stands in for it.
        val named = site.named("name") ?: site.named("attribute")
        val first = site.positional.takeIf { it.size >= 2 || site.named("expression") != null }?.firstOrNull()
        val key = (named ?: first)?.string ?: return emptyList()
        val name = key.text
        if (key.interpolations.isNotEmpty() || OPENS_OBJECT_OR_ARRAY.containsMatchIn(name)) return emptyList()
        AttributeKeys.nameProblem(name)?.let { return listOf(refusedKey(spec, key, name, it)) }
        if (!HAS_CAPITAL.containsMatchIn(name)) {
            val modifiers = if (addsModifiers(site, spec, src, lex)) "__" else ""
            return listOfNotNull(AttributeKeys.runsIntoModifiers(name, modifiers)?.let { refusedKey(spec, key, name, it) })
        }
        val reason = AttributeKeys.capitalIn(name, site.name) ?: return emptyList()
        val plain = src.substring(key.contentStart, key.contentEnd) == name
        return listOf(
            refusedKey(spec, key, name, reason).copy(
                code = IssueCode.ATTRIBUTE_NAME_CASE,
                fixes =
                    if (plain) {
                        AttributeKeys
                            .spellings(
                                name,
                            ).map { Fix("Change to $it", key.contentStart, key.contentEnd, it) }
                    } else {
                        emptyList()
                    },
            ),
        )
    }

    /** The values in the script [site] sends that the source shows to be text from outside: the browser runs what they hold. */
    private fun scriptValues(
        site: CallSite,
        opts: Reading,
        src: String,
        lex: KotlinLex,
    ): List<Issue> {
        val spec = catalog.scriptCallSites.getValue(site.name)
        val s = markupString(site, spec, src, lex) ?: return formattedScript(site, spec, opts, src)
        if (s.unterminated) return emptyList()
        val regions = jsRegions(markupView(src, s))
        return s.interpolations.mapNotNull { ip ->
            val text = ip.text.trim()
            val message =
                scriptMessage(valueShown(ip), text, codeSpan(src, ip, text)?.first ?: ip.start, regions[ip.decodedStart], opts, src)
            message?.let { Issue(ip.start, ip.end, it, Severity.WARNING, IssueCode.UNSAFE_INTERPOLATION) }
        }
    }

    /** The values of a script written `"say('%s')".format(name)`, each judged where its specifier stands. */
    private fun formattedScript(
        site: CallSite,
        spec: CallSiteSpec,
        opts: Reading,
        src: String,
    ): List<Issue> {
        val arg = site.selectArg(spec.arg, spec.named) ?: return emptyList()
        val format = formatted(arg.text) ?: return emptyList()
        val regions = jsRegions(format.literal.text)
        return format
            .texts()
            .mapNotNull { (at, value) ->
                val start = arg.start + value.second
                scriptMessage("the value `${shortened(value.first)}`", value.first, start, regions[at], opts, src)?.let {
                    Issue(start, start + value.first.length, it, Severity.WARNING, IssueCode.UNSAFE_INTERPOLATION)
                }
            }.distinctBy { it.start }
    }

    /** What is said of the value [text], written at [start], that stands in a script where [region] says, as [shown]; null where nothing is. */
    private fun scriptMessage(
        shown: String,
        text: String,
        start: Int,
        region: Byte,
        opts: Reading,
        src: String,
    ): String? {
        if (WRITES_JSON.containsMatchIn(text)) {
            if (region != Region.STRING && region != Region.TEMPLATE) return null
            return "Take $shown out of the script's quotes, as in 'Hi ' + it. " +
                "JSON brings quotes of its own, and a ' in the text ends the script's."
        }
        if (!outsideInCode(src, opts, text, start)) return null
        if (opts.modules.officialSdk) {
            return "Put $shown in a signal or a data-* attribute, and read it from there. $RUNS_SCRIPT $shown could be code."
        }
        return "Write $shown with JsonWriter.writeString, outside the script's own quotes, as in 'Hi ' + it. " +
            "$RUNS_SCRIPT $shown could be code."
    }

    private fun checkScriptSite(
        site: CallSite,
        spec: CallSiteSpec,
    ): List<Issue> {
        val s = site.selectString(spec) ?: return emptyList()
        if (s.unterminated) return emptyList()
        val idx = s.text.indexOfAsciiIgnoreCase("</script", 0)
        if (idx < 0) return emptyList()
        val r = s.toSource(idx, idx + 8)
        return listOf(
            Issue(
                r.first,
                r.last + 1,
                "`</script` inside a script body. Streamlord escapes it to `<\\/script`, which only works inside a JavaScript string or regex.",
                Severity.WARNING,
                IssueCode.SCRIPT_CLOSE,
            ),
        )
    }
}

/** An option of FetchOptions set to an expression: its [name], where the name starts, and the literal that is the expression. */
internal data class ExpressionOption(
    val name: String,
    val nameStart: Int,
    val value: KotlinString,
)

/**
 * An `attributes["data-..."] = "..."`: the attribute's [name], where it starts in the source, and the literal assigned. The
 * diagnostics judge the value only when it is [whole], the full statement and not the first half of a concatenation.
 */
internal data class AttributesIndex(
    val name: String,
    val nameStart: Int,
    val value: KotlinString?,
    val whole: Boolean,
)

/**
 * The issues that belong to one DSL call, or to one free-standing HTML string, and the [rewrite]
 * of its HTML string to a call of `interpolate`, where every value in it is one `interpolate` keeps.
 */
public data class SiteIssues(
    val site: CallSite?,
    val string: KotlinString?,
    val issues: List<Issue>,
    val rewrite: Fix? = null,
)

/**
 * The rewrite of an HTML string to a call of `interpolate` that an editor offers as a context
 * action for the caret or selection from [start] to [end] in a file whose [sites] are analysed:
 * the selection lies in one string that has a value the rewrite escapes and whose values
 * `interpolate` accepts, and no issue the selection touches offers the rewrite already. Null anywhere else.
 */
public fun rewriteAt(
    sites: List<SiteIssues>,
    start: Int,
    end: Int = start,
): Fix? {
    // The innermost: a literal inside a template of another has a rewrite of its own.
    val site =
        sites
            .filter { it.rewrite != null && start >= it.rewrite.start && end <= it.rewrite.end }
            .minByOrNull { it.rewrite!!.end - it.rewrite.start } ?: return null
    val rewrite = site.rewrite!!
    val offered = site.issues.any { i -> i.start <= end && start <= i.end && i.fixes.any { it.sharesTextWith(rewrite) } }
    return rewrite.takeUnless { offered }
}

/** The issues of the values of an HTML string, and its rewrite to `interpolate` where that can be offered. */
internal class Judged(
    val issues: List<Issue> = emptyList(),
    val rewrite: Fix? = null,
)

internal fun String.lastNonSpaceBefore(index: Int): Char? {
    var i = index - 1
    while (i >= 0 && this[i].isWhitespace()) i--
    return getOrNull(i)
}
