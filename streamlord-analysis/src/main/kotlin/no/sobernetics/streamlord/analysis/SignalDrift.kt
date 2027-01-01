package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.decodeEntities
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.SignalNames

/*
 * Signals a handler reads, against signals the pages declare.
 *
 * A signal nobody reads is harmless: it sits in the browser's store and comes back untouched.
 * A signal a handler reads that no page declares is the other way round, and it is always a
 * mistake: a rename that reached the markup and not the data class, a typo in a lookup, a
 * handler kept after its page went. The reader gets a default and nobody is told.
 *
 * Neither half of that is visible in one file, so this works over a set of them.
 */

/** Where a name was read, in the file it was read in. */
@InternalStreamlordApi
public data class SignalRead(
    val name: String,
    val start: Int,
    val end: Int,
    /** Whether the read only asks if the signal is there, `signals.has("query")`. */
    val asks: Boolean = false,
)

/**
 * A property of a `@Serializable` class, and where its name sits.
 *
 * The name is the one the signal goes by: under `@SerialName("page_no") val page`, it is `page_no`,
 * and the offsets are those of the annotation's text.
 */
@InternalStreamlordApi
public data class SignalProperty(
    val name: String,
    val start: Int,
    val end: Int,
    /** The property's name in Kotlin where [name] is another, given by `@SerialName` or `@JsonProperty`; null where the two are one. */
    val kotlinName: String? = null,
    /** Whether a request may leave the signal out: the property has a default, or the codec reads null for it. */
    val optional: Boolean = true,
)

/**
 * What one source file says about signals.
 *
 * @property declared Signal names the file puts on a page, from markup and from the DSL.
 * @property signalTypes Types the file reads signals into, by their simple name.
 * @property classes The classes the file declares whose signals the check can name, by simple name: each
 *   `@Serializable` one, and each Jackson one whose names its constructor holds.
 * @property lookups Names read by a `Signals` accessor, such as `signals.string("query")`.
 * @property encodedTypes Classes a page declares its signals from, `dataSignals(codec.toJsonValue(Form()))`,
 *   by simple name, with `*` for a value whose class the file does not name, and `payload` for what an
 *   action sends in place of the signals where the code computes it.
 * @property patchedTypes Classes a server patch sets the signals of, `patchSignals(Form())`, by simple
 *   name. Unlike a page's, a patch of a class the check cannot read declares nothing: the server
 *   sends what it sends, and a read only it could set is still worth a look.
 * @property packageName The file's package, and [imports] what it imports, `app.forms.Form` or
 *   `app.forms.*`: a simple name above is the class they make it, as Kotlin resolves it.
 * @property renamesSignals Whether the file sets a naming strategy for a Jackson mapper that renames, in
 *   code or in Spring's settings, so that no Jackson class's signals go by the names the check reads off it.
 * @property opaqueClasses The classes the file declares whose names the codec alone knows, by simple
 *   name: a Jackson class with names outside its constructor, or under `@JsonNaming`.
 * @property writesAtRunTime Whether the file writes signals whose names are known only at run time:
 *   a page whose `data-signals` a template writes, or JSON text a handler patches.
 * @property jacksonClasses The Jackson classes among [classes], by simple name.
 * @property propertyNamings The properties the file's DSL calls name a signal by, `dataBind(QuestForm::title)`.
 */
@InternalStreamlordApi
public data class SignalFacts(
    val declared: Set<String>,
    val signalTypes: Set<String>,
    val classes: Map<String, List<SignalProperty>>,
    val lookups: List<SignalRead>,
    val encodedTypes: Set<String> = emptySet(),
    val patchedTypes: Set<String> = emptySet(),
    val packageName: String = "",
    val imports: Set<String> = emptySet(),
    val renamesSignals: Boolean = false,
    val opaqueClasses: Set<String> = emptySet(),
    val writesAtRunTime: Boolean = false,
    val jacksonClasses: Set<String> = emptySet(),
    val propertyNamings: List<PropertyNaming> = emptyList(),
)

private val SIGNAL_TYPE_PARAMETER = regex("""\breadSignals\s*<\s*([A-Za-z_][A-Za-z0-9_]*)\s*>""")
private val SIGNAL_TYPE_DEFAULT = regex("""\breadSignalsOr\s*\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

/** The `Signals` accessors that take a signal name. `path` takes several; its first is the signal. */
private val LOOKUPS = setOf("string", "boolean", "int", "long", "double", "decimal", "obj", "array", "has", "path")

// A JSON object, a map and a result set have accessors of the same names, so the name of a call is
// not enough. A lookup counts when it is made on an untyped `readSignals()` call, on a name the
// file binds to one or declares as `Signals`, or on a name that is plainly `signals`.
private val SIGNALS_BINDING =
    regex(
        """\b(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*Signals\??\s*)?=[^\n;=]*\breadSignals\s*\([^()\n]*\)\s*$""",
        RegexOption.MULTILINE,
    )
private val SIGNALS_TYPED = regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*:\s*Signals\b""")
private val READ_SIGNALS_BEFORE = regex("""\breadSignals\s*$""")

/**
 * Reads [src] for everything the drift check needs.
 *
 * Declarations are collected the way completion collects them, which is deliberately generous:
 * a name offered twice costs nothing, and a name missed here would become a false warning.
 */
@InternalStreamlordApi
public fun collectSignalFacts(source: Source): SignalFacts {
    val src = source.text
    val language = source.language
    if (language == SourceLanguage.SETTINGS) {
        return SignalFacts(emptySet(), emptySet(), emptyMap(), emptyList(), renamesSignals = settingsRenameSignals(src))
    }
    if (language == SourceLanguage.HTML) {
        val payload = markupPayload(source)
        return SignalFacts(
            collectDeclaredSignals(src, language, source.prefix, source.engine) + payload.names,
            emptySet(),
            emptyMap(),
            emptyList(),
            encodedTypes = payload.types,
            writesAtRunTime = writesSignalsAtRunTime(src, language, source.prefix, engine = source.engine),
        )
    }

    val lex = lexKotlin(src)

    // A read written in a comment or a string is none.
    val types = LinkedHashSet<String>()
    for (re in listOf(SIGNAL_TYPE_PARAMETER, SIGNAL_TYPE_DEFAULT)) {
        for (m in re.findAll(src)) if (lex.mask[m.range.first]) types += m.groupValues[1]
    }

    val bound = hashSetOf("signals")
    for (re in listOf(SIGNALS_BINDING, SIGNALS_TYPED)) {
        for (m in re.findAll(src)) if (lex.mask[m.range.first]) bound += m.groupValues[1]
    }

    val lookups = ArrayList<SignalRead>()
    for (site in findCallSites(src, LOOKUPS, lex)) {
        if (!onSignals(src, lex.mask, site.nameStart, bound)) continue
        val first = site.positional.firstOrNull()?.string ?: continue
        lookups += SignalRead(first.text, first.contentStart, first.contentEnd, asks = site.name == "has")
    }

    val packageName = packageOf(src, lex)
    val imports = importsOf(src, lex).toCollection(LinkedHashSet())
    val classes = signalClasses(src, lex)
    val patched = patchedSignalTypes(src, lex)
    val payload = kotlinPayload(src, lex)
    return SignalFacts(
        collectDeclaredSignals(src, language, source.prefix) + payload.names,
        types,
        classes.filter { it.serializable || (it.readable && it.properties.isNotEmpty()) }.associate { it.name to it.properties },
        lookups,
        encodedSignalTypes(src, lex = lex) + payload.types,
        patched,
        packageName,
        imports,
        codeRenamesSignals(src, lex),
        classes.filter { !it.serializable && !it.readable }.mapTo(LinkedHashSet()) { it.name },
        writesSignalsAtRunTime(src, language, source.prefix, lex, patched),
        classes.filter { !it.serializable && it.readable }.mapTo(LinkedHashSet()) { it.name },
        collectPropertyNamings(src, lex),
    )
}

/** The type name of a payload the code computes, which may hold any signal. No class goes by it. */
private const val PAYLOAD = "payload"

/** What the actions of a file send in place of the signals: the [names] of the objects written there, and whether the code computes one. */
private class Payload {
    val names = LinkedHashSet<String>()
    var computed = false
    val types: Set<String> get() = if (computed) setOf(PAYLOAD) else emptySet()

    /** Reads [js], a payload written as an expression. */
    fun read(js: String) {
        val value = js.trim(::isJsSpace)
        val spread = Spread()
        if (value.startsWith("{") && value.endsWith("}")) {
            objectKeys(value.substring(1, value.length - 1), spread).mapTo(names) { it.path }
        } else if (value != "null" && value != "undefined") {
            computed = true
        }
        computed = computed || spread.any
    }

    /** Reads the payload of each backend action called in the expression [js]; false where there is none. */
    fun readActions(js: String): Boolean {
        val catalog = Catalog.default
        val calls = actionOptions(catalog, js) { it in catalog.backendActions }
        for (call in calls) call?.get(PAYLOAD)?.let { read(js.substring(it.start, it.end)) }
        return calls.isNotEmpty()
    }
}

private fun markupPayload(source: Source): Payload {
    val out = Payload()
    if (PAYLOAD !in source.text) return out
    for (tag in walked(source.text, engine = source.engine).tokens.tags) {
        for (attribute in tag.attributes) {
            val value = attribute.value?.takeIf { PAYLOAD in it && '@' in it } ?: continue
            // What a template writes into the call leaves no expression to read.
            if (!out.readActions(decodeEntities(value).text)) out.computed = true
        }
    }
    return out
}

private val PAYLOAD_SET = regex("""\bpayload(Expr)?\s*=(?!=)\s*""")
private val DECLARES = regex("""\bva[lr]\s+\z""")
private val MAPS = setOf("mapOf", "mutableMapOf", "linkedMapOf", "hashMapOf")

/** The payloads of [src]: those of the actions in its strings, and `payload` and `payloadExpr` in the options of a DSL action. */
private fun kotlinPayload(
    src: String,
    lex: KotlinLex,
): Payload {
    val out = Payload()
    if (PAYLOAD !in src) return out
    for (s in lex.strings) if (PAYLOAD in s.text && '@' in s.text) out.readActions(s.text)
    val catalog = Catalog.default
    val helpers = catalog.actions.filter { it.kind == "backend" }.flatMapTo(HashSet()) { listOfNotNull(it.kotlin, it.kotlin + "Expr") }
    val options =
        findCallSites(src, helpers, lex).filter { it.trailingLambda }.mapNotNull { site ->
            val open = src.indexOf('{', site.closeParen + 1).takeIf { it >= 0 } ?: return@mapNotNull null
            open..matching(src, lex.mask, open, alone = true).let { if (it < 0) src.length - 1 else it }
        }
    val maps by lazy(LazyThreadSafetyMode.NONE) { findCallSites(src, MAPS, lex).associateBy { it.nameStart } }
    for (m in PAYLOAD_SET.findAll(src)) {
        val at = m.range.first
        if (!lex.mask[at] || options.none { at in it } || DECLARES.containsMatchIn(src.substring(maxOf(0, at - 16), at))) continue
        val from = m.range.last + 1
        if (m.groupValues[1].isNotEmpty()) {
            lex.stringAt(from + 1)?.takeIf { it.start == from }?.let { out.read(it.text) } ?: run { out.computed = true }
            continue
        }
        if (src.startsWith("null", from)) continue
        val map = maps[from]
        val pairs = map?.let { literalPairs(src.substring(from, it.closeParen + 1)) }.orEmpty()
        pairs.mapTo(out.names) { it.key.text }
        if (map == null || pairs.size < map.args.size) out.computed = true
    }
    return out
}

private val PACKAGE = regex("""^[ \t]*package\s+([A-Za-z_][A-Za-z0-9_.]*)""", RegexOption.MULTILINE)

// An import under another name, `import a.Form as F`, is left out: the class is then read by no name the check knows.
private val IMPORT = regex("""^[ \t]*import\s+([A-Za-z_][A-Za-z0-9_.]*(?:\.\*)?)[ \t]*(?:;|//|/\*|$)""", RegexOption.MULTILINE)

/** A class of the project, by the file that declares it and its package. */
private class DeclaredClass(
    val file: String,
    val packageName: String,
    val properties: List<SignalProperty>,
    val opaque: Boolean = false,
)

/**
 * The classes of [byName] that the simple name [type] means in [reader], as Kotlin looks it up: an
 * explicit import first, then the reader's own package, then a star import. More than one is a
 * name the check cannot settle.
 */
private fun resolve(
    reader: SignalFacts,
    type: String,
    byName: Map<String, List<DeclaredClass>>,
): List<DeclaredClass> {
    val all = byName[type].orEmpty()
    // An explicit import of the name decides, even of a class outside the project.
    if (reader.imports.any { it == type || it.endsWith(".$type") }) {
        return all.filter { c -> "${c.packageName}.$type".let { q -> q in reader.imports || reader.imports.any { nests(it, q) } } }
    }
    all.filter { it.packageName == reader.packageName }.let { if (it.isNotEmpty()) return it }
    return all.filter { it.packageName.isNotEmpty() && "${it.packageName}.*" in reader.imports }
}

/** Whether the accessor whose name starts at [nameStart] is called on something that holds signals. */
private fun onSignals(
    src: String,
    code: BooleanArray,
    nameStart: Int,
    bound: Set<String>,
): Boolean {
    var i = codeBefore(src, code, nameStart)
    if (i < 0 || src[i] != '.') return false
    i--
    if (i >= 0 && src[i] == '?') i--
    while (i >= 0 && src[i] == '!') i--
    while (i >= 0 && src[i].isWhitespace()) i--
    if (i < 0) return false

    if (src[i] == ')') {
        val open = matching(src, code, i, alone = true)
        return open >= 0 && READ_SIGNALS_BEFORE.containsMatchIn(src.substring(maxOf(0, open - 40), open))
    }

    val end = i + 1
    while (i >= 0 && src[i].isIdentPart()) i--
    return src.substring(i + 1, end) in bound
}

/** Every `@Serializable` class in the file, with the names and offsets of its constructor properties. */
internal fun serializableProperties(
    src: String,
    lex: KotlinLex? = null,
): Map<String, List<SignalProperty>> = signalClasses(src, lex).filter { it.serializable }.associate { it.name to it.properties }

// A naming strategy handed to a Jackson mapper. kotlinx.serialization's is not read: the check judged
// a `@Serializable` class by its names before it read any strategy, and still does.
private val NAMING_STRATEGY = regex("""\bPropertyNamingStrateg(?:y|ies)\b|\bpropertyNamingStrategy\b""")

// Jackson's default, which renames nothing.
private val LOWER_CAMEL = regex("""(?i)lower[_-]?camel""")
private val JSON_NAMING = regex("""@(?:[A-Za-z_][\w.]*\.)?JsonNaming\s*\(""")
private val IMPORT_LINE = regex("""^[ \t]*import\b[^\n]*""", RegexOption.MULTILINE)

/**
 * Whether the code of [src] sets a naming strategy for a Jackson mapper that renames: one named in
 * `@JsonNaming` is that class's alone, an import sets none, and `LOWER_CAMEL_CASE` renames nothing.
 */
internal fun codeRenamesSignals(
    src: String,
    lex: KotlinLex,
): Boolean {
    if (!src.contains("amingStrateg")) return false
    val own =
        JSON_NAMING
            .findAll(src)
            .filter { lex.mask[it.range.first] }
            .map {
                it.range.first..maxOf(it.range.last, matching(src, lex.mask, it.range.last, alone = true))
            }.toList()
    val imports = IMPORT_LINE.findAll(src).map { it.range }.toList()
    return NAMING_STRATEGY.findAll(src).any { m ->
        lex.mask[m.range.first] && own.none { m.range.first in it } && imports.none { m.range.first in it } &&
            !LOWER_CAMEL.containsMatchIn(lineFrom(src, m.range.first))
    }
}

// Spring's `spring.jackson.property-naming-strategy`, as its relaxed binding lets it be written.
private val SETTINGS_NAMING = regex("""(?i)property[-_]?naming[-_]?strategy""")

/** Whether Spring's settings in [text] set a naming strategy, on a line that is no comment. */
internal fun settingsRenameSignals(text: String): Boolean =
    text.lineSequence().any { line ->
        val start = line.trimStart()
        !start.startsWith("#") && !start.startsWith("!") && SETTINGS_NAMING.containsMatchIn(line) && !LOWER_CAMEL.containsMatchIn(line)
    }

/** The text of [src] from [at] to the end of its line. */
private fun lineFrom(
    src: String,
    at: Int,
): String = src.substring(at, src.indexOf('\n', at).let { if (it < 0) src.length else it })

/**
 * The classes a simple name may mean in [src], as Kotlin looks it up: an explicit import alone, or
 * else the file's own package before each star import, written `pkg.Name`. The file is read once.
 */
internal fun candidateClasses(
    src: String,
    lex: KotlinLex,
): Candidates {
    val imports = importsOf(src, lex)
    val explicit = imports.filter { !it.endsWith(".*") }.associateBy { it.substringAfterLast('.') }
    val stars = imports.filter { it.endsWith(".*") }.map { it.removeSuffix("*") }
    val own = packageOf(src, lex)
    return Candidates(explicit, stars, own)
}

/** The classes a simple name may mean, from a file's imports and package. */
internal class Candidates(
    private val explicit: Map<String, String>,
    private val stars: List<String>,
    private val own: String,
) {
    fun of(type: String): List<String> =
        explicit[type]?.let { listOf(it) } ?: (listOf(if (own.isEmpty()) type else "$own.$type") + stars.map { it + type })
}

/** What [src] imports, each in code, a star import with its `.*`. */
private fun importsOf(
    src: String,
    lex: KotlinLex,
): List<String> =
    IMPORT
        .findAll(src)
        .filter { lex.mask[it.range.first] }
        .map { it.groupValues[1] }
        .toList()

/** The package [src] declares, or the empty one. */
internal fun packageOf(
    src: String,
    lex: KotlinLex,
): String =
    PACKAGE
        .findAll(src)
        .firstOrNull { lex.mask[it.range.first] }
        ?.groupValues
        ?.get(1)
        .orEmpty()

/**
 * Where a signal may come from that the project does not show, ending the message of a signal no
 * file declares, with the [switch] that turns the check off as the editor names it. Outside an
 * editor there is no folder to open nor a switch.
 */
internal fun outsideProject(switch: String?): String =
    if (switch == null) {
        " A page outside this project may declare it, or JSON built elsewhere may patch it."
    } else {
        " If a page outside this project declares it, or JSON built elsewhere patches it, open the folder that holds both, or turn $switch off."
    }

/**
 * What the drift check saw, and what it found.
 *
 * [issues] being empty is the good answer only when [read] is not. A check that recognised no
 * reads at all reports exactly the same empty map as a project in perfect order, and the two are
 * worth telling apart: the collectors are patterns over source text, so a signals class written
 * in a shape they do not match contributes nothing and takes the finding with it. That is not a
 * hypothetical. The first version of this check called a 45-file corpus clean because its pattern
 * for a signals class did not allow a modifier before `class`, and every `@Serializable public
 * data class` in it was invisible.
 *
 * So assert on both. `report.read` tells you the check had something to judge, or a hint in
 * [issues] says why it left a read unjudged.
 *
 * @property issues Findings by file, empty when nothing drifted.
 * @property declared Every signal name the files declare, from markup and from the DSL.
 * @property read Every signal name the files read, through a signals class or a lookup. A class read
 *   without `@Serializable` where a page or a patch writes signals at run time, or a patch sends a class
 *   the check cannot read, is in it, unjudged, and [issues] holds a hint that says so on the first read
 *   of each file it spares.
 * @property declaredByCodec What a page is declared from, `dataSignals(codec.toJsonValue(...))`,
 *   whose names only the codec knows: a class the check cannot read, a Jackson class under a naming
 *   strategy, `*` for a value of no named class, or `payload` for one the code computes for an action.
 *   While it is not empty every read counts as
 *   declared, and [issues] holds only a hint that says so, on the first read of each file it spares.
 */
@InternalStreamlordApi
public data class SignalDriftReport(
    val issues: Map<String, List<Issue>>,
    val declared: Set<String>,
    val read: Set<String>,
    val declaredByCodec: Set<String> = emptySet(),
)

/**
 * The signals read in the file whose facts are [own] that neither it nor any of [others] declares:
 * that file's part of [signalDrift]. A file with no signals class and no lookup can report
 * nothing, so [others] is read only for one that has.
 */
internal fun signalDriftIn(
    own: SignalFacts,
    others: () -> Iterable<SignalFacts>,
    switch: String? = null,
): List<Issue> {
    if (own.classes.isEmpty() && own.lookups.isEmpty() && own.propertyNamings.isEmpty()) return emptyList()
    val facts = HashMap<String, SignalFacts>()
    // Only this file's issues are asked for, so another file's lookups and properties play no part.
    others().forEachIndexed { i, o -> facts["$i"] = o.copy(lookups = emptyList(), propertyNamings = emptyList()) }
    facts[OWN_FILE] = own
    return signalDrift(facts, switch).issues[OWN_FILE].orEmpty()
}

/** The key of the file [signalDriftIn] judges, which no index of the others is. */
private const val OWN_FILE = ""

/**
 * Signals read in one file that nothing in [facts] declares.
 *
 * [facts] is every file of the project, keyed by whatever the caller calls a file: the union of
 * their declarations is what a read is judged against, because the page that declares a signal is
 * rarely the file that reads it.
 *
 * A class is only looked at when some file reads signals into it. A project's other classes are
 * its own business, and a request body that happens to be one is not a signal.
 */
@InternalStreamlordApi
public fun signalDrift(facts: Map<String, SignalFacts>): SignalDriftReport = signalDrift(facts, null)

/** As the public [signalDrift], its messages naming the [switch] that turns the check off. */
internal fun signalDrift(
    facts: Map<String, SignalFacts>,
    switch: String?,
): SignalDriftReport {
    val declared = facts.values.flatMapTo(LinkedHashSet()) { it.declared }
    val read = LinkedHashSet<String>()

    // A naming strategy renames a Jackson class's signals, so none is read off its properties: the
    // check is then as it was before it read Jackson classes.
    val renamed = facts.values.any { it.renamesSignals }
    val byName = HashMap<String, MutableList<DeclaredClass>>()
    // The classes whose names the codec alone knows, which a patch may name as well as one the check reads.
    val opaque = HashMap<String, MutableList<DeclaredClass>>()
    for ((file, one) in facts) {
        for ((type, properties) in one.classes) {
            if (renamed && type in one.jacksonClasses) continue
            byName.getOrPut(type) { ArrayList() } += DeclaredClass(file, one.packageName, properties)
        }
        for (type in one.opaqueClasses) {
            opaque.getOrPut(type) { ArrayList() } += DeclaredClass(file, one.packageName, emptyList(), opaque = true)
        }
    }

    fun among(type: String): Map<String, List<DeclaredClass>> = opaque[type]?.let { mapOf(type to byName[type].orEmpty() + it) } ?: byName

    // A page that declares its signals from an encoded class declares that class's properties. A
    // class this check cannot read, a Jackson one or none named, may declare any name. A patch
    // declares the properties of a class it reads and nothing of one it cannot.
    val byCodec = LinkedHashSet<String>()
    val atRunTime = facts.values.any { it.writesAtRunTime }
    val byPatch = LinkedHashSet<String>()
    for (one in facts.values) {
        for (type in one.encodedTypes) {
            // A class the check cannot read takes part in Kotlin's lookup, and declares what only its codec knows.
            val found = if (type == ANY_SIGNAL || type == PAYLOAD) emptyList() else resolve(one, type, among(type))
            if (found.isEmpty() || found.any { it.opaque }) byCodec += type
            for (c in found) c.properties.forEach { declared += it.name }
        }
        for (type in one.patchedTypes) {
            // The one Kotlin's lookup finds among them all is the one sent.
            val sent = resolve(one, type, among(type))
            if (sent.any { it.opaque }) byPatch += type
            for (c in sent) c.properties.forEach { declared += it.name }
        }
    }
    // A class is judged where one class alone is what a read names: two the read may mean are left alone.
    // A Jackson class was never judged before the check could read it; where signals are written at run
    // time, or a patch sends a class the check cannot read, it is not judged still, and a hint says so.
    val uncertain = atRunTime || byPatch.isNotEmpty()
    val judged = HashSet<Pair<String, String>>()
    val spared = HashSet<Pair<String, String>>()
    for (one in facts.values) {
        for (type in one.signalTypes) {
            val c = resolve(one, type, among(type)).singleOrNull()?.takeIf { !it.opaque } ?: continue
            if (uncertain && type in facts[c.file]?.jacksonClasses.orEmpty()) {
                spared += c.file to type
                continue
            }
            judged += c.file to type
        }
    }
    val named = byCodec - PAYLOAD
    val unjudged =
        "Not checked against the pages: " +
            if (named.isEmpty()) {
                "an action sends a payload the code computes, which may hold any signal."
            } else {
                "a page declares its signals through the codec from " +
                    named.joinToString(", ") { if (it == ANY_SIGNAL) "a value of no named class" else it } +
                    ", whose names only the codec knows."
            }
    val byCodecHint = unjudged.takeIf { byCodec.isNotEmpty() }
    val writer =
        if (atRunTime) {
            "a page or a patch writes signals at run time"
        } else {
            "a patch sends ${byPatch.joinToString()}, whose names only the codec knows"
        }
    val sparedHint = "Not checked against the pages: $writer, so a class read without @Serializable may have any signal."

    val out = LinkedHashMap<String, List<Issue>>()
    for ((file, one) in facts) {
        val issues = ArrayList<Issue>()
        var hinted = false

        // Where a read is left unjudged, [why], the file's first such read says so, once.
        fun notJudged(
            start: Int,
            end: Int,
            why: String?,
        ): Boolean {
            if (why == null) return false
            if (!hinted) issues += Issue(start, end, why, Severity.HINT, IssueCode.SIGNAL_NEVER_DECLARED)
            hinted = true
            return true
        }

        for ((type, properties) in one.classes) {
            val why =
                when (file to type) {
                    in judged -> byCodecHint
                    in spared -> byCodecHint ?: sparedHint
                    else -> continue
                }
            for (property in properties) {
                read += property.name
                if (property.name in declared || notJudged(property.start, property.end, why)) continue
                val written = "$type.${property.kotlinName ?: property.name}"
                val then =
                    if (property.optional) {
                        ", so $written will always be its default"
                    } else {
                        ", and $written has no default, so reading $type fails on every request that leaves it out"
                    }
                issues +=
                    Issue(
                        start = property.start,
                        end = property.end,
                        message =
                            "No markup declares the signal '${property.name}'$then. " +
                                "Check the name against the page, or drop the property." + outsideProject(switch),
                        severity = Severity.WARNING,
                        code = IssueCode.SIGNAL_NEVER_DECLARED,
                    )
            }
        }

        for (lookup in one.lookups) {
            read += lookup.name
            if (lookup.name in declared || notJudged(lookup.start, lookup.end, byCodecHint)) continue
            val outcome = if (lookup.asks) "is always false" else "read will always be null"
            issues +=
                Issue(
                    start = lookup.start,
                    end = lookup.end,
                    message =
                        "No markup declares the signal '${lookup.name}', so this $outcome. " +
                            "Check the name against the page." + outsideProject(switch),
                    severity = Severity.WARNING,
                    code = IssueCode.SIGNAL_NEVER_DECLARED,
                )
        }

        // The DSL writes a property's name in Kotlin, so one its codec writes under another is a signal the server never reads.
        for (naming in one.propertyNamings) {
            val c = resolve(one, naming.owner, byName).singleOrNull() ?: continue
            val p = c.properties.firstOrNull { it.kotlinName == naming.property } ?: continue
            issues +=
                Issue(
                    start = naming.start,
                    end = naming.end,
                    message =
                        "The codec writes ${naming.owner}.${naming.property} as the signal '${p.name}', and the DSL names " +
                            "the signal '${naming.property}'. " +
                            if (SignalNames.nameProblem(p.name) == null && '.' !in p.name) {
                                "Name the signal by a string instead, with ${p.name} for ${naming.property}, or drop the rename."
                            } else {
                                "Drop the rename, or rename it to letters, digits and _: no string names '${p.name}' in the DSL either."
                            },
                    severity = Severity.ERROR,
                    code = IssueCode.SIGNAL_PROPERTY_RENAMED,
                )
        }

        if (issues.isNotEmpty()) out[file] = issues
    }
    return SignalDriftReport(out, declared, read, byCodec)
}

/**
 * What the project knows about signals, which an editor's index holds: the driven port of
 * [projectSignalIssues], which asks each question only where its answer is needed.
 */
@InternalStreamlordApi
public interface ProjectSignals {
    /** Every signal the project defines, or null where that is not known. */
    public fun defined(): Set<String>?

    /** What the file asked about says about signals, or null where that is not known. */
    public fun own(): SignalFacts?

    /** What every other file says about signals. */
    public fun others(): Iterable<SignalFacts>

    /**
     * The drift check's issues for the file, where the host keeps them for what every file says now,
     * or null for them to be worked out from [own] and [others].
     */
    public fun drift(): List<Issue>? = null

    /**
     * How the editor names the switch that turns these checks off, with its article, as `the setting x`,
     * where a message sends the reader to it; null outside an editor.
     */
    public val switch: String? get() = null
}

/**
 * What the [project] says of the signals one file in [language] reads, the one entry both editors
 * ask: each of [refs] that reads a signal the project does not define, and in a Kotlin file each
 * signal it reads through a signals class or a lookup that no file declares.
 */
@InternalStreamlordApi
public fun projectSignalIssues(
    language: SourceLanguage,
    refs: List<SignalReference>,
    project: ProjectSignals,
): List<Issue> {
    val defined = if (refs.isEmpty()) null else project.defined()
    val own = if (language == SourceLanguage.KOTLIN) project.own() else null
    return defined?.let { unknownSignalIssues(refs, it, project.switch) }.orEmpty() +
        own
            // A file with no signals class and no lookup can report nothing, so the project is not asked.
            ?.takeIf { it.classes.isNotEmpty() || it.lookups.isNotEmpty() || it.propertyNamings.isNotEmpty() }
            ?.let { project.drift() ?: signalDriftIn(it, project::others, project.switch) }
            .orEmpty()
}
