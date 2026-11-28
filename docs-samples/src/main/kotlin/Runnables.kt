import io.github.markusaugust.streamlord.demo.RUNNABLES
import io.github.markusaugust.streamlord.demo.RUN_VALUE_MAX
import io.github.markusaugust.streamlord.demo.Runnable
import io.github.markusaugust.streamlord.demo.recordedOutput
import kotlinx.coroutines.runBlocking
import kotlinx.html.button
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
import java.io.File
import java.security.MessageDigest
import kotlin.system.exitProcess

/*
 * The Run buttons, held to the service that answers them.
 *
 * A ```kotlin fence marked `run=<id>` shows one of the demo's runnable examples, and its body is
 * the region between `// run:<id>` and `// end run` in demo's Runnable.kt: the code the button
 * runs. Locally a fence that differs is rewritten from the region; in CI it fails the build. So
 * there is one copy of the code, and the page shows it.
 *
 * Each example's panel is written to docs/src/generated/run/<id>.html: the values the reader may
 * choose, the button, and the output the example gives for its defaults, recorded by running the
 * route's own code. The site's remark step puts the panel after its fence. The service's address
 * is the one thing it fills in, since it differs between a local build and the published one.
 */

/** Where the site's remark step writes the service's address. */
const val RUN_SERVICE = "__SERVICE__"

/** Every region in [source], by id, without the marker lines and dedented to the marker's indent. */
fun runRegions(source: String): Map<String, String> {
    val regions = LinkedHashMap<String, String>()
    val lines = source.lines()
    val start = Regex("""^(\s*)// run:([a-z]+)\s*$""")
    var index = 0
    while (index < lines.size) {
        val match = start.find(lines[index])
        if (match == null) {
            index++
            continue
        }
        val indent = match.groupValues[1]
        val id = match.groupValues[2]
        val end =
            (index + 1 until lines.size).firstOrNull { lines[it].trim() == "// end run" }
                ?: error("Runnable.kt: the region run:$id never ends; close it with // end run")
        check(id !in regions) { "Runnable.kt: two regions are named run:$id" }
        regions[id] = lines.subList(index + 1, end).joinToString("\n") { it.removePrefix(indent).trimEnd() }
        index = end + 1
    }
    return regions
}

/** A fence that shows a runnable: the id it names, the line it opens on, and its body. */
data class RunFence(
    val id: String,
    val line: Int,
    val body: String,
)

private fun runIdOf(info: String): String? = info.split(" ").firstOrNull { it.startsWith("run=") }?.removePrefix("run=")

/** The `run=` fences in a page's text. */
fun runFences(text: String): List<RunFence> {
    val lines = text.lines()
    val fences = mutableListOf<RunFence>()
    var index = 0
    while (index < lines.size) {
        if (!lines[index].startsWith("```")) {
            index++
            continue
        }
        val info = lines[index].removePrefix("```").trim()
        val closing = (index + 1 until lines.size).firstOrNull { lines[it].startsWith("```") } ?: break
        val id = runIdOf(info)
        if (id != null) fences += RunFence(id, index + 1, lines.subList(index + 1, closing).joinToString("\n"))
        index = closing + 1
    }
    return fences
}

/**
 * [text] with every `run=` fence's body set to its region, and the problems found on the way.
 *
 * A fence also carries `recorded=` and the [digests] of its panel. Astro caches a rendered page
 * by its markdown, so a panel that changed under a page that did not would never reach it; the
 * digest makes a new recording a change to the page, and the site's build refuses a panel whose
 * digest the page does not name.
 */
fun syncRunFences(
    text: String,
    regions: Map<String, String>,
    digests: Map<String, String> = emptyMap(),
): Pair<String, List<String>> {
    val problems = mutableListOf<String>()
    val lines = text.lines().toMutableList()
    var index = 0
    while (index < lines.size) {
        if (!lines[index].startsWith("```")) {
            index++
            continue
        }
        val info = lines[index].removePrefix("```").trim()
        val closing = (index + 1 until lines.size).firstOrNull { lines[it].startsWith("```") } ?: break
        val id = runIdOf(info)
        if (id == null) {
            index = closing + 1
            continue
        }
        if (!info.startsWith("kotlin ")) problems += "line ${index + 1}: a run= fence is Kotlin, and its marker reads '$info'"
        if (info.split(" ").none { it == "sample=none" }) {
            problems += "line ${index + 1}: run=$id needs sample=none beside it; the demo compiles the code, not this module"
        }
        val region = regions[id]
        if (region == null) {
            problems += "line ${index + 1}: no runnable is named '$id'. Known: ${regions.keys.joinToString()}"
            index = closing + 1
            continue
        }
        digests[id]?.let { digest ->
            val tokens = info.split(" ").filterNot { it.startsWith("recorded=") } + "recorded=$digest"
            lines[index] = "```" + tokens.joinToString(" ")
        }
        val wanted = region.split("\n")
        repeat(closing - index - 1) { lines.removeAt(index + 1) }
        lines.addAll(index + 1, wanted)
        index += wanted.size + 2
    }
    return lines.joinToString("\n") to problems
}

/** The first twelve hex digits of the SHA-256 of [panel], as the site's remark step computes them. */
fun runDigest(panel: String): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(panel.toByteArray())
        .joinToString("") { "%02x".format(it) }
        .take(12)

/** The panel after an example's fence: the values, the button, and the recorded output. */
fun runPanel(
    runnable: Runnable<*>,
    recorded: String,
): String {
    val id = runnable.id
    val state = "\$run.$id"
    // An object of the expression language rather than JSON text, as the site's pages write theirs: keys
    // as names, which the analysis reads as declarations, and each value a JSON literal, which is one there too.
    val values =
        runnable.inputs.joinToString(", ") { input ->
            val value = input.default
            "${input.name}: " + if (value is Int) value.toString() else JsonPrimitive(value.toString()).toString()
        }
    val signals = "{run: {$id: {$values, _said: \"\"}}}"

    // The request's own life tells the page whether the service answered: a patch means it did, and an
    // error status or retries run out mean it did not, so the recorded output stays.
    val heard =
        "evt.detail.el === el && (evt.detail.type === 'datastar-patch-elements' ? ($state._said = 'live') : " +
            "['error', 'retries-failed'].includes(evt.detail.type) && ($state._said = 'recorded'))"
    val ask =
        "@post('$RUN_SERVICE/run/$id', {filterSignals: {include: /^run\\.$id\\./}, retryInterval: 500, retryMaxCount: 1})"
    val status =
        "$state._busy ? 'Running' : $state._said === 'live' ? 'The service answered just now' : 'Recorded when the page was built'"

    return createHTML(prettyPrint = false).div("run") {
        attributes["data-signals"] = signals
        div("run__inputs") {
            for (given in runnable.inputs) {
                val field = "run-$id-${given.name}"
                div("lt-field run__field") {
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
                            if (given.default is Int) {
                                type = kotlinx.html.InputType.number
                            } else {
                                type = kotlinx.html.InputType.text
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
        div("run__row") {
            button(classes = "lt-button") {
                type = kotlinx.html.ButtonType.button
                attributes["data-indicator"] = "run.$id._busy"
                attributes["data-attr:aria-busy"] = "$state._busy"
                attributes["data-on:datastar-fetch"] = heard
                attributes["data-on:click"] = ask
                +"Run"
            }
            p("run__status") {
                attributes["data-text"] = status
                +"Recorded when the page was built"
            }
        }
        p("run__note") {
            attributes["data-show"] = "$state._said === 'recorded'"
            attributes["style"] = "display: none"
            +"The service did not answer, so this is the result recorded when the page was built."
        }
        div("run__out") {
            this.id = "run-$id"
            attributes["aria-live"] = "polite"
            unsafe { +recorded }
        }
    }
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

    val missing = RUNNABLES.map { it.id }.toSet() - regions.keys
    for (id in missing) problems += "Runnable.kt: the example $id has no // run:$id region"

    val wanted = RUNNABLES.associate { "${it.id}.html" to runPanel(it, runBlocking { recordedOutput(it) }) + "\n" }
    val digests = RUNNABLES.associate { it.id to runDigest(wanted.getValue("${it.id}.html")) }

    for (page in pages.walkTopDown().filter { it.extension == "md" }.sortedBy { it.path }) {
        val text = page.readText()
        for (fence in runFences(text)) shown.getOrPut(fence.id) { mutableListOf() } += "${page.name}:${fence.line}"
        val (synced, found) = syncRunFences(text, regions, digests)
        problems += found.map { "${page.name} $it" }
        if (synced != text) {
            if (failOnChange) {
                stale += page.name
            } else {
                page.writeText(synced)
            }
        }
    }

    for (runnable in RUNNABLES) {
        val where = shown[runnable.id].orEmpty()
        if (where.isEmpty()) problems += "no page shows the runnable ${runnable.id}; add a ```kotlin sample=none run=${runnable.id} fence"
        if (where.size >
            1
        ) {
            problems += "the runnable ${runnable.id} is shown twice, at ${where.joinToString()}; its output id must be unique"
        }
    }

    target.mkdirs()
    for ((name, panel) in wanted) {
        val file = File(target, name)
        if (!file.exists() || file.readText() != panel) {
            if (failOnChange) {
                stale += "generated/run/$name"
            } else {
                file.writeText(panel)
            }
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
