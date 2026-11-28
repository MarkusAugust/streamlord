package io.github.markusaugust.streamlord.demo

import io.github.markusaugust.streamlord.core.StreamlordException
import io.github.markusaugust.streamlord.core.domain.DatastarEvent
import io.github.markusaugust.streamlord.core.domain.ElementPatchMode
import io.github.markusaugust.streamlord.core.domain.PatchElements
import io.github.markusaugust.streamlord.core.domain.Trusted
import io.github.markusaugust.streamlord.core.domain.interpolate
import io.github.markusaugust.streamlord.core.port.driven.SignalsCodec
import io.github.markusaugust.streamlord.core.port.driving.DatastarStream
import io.github.markusaugust.streamlord.core.protocol.SseEncoder
import io.github.markusaugust.streamlord.html.patchElements
import kotlinx.html.TagConsumer
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import kotlinx.html.unsafe
import kotlinx.serialization.Serializable

/*
 * The Run buttons on the reference pages.
 *
 * Each example below is a fixed piece of Streamlord code, and the code between its `// run:<id>`
 * and `// end run` lines is what its page shows: :docs-samples holds the fence on the page to that
 * region, so the two cannot drift. The reader chooses values, never code. The values are data,
 * read through the codec like every other signal on the site, and the example does with them
 * what the page says Streamlord does: escapes them, writes them as JSON, or refuses them.
 *
 * The route patches one report into `#run-<id>`: what the code rendered, the frames it put on the
 * wire, or what Streamlord refused. The same report, run with the defaults, is recorded into the
 * page when the site is built, so a reader whose request does not get through still sees it.
 */

/** The longest value a box takes. The page's `maxlength` says the same; a longer one is refused. */
public const val RUN_VALUE_MAX: Int = 120

@Serializable
public data class FeedRun(
    val text: String = "A new head hangs on the wall",
    val heads: Int = 14,
)

@Serializable
public data class EscapeRun(
    val name: String = "<b>Merigall</b>",
)

@Serializable
public data class TrustedRun(
    val color: String = "crimson",
)

@Serializable
public data class OnclickRun(
    val name: String = "x'); steal(); ('",
)

@Serializable
public data class SignalsRun(
    val hero: String = "Gorvek",
)

@Serializable
public data class RedirectRun(
    val url: String = "javascript:alert(1)",
)

@Serializable
public data class ModesRun(
    val mode: String = "before",
)

/** One object per example, under its id, as the page namespaces them: `run.<id>.<name>`. */
@Serializable
public data class RunInputs(
    val feed: FeedRun = FeedRun(),
    val escape: EscapeRun = EscapeRun(),
    val trusted: TrustedRun = TrustedRun(),
    val onclick: OnclickRun = OnclickRun(),
    val signals: SignalsRun = SignalsRun(),
    val redirect: RedirectRun = RedirectRun(),
    val modes: ModesRun = ModesRun(),
)

/** What a Run button sends: only its own example's values, by `filterSignals`. */
@Serializable
public data class RunSignals(
    val run: RunInputs = RunInputs(),
)

/** A value the reader may choose, as the page offers it: a box, or a list when [options] is not empty. */
public class RunInput(
    public val name: String,
    /** A [String] or an [Int], which is the type the page's signal starts as. */
    public val default: Any,
    public val options: List<String>,
)

/** A value of [V], read out of it by name. */
public class Choice<V>(
    internal val name: String,
    internal val options: List<String> = emptyList(),
    internal val read: (V) -> Any,
)

public class Runnable<V> internal constructor(
    public val id: String,
    private val pick: (RunInputs) -> V,
    private val choices: List<Choice<V>>,
    /**
     * Markup the example's own events act on, shown in the report in place of what they rendered.
     * The events are then sent on after the report, and the browser applies them to it. Only the
     * patch modes have one: the wall their patch is aimed at.
     */
    private val stage: (TagConsumer<*>.() -> Unit)? = null,
    private val code: suspend DatastarStream.(V) -> Unit,
) {
    public val inputs: List<RunInput> =
        pick(RunInputs()).let { defaults ->
            choices.map { RunInput(it.name, it.read(defaults), it.options) }
        }

    /** The events the route sends for [inputs]: the report, and the example's own when it has a [stage]. */
    internal suspend fun answer(inputs: RunInputs): List<DatastarEvent> {
        val values = pick(inputs)
        refusal(values)?.let { return listOf(report { refused(it) }) }

        val captured = Captured()
        try {
            captured.code(values)
        } catch (refused: StreamlordException) {
            return listOf(report { refused(refused.message ?: "Streamlord refused it.") })
        } catch (refused: IllegalArgumentException) {
            // What `require` throws, as redirect does for a URL it will not follow.
            return listOf(report { refused(refused.message ?: "Streamlord refused it.") })
        }

        val events = captured.events
        val shown = report { output(events) }
        return if (stage != null) listOf(shown) + events else listOf(shown)
    }

    /** A value too long, or not one of a list's options, is refused before the code sees it. */
    private fun refusal(values: V): String? {
        for (choice in choices) {
            val value = choice.read(values)
            if (value is String && value.length > RUN_VALUE_MAX) {
                return "That is longer than the $RUN_VALUE_MAX characters this example takes."
            }
            if (choice.options.isNotEmpty() && value !in choice.options) {
                return "That is not one of the choices for ${choice.name}."
            }
        }
        return null
    }

    private fun report(block: TagConsumer<*>.() -> Unit): PatchElements =
        patchElements(selector = "#run-$id", mode = ElementPatchMode.INNER) { block() }

    /** What the code rendered, unless the browser applies it itself, and then what went over the wire. */
    private fun TagConsumer<*>.output(events: List<DatastarEvent>) {
        if (stage != null) {
            p("run__label") { +"The wall: Run sends the patch below, and your browser applies it here" }
            stage()
        } else {
            val rendered = events.filterIsInstance<PatchElements>().mapNotNull { it.elements }
            if (rendered.isNotEmpty()) {
                p("run__label") { +"Rendered" }
                for (elements in rendered) {
                    // The code's own markup, whose values it escaped; a list item stands in a list.
                    if (elements.startsWith("<li")) {
                        ul("run__rendered") { unsafe { +elements } }
                    } else {
                        div("run__rendered") { unsafe { +elements } }
                    }
                }
            }
        }
        p("run__label") { +"On the wire" }
        div("run__wire") { frames(events.map { SseEncoder.encode(it) }) }
    }

    private fun TagConsumer<*>.refused(message: String) {
        div("run__refused") {
            p("run__label") { +"Refused" }
            p { +message }
        }
    }
}

/** The modes' wall: a course, the stone the patch is aimed at, and a course. */
private fun TagConsumer<*>.wall() {
    div("run__rendered run__wall") {
        id = "wall"
        p("run__course") { +"Gorvek's course" }
        p("run__stone") {
            id = "stone"
            +"The stone"
        }
        p("run__course") { +"Gorvek's last course" }
    }
}

/** The stream the example writes to, kept rather than sent, so the route can show it. */
private class Captured : DatastarStream {
    override val codec: SignalsCodec = SIGNALS
    val events = mutableListOf<DatastarEvent>()

    override suspend fun send(event: DatastarEvent) {
        events += event
    }

    override suspend fun comment(text: String) {}
}

private val MODES = ElementPatchMode.entries.map { it.wire }

private val COLORS = listOf("crimson", "teal", "darkorange", "royalblue")

public val RUNNABLES: List<Runnable<*>> =
    listOf(
        Runnable(
            "feed",
            { it.feed },
            listOf(Choice("text") { it.text }, Choice("heads") { it.heads }),
        ) { (text, heads) ->
            // run:feed
            patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
                li { +text }
            }
            patchSignals("heads" to heads)
            // end run
        },
        Runnable("escape", { it.escape }, listOf(Choice("name") { it.name })) { (name) ->
            // run:escape
            patchElements(interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }, selector = "#greeting")
            // end run
        },
        Runnable("trusted", { it.trusted }, listOf(Choice("color", COLORS) { it.color })) { (color) ->
            // run:trusted
            val banner = Trusted("color: $color")

            patchElements(interpolate { """<p style="${+banner}">Merigall holds the wall</p>""" }, selector = "#banner")
            // end run
        },
        Runnable("onclick", { it.onclick }, listOf(Choice("name") { it.name })) { (name) ->
            // run:onclick
            patchElements(
                interpolate { """<button onclick="greet('${+name}')">Greet Merigall</button>""" },
                selector = "#greet",
            )
            // end run
        },
        Runnable("signals", { it.signals }, listOf(Choice("hero") { it.hero })) { (hero) ->
            // run:signals
            patchSignals("hero" to hero, "gorvekHealth" to 80)
            // end run
        },
        Runnable("redirect", { it.redirect }, listOf(Choice("url") { it.url })) { (url) ->
            // run:redirect
            redirect(url)
            // end run
        },
        Runnable("modes", { it.modes }, listOf(Choice("mode", MODES) { it.mode }), stage = { wall() }) { (mode) ->
            // run:modes
            val chosen = ElementPatchMode.entries.first { it.wire == mode }

            if (chosen == ElementPatchMode.REMOVE) {
                removeElements("#stone")
            } else {
                patchElements(selector = "#stone", mode = chosen) {
                    p { +"Merigall's stone" }
                }
            }
            // end run
        },
    )

/** The report for [runnable]'s defaults: what the page is built with, and what a Run press replaces. */
public suspend fun recordedOutput(runnable: Runnable<*>): String {
    val report = runnable.answer(RunInputs()).first() as PatchElements
    return report.elements.orEmpty()
}
