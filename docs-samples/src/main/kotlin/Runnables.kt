import kotlinx.coroutines.runBlocking
import kotlinx.html.ButtonType
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.code
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.stream.createHTML
import kotlinx.html.unsafe
import kotlinx.serialization.json.JsonPrimitive
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.PatchElements
import no.sobernetics.streamlord.demo.RUNNABLES
import no.sobernetics.streamlord.demo.RUN_VALUE_MAX
import no.sobernetics.streamlord.demo.Runnable
import no.sobernetics.streamlord.demo.recordedEvents
import java.io.File
import kotlin.system.exitProcess

/*
 * The Run buttons, held to the service that answers them.
 *
 * A ```kotlin fence marked `run=<id>` shows one of the demo's runnable examples, and its body is
 * the region between `// run:<id>` and `// end run` in demo's Runnable.kt: the whole of the code
 * that example runs. Locally a fence that differs is rewritten from the region; in CI it fails the
 * build. So there is one copy of the code, and the page shows it.
 *
 * Each example's panel is written to docs/src/generated/run/<id>.html: the values the reader may
 * choose, the button, and the output the example gives for its defaults, recorded by running the
 * route's own code. The site's remark step puts the panel after its fence and fills in the
 * service's address, which differs between a local build and the published one.
 */

/** Where the site's remark step writes the service's address. */
const val RUN_SERVICE = "__SERVICE__"

private val REGION_START = Regex("""^(\s*)// run:([a-z]+)\s*$""")
private val RUNNABLE_CALL = Regex("""\bRunnable\(\s*"([a-z]+)"""")

/**
 * Every region in [source], by id, without the marker lines and dedented to the marker's indent.
 *
 * A region is tied to its example by where it stands: inside `Runnable("<id>", ...)`, starting on
 * the line after that example's lambda opens and ending on the line before it closes, so a marker
 * moved to another example, or a line of the code left out of the region, fails here.
 */
fun runRegions(source: String): Map<String, String> {
    val regions = LinkedHashMap<String, String>()
    val lines = source.lines()
    val offsets = lines.runningFold(0) { at, line -> at + line.length + 1 }
    val calls = RUNNABLE_CALL.findAll(source).map { Call(it.groupValues[1], it.range.first, callEnd(source, it.range.first)) }.toList()
    var index = 0
    while (index < lines.size) {
        val match = REGION_START.find(lines[index])
        if (match == null) {
            index++
            continue
        }
        val indent = match.groupValues[1]
        val id = match.groupValues[2]
        val end =
            (index + 1 until lines.size).firstOrNull { lines[it].trim() == "// end run" }
                ?: error("Runnable.kt: the region run:$id never ends; close it with // end run")

        val at = offsets[index]
        val call = calls.lastOrNull { at in it.start..it.end } ?: error("Runnable.kt: run:$id is in no Runnable(...)")
        check(call.id == id) { "Runnable.kt: run:$id sits in Runnable(\"${call.id}\", ...)" }
        check(offsets[end] < call.end) { "Runnable.kt: run:$id ends outside Runnable(\"$id\", ...)" }
        check(lines[index - 1].trimEnd().endsWith("->")) {
            "Runnable.kt: run:$id does not start where its code does; the line before it must open the lambda"
        }
        check(lines.getOrNull(end + 1)?.trim()?.trimEnd(',', ')') == "}") {
            "Runnable.kt: run:$id does not end where its code does; the line after // end run must close the lambda"
        }
        check(id !in regions) { "Runnable.kt: two regions are named run:$id" }

        regions[id] = lines.subList(index + 1, end).joinToString("\n") { it.removePrefix(indent).trimEnd() }
        index = end + 1
    }
    return regions
}

/** A `Runnable("<id>", ...) { ... }` call, from its name to the end of its trailing lambda. */
private class Call(
    val id: String,
    val start: Int,
    val end: Int,
)

/**
 * Where the call starting at [start] ends: past its parentheses and the lambda that follows them,
 * counted with the brackets in strings, characters and comments left out, since the examples'
 * markup holds brackets of its own.
 */
private fun callEnd(
    source: String,
    start: Int,
): Int {
    val parenthesis = closing(source, source.indexOf('(', start), '(', ')')
    val lambda = (parenthesis + 1 until source.length).firstOrNull { !source[it].isWhitespace() }
    return if (lambda != null && source[lambda] == '{') closing(source, lambda, '{', '}') else parenthesis
}

/** The index of the [close] that matches the [open] at [from]. */
private fun closing(
    source: String,
    from: Int,
    open: Char,
    close: Char,
): Int {
    var depth = 0
    var at = from
    while (at < source.length) {
        when {
            source.startsWith("\"\"\"", at) -> at = source.indexOf("\"\"\"", at + 3).let { if (it < 0) source.length else it + 2 }
            source[at] == '"' -> at = closingQuote(source, at, '"')
            source[at] == '\'' -> at = closingQuote(source, at, '\'')
            source.startsWith("//", at) -> at = source.indexOf('\n', at).let { if (it < 0) source.length else it }
            source.startsWith("/*", at) -> at = source.indexOf("*/", at + 2).let { if (it < 0) source.length else it + 1 }
            source[at] == open -> depth++
            source[at] == close -> if (--depth == 0) return at
        }
        at++
    }
    return source.length
}

/** The index of the quote that closes the literal opening at [open], past escaped ones. */
private fun closingQuote(
    source: String,
    open: Int,
    quote: Char,
): Int {
    var at = open + 1
    while (at < source.length && source[at] != quote) at += if (source[at] == '\\') 2 else 1
    return at
}

/** A fenced block as markdown reads one: its lines, its indent, its info string and its body. */
private class Fence(
    val open: Int,
    val close: Int,
    val indent: String,
    val info: String,
    val body: List<String>,
)

private val FENCE_OPEN = Regex("""^( *)(`{3,}|~{3,})(.*)$""")

private val COMMENT_OPEN = Regex("""^ {0,3}<!--""")

/**
 * Every fenced block in [lines] as markdown reads the top level of a page: opened by ``` or ~~~
 * indented at most three spaces, and closed by a run of the same, as long or longer. A fence
 * indented four or more is an indented code block, and one inside an HTML comment is the
 * comment's text, so neither is a fence. A Run fence nested in a list or a quote is refused by
 * the site's remark step, so the top level is all there is to read.
 */
private fun fences(lines: List<String>): List<Fence> {
    val found = mutableListOf<Fence>()
    var index = 0
    while (index < lines.size) {
        if (COMMENT_OPEN.containsMatchIn(lines[index])) {
            val after = lines[index].substringAfter("<!--")
            index =
                if ("-->" in after) index + 1 else (index + 1 until lines.size).firstOrNull { "-->" in lines[it] }?.plus(1) ?: lines.size
            continue
        }
        val open = FENCE_OPEN.find(lines[index])
        // A backtick fence's info string may not hold a backtick; then it is inline code, not a fence.
        if (open == null || open.groupValues[1].length > 3 || (open.groupValues[2][0] == '`' && '`' in open.groupValues[3])) {
            index++
            continue
        }
        val (indent, run, info) = open.destructured
        val closing =
            (index + 1 until lines.size).firstOrNull {
                val line = lines[it].trim()
                line.startsWith(run) && line.all { char -> char == run[0] }
            } ?: lines.size
        val body = lines.subList(index + 1, closing).map { it.removePrefix(indent) }
        found += Fence(index, closing, indent, info.trim(), body)
        index = closing + 1
    }
    return found
}

private fun runIdOf(info: String): String? = info.split(" ").firstOrNull { it.startsWith("run=") }?.removePrefix("run=")

/** A fence that shows a runnable: the id it names, the line it opens on, and its body. */
data class RunFence(
    val id: String,
    val line: Int,
    val body: String,
)

/** The `run=` fences in a page's text. */
fun runFences(text: String): List<RunFence> =
    fences(text.lines()).mapNotNull { fence ->
        runIdOf(fence.info)?.let { RunFence(it, fence.open + 1, fence.body.joinToString("\n")) }
    }

/** [text] with every `run=` fence's body set to its region, and the problems found on the way. */
fun syncRunFences(
    text: String,
    regions: Map<String, String>,
): Pair<String, List<String>> {
    val problems = mutableListOf<String>()
    val lines = text.lines().toMutableList()
    // From the last, so that a rewritten body does not move the fences still to come.
    for (fence in fences(lines).reversed()) {
        val id = runIdOf(fence.info) ?: continue
        if (fence.info.substringBefore(" ") != "kotlin") problems += "line ${fence.open + 1}: a run= fence is Kotlin, not '${fence.info}'"
        val region = regions[id]
        if (region == null) {
            problems += "line ${fence.open + 1}: no runnable is named '$id'. Known: ${regions.keys.joinToString()}"
            continue
        }
        repeat(fence.close - fence.open - 1) { lines.removeAt(fence.open + 1) }
        lines.addAll(fence.open + 1, region.split("\n").map { if (it.isEmpty()) it else fence.indent + it })
    }
    return lines.joinToString("\n") to problems.reversed()
}

/**
 * [markup] with [patch] applied as the browser applies it to the element its `#id` selector names:
 * what a recorded wall shows after the example's own patch. Outer morphs the element into the new
 * one and replace swaps it, which leave the same markup when the new element shares nothing with it.
 */
fun applyPatch(
    markup: String,
    patch: PatchElements,
): String {
    val id = requireNotNull(patch.selector?.removePrefix("#")) { "a patch the wall can apply names its element by #id" }
    val open = Regex("""<([a-z][a-z0-9]*)\b[^>]*\bid="${Regex.escape(id)}"[^>]*>""").find(markup) ?: error("no element #$id")
    val tag = Regex("""<(/?)${open.groupValues[1]}\b[^>]*>""")
    var depth = 1
    var after = open.range.last + 1
    var closeStart = after
    while (depth > 0) {
        val next = tag.find(markup, after) ?: error("#$id never closes")
        depth += if (next.groupValues[1] == "/") -1 else 1
        closeStart = next.range.first
        after = next.range.last + 1
    }
    val start = open.range.first
    val inside = open.range.last + 1
    val new = patch.elements.orEmpty()
    return when (patch.mode) {
        ElementPatchMode.OUTER, ElementPatchMode.REPLACE -> markup.replaceRange(start, after, new)
        ElementPatchMode.INNER -> markup.replaceRange(inside, closeStart, new)
        ElementPatchMode.PREPEND -> markup.replaceRange(inside, inside, new)
        ElementPatchMode.APPEND -> markup.replaceRange(closeStart, closeStart, new)
        ElementPatchMode.BEFORE -> markup.replaceRange(start, start, new)
        ElementPatchMode.AFTER -> markup.replaceRange(after, after, new)
        ElementPatchMode.REMOVE -> markup.replaceRange(start, after, "")
    }
}

/** The output the page is built with: the report for the defaults, with any patch the browser applies to it applied. */
fun recordedOutput(runnable: Runnable<*>): String {
    val events = runBlocking { recordedEvents(runnable) }
    val report = (events.first() as PatchElements).elements.orEmpty()
    return events.drop(1).filterIsInstance<PatchElements>().fold(report, ::applyPatch)
}

private fun literal(value: Any): String = if (value is Int) value.toString() else JsonPrimitive(value.toString()).toString()

/** The panel after an example's fence: the values, the button, one line of status, and the recorded output. Its expressions are named by the runnable's id, which this project writes. */
@Suppress("KotlinInterpolationInspection")
fun runPanel(
    runnable: Runnable<*>,
    recorded: String,
): String {
    val id = runnable.id
    val state = "\$run.$id"
    // An object of the expression language rather than JSON text, as the site's pages write theirs: keys
    // as names, which the analysis reads as declarations, and each value a JSON literal, which is one there too.
    val values = runnable.inputs.joinToString(", ") { "${it.name}: ${literal(it.default)}" }
    val signals = "{run: {$id: {$values, _said: \"\", _shown: \"recorded\"}}}"

    // The request's life says which line of status is true. A patch is the service answering. A 4xx
    // is the service refusing the request, except a 404, which is a service without this route,
    // as the deployed one is until a release: that and a 5xx or the retries running out are no answer.
    val heard =
        "evt.detail.el === el && (evt.detail.type === 'datastar-patch-elements' ? ($state._said = 'live', $state._shown = 'live') : " +
            "evt.detail.type === 'error' && /^4/.test(evt.detail.argsRaw.status) && evt.detail.argsRaw.status !== '404' ? " +
            "($state._said = 'refused') : ['error', 'retries-failed'].includes(evt.detail.type) && ($state._said = 'offline'))"
    val ask =
        "@post('$RUN_SERVICE/run/$id', {filterSignals: {include: /^run\\.$id\\./}, retryInterval: 500, retryMaxCount: 1})"

    // One line of status at a time. Each says which output is below it, since after a failure the
    // inputs may hold values the output was not made with.
    val lines =
        listOf(
            "!$state._busy && $state._said === ''" to null,
            "$state._busy" to "Running.",
            "!$state._busy && $state._said === 'live'" to "The service answered just now.",
            "!$state._busy && $state._said === 'refused' && $state._shown === 'recorded'" to
                "The service refused the request; below is the recording with the values first shown.",
            "!$state._busy && $state._said === 'refused' && $state._shown === 'live'" to
                "The service refused the request; below is its last answer.",
            "!$state._busy && $state._said === 'offline' && $state._shown === 'recorded'" to
                "The service did not answer; below is the recording with the values first shown.",
            "!$state._busy && $state._said === 'offline' && $state._shown === 'live'" to
                "The service did not answer; below is its last answer.",
        )

    return createHTML(prettyPrint = false).div("runnable") {
        attributes["data-signals"] = signals
        div("runnable__inputs") {
            for (given in runnable.inputs) {
                val field = "run-$id-${given.name}"
                div("lt-field runnable__field") {
                    label("lt-label") {
                        htmlFor = field
                        +given.name
                    }
                    if (given.options.isNotEmpty()) {
                        select("lt-select") {
                            this.id = field
                            attributes["data-bind"] = "run.$id.${given.name}"
                            for (choice in given.options) {
                                option {
                                    value = choice
                                    if (choice == given.default) selected = true
                                    +choice
                                }
                            }
                        }
                    } else {
                        input(classes = "lt-input") {
                            this.id = field
                            val range = given.range
                            if (given.default is Int) {
                                type = InputType.number
                                attributes["step"] = "1"
                                if (range != null) {
                                    attributes["min"] = range.first.toString()
                                    attributes["max"] = range.last.toString()
                                }
                            } else {
                                type = InputType.text
                                maxLength = RUN_VALUE_MAX.toString()
                            }
                            value = given.default.toString()
                            attributes["spellcheck"] = "false"
                            attributes["data-bind"] = "run.$id.${given.name}"
                        }
                    }
                }
            }
        }
        div("runnable__row") {
            button(classes = "lt-button") {
                type = ButtonType.button
                attributes["data-indicator"] = "run.$id._busy"
                attributes["data-attr:aria-busy"] = "$state._busy"
                attributes["data-on:datastar-fetch"] = heard
                attributes["data-on:click"] = ask
                +"Run"
            }
            div("runnable__status") {
                attributes["aria-live"] = "polite"
                for ((shown, text) in lines) {
                    p {
                        attributes["data-show"] = shown
                        if (text == null) {
                            +"Recorded when the page was built, with "
                            runnable.inputs.forEachIndexed { index, given ->
                                if (index > 0) +", "
                                code { +"${given.name} = ${literal(given.default)}" }
                            }
                            +"."
                        } else {
                            attributes["style"] = "display: none"
                            +text
                        }
                    }
                }
            }
        }
        div("runnable__out") {
            this.id = "run-$id"
            unsafe { +recorded }
        }
    }
}

/**
 * The ids the fence check found on each page, by its path under the pages folder: written beside the
 * panels as pages.json, so the site's remark step fails a page whose panels markdown reads otherwise.
 */
fun runPages(onPage: Map<String, List<String>>): String {
    // Laid out as the site's formatter lays out JSON, so its lint passes the file as written.
    if (onPage.isEmpty()) return "{}"
    val entries =
        onPage.toSortedMap().map { (page, ids) ->
            "  ${JsonPrimitive(page)}: [${ids.joinToString(", ") { JsonPrimitive(it).toString() }}]"
        }
    return entries.joinToString(",\n", "{\n", "\n}")
}

/**
 * Holds the fences to the regions and writes the panels.
 *
 * args: the pages, Runnable.kt, the folder the panels go in, and `fail` to fail on a change
 * rather than write it, which is what CI passes.
 */
fun main(args: Array<String>) {
    val pages = File(args[0])
    val regions = runRegions(File(args[1]).readText())
    val target = File(args[2])
    val failOnChange = args.getOrNull(3) == "fail"

    val problems = mutableListOf<String>()
    val stale = mutableListOf<String>()
    val shown = mutableMapOf<String, MutableList<String>>()

    for (id in RUNNABLES.map { it.id }.toSet() - regions.keys) problems += "Runnable.kt: the example $id has no // run:$id region"

    val onPage = sortedMapOf<String, MutableList<String>>()
    for (page in pages.walkTopDown().filter { it.extension == "md" }.sortedBy { it.path }) {
        val text = page.readText()
        for (fence in runFences(text)) {
            shown.getOrPut(fence.id) { mutableListOf() } += "${page.name}:${fence.line}"
            onPage.getOrPut(page.relativeTo(pages).invariantSeparatorsPath) { mutableListOf() } += fence.id
        }
        val (synced, found) = syncRunFences(text, regions)
        problems += found.map { "${page.name} $it" }
        if (synced != text) {
            if (failOnChange) stale += page.name else page.writeText(synced)
        }
    }

    for (runnable in RUNNABLES) {
        val where = shown[runnable.id].orEmpty()
        when {
            where.isEmpty() -> problems += "no page shows ${runnable.id}; add a ```kotlin run=${runnable.id} fence"
            where.size > 1 -> problems += "${runnable.id} is shown twice, at ${where.joinToString()}; its output id must be unique"
        }
    }

    target.mkdirs()
    val wanted =
        RUNNABLES.associate { "${it.id}.html" to runPanel(it, recordedOutput(it)) + "\n" } +
            ("pages.json" to runPages(onPage) + "\n")
    for ((name, panel) in wanted) {
        val file = File(target, name)
        if (!file.exists() || file.readText() != panel) {
            if (failOnChange) stale += "generated/run/$name" else file.writeText(panel)
        }
    }
    for (file in target.listFiles().orEmpty().filter { it.name !in wanted }) {
        if (failOnChange) stale += "generated/run/${file.name}" else file.delete()
    }

    if (problems.isNotEmpty()) {
        System.err.println("The Run buttons do not match the demo:\n" + problems.joinToString("\n") { "  $it" })
        exitProcess(1)
    }
    if (stale.isNotEmpty()) {
        System.err.println(
            "The Run buttons are stale on ${stale.joinToString(", ")}. " +
                "Run ./gradlew :docs-samples:checkDocSamples locally and commit what it rewrites.",
        )
        exitProcess(1)
    }
    println("${RUNNABLES.size} Run buttons match the demo, and their recorded output is current.")
}
