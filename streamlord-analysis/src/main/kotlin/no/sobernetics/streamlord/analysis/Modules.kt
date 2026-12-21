package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * Which of Streamlord's modules a file can use, as the editor knows it or, where it cannot tell,
 * as the imports of a Kotlin file prove it. Completion and hover read a DSL call's string as
 * Datastar only where the file can call the DSL. Whether the project has Streamlord at all no
 * text can prove: a parent pom, a published catalog or a platform names it out of sight.
 */

/** Whether [src] imports Datastar's official SDK for Kotlin. */
internal fun importsOfficialSdk(src: String): Boolean = OFFICIAL_SDK_IMPORT.containsMatchIn(src.removePrefix("\uFEFF"))

/** Whether [src] imports anything of Streamlord's. */
internal fun importsStreamlord(src: String): Boolean = STREAMLORD_IMPORT.containsMatchIn(src.removePrefix("\uFEFF"))

private val OFFICIAL_SDK_IMPORT = regex("""^[ \t]*import[ \t]+dev\.datastar\.kotlin\.sdk\b""", RegexOption.MULTILINE)
private val STREAMLORD_IMPORT = regex("""^[ \t]*import[ \t]+no\.sobernetics\.streamlord\.""", RegexOption.MULTILINE)
private val IMPORT_OR_PACKAGE = regex("import|package")
private val SELECTOR_ARGUMENTS = setOf("selector", "viewTransitionSelector")

/**
 * What the host knows of which of Streamlord's modules a file's module has, as it picks it: [known]
 * where it can see the classpath, [UNKNOWN] where it cannot tell now (an IDE that indexes, or no
 * file), which reads the DSL's calls as the DSL's and its short helpers only where the file names
 * the DSL, and [FROM_IMPORTS] where it never sees a classpath, which reads a Kotlin file's imports.
 */
@InternalStreamlordApi
public class Modules private constructor(
    internal val core: Boolean?,
    internal val htmlDsl: Boolean?,
    internal val fromImports: Boolean,
    internal val officialSdk: Boolean = false,
) {
    @InternalStreamlordApi
    public companion object {
        public val UNKNOWN: Modules = Modules(null, null, false)
        public val FROM_IMPORTS: Modules = Modules(null, null, true)

        /** Datastar's official SDK and nothing of Streamlord, as the imports of the whole project say: see [ProjectIndex.withoutStreamlord]. */
        public val OFFICIAL_SDK: Modules = Modules(false, false, false, officialSdk = true)

        private val KNOWN = List(4) { Modules(it and 2 != 0, it and 1 != 0, false) }

        /** Whether the module has streamlord-core and streamlord-kotlinx-html. */
        public fun known(
            core: Boolean,
            htmlDsl: Boolean,
        ): Modules = KNOWN[(if (core) 2 else 0) + (if (htmlDsl) 1 else 0)]
    }
}

/** Which of Streamlord's modules a file can use, settled once from its [Source] by [settle], and carried to every rule. */
internal class FileModules(
    val core: Boolean,
    /** Null where nothing says. Without core there is no streamlord-kotlinx-html either. */
    val htmlDsl: Boolean?,
    /** Whether a call found by its name is somebody else's, as [Source.foreign] says: never, where no host reads the file. */
    val foreign: (name: String, nameStart: Int) -> Boolean,
    /** Whether a `patchElements` or an `executeScript` here that is nobody else's is the official SDK's, as the project's imports say or the file's own. */
    val officialSdk: Boolean = false,
    /** Whether a host resolved the call found by its name to Streamlord's, as [Source.foreign] says. */
    val streamlord: (name: String, nameStart: Int) -> Boolean = NONE_RESOLVED,
    /** Whether a host resolved the call whose name starts there to the official SDK's, as [Source.official] says. */
    val official: (nameStart: Int) -> Boolean = NONE_OFFICIAL,
    /** Whether a host that resolves calls reads the file, where the text alone would decide whose a call is. */
    val hosted: Boolean = false,
    /** Whether a host with types answers the values, as [Reading.typed] says: the text's own readings then stand in for none. */
    val typed: Boolean = false,
) {
    /** Whether the file may call the DSL: so it may unless something says it cannot. */
    val dsl: Boolean get() = htmlDsl != false

    /** The calls the analysis reads Datastar in that are Streamlord's here: none without core, none of the DSL's without it. */
    fun callNames(analyzer: Analyzer): Set<String> =
        when {
            !core -> emptySet()
            !dsl -> analyzer.callSiteNames - analyzer.dslNames
            else -> analyzer.callSiteNames
        }

    companion object {
        val DEFAULT = FileModules(true, null, NOT_FOREIGN)
    }
}

/**
 * The modules [source] can use. Read from the imports, a Kotlin file has the DSL through an import
 * of `no.sobernetics.streamlord.html` or from inside that package, and core unless it
 * imports the official SDK and nothing of Streamlord: core's functions are members of a stream a
 * file may be handed without any import. Markup read so is read as when nothing is known.
 */
internal fun settle(
    source: Source,
    lex: (String) -> KotlinLex = ::lexKotlin,
): FileModules {
    val m = source.modules
    val text = source.text
    val officialAlone = source.language == SourceLanguage.KOTLIN && importsOfficialSdk(text) && !importsStreamlord(text)
    val core =
        when {
            m.core != null -> {
                m.core
            }

            m.fromImports -> {
                !officialAlone
            }

            else -> {
                true
            }
        }
    val htmlDsl =
        when {
            !core -> false
            m.htmlDsl != null -> m.htmlDsl
            m.fromImports && source.language == SourceLanguage.KOTLIN -> importsDsl(text, lex)
            else -> null
        }
    val whose = source.foreign
    val foreign: (String, Int) -> Boolean = { name, at -> whose(name, at) == true }
    val streamlord: (String, Int) -> Boolean = { name, at -> whose(name, at) == false }
    val officialSdk = m.officialSdk || officialAlone
    return FileModules(
        core,
        htmlDsl,
        foreign,
        officialSdk,
        streamlord,
        source.official,
        hosted = whose !== NO_HOST,
        typed = source.valueAnswer != null,
    )
}

internal fun Analyzer.settle(source: Source): FileModules = settle(source, ::lex)

/** No call resolved to Streamlord's: what a source read by its text alone has. */
private val NONE_RESOLVED: (name: String, nameStart: Int) -> Boolean = { _, _ -> false }

/**
 * Whether a call of a Kotlin file, by its name and where the name starts, is somebody else's and defines no signal there: one of
 * the DSL's short helpers, `set`, `toggle` and `signal`, whose names other APIs use too, where the file cannot call the DSL, or
 * where the call surely means the file's own function of that name ([ownFunctionTakes]).
 */
internal fun foreignHelpers(source: Source) =
    when {
        source.language != SourceLanguage.KOTLIN -> NOT_FOREIGN
        !settle(source).dsl -> ANY_SHORT_HELPER
        else -> ownHelpers(source.text)
    }

/** Whether a call is one of the DSL's short helpers, by its name alone. */
private val ANY_SHORT_HELPER: (name: String, nameStart: Int) -> Boolean = { name, _ -> name in Catalog.default.signalNameHelpers }

/** Whether the call of one of the DSL's short helpers in [src], by its name and where the name starts, means the file's own function. */
private fun ownHelpers(src: String) = { name: String, at: Int -> ownHelper(src, name, at) }

/** Whether the call of one of the DSL's short helpers in [src] whose name starts at [at] surely means the file's own function. */
internal fun ownHelper(
    src: String,
    name: String,
    at: Int,
): Boolean = name in SHORT_HELPERS && ownFunctionTakes(src, name, at) == true

private val SHORT_HELPERS = Catalog.default.signalNameHelpers.keys

/** Whether [src] imports the DSL, or is in its package, in its code: a line in a comment or a raw string imports nothing. */
private fun importsDsl(
    src: String,
    lex: (String) -> KotlinLex,
): Boolean {
    // A file read from disk may start with a byte order mark, which would hide an import on its first line.
    val text = src.removePrefix("\uFEFF")
    if (!USES_HTML_DSL.containsMatchIn(text)) return false
    val mask = lex(text).mask
    return USES_HTML_DSL.findAll(text).any { m -> mask[m.range.first + IMPORT_OR_PACKAGE.find(m.value)!!.range.first] }
}

/** Whether [source] may call the DSL, as its modules settle it: what colouring and spelling read a DSL call's string by. */
@InternalStreamlordApi
public fun Analyzer.readsDsl(source: Source): Boolean = settle(source).dsl

/** Whether [offset] lies in an `attributes["data-..."] = "..."` of [prefix], kotlinx.html's own form, which is Datastar in every project. */
private fun Analyzer.inAttributesIndex(
    src: String,
    offset: Int,
    prefix: String,
): Boolean = attributesIndexes(src, prefix).any { it.nameStart <= offset && offset <= (it.value?.end ?: it.nameStart) }

/** The innermost call named one of [names] whose parentheses hold [offset]. */
private fun Analyzer.callAround(
    src: String,
    offset: Int,
    names: Set<String>,
): CallSite? = findCallSites(src, names, lex(src)).lastOrNull { it.openParen < offset && offset <= it.closeParen }

/**
 * The Datastar expression at [offset] in a Kotlin file with [modules]: in kotlinx.html's attributes
 * form whatever the file has, and in the string of a DSL call only where the file can call the DSL
 * and the call is not somebody else's.
 */
internal fun Analyzer.expressionAtCaret(
    src: String,
    offset: Int,
    prefix: String,
    modules: FileModules,
): ExpressionAtCaret? {
    val expression = expressionAtCaret(src, offset, kotlin = true, prefix = prefix) ?: return null
    if (inAttributesIndex(src, offset, prefix)) return expression
    if (!modules.dsl) return null
    val call = callAround(src, offset, catalog.expressionCallSites.keys)
    return expression.takeUnless { call != null && modules.foreign(call.name, call.nameStart) }
}

/** Whether [offset] is in the arguments of a call named as one of the DSL's that is not the DSL's: the file cannot call it, or it is somebody else's. */
internal fun Analyzer.inForeignDslCall(
    src: String,
    offset: Int,
    modules: FileModules,
): Boolean {
    val call = callAround(src, offset, dslNames) ?: return false
    return !modules.dsl || modules.foreign(call.name, call.nameStart)
}

/**
 * What is written before [offset] of a selector the caret stands in, or null: `selector = "#|"` on
 * any Streamlord call, or the first argument of a call that takes a selector first, `removeElements`.
 */
internal fun Analyzer.selectorBefore(
    src: String,
    offset: Int,
    modules: FileModules,
): String? {
    val sites = modules.callNames(this).takeIf { it.isNotEmpty() } ?: return null
    val site =
        findCallSites(src, sites, lex(src)).firstOrNull { it.openParen < offset && offset <= it.closeParen }
            ?: return typedSelector(src, offset, sites)
    val arg =
        site.args.firstOrNull { a ->
            val s = a.string
            s != null && s.start < offset && offset <= s.contentEnd + (if (s.unterminated) 1 else 0)
        } ?: return typedSelector(src, offset, sites)
    val selector =
        arg.named in SELECTOR_ARGUMENTS || (arg.named == null && site.name in catalog.selectorCallSites && site.args.indexOf(arg) == 0)
    return if (selector) src.substring(arg.string!!.contentStart, offset) else null
}

/** A call opened before a literal, `removeElements("`, or an argument named before one, `selector = "`. */
private val OPENED_CALL = regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*\(\s*$""")
private val NAMED_ARGUMENT = regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*=\s*$""")
private val ANY_CALL = regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

/**
 * The selector typed before [offset] in a literal still being typed, which has no closing quote or parenthesis of its own yet:
 * `removeElements("#|` as the first argument of a call that takes a selector first, or `selector = "#|` in one of [sites].
 */
private fun Analyzer.typedSelector(
    src: String,
    offset: Int,
    sites: Set<String>,
): String? {
    // A literal still being typed has no closing quote, or takes one from the code after it on its line.
    val s = lex(src).strings.lastOrNull { it.start < offset && offset <= it.contentEnd + (if (it.unterminated) 1 else 0) } ?: return null
    val head = src.substring(maxOf(0, s.start - 400), s.start)
    OPENED_CALL.find(head)?.let { m ->
        return if (m.groupValues[1] in catalog.selectorCallSites &&
            m.groupValues[1] in sites
        ) {
            src.substring(s.contentStart, offset)
        } else {
            null
        }
    }
    val named = NAMED_ARGUMENT.find(head)?.groupValues?.get(1) ?: return null
    if (named !in SELECTOR_ARGUMENTS) return null
    return if (ANY_CALL.findAll(head).any { it.groupValues[1] in sites }) src.substring(s.contentStart, offset) else null
}
