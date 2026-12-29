package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.asciiLowercase
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.EventRules
import no.sobernetics.streamlord.core.json.JsonParser
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/*
 * The literal arguments of an SSE call, or of an answer that is no stream, that core refuses as it
 * runs, judged by core's own EventRules and said in its words. What the code computes is not judged.
 */

/** Core's SSE calls and answers, as the catalog lists them. */
private val EVENT_CALLS: Map<String, EventCallSpec> = Catalog.default.eventCalls

/** The names the calls core judges are written with: a companion's function by its own, `remove`. */
internal val eventCallNames: Set<String> = EVENT_CALLS.keys.map { it.substringAfterLast('.') }.toSet()

/** `500.milliseconds`, `(-1).seconds`, `1.5.seconds`: a number and a unit, as Kotlin's Duration extensions write it. */
private val DURATION =
    regex("""(-?)\s*\(?\s*(-?[\d_]+(\.[\d_]+)?)\s*\)?\s*\.\s*(nanoseconds|microseconds|milliseconds|seconds|minutes|hours|days)""")

private val UNITS =
    mapOf(
        "nanoseconds" to DurationUnit.NANOSECONDS,
        "microseconds" to DurationUnit.MICROSECONDS,
        "milliseconds" to DurationUnit.MILLISECONDS,
        "seconds" to DurationUnit.SECONDS,
        "minutes" to DurationUnit.MINUTES,
        "hours" to DurationUnit.HOURS,
        "days" to DurationUnit.DAYS,
    )

/** The duration [text] writes as a literal, or null where it is anything else. */
private fun durationLiteral(text: String): Duration? {
    val t = text.trim()
    if (t == "Duration.ZERO" || t == "ZERO") return Duration.ZERO
    if (t == "Duration.INFINITE" || t == "INFINITE") return Duration.INFINITE
    val m = DURATION.matchEntire(t) ?: return null
    val unit = UNITS.getValue(m.groupValues[4])
    val digits = m.groupValues[2].replace("_", "")
    val sign = if (m.groupValues[1] == "-") -1 else 1
    return if (m.groupValues[3].isEmpty()) {
        digits.toLongOrNull()?.let { (sign * it).toDuration(unit) }
    } else {
        digits.toDoubleOrNull()?.let { (sign * it).toDuration(unit) }
    }
}

/** [s] where it holds no template and is closed. */
private fun plain(s: KotlinString?): KotlinString? = s?.takeIf { !it.unterminated && it.interpolations.isEmpty() }

/** The string literal [arg] is, where it holds no template and is closed. */
private fun literal(arg: Arg?): KotlinString? = plain(arg?.string)

/**
 * The issues of the literal arguments of [site], an SSE call or an answer, that core refuses as it
 * runs, where [calls] says it is Streamlord's. The selector of a patch is read where [selector]
 * says, as the markup's check reads it. [prefix] is the
 * attribute prefix, which names the effect attribute that removes a script once it has run.
 */
@OptIn(InternalStreamlordApi::class)
internal fun eventArgumentIssues(
    site: CallSite,
    selector: Arg?,
    calls: EventCalls,
    prefix: String,
    page: PageNames,
): List<Issue> {
    val name = calls.nameOf(site) ?: return emptyList()
    val call = EVENT_CALLS.getValue(name)
    if (!calls.named(site)) return emptyList()
    val out = ArrayList<Issue>()

    fun refused(
        start: Int,
        end: Int,
        problem: String?,
        code: IssueCode = IssueCode.EVENT_REFUSED,
        advice: String = "",
    ) {
        if (problem != null) out += Issue(start, end, "$name throws: $problem.$advice", Severity.ERROR, code)
    }

    fun selectorIssue(
        s: KotlinString?,
        field: String,
    ) {
        s ?: return
        val line = EventRules.selector(s.text, field)
        if (line != null) {
            val blank = s.text.isBlank()
            val advice =
                when {
                    blank -> ""
                    s.raw && '\n' !in s.text.trim() -> " Put it on one line, or add .trim()."
                    else -> " Put it on one line."
                }
            refused(s.start, s.end, line, if (blank) IssueCode.BLANK_SELECTOR else IssueCode.SELECTOR_NEWLINE, advice)
        } else if (call.response && EventRules.headerSelector(s.text) != null) {
            refused(s.start, s.end, EventRules.headerSelector(s.text))
        } else if (calls.ours(site)) {
            bareSelectorIssue(s, page)?.let { out += it }
        }
    }
    val takes = call.takes ?: return out
    val first = site.named(takes) ?: site.positional.firstOrNull().takeIf { !site.trailingLambda || takes != "elements" }
    // A removal's selector is judged on a receiver of any name, as it always was; the rest only where the receiver says a stream.
    if (takes == "selector") selectorIssue(literal(first), "selector")
    if (!calls.ours(site)) return out
    when (takes) {
        "elements" -> {
            selectorIssue(literal(selector), "selector")
        }

        "signals" -> {
            literal(first)?.let {
                // Text that is no JSON at all, `{a: 1}`: what else is refused, the reason names.
                val json = runCatching { JsonParser.parse(it.text) }.isSuccess
                val advice = if (json) "" else " Write strict JSON, such as {\"count\": 1}, or pairs, patchSignals(\"count\" to 1)."
                refused(it.start, it.end, EventRules.signals(it.text), advice = advice)
            }
        }

        "url" -> {
            literal(first)?.let { refused(it.start, it.end, EventRules.redirect(it.text)) }
        }

        // A hyphen has an issue of its own, with the name to write instead.
        "signalNames" -> {
            for ((s, why) in removalRefusals(site)) if ('-' !in s.text) refused(s.start, s.end, why)
        }

        "script" -> {
            literal(first)?.let { refused(it.start, it.end, EventRules.script(it.text)) }
            // An event takes autoRemove second and the attributes third, an answer its attributes second.
            // An autoRemove the code computes may be false, so the effect attribute is judged only beside a literal.
            val removes = if (call.response) null else site.named("autoRemove") ?: site.positional.getOrNull(1)
            val autoRemove = !call.response && (removes == null || removes.text.trim() == "true")
            val attributes = site.named("attributes") ?: site.positional.getOrNull(if (call.response) 1 else 2)
            val at = attributes?.start ?: 0
            val effect = prefix + "effect"
            for (pair in attributes?.let { literalPairs(it.text) }.orEmpty()) {
                plain(pair.key)?.let { refused(at + it.start, at + it.end, EventRules.scriptAttributeName(it.text, autoRemove, effect)) }
                if (call.response) plain(pair.value)?.let { refused(at + it.start, at + it.end, EventRules.scriptAttributeValue(it.text)) }
            }
        }
    }
    if (takes == "elements" || takes == "selector") {
        selectorIssue(literal(site.named("viewTransitionSelector")), "viewTransitionSelector")
        transitionOff(site, takes)?.let { out += it }
    }
    if (call.stream) {
        literal(site.named("eventId"))?.let { refused(it.start, it.end, EventRules.eventId(it.text)) }
        site.named("retry")?.let { arg -> durationLiteral(arg.text)?.let { refused(arg.start, arg.end, EventRules.retry(it)) } }
    }
    return out
}

/**
 * `selector = "list"`, an id or a class without its `#` or its dot: a word alone matches elements of that name, and HTML has
 * none of this one. A name with a hyphen may be a custom element's, and is told only where the [page] gives an element that id.
 */
private fun bareSelectorIssue(
    s: KotlinString,
    page: PageNames,
): Issue? {
    val word = s.text.trim()
    if (!namesNoElement(word)) return null
    if (page.hasElement(word) || ('-' in word && !page.hasId(word))) return null
    val at = s.toSource(s.text.indexOf(word), s.text.indexOf(word) + word.length)
    val id = Fix("Change to #$word", at.first, at.first, "#", preferred = page.hasId(word))
    val cls = Fix("Change to .$word", at.first, at.first, ".", preferred = page.hasClass(word))
    return Issue(
        s.start,
        s.end,
        "The selector $word matches elements named <$word>, and HTML has none. Write #$word for an id, or .$word for a class.",
        Severity.WARNING,
        IssueCode.SELECTOR_ELEMENT,
        if (page.hasClass(word) && !page.hasId(word)) listOf(cls, id) else listOf(id, cls),
    )
}

/** Whether the selector [word] is a name alone, and that of no element of HTML or SVG. A custom element's has a hyphen. */
internal fun namesNoElement(word: String): Boolean =
    BARE_WORD.matchEntire(word) != null && word.asciiLowercase().let { it !in HTML_ELEMENTS && it !in OTHER_ELEMENTS && !isSvgElement(it) }

/** The elements browsers know beside [HTML_ELEMENTS]: HTML's obsolete and newest ones, and MathML's. */
private val OTHER_ELEMENTS =
    (
        "acronym applet basefont bgsound big blink center dir font frame frameset geolocation image isindex keygen listing marquee " +
            "menuitem multicol nextid nobr noembed noframes param permission plaintext portal rb rtc selectedcontent spacer strike tt " +
            "xmp annotation annotation-xml maction math menclose merror mfenced mfrac mi mmultiscripts mn mo mover mpadded mphantom " +
            "mprescripts mroot mrow ms mspace msqrt mstyle msub msubsup msup mtable mtd mtext mtr munder munderover none semantics"
    ).split(' ').toSet()

private val BARE_WORD = regex("""[A-Za-z][\w-]*""")

/**
 * A `viewTransitionSelector` that [site] gives without `useViewTransition = true`: the client reads
 * the selector only inside a view transition (patchElements.ts), so it does nothing. A call that may
 * give `useViewTransition` by position, the fifth argument of a patch or the second of a removal, is
 * left alone, and so is one that computes it.
 */
private fun transitionOff(
    site: CallSite,
    takes: String,
): Issue? {
    val selector = site.named("viewTransitionSelector")?.takeIf { it.text.trim() != "null" } ?: return null
    val use = site.named("useViewTransition")
    val position =
        when {
            takes == "selector" -> 1
            site.trailingLambda -> 3
            else -> 4
        }
    if ((use != null && use.text.trim() != "false") || (use == null && site.positional.size > position)) return null
    val fix =
        if (use != null) {
            Fix("Change to true", use.start, use.end, "true")
        } else {
            Fix("Add useViewTransition = true", selector.end, selector.end, ", useViewTransition = true")
        }
    return Issue(
        selector.start,
        selector.end,
        "Datastar reads viewTransitionSelector only in a view transition, so it does nothing without useViewTransition = true.",
        Severity.WARNING,
        IssueCode.SELECTOR_WITHOUT_TRANSITION,
        listOf(fix),
    )
}

/**
 * The issue of [elements] where it is blank and core refuses it as nothing to patch in [mode]. Only
 * its blankness is read: the markup of a Kotlin string is not.
 */
@OptIn(InternalStreamlordApi::class)
internal fun blankElementsIssue(
    site: CallSite,
    calls: EventCalls,
    elements: KotlinString,
    mode: ElementPatchMode,
    selector: Arg?,
): Issue? {
    val name = calls.nameOf(site) ?: return null
    if (plain(elements)?.text?.isBlank() != true) return null
    // A selector the code computes is taken to be one, which judges the fewest elements as none.
    val given = selector?.text?.takeIf { it != "null" }?.let { literal(selector)?.text ?: "#" }
    val problem = EventRules.elements(elements.text, mode, given, null, EVENT_CALLS.getValue(name).response) ?: return null
    val advice =
        if (EVENT_CALLS.getValue(name).stream && mode != ElementPatchMode.INNER) {
            " To remove an element, call removeElements(\"#id\"). To empty one, use mode = ElementPatchMode.INNER."
        } else {
            ""
        }
    return Issue(elements.start, elements.end, "$name throws: $problem.$advice", Severity.ERROR, IssueCode.EVENT_REFUSED)
}

/** The message of a patch in [mode] that [site] makes without a selector, in core's words. */
@OptIn(InternalStreamlordApi::class)
internal fun modeWithoutSelector(
    site: CallSite,
    calls: EventCalls,
    mode: ElementPatchMode,
): String? = EventRules.modeWithoutSelector(mode)?.let { "${calls.nameOf(site) ?: site.name} throws: $it." }

/** A receiver named as a stream is: `sse`, `stream`, `datastarStream`. */
private val STREAM_RECEIVER = regex("""(?i)sse|stream|datastar""")
private val RECEIVER_NAME = regex("""[A-Za-z_][A-Za-z0-9_]*$""")
private const val STREAMLORD = "no.sobernetics.streamlord."
private const val STREAM_TYPE = "DatastarStream"

/** Ktor's call and its routing call, which `respondElements` and the rest extend. */
private val KTOR_CALLS = setOf("ApplicationCall", "RoutingCall")

/** A class of the file that implements core's stream: `class Recording : DatastarStream`, after its constructor if any. */
private val STREAM_CLASS =
    regex("""\b(?:class|object)\s+([A-Z][A-Za-z0-9_]*)(?:\s*\([^()]*(?:\([^()]*\)[^()]*)*\))?\s*:[^{\n]*\b$STREAM_TYPE\b""")

/** The name written before the `.` of [site] in [src], `PatchElements` of `PatchElements.remove(...)`; "" with no `.`, null with no name. */
private fun receiver(
    src: String,
    code: BooleanArray,
    site: CallSite,
): String? {
    var i = codeBefore(src, code, site.nameStart)
    if (i < 0 || src[i] != '.') return ""
    i--
    if (i >= 0 && src[i] == '?') i--
    return RECEIVER_NAME.find(src.substring(maxOf(0, i - 80), i + 1))?.value
}

/** The name [site] has among core's calls in [src], a companion's function as `PatchElements.remove`, or null with none. */
internal fun eventCallName(
    src: String,
    code: BooleanArray,
    site: CallSite,
): String? {
    val qualified = receiver(src, code, site)?.takeIf { it.isNotEmpty() }?.let { "$it.${site.name}" }
    return qualified?.takeIf { it in EVENT_CALLS } ?: site.name.takeIf { it in EVENT_CALLS }
}

/** The names core's removals of signals are written with: `removeSignals`, and the companion's `remove`. */
internal val removalCallNames: Set<String> =
    EVENT_CALLS
        .filter {
            it.value.takes == "signalNames"
        }.keys
        .map { it.substringAfterLast('.') }
        .toSet()

/**
 * The literal names [site], a removal of signals, hands core, each with why core refuses it as it
 * takes them together: a name under another one removed is left out.
 */
@OptIn(InternalStreamlordApi::class)
internal fun removalRefusals(site: CallSite): List<Pair<KotlinString, String>> {
    val names = site.positional.mapNotNull { literal(it) }
    return names.zip(EventRules.removedSignals(names.map { it.text })).mapNotNull { (s, why) -> why?.let { s to it } }
}

/** Whether [site] in [src] is, by its name and receiver, core's removal of signals. */
internal fun removesSignals(
    src: String,
    code: BooleanArray,
    site: CallSite,
): Boolean = eventCallName(src, code, site)?.let { EVENT_CALLS[it]?.takes } == "signalNames"

/**
 * Which calls of [src] are Streamlord's SSE calls and answers, read once for the file. A call may be
 * ([named]) when the file imports something of Streamlord's, does not declare the name or import it
 * from elsewhere ([shadowsCore]), the companion's name for a companion's function, and does not
 * declare the receiver with a type other than a stream's. It is ([ours]) when the receiver is
 * declared a stream, or the file declares no type of it and it is none, `this`, a receiver named as
 * a stream (`sse`, `stream`, `datastar` in any case), or `call` for Ktor's `respond*`.
 */
internal class EventCalls(
    private val src: String,
    private val code: BooleanArray,
) {
    private val imports =
        src
            .lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map {
                it
                    .removePrefix("import ")
                    .substringBefore("//")
                    .trim()
                    .removeSuffix(";")
                    .trim()
            }.toList()
    private val streamlord = imports.any { it.startsWith(STREAMLORD) }
    private val shadowed = HashMap<String, Boolean>()

    fun nameOf(site: CallSite): String? = eventCallName(src, code, site)

    /**
     * Whether [site] may be core's call: the file imports Streamlord and takes the name from nowhere
     * else, and the receiver, where the file declares its type, is a stream.
     */
    fun named(site: CallSite): Boolean {
        if (!streamlord) return false
        val declared = nameOf(site)?.substringBefore('.') ?: return false
        val elsewhere =
            shadowed.getOrPut(declared) {
                shadowsCore(src, declared) && imports.none { it.startsWith(STREAMLORD) && it.endsWith(".$declared") }
            }
        return !elsewhere && streamReceiver(site) != false
    }

    private val declarations by lazy(LazyThreadSafetyMode.NONE) { Declarations(src) }

    /** Core's stream type, and the classes of the file that implement it, a test's fake among them. */
    private val streamTypes by lazy(LazyThreadSafetyMode.NONE) { setOf(STREAM_TYPE) + STREAM_CLASS.findAll(src).map { it.groupValues[1] } }

    /**
     * Whether the receiver of [site] is one core's calls are made on, by the type the file declares it
     * with: a stream, or Ktor's call for its `respond*`; null where the file declares none.
     */
    private fun streamReceiver(site: CallSite): Boolean? {
        val type = receiverType(site) ?: return null
        return type in streamTypes || (site.name.startsWith("respond") && type in KTOR_CALLS)
    }

    /** The type the file declares the receiver of [site] with; null where it declares none. */
    fun receiverType(site: CallSite): String? =
        receiver(src, code, site)?.takeIf { it.isNotEmpty() && it != "this" }?.let { declarations.typeOf(it, site.nameStart) }

    /** Whether [site] is core's call as far as the text shows: [named], and on a receiver that is a stream's or a companion's. */
    fun ours(site: CallSite): Boolean {
        if (!named(site)) return false
        if ('.' in nameOf(site)!! || streamReceiver(site) == true) return true
        val receiver = receiver(src, code, site) ?: return false
        return receiver.isEmpty() || receiver == "this" || STREAM_RECEIVER.containsMatchIn(receiver) ||
            (receiver == "call" && site.name.startsWith("respond"))
    }
}
