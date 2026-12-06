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
import kotlinx.html.code
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.summary
import kotlinx.html.ul
import kotlinx.html.unsafe
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/*
 * The Run buttons on the reference pages.
 *
 * Each example below is a fixed piece of Streamlord code, and the code between its `// run:<id>`
 * and `// end run` lines is what its page shows: :docs-samples holds the fence on the page to that
 * region, so the two cannot drift. The reader chooses values, never code. The values are data,
 * and the example does with them what the page says Streamlord does: escapes them, writes them as
 * JSON, or refuses them.
 *
 * The route patches one report into `#run-<id>`: what the code rendered, the frames it put on the
 * wire, or what Streamlord refused. The same report, run with the defaults, is recorded into the
 * page when the site is built, so a reader whose request does not get through still sees it.
 *
 * A run answers with the frames open: the reader who pressed Run asked to see what went over the
 * wire. The recording keeps them folded where the report shows the rendered elements above them,
 * so the page shows the result first.
 */

/** The longest value a box takes. The page's `maxlength` says the same; a longer one is refused. */
public const val RUN_VALUE_MAX: Int = 120

/*
 * The values each example takes. Their property names are the inputs' names, and their defaults
 * the values the page is built with; nothing else names them.
 */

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
    val url: String = "/halls/gorvek",
)

@Serializable
public data class ModesRun(
    val mode: String = "before",
)

/**
 * What a Run button sends: its own example's values under its id, `run.<id>.<name>`, and nothing
 * else, by `filterSignals`. Each example reads its own object with its own serializer, so a value
 * that does not fit is that example's refusal rather than the plugin's 400.
 */
@Serializable
public data class RunSignals(
    val run: Map<String, JsonObject> = emptyMap(),
)

/** A value the reader may choose: a box, a number in [range], or a list when [options] is not empty. */
public class RunInput(
    public val name: String,
    /** A [String] or an [Int], which is the type the page's signal starts as. */
    public val default: Any,
    public val options: List<String>,
    public val range: IntRange?,
)

/** What an example's report shows above its frames. */
public enum class Shows {
    /** The elements it patched, in a list, as list items stand. */
    LIST,

    /** The elements it patched, in a block. */
    BLOCK,

    /** Nothing but the frames, which are the point, so even the recording shows them open. */
    WIRE,

    /** The modes' wall, which the browser then patches with the example's own events. */
    WALL,
}

private val MODES = ElementPatchMode.entries.map { it.wire }

/** Four colours that reach 3:1 as the panel's large bold text, in both themes. */
private val COLORS = listOf("crimson", "teal", "seagreen", "royalblue")

/** The lists and ranges some inputs keep to, by name; any other input is a box. */
private val OPTIONS = mapOf("color" to COLORS, "mode" to MODES)
private val RANGES = mapOf("heads" to 0..HEADS_MAX)

/** Reads and writes the values with their generated serializers, so the native image reflects over nothing. */
private val VALUES = Json { encodeDefaults = true }

public class Runnable<V : Any> internal constructor(
    public val id: String,
    defaults: V,
    private val serializer: KSerializer<V>,
    private val shows: Shows,
    private val code: suspend DatastarStream.(V) -> Unit,
) {
    private val encoded: JsonObject = VALUES.encodeToJsonElement(serializer, defaults).jsonObject

    public val inputs: List<RunInput> =
        encoded.map { (name, value) ->
            val primitive = value as JsonPrimitive
            val default: Any = if (primitive.isString) primitive.content else checkNotNull(primitive.intOrNull) { "$id.$name" }
            RunInput(name, default, OPTIONS[name].orEmpty(), RANGES[name])
        }

    /**
     * The events the route sends for the reader's [given] values: the report, and on [Shows.WALL]
     * the example's own. The [recorded] report is the one the page is built with, and the only
     * one that may fold the frames.
     */
    internal suspend fun answer(
        given: JsonObject?,
        recorded: Boolean = false,
    ): List<DatastarEvent> {
        val values = read(given) ?: return listOf(report { refused("That is not a value this example takes.") })

        val captured = Captured()
        try {
            captured.code(VALUES.decodeFromJsonElement(serializer, values))
        } catch (refused: RuntimeException) {
            // Streamlord refuses with a StreamlordException. Anything else is a fault, and goes on.
            if (refused !is StreamlordException) throw refused
            return listOf(report { refused(refused.message ?: "Streamlord refused it.") })
        }

        val events = captured.events
        val shown = report { output(values, events, recorded) }
        return if (shows == Shows.WALL) listOf(shown) + events else listOf(shown)
    }

    /** The reader's values over the defaults, or null when one is not what its input offers. */
    private fun read(given: JsonObject?): JsonObject? {
        val values = JsonObject(encoded + given.orEmpty().filterKeys { it in encoded })
        for (input in inputs) {
            val value = values[input.name] as? JsonPrimitive ?: return null
            if (input.default is Int) {
                val number = value.takeUnless { it.isString }?.intOrNull ?: return null
                if (input.range != null && number !in input.range) return null
            } else {
                if (!value.isString || value.content.length > RUN_VALUE_MAX) return null
                if (input.options.isNotEmpty() && value.content !in input.options) return null
            }
        }
        return values
    }

    private fun report(block: TagConsumer<*>.() -> Unit): PatchElements =
        patchElements(selector = "#run-$id", mode = ElementPatchMode.INNER) { block() }

    /** What the code rendered, or the wall it is about to patch, and then what went over the wire. */
    private fun TagConsumer<*>.output(
        values: JsonObject,
        events: List<DatastarEvent>,
        recorded: Boolean,
    ) {
        val rendered = events.filterIsInstance<PatchElements>().mapNotNull { it.elements }
        when (shows) {
            Shows.LIST -> {
                rendered.forEach { ul("runnable__rendered") { unsafe { +it } } }
            }

            Shows.BLOCK -> {
                rendered.forEach { div("runnable__rendered") { unsafe { +it } } }
            }

            Shows.WIRE -> {}

            Shows.WALL -> {
                p("runnable__label") {
                    +"After "
                    code { +"mode ${(values.getValue("mode") as JsonPrimitive).content}" }
                }
                wall()
            }
        }
        details("runnable__wire") {
            if (!recorded || shows == Shows.WIRE || shows == Shows.WALL) attributes["open"] = ""
            summary { +"On the wire" }
            // The blank line that ends a frame is the protocol's, and only space on a page.
            frames(events.map { SseEncoder.encode(it).trimEnd('\n') })
        }
    }

    private fun TagConsumer<*>.refused(message: String) {
        div("runnable__refused") {
            p("runnable__label") { +"Refused" }
            p { +message }
        }
    }
}

/** The modes' wall: a course, the stone the patch is aimed at, and a course. */
private fun TagConsumer<*>.wall() {
    div("runnable__rendered runnable__wall") {
        id = "wall"
        p("runnable__course") { +"Gorvek's course" }
        p("runnable__stone") {
            id = "stone"
            +"The stone"
        }
        p("runnable__course") { +"Gorvek's last course" }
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

public val RUNNABLES: List<Runnable<*>> =
    listOf(
        Runnable("feed", FeedRun(), FeedRun.serializer(), Shows.LIST) { (text, heads) ->
            // run:feed
            patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
                li { +text }
            }
            patchSignals("heads" to heads)
            // end run
        },
        Runnable("escape", EscapeRun(), EscapeRun.serializer(), Shows.BLOCK) { (name) ->
            // run:escape
            patchElements(interpolate { """<p class="lt-text">Welcome, ${+name}</p>""" }, selector = "#greeting")
            // end run
        },
        Runnable("trusted", TrustedRun(), TrustedRun.serializer(), Shows.BLOCK) { (color) ->
            // run:trusted
            val banner = Trusted("color: $color")

            patchElements(interpolate { """<p style="${+banner}">Merigall holds the wall</p>""" }, selector = "#banner")
            // end run
        },
        // The refusal is what the example shows.
        @Suppress("KotlinInterpolationInspection")
        Runnable("onclick", OnclickRun(), OnclickRun.serializer(), Shows.BLOCK) { (name) ->
            // run:onclick
            patchElements(
                interpolate { """<button onclick="greet('${+name}')">Greet Merigall</button>""" },
                selector = "#greet",
            )
            // end run
        },
        Runnable("signals", SignalsRun(), SignalsRun.serializer(), Shows.WIRE) { (hero) ->
            // run:signals
            patchSignals("hero" to hero, "gorvekHealth" to 80)
            // end run
        },
        Runnable("redirect", RedirectRun(), RedirectRun.serializer(), Shows.WIRE) { (url) ->
            // run:redirect
            redirect(url)
            // end run
        },
        Runnable("modes", ModesRun(), ModesRun.serializer(), Shows.WALL) { (mode) ->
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

/**
 * The report the page is built with, for [runnable]'s defaults, and for the wall the patch the
 * browser applies to it. The route sends the same for the defaults, with the frames open.
 */
public suspend fun recordedEvents(runnable: Runnable<*>): List<DatastarEvent> = runnable.answer(null, recorded = true)
