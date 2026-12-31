package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.catalog.CatalogNames
import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.indexOfAsciiIgnoreCase
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.AttributeKeys
import no.sobernetics.streamlord.core.domain.CspNonce
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.ModifierRules
import no.sobernetics.streamlord.core.domain.SignalNames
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

    /** What this file and the project's others mark with `@DatastarExpression`. */
    val marks: MarksInSight by lazy(LazyThreadSafetyMode.NONE) {
        fileFacts(source.text).marks.let { MarksInSight(source.marked + it.names, it) }
    }

    /**
     * Whether a host with types answers the values: without one the text alone reads them, and an unknown type is a hint. The
     * reading that gathers the questions is a host's too, so it takes the branches the reading with answers takes. While IntelliJ
     * indexes a host is there with no answers yet, and an unknown type is then a warning.
     */
    val typed: Boolean get() = source.valueAnswer != null || asked != null

    /** Whether this reading gathers the questions, before any is answered: it then asks of all a reading with answers may ask of. */
    val gathering: Boolean get() = asked != null

    /**
     * What the editor knows of the value at [start] to [end]. Asked whatever the answers to the others are, so a reading with
     * no answers notes every value one with answers asks about.
     */
    fun fact(
        start: Int,
        end: Int,
    ): ValueFact? = answer(start, end)?.fact()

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
            val code = fileCode(text).code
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
            typed,
        )
    }
}

/**
 * A value of a Kotlin file the analysis asks the editor about, by where it stands: a template of a Datastar expression or a
 * script, an operand of a `+` chain, or a part of one of these whose type decides how the whole is read.
 */
@InternalStreamlordApi
public class ValueQuestion internal constructor(
    public val start: Int,
    public val end: Int,
)

/**
 * What is known of a value, from the text or from what an editor answered ([ValueAnswer]): its type, or that it
 * is a constant. [NULLABLE] is a
 * number or a boolean that may be null (`Int?`): digits, true, false or null. [NULLABLE_STRING] is
 * a `String?`, which a Kotlin template writes as `null`. [UNSIGNED] is a `UInt`, `ULong`, `UShort` or `UByte`: digits,
 * but not a `kotlin.Number`.
 */
internal enum class ValueFact {
    STRING,
    NULLABLE_STRING,
    NUMBER,
    BOOLEAN,
    NULLABLE,
    CONSTANT,
    UNSIGNED,

    /** A List, a Set, a Map or an array, which a template writes in brackets. */
    COLLECTION,

    /**
     * A date, a time or a duration of java.time, or one of its months or weekdays: words, digits and punctuation of a fixed
     * form, which need no escaping, but are no number where a script, a style or a Datastar expression reads them.
     */
    FIXED_FORM,

    /** A `kotlin.Number` of no closed type: a number, but a class of it may write any text in code. */
    OPEN_NUMBER,
    ;

    /** What [ofTypeName] in ValueTypes.kt hangs on. */
    companion object
}

/** An element of an array in the path of a signal, `items[0]`, whose name is `items.0`. */
private val INDEX_IN_BRACKETS = regex("""\[(\d+)]""")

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

/** A value Streamlord writes as JSON. */
private val WRITES_JSON = regex("""^(?:[\w.]+\.)?JsonWriter\.writeString\(""")

private const val RUNS_SCRIPT = "The browser runs the script, so text in"

/** The calls of the official SDK that are judged as Streamlord's of the same names, by what the client does. */
private val OFFICIAL_CALLS = setOf("patchElements", "executeScript")

private const val OFFICIAL_STREAM = "ServerSentEventGenerator"

private val INDICATOR_ORDER_CALLS = setOf("dataInit", "dataEffect", "dataIndicator")

/** The codes of what Kotlin writes into a string, whatever the client then makes of it. */
private val KOTLIN_OWN =
    setOf(
        IssueCode.KOTLIN_INTERPOLATION,
        IssueCode.UNSAFE_INTERPOLATION,
    )

/** What is said of a value where it is written, whatever it is handed to. */
private val TOLD_ONCE = setOf(IssueCode.VALUE_AS_EXPRESSION, IssueCode.UNSAFE_INTERPOLATION)

/** Words of a sentence before or after a value: no quote, bracket or operator. */
private val WORDS_BESIDE = regex("""[\p{L}\p{M}\p{Nd} ,.!:]*""")

/** The words every message of a refusal of the DSL's as the page renders has. */
private val STREAMLORD_REFUSES = regex("""Streamlord (?:refuses|throws)|as the page renders""")

/**
 * kotlinx.html's own way to write any attribute, `attributes["data-on:click"] = "..."`, of the bundle's [prefix] or the default
 * bundle's, as an HTML file is read: the key alone, as it stands while it is typed, and the assignment (#496).
 */
private class AttributesForm(
    val prefix: String,
) {
    private val name = if (prefix == CatalogNames.PREFIX) Regex.escape(prefix) else "(?:${Regex.escape(prefix)}|${CatalogNames.PREFIX})"
    val key = regex("""\battributes\s*\[\s*"($name[^"\\]*)"\s*]""")
    val index = regex("""\battributes\s*\[\s*"($name[^"\\]*)"\s*]\s*=\s*""")
}

// A file is read with one prefix, so the form of the last one is kept.
@Volatile
private var lastAttributesForm: AttributesForm? = null

private fun attributesForm(prefix: String): AttributesForm =
    lastAttributesForm?.takeIf { it.prefix == prefix } ?: AttributesForm(prefix).also { lastAttributesForm = it }

/** What may follow the value of an assignment: the end of the statement, or a comment before it, nothing more of an expression. */
private val STATEMENT_END = regex("""[ \t]*(?:[;}\n\r]|//|/\*|$)""")

/** The helpers that write an assignment. */
private val ASSIGNS = setOf("set", "setExpr", "toggle")

/** The filter of signals, and its arguments that are written into the page as code, each with its place. */
private val FILTER_CALL = setOf("SignalFilter")
private val FILTER_EXPRESSIONS = listOf(2 to "includeExpr", 3 to "excludeExpr", 4 to "filterExpr")

/** Where a function on FetchOptions has its arguments, and where a lambda on it opens; and the block after those arguments. */
private val OPTIONS_BLOCK = regex("""\bFetchOptions\s*\.\s*(?:\(\s*\)\s*->\s*Unit\s*=\s*\{|[\p{L}_][\p{L}\p{Nd}_]*\s*\()""")
private val BLOCK_AFTER = regex("""\s*(?::\s*Unit\s*)?\{""")

/** `this.` before a name, of the options themselves. */
private val ON_THIS_BEFORE = regex("""\bthis\s*\.\s*\z""")

/** A declaration of the name that follows, `val payloadExpr = `, which sets no option. */
private val DECLARED_BEFORE = regex("""\bva[lr]\s+\z""")

private val CONSTANT_NAME = regex("""(?:^|\.)([A-Z]+)\s*$""")

/** The constant [arg] names, `APPEND` of `ElementPatchMode.APPEND` or of an imported `APPEND`; null for a value the code computes. */
private fun constantName(arg: Arg): String? = CONSTANT_NAME.find(arg.text)?.groupValues?.get(1)

/**
 * The analysis of Kotlin source and HTML documents against one catalog. Stateless apart from a
 * one-entry cache of the last Kotlin file lexed, so that completion or hover right after a
 * diagnostics pass does not lex the file again.
 *
 * It lexes and parses on the calling thread, so a server that runs it on a request calls it from
 * `Dispatchers.Default`, leaving the request threads to the connections.
 *
 * What an application may count on is [analyzeKotlin] and [analyzeHtml] of a string, and
 * [analyzeProject] and [checkProject] of a folder. The rest serves the editors and the build check.
 */
public class Analyzer {
    /** The attributes, actions and options of the Datastar release Streamlord follows. */
    @InternalStreamlordApi
    public val catalog: Catalog = Catalog.default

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
     * The calls streamlord-kotlinx-html alone defines, which are somebody else's in a project without it:
     * the attributes' helpers, the expression call sites and the expression helpers.
     */
    internal val dslNames: Set<String> =
        catalog.attributes.flatMap { it.kotlin }.toSet() + catalog.expressionCallSites.keys + catalog.signalNameHelpers.keys +
            catalog.expressionOptions.keys + "statements"

    /** Whether the call named [name] at [nameStart] is not Streamlord's, as [opts] says: then its strings are free strings. */
    private fun foreignCalls(opts: Reading): (name: String, nameStart: Int) -> Boolean {
        val modules = opts.modules
        val src = opts.source.text
        // Every call the analysis looks for is core's or the DSL's, so without core none is Streamlord's. A short helper the host
        // did not resolve is the file's own function where the text shows Kotlin surely calls that one.
        return { name, at ->
            !modules.core || modules.foreign(name, at) || (modules.htmlDsl == false && name in dslNames) ||
                (!modules.streamlord(name, at) && ownHelper(src, name, at))
        }
    }

    /** `payloadExpr = ` and the other options that take an expression, set: what [expressionOptions] looks for. */
    private val optionAssigned: Regex? =
        catalog.expressionOptions.keys
            .takeIf { it.isNotEmpty() }
            ?.let { regex("""\b(""" + it.joinToString("|") + """)\s*(\+?)=(?!=)\s*""") }

    /** Names of all DSL functions the analysis recognises in Kotlin source. */
    internal val callSiteNames: Set<String> get() = allSiteNames

    // A file's lexing takes some 31 bytes a character, so one only this long is kept between questions. Set lower by the
    // tests, to read a file past it without one of millions of characters.
    internal var lexCacheCap = 4 * 1024 * 1024

    @Volatile
    private var lastLex: Pair<String, KotlinLex>? = null

    /** The lexed form of a Kotlin file, cached for the last file seen; a very long file only while the whole of it is read. */
    @InternalStreamlordApi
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
            if (lastNested?.first === held.second) lastNested = null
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

    /**
     * The issues of a Kotlin file of which nothing more is known than its text, [source], its attributes read
     * under [prefix], `data-star-` where the page loads the aliased bundle.
     */
    public fun analyzeKotlin(
        source: String,
        prefix: String = CatalogNames.PREFIX,
    ): List<Issue> = analyzeKotlin(Source(source, SourceLanguage.KOTLIN, prefix))

    @InternalStreamlordApi
    public fun analyzeKotlin(source: Source): List<Issue> = analyzeKotlinSites(source).flatMap { it.issues }

    /** The issues of a Kotlin file grouped by the string or call they belong to. */
    @InternalStreamlordApi
    public fun analyzeKotlinSites(source: Source): List<SiteIssues> = holding(source.text) { kotlinSites(Reading(source, settle(source))) }

    /**
     * The values of the Kotlin file [source] the analysis asks the editor about through [Source.valueAnswer], in the order it
     * asks: an editor answers for each of these and for nothing else, by the very range it is asked by. The file is read as
     * [analyzeKotlinSites] reads it, and costs as much.
     */
    @InternalStreamlordApi
    public fun valueQuestions(source: Source): List<ValueQuestion> {
        val asked = LinkedHashMap<Pair<Int, Int>, ValueQuestion>()
        holding(source.text) { kotlinSites(Reading(source, settle(source), asked)) }
        return asked.values.toList()
    }

    /**
     * Every answer the analysis wants of the Kotlin file [source], gathered from an editor that answers through [answer]:
     * it is asked once about the values of [asked], what [valueQuestions] lists of [source], given where the editor has it
     * already. The answers are what [Source.valueAnswer] gives back, by the range each was asked by; an editor answers only
     * what it can.
     */
    @InternalStreamlordApi
    public fun answered(
        source: Source,
        asked: List<ValueQuestion> = valueQuestions(source),
        answer: (List<ValueQuestion>) -> Map<Pair<Int, Int>, ValueAnswer>,
    ): Map<Pair<Int, Int>, ValueAnswer> = if (asked.isEmpty()) emptyMap() else answer(asked)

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
        val lex = lex(src)
        val foreign = foreignCalls(opts)
        val page = pageNames(src, SourceLanguage.KOTLIN, opts.prefix, namesakes(opts), lex)
        val dsl = opts.modules.htmlDsl
        val eventCalls = EventCalls(src, lex.mask)
        // At a DSL call the DSL is there; an import from elsewhere may still take a helper's name.
        val siteHelpers by lazy(LazyThreadSafetyMode.NONE) { unshadowed(src, EXPRESSION_HELPERS) }

        // Where each script held in a `val` is written that has been read: it is told of once, however often it is sent.
        val held = HashSet<Int>()

        // Other libraries have an executeScript too, a browser's driver and a database's among them, and a host says nothing of a
        // call it cannot resolve. So the file imports the library, and the text goes by the receiver where no host resolves.
        val resolved = opts.modules.hosted

        // What the host resolved to Streamlord's is; one it could not resolve the file must import Streamlord for.
        fun sends(site: CallSite) =
            if (resolved) opts.modules.streamlord(site.name, site.nameStart) || eventCalls.named(site) else eventCalls.ours(site)

        fun officialSends(site: CallSite) =
            importsOfficialSdk(src) && (resolved || eventCalls.receiverType(site).let { it == null || it == OFFICIAL_STREAM })

        // A call the host resolves to the official SDK's is so whatever the file imports.
        fun official(site: CallSite) =
            opts.modules.official(site.nameStart) ||
                (opts.modules.officialSdk && (site.name == "patchElements" || officialSends(site)))

        for (site in findCallSites(src, allSiteNames, lex)) {
            // The official SDK's: the same client takes its script, whose values are judged here; its markup is not read.
            if (site.name in OFFICIAL_CALLS && official(site)) {
                val own = opts.modules.foreign(site.name, site.nameStart) || callsFileFunction(src, site.name, site.nameStart)
                val issues =
                    when {
                        own -> emptyList()
                        site.name == "patchElements" -> emptyList()
                        else -> scriptValues(site, opts, src, lex, true, held)
                    }
                if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
                continue
            }
            // Somebody else's call: its strings are judged as any string handed to an unknown function.
            if (foreign(site.name, site.nameStart)) continue
            val issues = ArrayList<Issue>()
            // An expression handed over whole, `dataText(userName)`, which no literal is.
            catalog.expressionCallSites[site.name]?.let { issues += valueAsExpressionIssues(site, it, src, lex, opts) }
            catalog.expressionCallSites[site.name]?.let { issues += checkExpressionSite(site, it, src, lex, page, opts, siteHelpers) }
            if (site.name in catalog.scriptCallSites &&
                sends(site)
            ) {
                issues += scriptValues(site, opts, src, lex, opts.modules.officialSdk, held)
            }
            // An answer sends its script as it is, and the client sets it as the element's text: only a stream escapes a script end.
            val answer = catalog.eventCalls[site.name]?.response == true
            if (!answer) catalog.scriptCallSites[site.name]?.let { issues += checkScriptSite(site, it) }
            catalog.htmlCallSites[site.name]?.let { issues += checkPatchSite(site, it, opts, src, lex, eventCalls, page) }
            val event = site.name in eventCallNames && site.name !in htmlSiteNames
            if (event) issues += eventArgumentIssues(site, null, eventCalls, opts.prefix, page)
            issues += checkKeyCaseSite(site, src, lex, opts)
            issues += modifierLambdaIssues(site, src, lex)
            if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
        }
        // The calls whose arguments core alone judges, those the loop above has not read.
        for (site in findCallSites(src, eventOnlyNames, lex)) {
            if (foreign(site.name, site.nameStart)) continue
            val issues = eventArgumentIssues(site, null, eventCalls, opts.prefix, page)
            if (issues.isNotEmpty()) out += SiteIssues(site, null, issues)
        }
        for (place in opts.source.expressions ?: (opts.marks.places + givenToMarked(src, lex, opts.marks)).distinct()) {
            val issues = markedPlaceIssues(place, opts, src, lex, page, siteHelpers)
            if (issues.isNotEmpty()) out += SiteIssues(null, null, issues)
        }
        out += indicatorOrderIssues(src, lex, foreign)
        out += dslElementIssues(src, lex, foreign)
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
        for (m in attributesForm(opts.prefix).index.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            val value = attributesIndexValue(src, m, lex)
            val issues =
                checkAttributesIndex(m.groupValues[1], m.range.first + m.value.indexOf('"') + 1, value, opts, src, page, helpers) +
                    if (value == null) assignedToAttribute(m, opts, src, lex, page, siteHelpers) else emptyList()
            if (issues.isNotEmpty()) out += SiteIssues(null, value, issues)
        }
        for (given in attributesGiven(src, lex)) {
            val issues = attributeGivenIssues(given, opts, src, lex, page, helpers, siteHelpers)
            if (issues.isNotEmpty()) out += SiteIssues(null, null, issues)
        }
        for (assigned in assignedOptions(src, lex)) {
            assigned.place?.let { place ->
                val issues = markedPlaceIssues(place, opts, src, lex, page, siteHelpers)
                if (issues.isNotEmpty()) out += SiteIssues(null, null, issues)
            }
            val o = assigned.literal ?: continue
            if (foreign(o.name, o.nameStart)) continue
            // FetchOptions writes each expression option in parentheses.
            val issues = expressionIssues(o.value, src, opts, page, siteHelpers, "the expression of ${o.name}", null, null, o.name)
            if (issues.isNotEmpty()) out += SiteIssues(null, o.value, issues)
        }

        val ignored = dslIgnored(src, lex, namesakes(opts), opts.prefix)
        // The attribute that ignores the element is no part of what it ignores: `attributes["data-ignore"] = "true"` is told of.
        val ignoring =
            attributesForm(opts.prefix)
                .index
                .findAll(src)
                .filter { m ->
                    lex.mask[m.range.first] &&
                        catalog.parseAttributeName(m.groupValues[1].asciiLowercase(), opts.prefix)?.spec?.name == "ignore"
                }.map { m -> m.range.first until (attributesIndexValue(src, m, lex)?.end ?: (m.range.last + 1)) }
                .toList()
        // A value a marked map and an option both hold is told of once.
        val told = HashSet<Triple<Int, Int, IssueCode>>()
        return out.mapNotNull { s ->
            val kept =
                s.issues.filter {
                    (!ignored(it.start) || ownIssue(it) || ignoring.any { r -> it.start in r }) &&
                        (it.code !in TOLD_ONCE || told.add(Triple(it.start, it.end, it.code)))
                }
            if (kept.size == s.issues.size) s else s.copy(issues = kept).takeIf { kept.isNotEmpty() }
        }
    }

    /**
     * What Kotlin and Streamlord do with a call or a string, which `dataIgnore` does not change: a
     * template Kotlin writes into the text, and what the DSL refuses as the page renders.
     */
    private fun ownIssue(issue: Issue): Boolean = issue.code in KOTLIN_OWN || STREAMLORD_REFUSES.containsMatchIn(issue.message)

    /**
     * The arguments of a call that takes markup, by [spec]: a mode that needs a selector given none, and the event's own
     * arguments. The markup is not read as HTML: a string handed to the call is the
     * caller's to get right, and markup a DSL block writes is checked as it renders.
     */
    private fun checkPatchSite(
        site: CallSite,
        spec: CallSiteSpec,
        opts: Reading,
        src: String,
        lex: KotlinLex,
        eventCalls: EventCalls,
        page: PageNames,
    ): List<Issue> {
        val s = markupString(site, spec, src, lex)
        if (s == null && !site.trailingLambda) return emptyList()
        if (s != null && s.unterminated) return emptyList()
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
                ?.let { if (it == "default") "outer" else it }
                ?.takeIf { it in catalog.patchModes }
        val issues = ArrayList<Issue>()
        val modeKnown = if (modeArg == null) ElementPatchMode.DEFAULT else mode?.let { ElementPatchMode.fromWire(it) }
        // A mode without a selector is judged on a receiver of any name, as it always was.
        val unselected = modeArg != null && selector == null && eventCalls.named(site)
        val needsSelector = modeKnown?.takeIf { unselected }?.let { modeWithoutSelector(site, eventCalls, it) }
        if (modeArg != null && needsSelector != null) {
            issues +=
                Issue(
                    start = site.nameStart,
                    end = site.openParen,
                    // No fix: only the author knows the element, and an empty selector is refused too.
                    message = "$needsSelector Name the element on the page to patch, as in selector = \"#feed\".",
                    severity = Severity.ERROR,
                    code = IssueCode.MODE_NEEDS_SELECTOR,
                )
        }
        issues += eventArgumentIssues(site, selectorArg, eventCalls, opts.prefix, page)
        if (s != null && modeKnown != null && eventCalls.ours(site)) {
            blankElementsIssue(site, eventCalls, s, modeKnown, selectorArg)?.let { issues += it }
        }
        return issues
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
        if (sites.none { it.name != "dataIndicator" } || sites.none { it.name == "dataIndicator" }) return emptyList()

        val blocks = Innermost(lex.blocks(src)) { it }

        fun blockOf(at: Int) = blocks.around(at)

        fun sendsAtOnce(init: CallSite): Boolean {
            if (init.trailingLambda) return false
            val arg = init.positional.firstOrNull() ?: init.named("expression") ?: return false
            val s = arg.string
            if (s !=
                null
            ) {
                return !s.unterminated && s.interpolations.isEmpty() &&
                    markup.sendsAtOnce(s.text)
            }
            return backendHelper.matchAt(arg.text, 0) != null
        }
        val sending = sites.filter { it.name != "dataIndicator" && sendsAtOnce(it) }.map { blockOf(it.nameStart) to it }
        val inits = sending.filter { it.second.name == "dataInit" }.groupBy { it.first }
        val indicators = sites.filter { it.name == "dataIndicator" }.reversed().associateBy { blockOf(it.nameStart) }
        val loops =
            sending.filter { it.second.name == "dataEffect" }.mapNotNull { (block, effect) ->
                val ind = block?.let(indicators::get) ?: return@mapNotNull null
                val message = indicatorLoopMessage("dataEffect", "dataIndicator", "dataInit", ind.nameStart < effect.nameStart)
                val end = effect.nameStart + effect.name.length
                SiteIssues(effect, null, listOf(Issue(effect.nameStart, end, message, Severity.WARNING, IssueCode.INDICATOR_LOOP)))
            }
        return loops +
            sites
                .filter { it.name == "dataIndicator" }
                .mapNotNull { ind ->
                    val block = blockOf(ind.nameStart) ?: return@mapNotNull null
                    val init =
                        inits[block]?.firstOrNull { it.second.nameStart < ind.nameStart }
                            ?: return@mapNotNull null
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
                                listOfNotNull(callFirst(src, lex, ind, init.second)),
                            ),
                        ),
                    )
                }
    }

    /**
     * The fix that moves the call [site] before the call [before] of the same block. Only where both are
     * statements of their own and the call is handed literals alone, so that nothing between the two can matter to it.
     */
    private fun callFirst(
        src: String,
        lex: KotlinLex,
        site: CallSite,
        before: CallSite,
    ): Fix? {
        if (site.trailingLambda ||
            site.args.any { a -> a.string?.let { it.unterminated || it.interpolations.isNotEmpty() } != false }
        ) {
            return null
        }
        if (statementStart(src, lex, site) == null || statementStart(src, lex, before) == null) return null
        val call = src.substring(site.nameStart, site.closeParen + 1)
        val line = src.lastIndexOf('\n', site.nameStart - 1)
        val after = src.indexOfNonBlank(site.closeParen + 1)
        val prior = src.substring(0, site.nameStart).trimEnd(' ', '\t').length - 1
        val cut =
            when {
                prior == line && src.getOrNull(after) == '\n' -> Edit(line, after, "")
                src[prior] == ';' && (src.getOrNull(after) ?: '\n') in ";}\n" -> Edit(prior, site.closeParen + 1, "")
                else -> return null
            }
        val indent = src.substring(src.lastIndexOf('\n', before.nameStart - 1) + 1, before.nameStart)
        val written = if (indent.isBlank()) "$call\n$indent" else "$call; "
        return Fix("Call ${site.name} first", before.nameStart, before.nameStart, written, listOf(cut))
    }

    private fun String.indexOfNonBlank(from: Int): Int {
        var i = from
        while (i < length && (this[i] == ' ' || this[i] == '\t')) i++
        return i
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
    internal fun attributesIndexes(
        src: String,
        prefix: String,
    ): List<AttributesIndex> {
        lastIndexes?.takeIf { it.first.first == src && it.first.second == prefix }?.let { return it.second }
        return readAttributesIndexes(src, prefix).also { lastIndexes = (src to prefix) to it }
    }

    // Completion and hover ask for the same file's several times in one question.
    @Volatile
    private var lastIndexes: Pair<Pair<String, String>, List<AttributesIndex>>? = null

    private fun readAttributesIndexes(
        src: String,
        prefix: String,
    ): List<AttributesIndex> {
        val lex = lex(src)
        val out = ArrayList<AttributesIndex>()
        val form = attributesForm(prefix)
        for (m in form.key.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            val nameStart = m.range.first + m.value.indexOf('"') + 1
            // While the assignment is still being typed the key stands alone, with no value.
            val assigned =
                form.index.matchAt(src, m.range.first) ?: run {
                    out += AttributesIndex(m.groupValues[1], nameStart, null, false)
                    continue
                }
            val value = lex.stringAt(assigned.range.last + 2)?.takeIf { it.start == assigned.range.last + 1 }
            val whole = attributesIndexValue(src, assigned, lex)
            // A chain is the value as a whole, so completion and colouring read it from its first literal.
            out += AttributesIndex(m.groupValues[1], nameStart, whole ?: value, whole != null)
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
    ): List<ExpressionOption> = assignedOptions(src, lex).mapNotNull { it.literal }

    /** Each value an option of FetchOptions that takes an expression is set to in [src]: a literal, or a value of another kind. */
    private fun assignedOptions(
        src: String,
        lex: KotlinLex,
    ): List<AssignedOption> {
        val assigned = optionAssigned ?: return emptyList()
        val out = ArrayList<AssignedOption>()
        val maps by lazy(LazyThreadSafetyMode.NONE) { ExpressionMaps(src) }
        val lambdas by lazy(LazyThreadSafetyMode.NONE) { optionLambdas(src, lex) }
        for (m in assigned.findAll(src)) {
            val at = m.range.first
            if (!lex.mask[at] || DECLARED_BEFORE.containsMatchIn(src.substring(maxOf(0, at - 16), at))) continue
            // Set in the lambda of a backend action's options, and on nothing else: `form.payloadExpr` is another's, `this.payloadExpr` is not.
            if (src.getOrNull(codeBefore(src, lex.mask, at)) == '.' &&
                !ON_THIS_BEFORE.containsMatchIn(src.substring(maxOf(0, at - 16), at))
            ) {
                continue
            }
            if (lambdas.none { at in it }) continue
            val name = m.groupValues[1]
            val after = m.range.last + 1
            if ("map" !in catalog.expressionOptions.getValue(name)) {
                // What is added to an option is no expression alone.
                if (m.groupValues[2].isNotEmpty()) continue
                val value = lex.stringAt(after + 1)?.takeIf { it.start == after }
                val whole =
                    value?.takeIf { it.unterminated || STATEMENT_END.matchesAt(src, it.end) } ?: value?.let { wholeChain(src, it, lex) }
                out +=
                    if (whole != null) {
                        AssignedOption(ExpressionOption(name, at, whole), null)
                    } else {
                        AssignedOption(null, fileFacts(src).reader.value(after, name).firstOrNull() ?: continue)
                    }
                continue
            }
            val map = fileFacts(src).reader.value(after, name).firstOrNull() ?: continue
            for (value in maps.values(map.start, map.end, name, self = name) ?: listOf(map)) {
                val literal = lex.stringAt(value.start + 1)?.takeIf { it.start == value.start && it.end == value.end }
                out += if (literal != null) AssignedOption(ExpressionOption(name, at, literal), null) else AssignedOption(null, value)
            }
        }
        for (site in findCallSites(src, FILTER_CALL, lex)) {
            for ((index, name) in FILTER_EXPRESSIONS) {
                val arg = site.selectArg(index, name)?.takeUnless { it.text.trim() == "null" } ?: continue
                val value = arg.string
                out +=
                    if (value != null) {
                        AssignedOption(ExpressionOption(name, site.nameStart, value), null)
                    } else {
                        AssignedOption(null, ExpressionPlace(arg.start, arg.end, name))
                    }
            }
        }
        // A map held in a `val` is told of once, however many options it is given to.
        return out.distinctBy { it.literal?.value?.start ?: it.place?.start }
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
        // Options a library names: `fun FetchOptions.auth(token: String) { }`, and a lambda held as `FetchOptions.() -> Unit`.
        for (m in OPTIONS_BLOCK.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            var open = m.range.last
            if (src[open] == '(') {
                val close = matching(src, lex.mask, open).takeIf { it >= 0 } ?: continue
                open = BLOCK_AFTER.matchAt(src, close + 1)?.range?.last ?: continue
            }
            out += open..matching(src, lex.mask, open, alone = true).let { if (it < 0) src.length - 1 else it }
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

    /** The DSL's backend helpers, `get` and `getExpr` and the rest, which take a lambda of FetchOptions. */
    private val backendHelpers: Set<String> =
        catalog.actions
            .filter { it.kind == "backend" && it.kotlin.isNotEmpty() }
            .map { it.kotlin }
            .toSet() +
            catalog.expressionCallSites.filterValues { spec -> catalog.actions.any { it.name == spec.action && it.kind == "backend" } }.keys

    /**
     * The string assigned in an `attributes["..."] =` match, when it is the whole value: a literal, or a `+` chain that starts with
     * one, `"a && " + "b"`, read as the one string Kotlin makes of it.
     */
    private fun attributesIndexValue(
        src: String,
        m: MatchResult,
        lex: KotlinLex,
    ): KotlinString? {
        val s = lex.stringAt(m.range.last + 2)?.takeIf { it.start == m.range.last + 1 && !it.unterminated } ?: return null
        if (STATEMENT_END.matchesAt(src, s.end)) return s
        return wholeChain(src, s, lex)
    }

    /** The `+` chain that starts with [first] when it is the whole of what is assigned: nothing of an expression after it. */
    private fun wholeChain(
        src: String,
        first: KotlinString,
        lex: KotlinLex,
    ): KotlinString? =
        chainFrom(src, first, lex.mask)?.takeIf {
            it.end > first.end && it.literals.none { l -> l.unterminated } && STATEMENT_END.matchesAt(src, it.end)
        }

    /** What [src] says of its page. A signal it declares with a hyphen, `data-signals:my-value__case.kebab`, is there as the client stores it. */
    private fun pageNames(
        src: String,
        language: SourceLanguage,
        prefix: String,
        foreign: (String, Int) -> Boolean = { _, _ -> false },
        lex: KotlinLex? = null,
        engine: TemplateEngine? = null,
    ): PageNames = PageNames(collectSignalDefinitions(src, language, foreign, lex, prefix, engine), src, language == SourceLanguage.KOTLIN)

    /** Whether the attribute [name] runs what it is given. `data-signals` takes JSON, which the text does not tell from an expression. */
    private fun runsValue(
        name: String,
        opts: Reading,
    ): Boolean =
        catalog.parseAttributeName(name.asciiLowercase(), opts.prefix)?.spec.let {
            it?.valueKind == ValueKind.EXPRESSION &&
                it.name != "signals"
        }

    /** `attributes.put("data-on:click", onClick)` and the other ways of [attributesGiven], judged as an assignment to `attributes[...]` is. */
    private fun attributeGivenIssues(
        given: AttributeGiven,
        opts: Reading,
        src: String,
        lex: KotlinLex,
        page: PageNames,
        helpers: Set<String>,
        siteHelpers: Set<String>,
    ): List<Issue> {
        if (!given.name.startsWith(opts.prefix) && !given.name.startsWith(CatalogNames.PREFIX)) return emptyList()
        val place = ExpressionPlace(given.value.start, given.value.end, given.name)
        if (given.nameStart <
            0
        ) {
            return if (runsValue(given.name, opts)) markedPlaceIssues(place, opts, src, lex, page, siteHelpers) else emptyList()
        }
        val arg = Arg(place.start, place.end, null, src.substring(place.start, place.end), null)
        val value = lex.stringAt(arg.start + 1)?.takeIf { it.start == arg.start && it.end == arg.end } ?: joinedArg(src, arg, lex)
        // A string still being typed runs to the end of its line.
        if (value?.unterminated == true || value?.literals?.any { it.unterminated } == true ||
            lex.stringAt(arg.end)?.unterminated == true
        ) {
            return checkAttributesIndex(given.name, given.nameStart, null, opts, src, page, helpers)
        }
        return checkAttributesIndex(given.name, given.nameStart, value, opts, src, page, helpers) +
            if (value == null && runsValue(given.name, opts)) markedPlaceIssues(place, opts, src, lex, page, siteHelpers) else emptyList()
    }

    /** `attributes["data-on:click"] = onClick`: a value that is no literal, judged as one handed to the DSL's own call is. */
    private fun assignedToAttribute(
        m: MatchResult,
        opts: Reading,
        src: String,
        lex: KotlinLex,
        page: PageNames,
        helpers: Set<String>,
    ): List<Issue> {
        val name = m.groupValues[1]
        if (!runsValue(name, opts)) return emptyList()
        // `attributes["data-show"] == null` compares.
        if (src.getOrNull(m.range.last + 1) == '=') return emptyList()
        val place = fileFacts(src).reader.value(m.range.last + 1, name).firstOrNull() ?: return emptyList()
        return markedPlaceIssues(place, opts, src, lex, page, helpers)
    }

    /**
     * `attributes["data-on:click"] = "$count++"` judged as the attribute it writes: the name as in
     * markup, the value as the expression a DSL call takes, with Kotlin's interpolation trap. A
     * value that is not a literal is taken for a template, so only the name is judged.
     */
    private fun checkAttributesIndex(
        name: String,
        nameStart: Int,
        value: KotlinString?,
        opts: Reading,
        src: String,
        page: PageNames,
        helpers: Set<String>,
    ): List<Issue> {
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
        if (value != null && kind == ValueKind.SIGNAL) issues += signalNameTemplates(value, src, opts, name, dsl = false)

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
        for (i in markup.validateAttributes(tag, opts.prefix, null, page, kotlin = true, prefixSetting = opts.prefixSetting)) {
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
            issues +=
                i.copy(start = r.first, end = r.last + 1, message = if (value == null) i.message else saidInKotlin(i, value), fixes = fixes)
        }
        return issues
    }

    /**
     * Whether the value of [ip], whose [fact] the reading made, is a number or a boolean, which names no signal: by its fact,
     * by the type the host answers, or by the literal a declaration of this file sets it to, `const val LIMIT = 3`, whose
     * fact is a constant's.
     */
    private fun namesNoSignal(
        src: String,
        opts: Reading,
        ip: Interpolation,
        fact: ValueFact?,
    ): Boolean {
        if (fact.scalar()) return true
        if (opts.answer(ip.start, ip.end)?.type?.let(::scalarType) == true) return true
        val declared = declarationOf(src, ip.text, ip.start) ?: return false
        return declared.literal != null || declared.type?.let { ValueFact.ofTypeName(it) }.scalar()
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
        dsl: Boolean,
    ): List<Issue> {
        val out = ArrayList<Issue>()
        for (ip in s.interpolations) {
            // A literal that is `$name` alone is the trap whatever the val holds, `val query = "q"`, `dataBind("$query")`, and
            // a number or a boolean alone names no signal at all; only a `const val` of text is a name written so on purpose.
            // A `$name` a part of the path starts with, `"$user.loading"` or `"form.$NAME"`, is the trap unless its value
            // writes itself or, after a part written out, Kotlin has one of that name. A value after a
            // part's first letters, `"row$i"`, is part of it on purpose, and judged as any value written into the path.
            val fact = factOf(s, src, opts, ip).plain()
            val leading =
                ip.kind == InterpolationKind.SIMPLE && ip.dollars == 1 && (ip.start == s.contentStart || src[ip.start - 1] == '.')
            val alone =
                leading && ip.end == s.contentEnd && s.literals.isEmpty() &&
                    (namesNoSignal(src, opts, ip, fact) || !constantAt(src, ip.text, ip.start, opts.constants))
            if (!alone && fact.writesItself()) continue
            if (leading) {
                // The literal without the dollar, as written: what the fix writes and the message shows.
                val written = src.substring(s.contentStart, ip.start) + src.substring(ip.start + 1, s.contentEnd)
                if (ip.start > s.contentStart && (fact != null || declarationOf(src, ip.text, ip.start) != null)) {
                    // After a part written out, a value Kotlin has chooses the signal on purpose: `dataBind("form.$field")`.
                    if (!dsl) out += signalPathIssue(ip, attribute, hintOrWarning(src, opts, ip, fact))
                    continue
                }
                out +=
                    Issue(
                        start = ip.start,
                        end = ip.end,
                        message =
                            "Kotlin fills in \$${ip.text} here, and $attribute takes a signal name, not an expression. Write $written.",
                        severity = Severity.ERROR,
                        code = IssueCode.KOTLIN_INTERPOLATION,
                        fixes = listOf(Fix("Write $written", s.contentStart, s.contentEnd, written, certain = true)),
                    )
                continue
            }
            // The DSL refuses a name that is none as the page renders.
            if (!dsl) out += signalPathIssue(ip, attribute, hintOrWarning(src, opts, ip, fact))
        }
        return out
    }

    /** A Kotlin value in the name of a signal [attribute] takes: it picks the signal, with [risk] where the text is not the code's own. */
    private fun signalPathIssue(
        ip: Interpolation,
        attribute: String,
        severity: Severity,
        risk: String = "text from outside could name any signal on the page.",
    ) = Issue(
        ip.start,
        ip.end,
        "${valueShown(ip)} becomes part of the signal's name in $attribute. Use only names your own code chooses: $risk",
        severity,
        IssueCode.UNSAFE_INTERPOLATION,
    )

    /** The one of [outermost] calls that holds [s] between its parentheses. */
    private fun around(
        outermost: List<CallSite>,
        s: KotlinString,
    ): CallSite? {
        val before = outermost.binarySearch { if (it.openParen < s.start) -1 else 1 }.let { -it - 2 }
        return outermost.getOrNull(before)?.takeIf { s.end <= it.closeParen + 1 }
    }

    /**
     * The string handed to a call site that takes markup or a script, by [spec], or null when the markup is a
     * trailing lambda: in the kotlinx.html form, `patchElements(selector, mode, ...) { li { } }`, the first string
     * is the selector. With [src], a `+` chain is the string too.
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

    /** The strings of a call's expressions, as [CallSite.expressionStrings] reads them, with a `+` chain where the expression is one. */
    internal fun joinedExpressionStrings(
        site: CallSite,
        spec: CallSiteSpec,
        src: String,
        lex: KotlinLex,
    ): List<KotlinString> {
        val strings = site.expressionStrings(spec)
        if (site.selectString(spec) != null) return strings
        return listOfNotNull(chainArg(site, spec, src, lex)) + strings
    }

    /** The argument a call site takes its string from, when it is a `+` chain that starts with a literal: `patchElements("<p>" + name + "</p>")`. */
    private fun chainArg(
        site: CallSite,
        spec: CallSiteSpec,
        src: String,
        lex: KotlinLex,
    ): KotlinString? = site.selectArg(spec.arg, spec.named)?.let { argString(it, src, lex) }

    /** The string [arg] is: one literal, with a trim call after it or not, or a `+` chain that starts with one. */
    private fun argString(
        arg: Arg,
        src: String,
        lex: KotlinLex,
    ): KotlinString? {
        arg.string?.let { return it }
        // The strings come in the order of the file, so the one the argument starts with is looked up, not searched for.
        val first = lex.strings.getOrNull(lex.strings.binarySearchBy(arg.start) { it.start }) ?: return null
        // A comment after the chain is no part of it: the argument may end in one, `"@post('/order'" // the order`.
        return chainFrom(src, first, lex.mask)?.takeIf { skipTrivia(src, it.end, arg.end) == arg.end }
    }

    /**
     * Analyse an HTML document (a template): attributes and expressions only, no id or completeness rules, the
     * attributes read under [prefix] as in [analyzeKotlin].
     */
    public fun analyzeHtml(
        source: String,
        prefix: String = CatalogNames.PREFIX,
    ): List<Issue> = analyzeHtml(Source(source, SourceLanguage.HTML, prefix))

    /** As [analyzeHtml], for markup the host knows more of: its prefix, and how it names the prefix setting. */
    @InternalStreamlordApi
    public fun analyzeHtml(source: Source): List<Issue> =
        analyzeHtml(
            source.text,
            Reading(source, settle(source)),
            pageNames(source.text, SourceLanguage.HTML, source.prefix, engine = source.engine),
        )

    internal fun analyzeHtml(
        src: String,
        opts: Reading,
        page: PageNames,
        templates: Boolean = true,
    ): List<Issue> {
        val issues = ArrayList<Issue>()
        val walk = walked(src, templates, opts.source.engine)
        val tags = walk.tokens.tags
        val parents = walk.parents
        val applied = appliedTags(tags, opts.prefix, walk.elements, walk.dropped)
        val inBraces = markup.signalsInBraces(src, tags, opts.prefix, opts.source.engine)
        for (tag in applied) {
            issues +=
                markup.validateAttributes(
                    tag,
                    opts.prefix,
                    src.substring(tag.start, tag.end),
                    page,
                    prefixSetting = opts.prefixSetting,
                    movable = templates,
                    engine = opts.source.engine,
                    inBraces = inBraces,
                )
        }
        issues += markup.documentIssues(src, tags, applied, parents, opts.prefix, movable = templates, patchEnd = walk.patchEnd)
        return issues
    }

    /**
     * Every signal the Datastar expressions of a file read. In markup, those of its attributes; in
     * Kotlin, those in the expression handed to a DSL call, in the name handed to a helper such as
     * `signal("count")`, and in the value of an attribute the DSL writes. Markup written in a string is
     * no DSL's and is not searched. A Kotlin template (`$count` in a plain literal) is not a signal and is left out; the
     * interpolation check speaks for it.
     */
    @InternalStreamlordApi
    public fun signalReferences(source: Source): List<SignalReference> {
        val src = source.text
        if (source.language == SourceLanguage.SETTINGS) return emptyList()
        if (source.language != SourceLanguage.KOTLIN) return markupSignalReferences(src, catalog, source.prefix, engine = source.engine)
        val out = ArrayList<SignalReference>()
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
        for (site in findCallSites(src, allSiteNames, lex)) {
            if (foreign(site.name, site.nameStart)) continue
            catalog.expressionCallSites[site.name]?.let { spec ->
                if (!site.givesExpression(spec)) return@let
                for (s in joinedExpressionStrings(
                    site,
                    spec,
                    src,
                    lex,
                )) {
                    if (!s.unterminated) add(s, expressionSignalReferences(s.text), site)
                }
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
        for (m in attributesForm(opts.prefix).index.findAll(src)) {
            if (!lex.mask[m.range.first]) continue
            val s = attributesIndexValue(src, m, lex) ?: continue
            if (catalog.parseAttributeName(m.groupValues[1].asciiLowercase(), opts.prefix)?.spec?.valueKind == ValueKind.EXPRESSION) {
                add(s, expressionSignalReferences(s.text), null)
            }
        }
        for (given in attributesGiven(src, lex)) {
            val s = lex.stringAt(given.value.start + 1)?.takeIf { it.start == given.value.start && it.end == given.value.end } ?: continue
            if (!s.unterminated && runsValue(given.name, opts)) add(s, expressionSignalReferences(s.text), null)
        }
        for (o in expressionOptions(src, lex)) {
            if (foreign(o.name, o.nameStart)) continue
            if (!o.value.unterminated) add(o.value, expressionSignalReferences(o.value.text), null)
        }
        val ignored = dslIgnored(src, lex, namesakes(opts), opts.prefix)
        return out.filter { !ignored(it.start) }
    }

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
            i.copy(start = r.first, end = r.last + 1, message = saidInKotlin(i, s), fixes = fixes)
        }

    /** The message of [issue] with the `$` of the signal it tells the author to write as [s] has to write it. */
    private fun saidInKotlin(
        issue: Issue,
        s: KotlinString,
    ): String =
        when {
            (issue.code != IssueCode.BARE_NAME && issue.code != IssueCode.OBJECT_EXPECTED) || s.dollars > 1 -> issue.message
            s.raw -> issue.message.replace("$", "\${'$'}")
            else -> issue.message.replace("$", "\\$")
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
        page: PageNames,
        opts: Reading,
        helpers: Set<String>,
    ): List<Issue> {
        if (!site.givesExpression(spec)) return emptyList()
        val attribute = catalog.attributesByKotlin[site.name]
        val named = attribute?.let { opts.prefix + it.name } ?: "the expression of ${site.name}"
        val strings = listOfNotNull(expressionString(site, spec, src, lex)) + site.moreStrings(spec)
        val oneValue = site.name.takeIf { spec.oneValue }
        // dataAttr("viewBox", expression = "...") has its key all the same.
        val objectForm = !site.keyed && site.args.size == 1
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
                expressionIssues(s, src, opts, page, helpers, named, attribute, dslEvent(site), oneValue, objectForm)
                    .filterNot {
                        site.name == "dataComputed" &&
                            it.readsItself(src, (site.named("name") ?: site.positional.firstOrNull())?.string?.text)
                    }
            }
        }
    }

    /** The issues of [place], an expression by a `@DatastarExpression`: a literal as one handed to the DSL, and any other value as one. */
    private fun markedPlaceIssues(
        place: ExpressionPlace,
        opts: Reading,
        src: String,
        lex: KotlinLex,
        page: PageNames,
        helpers: Set<String>,
    ): List<Issue> {
        val named = "the expression of ${place.of}"
        val start = skipTrivia(src, place.start, place.end)
        val arg = uncommented(src, Arg(start, place.end, null, src.substring(start, place.end), null))
        val s = lex.stringAt(arg.start + 1)?.takeIf { it.start == arg.start && it.end == arg.end } ?: joinedArg(src, arg, lex)
        // A marked map holds expressions, where it can be given no more after it is made.
        if (s == null && !HOLDS_MORE.containsMatchIn(arg.text)) {
            ExpressionMaps(src).values(arg.start, arg.end, place.of)?.let { all ->
                return all.flatMap { markedPlaceIssues(it, opts, src, lex, page, helpers) }
            }
        }
        if (s == null) return listOfNotNull(valueAsExpressionIssue(arg, named, src, opts))
        // An optional expression is `""` where there is none.
        if (s.text.isBlank()) return emptyList()
        // The object of a `data-class` is no expression of its own where nothing says which attribute it is for.
        if (s.text.trimStart().startsWith("{")) return expressionTemplates(s, src, opts, named, helpers)
        return expressionIssues(s, src, opts, page, helpers, named, null, null)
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
        val backend = catalog.actions.any { it.kind == "backend" && it.name == catalog.expressionCallSites[function]?.action }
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
        page: PageNames,
        helpers: Set<String>,
        named: String,
        attribute: AttributeSpec?,
        event: String?,
        oneValue: String? = null,
        objectForm: Boolean = false,
    ): List<Issue> {
        if (s.unterminated) return emptyList()
        // An import from elsewhere, Hamcrest's not, takes a helper's name here too.
        val issues = ArrayList(expressionTemplates(s, src, opts, named, helpers))
        oneValue?.let { commaOperatorIssue(s, it) }?.let { issues += it }
        val judged =
            expressions.validate(
                s.text,
                page = page,
                attribute = attribute,
                event = event,
                prefix = opts.prefix,
                objectForm = objectForm && attribute?.keyed == true,
            )
        val beside = if (attribute?.name in TEXT_ATTRIBUTES) textBesideJs(s, src) else null
        if (beside != null) return issues + beside
        val simple = s.interpolations.filter { it.kind == InterpolationKind.SIMPLE }.mapTo(HashSet()) { it.decodedStart }
        val dollars = if (attribute?.keyed == true) dollarKeys(s.text, judged) else emptyList()
        issues += mapIssues(s, src, dollars.ifEmpty { aroundPlaceholders(s.text, judged) { it in simple } })
        return issues
    }

    /**
     * The templates of a literal Datastar runs as an expression, and the values joined to it with
     * `+`. `$name` where a signal could stand is the trap. Any other template, `${expr}`, one inside
     * a JavaScript string (`@post('/x/$id')`, where Datastar leaves a `$` alone, engine.ts:546 in
     * 1.0.5), or one in a `$$` literal, writes the Kotlin value into code Datastar runs: a `'` in text
     * from outside ends the string and the rest runs. A number or a boolean is safe there.
     */
    private fun expressionTemplates(
        s: KotlinString,
        src: String,
        opts: Reading,
        attribute: String,
        helpers: Set<String>? = null,
    ): List<Issue> {
        val regions = jsRegions(s.text)
        val named = attribute.substringAfter(opts.prefix).substringBefore(':')
        val declares = named == "signals"
        // `dataText("$count")` that reads no signal shows a number that never changes, which nobody writes data-text for.
        val showsNothing = named in TEXT_ATTRIBUTES && !s.writesSignals
        val facts = HashMap<Int, ValueFact?>()

        fun fact(ip: Interpolation) = facts.getOrPut(ip.start) { factOf(s, src, opts, ip).plain() }
        val own = { ip: Interpolation ->
            when {
                ip.text != "it" && opts.fact(ip.start, ip.end) == null && declarationOf(src, ip.text, ip.start) == null -> null
                fact(ip).isString() || fact(ip).isConstant() -> "js(${ip.text})"
                else -> "${ip.text}.toString()"
            }
        }
        val request by lazy(LazyThreadSafetyMode.NONE) { requestCall(s, src).takeIf { s.interpolations.size <= MOST_ESCAPED } }
        val trapOf =
            traps(s, src, helpers, own) {
                swallowed(
                    s,
                    it,
                    regions,
                    fact(it),
                    declares,
                    namesSignal(s, src, it) || heldExpression(src, opts, it.text, it.start) != null ||
                        markedValue(src, opts, it.text, it.start, opts.parts(it.start, it.end)),
                ) {
                    !showsNothing && own(it) != null && it.text !in fileFacts(src).signals(opts.prefix)
                }
            }
        val dsl = helpers != null && "signal" in helpers
        val out = ArrayList<Issue>()
        var past = -1
        val values by lazy(LazyThreadSafetyMode.NONE) { s.interpolations.associateBy { it.decodedStart } }
        for (ip in s.interpolations) {
            // Told of with the template before it, whose signal it ends the name of.
            if (ip.start < past) continue
            val trap = trapOf(ip)
            if (trap != null) {
                val whole = if (dsl && own(ip) == null) signalOfTwo(s, src, ip, values) { own(it) != null } else null
                past = whole?.end ?: past
                out += whole ?: trap
                continue
            }
            val region = regions.getOrElse(ip.decodedStart) { Region.CODE }
            if (region == Region.CODE) assignedAfterOperator(s, src, opts, ip)?.let { out += it }
            // Kotlin writes the digits of an unsigned number, and `null` of a number or a boolean that may be null (#497).
            if (fact(ip).writesItself() || fact(ip) == ValueFact.NULLABLE) continue
            // js, set and the backend helpers write a string of their own, which only quotes around it would open.
            if (region == Region.CODE && ownTemplate(src, opts, ip, s.start)) continue
            // A date's text ends no string.
            if (region == Region.STRING && fact(ip) == ValueFact.FIXED_FORM) continue
            val severity = hintOrWarning(src, opts, ip, fact(ip))
            out +=
                if (namesSignal(s, src, ip)) {
                    signalPathIssue(ip, attribute, severity, "text from outside could run as code.")
                } else {
                    val issue =
                        datastarIssue(ip, attribute, severity, if (dsl) escapedWith(s, src, ip, request, region, fact(ip)) else null)
                    // Inside JavaScript's quotes it is text, an expression or not.
                    if (dsl && region == Region.CODE) {
                        issue.copy(
                            message = "${issue.message} ${if (onReceiver(src, ip)) MARK_RECEIVER else MARK_YOUR_OWN}",
                            fixes = issue.fixes + listOfNotNull(markFix(src, ip.text.trim(), ip.start)),
                        )
                    } else {
                        issue
                    }
                }
        }
        return out
    }

    /** Whether [ip] writes the receiver of the function around it, `"!($this)"` of `fun String.negated()`. */
    private fun onReceiver(
        src: String,
        ip: Interpolation,
    ): Boolean {
        if (ip.text != "this") return false
        val facts = fileFacts(src)
        val open = facts.reader.receiverAt(ip.start) ?: return false
        return facts.functions.values.any { all -> all.any { it.open == open && it.receiver } }
    }

    /** `"$open_$id"`: a signal whose name ends with a value, which the helper `signal` writes. */
    private fun signalOfTwo(
        s: KotlinString,
        src: String,
        ip: Interpolation,
        values: Map<Int, Interpolation>,
        declared: (Interpolation) -> Boolean,
    ): Issue? {
        if (s.literals.isNotEmpty() || ip.dollars != 1) return null
        val after = ip.decodedStart + PLACEHOLDER.length
        val next = values[after] ?: return null
        // `$a$b` of names Kotlin has none of is two signals, and no name of one.
        if (!ip.text.endsWith("_") && next.kind == InterpolationKind.SIMPLE && !declared(next)) return null
        // Every value and word written on to it, `$open_${row}_$id`.
        var at = after
        while (at in values || isWordPart(s.text.getOrNull(at))) at += if (at in values) PLACEHOLDER.length else 1
        val end = s.toSource(at - 1, at).last + 1
        val written = "\${signal(\"" + ip.text + src.substring(ip.end, end) + "\")}"
        return Issue(
            ip.start,
            end,
            "Kotlin fills in \$${ip.text} here, so the browser never gets the signal. Write $written, which writes the whole name.",
            Severity.ERROR,
            IssueCode.KOTLIN_INTERPOLATION,
            listOf(Fix("Write it with signal", ip.start, end, written, importEdits(src, HTML_PACKAGE, "signal"))),
        )
    }

    /**
     * `"evt.key === 'a' && ${set("open", false)}"`: JavaScript reads `a && $open = false` as an assignment to `a && $open`, which
     * is none, so the browser runs nothing.
     */
    private fun assignedAfterOperator(
        s: KotlinString,
        src: String,
        opts: Reading,
        ip: Interpolation,
    ): Issue? {
        var end = ip.decodedStart
        while (end > 0 && s.text[end - 1].isWhitespace()) end--
        val operator = s.text.substring(maxOf(0, end - 2), end)
        if (operator != "&&" && operator != "||" && operator != "??") return null
        val call = helperCall(src, uncommented(ip.text).trim(), ip.start, opts.modules, opts.parts(ip.start, ip.end)) ?: return null
        if (call.name !in ASSIGNS) return null
        val written = src.substring(ip.start, ip.end)
        val grouped = if (written.startsWith("$")) "($written)" else "\"(\" + $written + \")\""
        return Issue(
            ip.start,
            ip.end,
            "${call.name} writes an assignment, and JavaScript takes none after $operator without parentheses: the browser runs " +
                "nothing of the expression. Write $grouped.",
            Severity.ERROR,
            IssueCode.EXPRESSION_SYNTAX,
            listOf(Fix("Put it in parentheses", ip.start, ip.end, grouped)),
        )
    }

    /** `dataText("Hello ${js(name)}")`: js writes `'Bo'`, a string of its own, and the words beside it have no quotes. */
    private fun textBesideJs(
        s: KotlinString,
        src: String,
    ): Issue? {
        val ip = s.interpolations.singleOrNull()?.takeIf { it.text.trim().startsWith("js(") } ?: return null
        val before = s.text.substring(0, ip.decodedStart)
        val after = s.text.substring(ip.decodedStart + PLACEHOLDER.length)
        if (WORDS_BESIDE.matchEntire(before) == null || WORDS_BESIDE.matchEntire(after) == null) return null
        // What js writes is a string, and `'Bo'.length` is code that works.
        if (JsParser.expression("($before''$after)").error == null) return null
        val written = listOf(before.quoted(), src.substring(ip.start, ip.end), after.quoted()).filter { it != "''" }.joinToString(" + ")
        val template = src.startsWith("$", ip.start)
        val fix = if (s.literals.size == 1 && template) Fix("Change to $written", s.contentStart, s.contentEnd, written) else null
        return Issue(
            s.start,
            s.end,
            "Datastar runs the value as code, so the text beside js needs quotes of its own" + if (template) ": $written." else ".",
            Severity.ERROR,
            IssueCode.EXPRESSION_SYNTAX,
            listOfNotNull(fix),
        )
    }

    private fun String.quoted() = "'$this'"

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
        opts: Reading,
    ): List<Issue> {
        val prefix = opts.prefix
        val spec = catalog.attributesByKotlin[site.name] ?: return emptyList()
        if (site.name in valueNameHelpers) return valueNameIssues(site, spec, src, opts)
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
        if (objectForm) return emptyList()
        // A Kotlin template in a signal's name is the trap there as in data-bind: the name is written without the dollar.
        if (key.interpolations.isNotEmpty()) {
            return if (spec.keyCase ==
                KeyCase.CAMEL
            ) {
                signalNameTemplates(key, src, opts, site.name, dsl = true)
            } else {
                emptyList()
            }
        }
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
        )?.let {
            return listOf(
                if (signalKey) {
                    refusedSignal(spec, site, key, src, it)
                } else {
                    val issue = refusedKey(spec, key, name, it)
                    if (site.name == "dataClass" &&
                        name.isNotBlank()
                    ) {
                        issue.copy(message = issue.message + objectFormAdvice(name))
                    } else {
                        issue
                    }
                },
            )
        }
        // A hyphen it refuses before the modifiers are joined on, which signalNameHyphenIssues says.
        if (signalKey && '-' in name) return emptyList()
        // `case = Case.X`, a positional `Case.X` (dataClass("name", "x", Case.CAMEL)) or `case = Case.X` in the trailing lambda.
        val named = site.args.firstOrNull { it.named == "case" || (it.named == null && CASE_ARG.matchEntire(it.text) != null) }?.text
        val explicit = if (named != null) CASE_VALUE.find(named) else CASE_IN_LAMBDA.find(modifiersLambda(site, src, lex))
        val explicitCase = explicit?.groupValues?.get(1)?.lowercase()
        val capital = HAS_CAPITAL.containsMatchIn(name)
        val wire = if (capital) wireKey(name, spec, explicitCase) else name + (explicitCase?.let { "__case.$it" } ?: "")
        // What the DSL writes after the key, as Casing.withModifiers is handed it: the case, then the rest.
        if (wire != null) {
            // The key itself, not what comes before the first __: in b___case.pascal that is b.
            val keyPart =
                if (!capital) {
                    name
                } else if ("__case." in wire) {
                    ClientCasing.kebab(name)
                } else {
                    wire
                }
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
        val bare = if (spec.name == "on" && explicitCase == null) catalog.eventWithoutOn(name.asciiLowercase()) else null
        if (bare != null) {
            return listOf(
                Issue(
                    start = key.start,
                    end = key.end,
                    message = "${site.name}(\"$name\") listens for $name, which no browser fires: the event is $bare, without on.",
                    severity = Severity.WARNING,
                    code = IssueCode.KEY_CASE_WIRE,
                    fixes = listOf(Fix("Change to $bare", key.contentStart, key.contentEnd, bare)),
                ),
            )
        }
        val near = if (spec.name == "on" && explicitCase == null) catalog.nearDomEvent(name.asciiLowercase()) else null
        if (near != null) {
            return listOf(
                Issue(
                    start = key.start,
                    end = key.end,
                    message = unknownEventMessage(name, near),
                    severity = Severity.WARNING,
                    code = IssueCode.UNKNOWN_EVENT,
                    fixes = listOf(Fix("Change to $near", key.contentStart, key.contentEnd, near, preferred = false)),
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
                        "Streamlord refuses \"$name\" at runtime: the browser lowercases attribute names, and Datastar " +
                            "would read the key back as ${ClientCasing.readsAs(name)}." +
                            if (site.name == "dataClass") objectFormAdvice(name) else " Write it in one case.",
                    severity = Severity.ERROR,
                    code = IssueCode.KEY_REFUSED,
                ),
            )
        }
        if (spec.name == "style" && name.startsWith("--")) {
            val kebab = AttributeKeys.cssProperty(name)
            return listOf(
                refusedKey(spec, key, name, "is a custom property with a capital, which Datastar writes in kebab-case").let {
                    it.copy(message = it.message + " Name it $kebab, here and in the CSS.")
                },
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
        src: String,
        opts: Reading,
    ): List<Issue> {
        val name = (site.named("signal") ?: site.named("name") ?: site.positional.firstOrNull())?.string ?: return emptyList()
        // `dataBind("$name")` binds the Kotlin value, not a signal: the trap, as in attributes["data-bind"].
        if (name.interpolations.isNotEmpty()) return signalNameTemplates(name, src, opts, site.name, dsl = true)
        return listOfNotNull(signalNameRefusal(name.text)?.let { refusedSignal(spec, site, name, src, it) })
    }

    /** The object form of `dataClass` for the class [name], or nothing for one that needs an escape there. */
    private fun objectFormAdvice(name: String): String {
        if (name.any { it in "\"'\\$" }) return ""
        return " Write dataClass(\"{'$name': ...}\"), whose keys are used as written."
    }

    /** [refusedKey] of the name of a signal, with the name to write where the one written shows it. */
    private fun refusedSignal(
        spec: AttributeSpec,
        site: CallSite,
        key: KotlinString,
        src: String,
        reason: String,
    ): Issue {
        val name = key.text
        val dollar = name.startsWith("$")
        val meant = if (dollar) name.trimStart('$') else name.replace(INDEX_IN_BRACKETS, ".$1")
        val issue = refusedKey(spec, key, name, reason)
        if (meant == name || SignalNames.nameProblem(meant) != null) return issue
        val message =
            (if (dollar) "${site.name} takes the signal's name without the dollar." else issue.message) + " Write \"$meant\"."
        val plain = key.literals.isEmpty() && key.interpolations.isEmpty() && src.substring(key.start, key.end).none { it == '\n' }
        return issue.copy(
            message = message,
            fixes = if (plain) listOf(Fix("Change to $meant", key.contentStart, key.contentEnd, meant)) else emptyList(),
        )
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
     * A capital in the key of `dataAttr` or `dataAnimate`, which the DSL refuses at runtime, since the
     * browser lowercases an attribute name. The fix writes the name as HTML has it
     * ([AttributeKeys.attributeName]), or for one SVG has with a capital the object form, where the
     * expression is a literal it can carry over.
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
        val right = AttributeKeys.attributeName(name)
        val fix =
            when {
                src.substring(key.contentStart, key.contentEnd) != name -> null
                HAS_CAPITAL.containsMatchIn(right) -> objectFormCall(site, right, src)
                else -> Fix("Change to $right", key.contentStart, key.contentEnd, right)
            }
        return listOf(refusedKey(spec, key, name, reason).copy(code = IssueCode.ATTRIBUTE_NAME_CASE, fixes = listOfNotNull(fix)))
    }

    /**
     * The values in the script [site] sends that the source shows to be text from outside: the browser runs what they hold. The advice
     * is the [official] SDK's or Streamlord's. A script held in a `val` is read where it is written, unless [read] holds it already.
     */
    private fun scriptValues(
        site: CallSite,
        opts: Reading,
        src: String,
        lex: KotlinLex,
        official: Boolean,
        read: MutableSet<Int>,
    ): List<Issue> {
        val spec = catalog.scriptCallSites.getValue(site.name)
        val arg = site.selectArg(spec.arg, spec.named) ?: return emptyList()
        val sent = heldScript(arg, opts, src)?.takeIf { read.add(it.start) } ?: arg
        val s = argString(sent, src, lex) ?: return formattedScript(sent.text, sent.start, opts, src, official)
        if (s.unterminated) return emptyList()
        val regions = jsRegions(markupView(src, s))
        return s.interpolations.mapNotNull { ip ->
            val text = ip.text.trim()
            val message =
                scriptMessage(
                    valueShown(ip),
                    text,
                    codeSpan(src, ip, text)?.first ?: ip.start,
                    regions[ip.decodedStart],
                    opts,
                    src,
                    official,
                )
            message?.let { Issue(ip.start, ip.end, it, Severity.WARNING, IssueCode.UNSAFE_INTERPOLATION) }
                ?: scriptHint(valueShown(ip), text, codeSpan(src, ip, text)?.first ?: ip.start, opts, src, official)
                    ?.let { Issue(ip.start, ip.end, it, Severity.HINT, IssueCode.UNSAFE_INTERPOLATION) }
        }
    }

    /**
     * A hint, where no host with types answers, for a value written as a plain name or a chain of properties whose type the text
     * cannot tell: it may be text from outside, which only a host with types can say.
     */
    private fun scriptHint(
        shown: String,
        text: String,
        start: Int,
        opts: Reading,
        src: String,
        official: Boolean,
    ): String? {
        if (opts.typed || !plainChain(text) || WRITES_JSON.containsMatchIn(text) || !unknownInCode(src, opts, text, start)) return null
        val write =
            if (official) {
                "put it in a signal or a data-* attribute, and read it from there"
            } else {
                "write it with JsonWriter.writeString, outside the script's own quotes"
            }
        return "The type of $shown cannot be told from the text. If it is text from outside, $write. $RUNS_SCRIPT $shown could be code."
    }

    /**
     * What the `val` [arg] names is set to, as an argument written in its place, when a host with types finds the name declared where
     * the text does: `val s = "go('$q')"`. By the text alone a name may mean another declaration than the one its text finds, so it
     * is not read.
     */
    private fun heldScript(
        arg: Arg,
        opts: Reading,
        src: String,
    ): Arg? {
        val name = arg.text.trim()
        if (!opts.typed || KOTLIN_NAME.matchEntire(name) == null) return null
        val start = arg.start + arg.text.indexOf(name)
        val declaredAt = opts.answer(start, start + name.length)?.declaredAt
        val declared = declarationOf(src, name, start)?.takeIf { !it.mutable } ?: return null
        // No answer says yet where the name is declared, so what the text finds is read for its questions.
        if (declaredAt != declared.at && !opts.gathering) return null
        val set = declared.setTo?.let { valueText(src, it) } ?: return null
        val at = src.indexOf(set.text, set.start).takeIf { it in set.start until set.end } ?: return null
        return makeArg(src, at, at + set.text.length)
    }

    /**
     * [text], written at [start], a `format` of a `val`, `f.format(q)`, with what the `val` is set to written in its place, as
     * [heldScript] reads a script held whole in one: where a host with types finds the name declared where the text does. With it,
     * how much longer the text has grown before the arguments, which stand where they stood less that.
     */
    private fun heldFormat(
        text: String,
        start: Int,
        opts: Reading,
        src: String,
    ): Pair<String, Int>? {
        if (!opts.typed) return null
        val call = lastCall(text)?.takeIf { it.name == "format" && it.lambda == null && it.receiver != null } ?: return null
        val name = call.receiver!!.trim()
        if (KOTLIN_NAME.matchEntire(name) == null || name == "String") return null
        val dot = text.lastIndexOf("format", text.length - call.args.length - 2)
        val at = start + text.indexOf(name)
        if (dot < 0 || text.indexOf(name) >= dot) return null
        val declaredAt = opts.answer(at, at + name.length)?.declaredAt
        val declared = declarationOf(src, name, at)?.takeIf { !it.mutable } ?: return null
        if (declaredAt != declared.at && !opts.gathering) return null
        val set = declared.setTo?.let { valueText(src, it) }?.text ?: return null
        return "$set.${text.substring(dot)}" to set.length + 1 - dot
    }

    /** The values of a script written `"say('%s')".format(name)`, [text] written at [start], each judged where its specifier stands. */
    private fun formattedScript(
        text: String,
        start: Int,
        opts: Reading,
        src: String,
        official: Boolean,
    ): List<Issue> {
        val held = heldFormat(text, start, opts, src)
        val format = formatted(held?.first ?: text) ?: return emptyList()
        val shift = held?.second ?: 0
        val regions = jsRegions(format.code)
        return format
            .texts()
            .mapNotNull { (at, value) ->
                val from = start + value.second - shift
                scriptMessage("the value `${shortened(value.first)}`", value.first, from, regions[at], opts, src, official)?.let {
                    Issue(from, from + value.first.length, it, Severity.WARNING, IssueCode.UNSAFE_INTERPOLATION)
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
        official: Boolean,
    ): String? {
        if (WRITES_JSON.containsMatchIn(text)) {
            if (region != Region.STRING && region != Region.TEMPLATE) return null
            return "Take $shown out of the script's quotes, as in 'Hi ' + it. " +
                "JSON brings quotes of its own, and a ' in the text ends the script's."
        }
        if (!outsideInCode(src, opts, text, start)) return null
        if (official) {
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
        scriptElementIssue(s, site.name)?.let { return listOf(it) }
        var idx = s.text.indexOfAsciiIgnoreCase("</script", 0)
        if (idx < 0) return emptyList()
        // In a string, a template literal or a regular expression `<\\/script` is the same text.
        val regions = jsRegions(s.text)
        while (idx >= 0 && regions[idx] != Region.CODE) idx = s.text.indexOfAsciiIgnoreCase("</script", idx + 1)
        if (idx < 0) return emptyList()
        val r = s.toSource(idx, idx + 8)
        return listOf(
            Issue(
                r.first,
                r.last + 1,
                "`</script` in the code of a script. Streamlord writes it as `<\\/script`, so it cannot end the element, and in " +
                    "code that is a syntax error. Take it out.",
                Severity.WARNING,
                IssueCode.SCRIPT_CLOSE,
            ),
        )
    }
}

/** What an option of FetchOptions is set to: a [literal] that is the whole of it, or any other value, at [place]. */
private class AssignedOption(
    val literal: ExpressionOption?,
    val place: ExpressionPlace?,
)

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

/** The issues that belong to one DSL call. */
@InternalStreamlordApi
public data class SiteIssues(
    val site: CallSite?,
    val string: KotlinString?,
    val issues: List<Issue>,
)

internal fun String.lastNonSpaceBefore(index: Int): Char? {
    var i = index - 1
    while (i >= 0 && this[i].isWhitespace()) i--
    return getOrNull(i)
}
