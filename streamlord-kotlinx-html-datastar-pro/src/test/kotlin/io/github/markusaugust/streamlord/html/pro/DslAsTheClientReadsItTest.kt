package io.github.markusaugust.streamlord.html.pro

import io.github.markusaugust.streamlord.core.json.JsonParser
import io.github.markusaugust.streamlord.html.Case
import io.github.markusaugust.streamlord.html.FetchOptions
import io.github.markusaugust.streamlord.html.SignalFilter
import io.github.markusaugust.streamlord.html.dataAttr
import io.github.markusaugust.streamlord.html.dataBind
import io.github.markusaugust.streamlord.html.dataClass
import io.github.markusaugust.streamlord.html.dataComputed
import io.github.markusaugust.streamlord.html.dataEffect
import io.github.markusaugust.streamlord.html.dataIgnore
import io.github.markusaugust.streamlord.html.dataIgnoreMorph
import io.github.markusaugust.streamlord.html.dataIndicator
import io.github.markusaugust.streamlord.html.dataInit
import io.github.markusaugust.streamlord.html.dataJsonSignals
import io.github.markusaugust.streamlord.html.dataNonce
import io.github.markusaugust.streamlord.html.dataOn
import io.github.markusaugust.streamlord.html.dataOnChange
import io.github.markusaugust.streamlord.html.dataOnClick
import io.github.markusaugust.streamlord.html.dataOnFetch
import io.github.markusaugust.streamlord.html.dataOnInput
import io.github.markusaugust.streamlord.html.dataOnIntersect
import io.github.markusaugust.streamlord.html.dataOnInterval
import io.github.markusaugust.streamlord.html.dataOnKeydown
import io.github.markusaugust.streamlord.html.dataOnSignalPatch
import io.github.markusaugust.streamlord.html.dataOnSubmit
import io.github.markusaugust.streamlord.html.dataPreserveAttr
import io.github.markusaugust.streamlord.html.dataRef
import io.github.markusaugust.streamlord.html.dataShow
import io.github.markusaugust.streamlord.html.dataSignals
import io.github.markusaugust.streamlord.html.dataStyle
import io.github.markusaugust.streamlord.html.dataText
import io.github.markusaugust.streamlord.html.decrement
import io.github.markusaugust.streamlord.html.delete
import io.github.markusaugust.streamlord.html.get
import io.github.markusaugust.streamlord.html.increment
import io.github.markusaugust.streamlord.html.js
import io.github.markusaugust.streamlord.html.not
import io.github.markusaugust.streamlord.html.patch
import io.github.markusaugust.streamlord.html.peek
import io.github.markusaugust.streamlord.html.peekExpr
import io.github.markusaugust.streamlord.html.post
import io.github.markusaugust.streamlord.html.postExpr
import io.github.markusaugust.streamlord.html.put
import io.github.markusaugust.streamlord.html.query
import io.github.markusaugust.streamlord.html.set
import io.github.markusaugust.streamlord.html.setAll
import io.github.markusaugust.streamlord.html.setExpr
import io.github.markusaugust.streamlord.html.signal
import io.github.markusaugust.streamlord.html.statements
import io.github.markusaugust.streamlord.html.toggle
import io.github.markusaugust.streamlord.html.toggleAll
import kotlinx.html.ButtonType
import kotlinx.html.InputType
import kotlinx.html.body
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.html
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.pre
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.svg
import kotlinx.html.textArea
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the free Datastar client does with the HTML the DSL writes, held to what each call means:
 * `conformance/dsl/free.json`, filled in by `conformance/generate/dsl.mjs` running the client's
 * own bundle. Each case says, as literals, what the user asked for: the event the client should
 * listen to, the signal it should store, the class it should set. An expression calls `probe()`
 * where the case counts its runs.
 */
class DslAsTheClientReadsItTest {
    private val fixture =
        ClientReadings(
            "free.json",
            "What the free Datastar client did with the HTML the DSL writes: each case's name, call, prefix, probe and html " +
                "come from DslAsTheClientReadsItTest under ./gradlew :streamlord-kotlinx-html-datastar-pro:updateClientReadings, " +
                "its read from " +
                "conformance/generate/dsl.mjs, which runs the client's bundle in happy-dom.",
        )

    private val burst = mapOf("burst" to 2, "rounds" to 1)

    /** A pattern, a string, and whether the Kotlin regex finds it there, which the JavaScript literal must agree with. */
    private val filterPatterns =
        listOf(
            Triple("x\\\\", "x\\", true),
            Triple("\\'", "'", true),
            Triple("it's", "it's", true),
            Triple("a\"b", "a\"b", true),
            Triple("back`tick", "back`tick", true),
            Triple("^[_\$a-z]+\$", "a\$b", true),
            Triple("^a\$b", "ab", false),
            Triple("\\\$x", "\$x", true),
            Triple("a@b(c)?", "a@b", true),
            Triple("\$\\Qab\\E?", "", false),
            Triple("a\$\\Q_\\E", "a_", false),
        )

    private val events =
        listOf(
            dslCase("on click", "dataOnClick", expect = {
                listens("button", "click")
                heard("button", "click", 1, 1)
            }) { button { dataOnClick("probe(evt)") } },
            dslCase("on submit", "dataOnSubmit", expect = {
                listens("form", "submit")
                // The client stops a form's own submission of itself.
                heard("form", "submit", 1, 1, prevented = true)
            }) { form { dataOnSubmit("probe(evt)") } },
            dslCase("on change", "dataOnChange", expect = {
                listens("input", "change")
                heard("input", "change", 1, 1)
            }) { input { dataOnChange("probe(evt)") } },
            dslCase("on input", "dataOnInput", expect = {
                listens("input", "input")
                heard("input", "input", 1, 1)
            }) { input { dataOnInput("probe(evt)") } },
            dslCase("on keydown", "dataOnKeydown", expect = {
                listens("input", "keydown")
                heard("input", "keydown", 1, 1)
            }) { input { dataOnKeydown("probe(evt)") } },
            dslCase("on fetch", "dataOnFetch", expect = {
                listens("document", "datastar-fetch")
            }) { div { dataOnFetch("probe(evt)") } },
            dslCase("on a kebab-case event", "dataOn", key = "my-event", expect = {
                listens("button", "my-event")
                heard("button", "my-event", 1, 1)
            }) { button { dataOn("my-event", "probe(evt)") } },
            dslCase("on a camelCase event once", "dataOn", key = "widgetLoaded", expect = {
                listens("button", "widgetLoaded", once = true)
                heard("button", "widgetLoaded", 1, 0)
            }) { button { dataOn("widgetLoaded", "probe(evt)") { once = true } } },
            dslCase("on a PascalCase event", "dataOn", key = "WidgetLoaded", expect = {
                listens("button", "WidgetLoaded")
                heard("button", "WidgetLoaded", 1, 1)
            }) { button { dataOn("WidgetLoaded", "probe(evt)") } },
            dslCase("on an acronym event", "dataOn", key = "DOMContentLoaded", expect = {
                listens("button", "DOMContentLoaded")
                heard("button", "DOMContentLoaded", 1, 1)
            }) { button { dataOn("DOMContentLoaded", "probe(evt)") } },
            dslCase("on an event with a digit", "dataOn", key = "item-2", expect = {
                listens("button", "item-2")
                heard("button", "item-2", 1, 1)
            }) { button { dataOn("item-2", "probe(evt)") } },
            dslCase("on a snake_case event", "dataOn", key = "my_event", expect = {
                listens("button", "my_event")
                heard("button", "my_event", 1, 1)
            }) { button { dataOn("my_event", "probe(evt)") } },
            dslCase("on with case camel", "dataOn", key = "my-event", case = "camel", expect = {
                // modifyCasing("my-event", case.camel) in conformance/client/casing.json.
                listens("button", "myEvent")
                heard("button", "myEvent", 1, 1)
            }) { button { dataOn("my-event", "probe(evt)") { case = Case.CAMEL } } },
            dslCase("on with case snake", "dataOn", key = "my-event", case = "snake", expect = {
                listens("button", "my_event")
                heard("button", "my_event", 1, 1)
            }) { button { dataOn("my-event", "probe(evt)") { case = Case.SNAKE } } },
            dslCase("on with case pascal", "dataOn", key = "my-event", case = "pascal", expect = {
                listens("button", "MyEvent")
                heard("button", "MyEvent", 1, 1)
            }) { button { dataOn("my-event", "probe(evt)") { case = Case.PASCAL } } },
            dslCase("on with case kebab", "dataOn", key = "myEvent", case = "kebab", expect = {
                listens("button", "my-event")
                heard("button", "my-event", 1, 1)
            }) { button { dataOn("myEvent", "probe(evt)") { case = Case.KEBAB } } },
            dslCase("on passive", "dataOnClick", expect = {
                listens("button", "click", passive = true)
                heard("button", "click", 1, 1)
            }) { button { dataOnClick("probe(evt)") { passive = true } } },
            dslCase("on capture", "dataOnClick", expect = {
                listens("button", "click", capture = true)
                heard("button", "click", 1, 1)
            }) { button { dataOnClick("probe(evt)") { capture = true } } },
            dslCase("on prevent", "dataOnClick", expect = {
                listens("button", "click")
                heard("button", "click", 1, 1, prevented = true)
            }) { button { dataOnClick("probe(evt)") { prevent = true } } },
            dslCase("on stop", "dataOnClick", expect = {
                listens("button", "click")
                heard("button", "click", 1, 1, bubbled = false)
            }) { button { dataOnClick("probe(evt)") { stop = true } } },
            dslCase("on window", "dataOnKeydown", expect = {
                listens("window", "keydown")
                heard("window", "keydown", 1, 1)
            }) { div { dataOnKeydown("probe(evt)") { window = true } } },
            dslCase("on document", "dataOnKeydown", expect = {
                listens("document", "keydown")
                heard("document", "keydown", 1, 1)
            }) { div { dataOnKeydown("probe(evt)") { document = true } } },
            dslCase(
                "on outside",
                "dataOnClick",
                probe =
                    mapOf(
                        "dispatch" to listOf(listOf("button", "click"), listOf("document", "click")),
                        "rounds" to 1,
                    ),
                expect = {
                    listens("document", "click")
                    // A click on the element itself is not outside it.
                    heard("button", "click", 0)
                    heard("document", "click", 1)
                },
            ) { button { dataOnClick("probe(evt)") { outside = true } } },
            dslCase("on view transition", "dataOnClick", expect = {
                listens("button", "click")
                // The browser runs the update after startViewTransition returns.
                heard("button", "click", 1, 1, sync = listOf(0, 0))
                viewTransitions = 2
            }) { button { dataOnClick("probe(evt)") { viewTransition = true } } },
            dslCase("on passive and prevent", "dataOnClick", expect = {
                listens("button", "click", passive = true)
                // A passive listener cannot cancel the event.
                heard("button", "click", 1, 1)
            }) {
                button {
                    dataOnClick("probe(evt)") {
                        passive = true
                        prevent = true
                    }
                }
            },
            dslCase("on every flag", "dataOn", key = "widgetLoaded", expect = {
                listens("window", "widgetLoaded", capture = true, passive = true, once = true)
                heard("window", "widgetLoaded", 1, 0, sync = listOf(0, 0))
                viewTransitions = 1
            }) {
                div {
                    dataOn("widgetLoaded", "probe(evt)") {
                        once = true
                        passive = true
                        capture = true
                        window = true
                        prevent = true
                        stop = true
                        viewTransition = true
                    }
                }
            },
        )

    private val timing =
        listOf(
            dslCase("on delay", "dataOnClick", expect = {
                listens("button", "click")
                timer("setTimeout", 500)
                timer("setTimeout", 500)
                heard("button", "click", 1, 1, sync = listOf(0, 0))
            }) { button { dataOnClick("probe(evt)") { delay = 500.milliseconds } } },
            // Each of these sends two clicks before any timer runs, as a quick double click does,
            // so the leading and trailing runs of timing.ts's throttle can be told apart.
            dslCase("on debounce", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                timer("setTimeout", 1000)
                timer("setTimeout", 1000)
                heard("button", "click", 1, sync = listOf(0))
            }) { button { dataOnClick("probe(evt)") { debounce = 1.seconds } } },
            dslCase("on debounce leading", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                timer("setTimeout", 500)
                timer("setTimeout", 500)
                heard("button", "click", 2, sync = listOf(1))
            }) {
                button {
                    dataOnClick("probe(evt)") {
                        debounce = 500.milliseconds
                        debounceLeading = true
                    }
                }
            },
            dslCase("on debounce leading without trailing", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                timer("setTimeout", 500)
                timer("setTimeout", 500)
                heard("button", "click", 1, sync = listOf(1))
            }) {
                button {
                    dataOnClick("probe(evt)") {
                        debounce = 500.milliseconds
                        debounceLeading = true
                        debounceNoTrailing = true
                    }
                }
            },
            dslCase("on throttle", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                timer("setTimeout", 1000)
                heard("button", "click", 1, sync = listOf(1))
            }) { button { dataOnClick("probe(evt)") { throttle = 1.seconds } } },
            dslCase("on throttle without leading", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                timer("setTimeout", 1000)
                // Without trailing either, nothing is left to run.
                heard("button", "click", 0)
            }) {
                button {
                    dataOnClick("probe(evt)") {
                        throttle = 1.seconds
                        throttleNoLeading = true
                    }
                }
            },
            dslCase("on throttle trailing", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                timer("setTimeout", 1000)
                heard("button", "click", 2, sync = listOf(1))
            }) {
                button {
                    dataOnClick("probe(evt)") {
                        throttle = 1.seconds
                        throttleTrailing = true
                    }
                }
            },
            dslCase("on delay, debounce and throttle together", "dataOnClick", probe = burst, expect = {
                listens("button", "click")
                // modifyTiming wraps the delay first, then the debounce, then the throttle: the first
                // click passes the throttle into the debounce, the second is held by the throttle,
                // and the debounce's run then waits out the delay.
                timer("setTimeout", 20)
                timer("setTimeout", 50)
                timer("setTimeout", 10)
                heard("button", "click", 1, sync = listOf(0))
            }) {
                button {
                    dataOnClick("probe(evt)") {
                        delay = 10.milliseconds
                        debounce = 20.milliseconds
                        throttle = 50.milliseconds
                    }
                }
            },
            dslCase("on a zero delay", "dataOnClick", expect = {
                listens("button", "click")
                timer("setTimeout", 0)
                timer("setTimeout", 0)
                heard("button", "click", 1, 1, sync = listOf(0, 0))
            }) { button { dataOnClick("probe(evt)") { delay = Duration.ZERO } } },
            dslCase("on the longest delay", "dataOnClick", expect = {
                listens("button", "click")
                timer("setTimeout", Int.MAX_VALUE)
                timer("setTimeout", Int.MAX_VALUE)
                heard("button", "click", 1, 1, sync = listOf(0, 0))
            }) { button { dataOnClick("probe(evt)") { delay = Int.MAX_VALUE.milliseconds } } },
            dslCase("on a fractional delay", "dataOnClick", expect = {
                listens("button", "click")
                // Written in whole milliseconds, a fraction rounded down.
                timer("setTimeout", 1)
                timer("setTimeout", 1)
                heard("button", "click", 1, 1, sync = listOf(0, 0))
            }) { button { dataOnClick("probe(evt)") { delay = 1.5.milliseconds } } },
        )

    private val observers =
        listOf(
            dslCase("on intersect", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                intersects(1, 0)
            }) { div { dataOnIntersect("probe(1)") } },
            dslCase("on intersect half", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0.5), "div")
                intersects(1, 0)
            }) { div { dataOnIntersect("probe(1)") { half = true } } },
            dslCase("on intersect full", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 1), "div")
                intersects(1, 0)
            }) { div { dataOnIntersect("probe(1)") { full = true } } },
            dslCase("on intersect threshold", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0.25), "div")
                intersects(1, 0)
            }) { div { dataOnIntersect("probe(1)") { threshold = 25 } } },
            dslCase("on intersect threshold 0 and 100", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                observes(mapOf("threshold" to 1), "span")
                intersects(1, 0)
                intersects(1, 0)
            }) {
                div { dataOnIntersect("probe(1)") { threshold = 0 } }
                span { dataOnIntersect("probe(2)") { threshold = 100 } }
            },
            dslCase("on intersect exit", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                intersects(0, 1)
            }) { div { dataOnIntersect("probe(1)") { exit = true } } },
            dslCase("on intersect once", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                // Once it has run, the client disconnects the observer.
                intersects(1, 0, again = 0)
            }) { div { dataOnIntersect("probe(1)") { once = true } } },
            // Two entries before the wait is out: the leading one runs, and no trailing one follows.
            dslCase(
                "on intersect debounce leading without trailing",
                "dataOnIntersect",
                probe =
                    mapOf("intersect" to listOf(listOf(true, true))),
                expect = {
                    observes(mapOf("threshold" to 0), "div")
                    timer("setTimeout", 20)
                    timer("setTimeout", 20)
                    fired += mapOf("at" to "intersection", "type" to "enter enter", "total" to 1)
                },
            ) {
                div {
                    dataOnIntersect("probe(1)") {
                        debounce = 20.milliseconds
                        debounceLeading = true
                        debounceNoTrailing = true
                    }
                }
            },
            dslCase("on intersect debounce", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                timer("setTimeout", 200)
                timer("setTimeout", 200)
                intersects(1, 0)
            }) { div { dataOnIntersect("probe(1)") { debounce = 200.milliseconds } } },
            dslCase("on intersect with every timing modifier", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                // The throttle holds the entry for its trailing run, which passes the debounce at
                // once as its leading run and then waits out the delay.
                repeat(2) {
                    timer("setTimeout", 30)
                    timer("setTimeout", 10)
                    timer("setTimeout", 20)
                }
                intersects(1, 0)
            }) {
                div {
                    dataOnIntersect("probe(1)") {
                        delay = 10.milliseconds
                        debounce = 20.milliseconds
                        debounceLeading = true
                        debounceNoTrailing = true
                        throttle = 30.milliseconds
                        throttleNoLeading = true
                        throttleTrailing = true
                    }
                }
            },
            dslCase("on intersect view transition", "dataOnIntersect", expect = {
                observes(mapOf("threshold" to 0), "div")
                intersects(1, 0)
                viewTransitions = 2
            }) { div { dataOnIntersect("probe(1)") { viewTransition = true } } },
            dslCase("on interval", "dataOnInterval", expect = {
                timer("setInterval", 1000)
                probes = listOf(listOf(1))
            }) { div { dataOnInterval("probe(1)") } },
            dslCase("on interval duration leading", "dataOnInterval", expect = {
                timer("setInterval", 250)
                probes = listOf(listOf(1), listOf(1))
            }) {
                div {
                    dataOnInterval("probe(1)") {
                        duration = 250.milliseconds
                        leading = true
                    }
                }
            },
            dslCase("on interval view transition", "dataOnInterval", expect = {
                timer("setInterval", 1000)
                probes = listOf(listOf(1))
                viewTransitions = 1
            }) { div { dataOnInterval("probe(1)") { viewTransition = true } } },
            dslCase("init", "dataInit", expect = { probes = listOf(listOf("i")) }) { div { dataInit("probe('i')") } },
            dslCase("init delay", "dataInit", expect = {
                timer("setTimeout", 300)
                probes = listOf(listOf("i"))
            }) { div { dataInit("probe('i')") { delay = 300.milliseconds } } },
            dslCase("init view transition", "dataInit", expect = {
                probes = listOf(listOf("i"))
                viewTransitions = 1
            }) { div { dataInit("probe('i')") { viewTransition = true } } },
            dslCase("effect", "dataEffect", expect = { probes = listOf(listOf("e")) }) { div { dataEffect("probe('e')") } },
            dslCase("on signal patch", "dataOnSignalPatch", probe = mapOf("eval" to "Datastar.mergePatch({a: 2})"), expect = {
                listensPlain("document", "datastar-signal-patch")
                store = """{"a":1}"""
                storeAfter = """{"a":2}"""
                probes = listOf(listOf(mapOf("a" to 2)))
            }) {
                div {
                    dataSignals("a", "1")
                    dataOnSignalPatch("probe(patch)")
                }
            },
            dslCase(
                "on signal patch filtered",
                "dataOnSignalPatch",
                probe =
                    mapOf("eval" to "Datastar.mergePatch({a: 2}); Datastar.mergePatch({b: 3})"),
                expect = {
                    listensPlain("document", "datastar-signal-patch")
                    store = """{"a":1,"b":1}"""
                    storeAfter = """{"a":2,"b":3}"""
                    probes = listOf(listOf(mapOf("b" to 3)))
                },
            ) {
                div {
                    dataSignals("a" to 1, "b" to 1)
                    dataOnSignalPatch("probe(patch)", SignalFilter(include = Regex("^b$")))
                }
            },
            dslCase(
                "on signal patch with every timing modifier",
                "dataOnSignalPatch",
                probe =
                    mapOf(
                        "eval" to "Datastar.mergePatch({a: 2})",
                    ),
                expect = {
                    listensPlain("document", "datastar-signal-patch")
                    timer("setTimeout", 30)
                    timer("setTimeout", 10)
                    timer("setTimeout", 20)
                    store = """{"a":1}"""
                    storeAfter = """{"a":2}"""
                    probes = listOf(listOf(mapOf("a" to 2)))
                },
            ) {
                div {
                    dataSignals("a", "1")
                    dataOnSignalPatch("probe(patch)") {
                        delay = 10.milliseconds
                        debounce = 20.milliseconds
                        debounceLeading = true
                        debounceNoTrailing = true
                        throttle = 30.milliseconds
                        throttleNoLeading = true
                        throttleTrailing = true
                    }
                }
            },
            dslCase(
                "on signal patch debounce leading without trailing",
                "dataOnSignalPatch",
                probe =
                    mapOf("eval" to "Datastar.mergePatch({a: 2}); Datastar.mergePatch({a: 3})"),
                expect = {
                    listensPlain("document", "datastar-signal-patch")
                    timer("setTimeout", 20)
                    timer("setTimeout", 20)
                    store = """{"a":1}"""
                    storeAfter = """{"a":3}"""
                    probes = listOf(listOf(mapOf("a" to 2)))
                },
            ) {
                div {
                    dataSignals("a", "1")
                    dataOnSignalPatch("probe(patch)") {
                        debounce = 20.milliseconds
                        debounceLeading = true
                        debounceNoTrailing = true
                    }
                }
            },
            dslCase("on signal patch debounce", "dataOnSignalPatch", probe = mapOf("eval" to "Datastar.mergePatch({a: 2})"), expect = {
                listensPlain("document", "datastar-signal-patch")
                timer("setTimeout", 100)
                store = """{"a":1}"""
                storeAfter = """{"a":2}"""
                probes = listOf(listOf(mapOf("a" to 2)))
            }) {
                div {
                    dataSignals("a", "1")
                    dataOnSignalPatch("probe(patch)") { debounce = 100.milliseconds }
                }
            },
        )

    private val signals =
        listOf(
            dslCase("signals keyed camelCase", "dataSignals", key = "fooBar", expect = {
                store = """{"fooBar":1}"""
            }) { div { dataSignals("fooBar", "1") } },
            dslCase("signals keyed dotted", "dataSignals", key = "user.firstName", expect = {
                store = """{"user":{"firstName":"x"}}"""
            }) { div { dataSignals("user.firstName", "'x'") } },
            dslCase("signals keyed names", "dataSignals", expect = {
                store = """{"URLBase":1,"x2y":2,"v2Api":3,"_private":4,"b_":5,"a":7}"""
            }) {
                div {
                    dataSignals("URLBase", "1")
                    dataSignals("x2y", "2")
                    dataSignals("v2Api", "3")
                    dataSignals("_private", "4")
                    dataSignals("b_", "5")
                    dataSignals("a", "7")
                }
            },
            dslCase("signals keyed if missing", "dataSignals", key = "a", expect = {
                store = """{"a":1}"""
            }) {
                div {
                    dataSignals("a", "1")
                    div { dataSignals("a", "2", ifMissing = true) }
                }
            },
            dslCase("signals object form", "dataSignals", expect = {
                store = """{"a":1,"b":{"c":"x"}}"""
            }) { div { dataSignals("{a: 1, b: {c: 'x'}}") } },
            dslCase("signals object form if missing", "dataSignals", expect = {
                store = """{"a":1,"b":2}"""
            }) {
                div {
                    dataSignals("a", "1")
                    div { dataSignals("{a: 2, b: 2}", ifMissing = true) }
                }
            },
            dslCase("signals pairs", "dataSignals", expect = {
                // The client holds no null: a patch's null removes the key, so "none" is not
                // declared, and reading $none would give "" (signals.md).
                store = """{"count":0,"user":{"firstName":"","tags":["a","b"]},"ratio":0.5,"on":true}"""
            }) {
                div {
                    dataSignals(
                        "count" to 0,
                        "user.firstName" to "",
                        "user.tags" to listOf("a", "b"),
                        "ratio" to 0.5,
                        "on" to true,
                        "none" to null,
                    )
                }
            },
            dslCase("signals pairs with a nested key as written", "dataSignals", expect = {
                store = """{"user":{"first-name":""}}"""
            }) { div { dataSignals("user" to mapOf("first-name" to "")) } },
            dslCase("signals pairs if missing", "dataSignals", expect = {
                store = """{"a":1,"b":2}"""
            }) {
                div {
                    dataSignals("a" to 1)
                    div { dataSignals("a" to 2, "b" to 2, ifMissing = true) }
                }
            },
            dslCase("signals from a JSON value", "dataSignals", expect = {
                // A null inside an array is read back as "", as every null the client reads is.
                // The big number is a JavaScript number in the client, as JSON.parse makes it.
                store = """{"a":1,"b":{"c":[true,""]},"big":1234567890.1234567}"""
            }) { div { dataSignals(JsonParser.parse("""{"a":1,"b":{"c":[true,null]},"big":1234567890.1234567890}""")) } },
            dslCase("signals with strings the HTML and JS must carry", "dataSignals", expect = {
                store = """{"s":"a\"b'c&amp;<\/script>\n\\  ;"}"""
            }) { div { dataSignals("s" to "a\"b'c&amp;</script>\n\\  ;") } },
            dslCase("computed keyed", "dataComputed", key = "total", expect = {
                store = """{"a":1,"total":2}"""
            }) {
                div {
                    dataSignals("a", "1")
                    dataComputed("total", "${'$'}a + 1")
                }
            },
            dslCase("computed keyed PascalCase", "dataComputed", key = "Total", expect = {
                store = """{"a":1,"Total":2}"""
            }) {
                div {
                    dataSignals("a", "1")
                    dataComputed("Total", "${'$'}a + 1")
                }
            },
            dslCase("computed object form", "dataComputed", expect = {
                store = """{"a":1,"double":2}"""
            }) {
                div {
                    dataSignals("a", "1")
                    dataComputed("{double: () => ${'$'}a * 2}")
                }
            },
            dslCase("ref", "dataRef", key = "myEl", expect = { store = """{"myEl":"<div>"}""" }) { div { dataRef("myEl") } },
            dslCase("indicator", "dataIndicator", key = "loading", probe = mapOf("rounds" to 1), expect = {
                listensPlain("document", "datastar-fetch")
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                store = """{"loading":false}"""
                // The indicator is set before the signals are read for the request.
                request("GET", "http://localhost/x?datastar=%7B%22loading%22%3Atrue%7D", headers = ACCEPT)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataIndicator("loading")
                    dataOnClick(get("/x"))
                }
            },
            dslCase("json signals", "dataJsonSignals", expect = {
                store = """{"a":1,"_b":2}"""
                // Unlike a fetch, it shows the signals that start with _.
                text("pre", "{\n  \"a\": 1,\n  \"_b\": 2\n}")
            }) {
                div {
                    dataSignals("a" to 1, "_b" to 2)
                    pre { dataJsonSignals() }
                }
            },
        )

    private val bind =
        listOf(
            dslCase(
                "bind a text input",
                "dataBind",
                key = "name",
                probe =
                    mapOf(
                        "set" to listOf(listOf("input", "value", "b")),
                        "dispatch" to listOf(listOf("input", "input")),
                        "rounds" to 1,
                    ),
                expect = {
                    listensPlain("input", "input")
                    listensPlain("input", "datastar-prop-change")
                    store = """{"name":"a"}"""
                    storeAfter = """{"name":"b"}"""
                    heard("input", "input", 0)
                },
            ) {
                input {
                    value = "a"
                    dataBind("name")
                }
            },
            dslCase("bind a dotted signal", "dataBind", key = "form.firstName", expect = {
                listensPlain("input", "input")
                listensPlain("input", "datastar-prop-change")
                store = """{"form":{"firstName":""}}"""
                heard("input", "input", 0, 0)
            }) { input { dataBind("form.firstName") } },
            dslCase(
                "bind a checkbox",
                "dataBind",
                key = "on",
                probe =
                    mapOf(
                        "set" to listOf(listOf("input", "checked", true)),
                        "dispatch" to listOf(listOf("input", "input")),
                        "rounds" to 1,
                    ),
                expect = {
                    listensPlain("input", "input")
                    listensPlain("input", "datastar-prop-change")
                    store = """{"on":false}"""
                    storeAfter = """{"on":true}"""
                    heard("input", "input", 0)
                },
            ) { input(type = InputType.checkBox) { dataBind("on") } },
            dslCase("bind radios", "dataBind", key = "r", expect = {
                listensPlain("input", "input")
                listensPlain("input", "datastar-prop-change")
                listensPlain("input2", "input")
                listensPlain("input2", "datastar-prop-change")
                store = """{"r":"b"}"""
                attr("input", "name", "r")
                attr("input2", "name", "r")
                heard("input", "input", 0, 0)
                heard("input2", "input", 0, 0)
            }) {
                input(type = InputType.radio) {
                    value = "a"
                    dataBind("r")
                }
                input(type = InputType.radio) {
                    value = "b"
                    checked = true
                    dataBind("r")
                }
            },
            dslCase("bind a select", "dataBind", key = "pick", expect = {
                listensPlain("select", "change")
                listensPlain("select", "datastar-prop-change")
                store = """{"pick":"a"}"""
                heard("select", "change", 0, 0)
            }) {
                select {
                    dataBind("pick")
                    option {
                        value = "a"
                        +"A"
                    }
                    option {
                        value = "b"
                        +"B"
                    }
                }
            },
            dslCase("bind a textarea", "dataBind", key = "note", expect = {
                listensPlain("textarea", "input")
                listensPlain("textarea", "datastar-prop-change")
                store = """{"note":"hi"}"""
                heard("textarea", "input", 0, 0)
            }) {
                textArea {
                    dataBind("note")
                    +"hi"
                }
            },
            dslCase(
                "bind a checkbox to its value",
                "dataBind",
                key = "c",
                expect = {
                    listensPlain("input", "input")
                    listensPlain("input", "datastar-prop-change")
                    // Without prop the signal would hold checked, false.
                    store = """{"c":"on"}"""
                    heard("input", "input", 0, 0)
                },
            ) { input(type = InputType.checkBox) { dataBind("c") { prop = "value" } } },
            dslCase(
                "bind a number to a property",
                "dataBind",
                key = "n",
                probe =
                    mapOf(
                        "set" to listOf(listOf("input", "value", "7")),
                        "dispatch" to listOf(listOf("input", "input")),
                        "rounds" to 1,
                    ),
                expect = {
                    listensPlain("input", "input")
                    listensPlain("input", "datastar-prop-change")
                    store = """{"n":3}"""
                    storeAfter = """{"n":7}"""
                    heard("input", "input", 0)
                },
            ) {
                input(type = InputType.number) {
                    value = "3"
                    dataBind("n") { prop = "valueAsNumber" }
                }
            },
            dslCase(
                "bind on other events",
                "dataBind",
                key = "name",
                probe =
                    mapOf(
                        "set" to listOf(listOf("input", "value", "b")),
                        "dispatch" to listOf(listOf("input", "blur")),
                        "rounds" to 1,
                    ),
                expect = {
                    listensPlain("input", "change")
                    listensPlain("input", "blur")
                    listensPlain("input", "datastar-prop-change")
                    store = """{"name":"a"}"""
                    storeAfter = """{"name":"b"}"""
                    heard("input", "blur", 0)
                },
            ) {
                input {
                    value = "a"
                    dataBind("name") { events = listOf("change", "blur") }
                }
            },
        )

    private val markup =
        listOf(
            dslCase("text", "dataText", expect = { text("div", "x") }) { div { dataText("'x'") } },
            dslCase("show false", "dataShow", expect = { attr("div", "style", "display: none;") }) { div { dataShow("false") } },
            dslCase("show true", "dataShow", expect = { attr("div", "style", null) }) { div { dataShow("true") } },
            dslCase("class keyed kebab", "dataClass", key = "is-open", expect = {
                attr("div", "class", "is-open")
            }) { div { dataClass("is-open", "true") } },
            dslCase("class keyed camelCase", "dataClass", key = "isOpen", expect = {
                attr("div", "class", "isOpen")
            }) { div { dataClass("isOpen", "true") } },
            dslCase("class keyed mixed", "dataClass", key = "foo-Bar", expect = {
                attr("div", "class", "foo-Bar")
            }) { div { dataClass("foo-Bar", "true") } },
            dslCase("class keyed with a colon", "dataClass", key = "hover:bg-red-500", expect = {
                attr("div", "class", "hover:bg-red-500")
            }) { div { dataClass("hover:bg-red-500", "true") } },
            dslCase("class keyed with case snake", "dataClass", key = "my-class", case = "snake", expect = {
                attr("div", "class", "my_class")
            }) { div { dataClass("my-class", "true", Case.SNAKE) } },
            dslCase(
                "class keyed with case kebab",
                "dataClass",
                key = "myClass",
                case = "kebab",
                expect = { attr("div", "class", "my-class") },
            ) {
                div { dataClass("myClass", "true", Case.KEBAB) }
            },
            dslCase(
                "class keyed with case pascal",
                "dataClass",
                key = "my-class",
                case = "pascal",
                expect = { attr("div", "class", "MyClass") },
            ) {
                div { dataClass("my-class", "true", Case.PASCAL) }
            },
            dslCase("class keyed ending in an underscore", "dataClass", key = "b_", expect = { attr("div", "class", "b_") }) {
                div { dataClass("b_", "true") }
            },
            dslCase("class object form", "dataClass", expect = {
                attr("div", "class", "MuiButton-root")
            }) { div { dataClass("{'MuiButton-root': true}") } },
            dslCase("style keyed", "dataStyle", key = "backgroundColor", expect = {
                attr("div", "style", "background-color: red;")
            }) { div { dataStyle("backgroundColor", "'red'") } },
            dslCase("style keyed kebab", "dataStyle", key = "font-size", expect = {
                attr("div", "style", "font-size: 12px;")
            }) { div { dataStyle("font-size", "'12px'") } },
            dslCase("style custom property", "dataStyle", key = "--brand2", expect = {
                attr("div", "style", "--brand2: #10161f;")
            }) { div { dataStyle("--brand2", "'#10161f'") } },
            dslCase("style object form", "dataStyle", expect = {
                attr("div", "style", "background-color: red;")
            }) { div { dataStyle("{backgroundColor: 'red'}") } },
            dslCase("attr keyed", "dataAttr", key = "aria-label", expect = {
                attr("div", "aria-label", "hi")
            }) { div { dataAttr("aria-label", "'hi'") } },
            dslCase("attr keyed with a colon", "dataAttr", key = "xlink:href", expect = {
                attr("div", "xlink:href", "/x")
            }) { div { dataAttr("xlink:href", "'/x'") } },
            dslCase("attr object form", "dataAttr", expect = { attr("div", "title", "t") }) { div { dataAttr("{title: 't'}") } },
            dslCase(
                "attr object form on svg",
                "dataAttr",
                expect = { attr("svg", "viewBox", "0 0 1 1") },
            ) { svg { dataAttr("{viewBox: '0 0 1 1'}") } },
            dslCase("ignore", "dataIgnore", expect = { text("span", "old") }) {
                div {
                    dataIgnore()
                    span {
                        dataText("'new'")
                        +"old"
                    }
                }
            },
            dslCase("ignore self", "dataIgnore", expect = {
                text("span", "new")
                attr("div", "class", null)
            }) {
                div {
                    dataIgnore(self = true)
                    dataClass("on", "true")
                    span {
                        dataText("'new'")
                        +"old"
                    }
                }
            },
            dslCase("ignore morph", "dataIgnoreMorph", patch = {
                div {
                    id = "m"
                    dataIgnoreMorph()
                    +"new"
                }
            }, expect = {
                text("m", "old")
            }) {
                div {
                    id = "m"
                    dataIgnoreMorph()
                    +"old"
                }
            },
            dslCase("preserve attr", "dataPreserveAttr", patch = {
                details {
                    id = "d"
                    dataPreserveAttr("open", "class")
                }
            }, expect = {
                attr("d", "open", "")
                attr("d", "class", "x")
            }) {
                details {
                    id = "d"
                    attributes["open"] = ""
                    attributes["class"] = "x"
                    dataPreserveAttr("open", "class")
                }
            },
            dslCase("nonce", "dataNonce", expect = {
                // The client reads the nonce once and takes it off the page, then compiles under it.
                attr("html", "data-nonce", null)
                text("div", "2")
            }) {
                html {
                    dataNonce("abc")
                    body { div { dataText("1 + 1") } }
                }
            },
        )

    private val actions =
        listOf(
            dslCase("get", "get", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                store = """{"a":1}"""
                request("GET", "http://localhost/x?datastar=%7B%22a%22%3A1%7D", headers = ACCEPT)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataSignals("a", "1")
                    dataOnClick(get("/x"))
                }
            },
            dslCase("post", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":1}"""
                request("POST", "http://localhost/x", """{"a":1}""", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataSignals("a", "1")
                    dataOnClick(post("/x"))
                }
            },
            dslCase("put", "put", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("PUT", "http://localhost/x", "{}", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(put("/x")) } },
            dslCase("patch", "patch", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("PATCH", "http://localhost/x", "{}", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(patch("/x")) } },
            dslCase("delete", "delete", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("DELETE", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(delete("/x")) } },
            dslCase("query", "query", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("QUERY", "http://localhost/x", "{}", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(query("/x")) } },
            dslCase("get a uri with a query and quotes", "get", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                // The client rebuilds the query with URLSearchParams, which encodes a space as +.
                request("GET", "http://localhost/x?q=it%27s+%22a%22&datastar=%7B%7D", headers = ACCEPT)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(get("/x?q=it's \"a\"")) } },
            dslCase("post as a form", "post", probe = mapOf("rounds" to 1, "dispatch" to listOf(listOf("button", "click"))), expect = {
                listens("button", "click")
                listensPlain("form", "submit")
                request("POST", "http://localhost/x", "q=z", ACCEPT + ("Content-Type" to "application/x-www-form-urlencoded"))
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                form {
                    input {
                        name = "q"
                        value = "z"
                    }
                    button(type = ButtonType.button) {
                        dataOnClick(
                            post("/x") {
                                contentType =
                                    FetchOptions.ContentType.FORM
                            },
                        )
                    }
                }
            },
            dslCase("post a form found by selector", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                listensPlain("f", "submit")
                request("POST", "http://localhost/x", "q=y", ACCEPT + ("Content-Type" to "application/x-www-form-urlencoded"))
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                form {
                    id = "f"
                    input {
                        name = "q"
                        value = "y"
                    }
                }
                button {
                    dataOnClick(
                        post("/x") {
                            contentType = FetchOptions.ContentType.FORM
                            selector = "#f"
                        },
                    )
                }
            },
            dslCase("post filtered signals", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":1,"b":2,"_c":3}"""
                request("POST", "http://localhost/x", """{"b":2}""", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataSignals("a" to 1, "b" to 2, "_c" to 3)
                    dataOnClick(
                        post("/x") {
                            filterSignals =
                                SignalFilter(include = Regex("^b$"))
                        },
                    )
                }
            },
            dslCase("post filtered by an exclude with a slash", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a/b":1,"c":2}"""
                request("POST", "http://localhost/x", """{"c":2}""", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataSignals("{'a/b': 1, c: 2}")
                    dataOnClick(post("/x") { filterSignals = SignalFilter(exclude = Regex("a/b")) })
                }
            },
            dslCase("post with headers", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("POST", "http://localhost/x", "{}", JSON_BODY + ("X-Csrf" to "t'k\"n"))
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(post("/x") { headers = mapOf("X-Csrf" to "t'k\"n") }) } },
            dslCase("post with a payload", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("POST", "http://localhost/x", """{"id":7,"tags":["a"],"s":"it's"}""", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(post("/x") { payload = mapOf("id" to 7, "tags" to listOf("a"), "s" to "it's") }) } },
            dslCase("post with a payload expression", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"sel":3}"""
                request("POST", "http://localhost/x", """{"id":3}""", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataSignals("sel", "3")
                    dataOnClick(post("/x") { payloadExpr = "{id: ${'$'}sel}" })
                }
            },
            dslCase("post to an address and with a header the page computes", "postExpr", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"id":3}"""
                request("POST", "http://localhost/items/3", """{"id":3}""", JSON_BODY + ("X-Id" to 3))
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataSignals("id", "3")
                    dataOnClick(postExpr("'/items/' + ${'$'}id") { headerExprs = mapOf("X-Id" to "${'$'}id") })
                }
            },
            dslCase("get open when hidden", "get", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(get("/x") { openWhenHidden = true }) } },
            dslCase("post closed when hidden", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                request("POST", "http://localhost/x", "{}", JSON_BODY)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(post("/x") { openWhenHidden = false }) } },
            dslCase("get retried on error", "get", probe = mapOf("rounds" to 1, "respond" to mapOf("status" to 500)), expect = {
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                // Each wait is the one before times the scaler, up to the longest.
                timer("setTimeout", 100)
                timer("setTimeout", 300)
                timer("setTimeout", 500)
                // Each retry is a request of its own; only the last is cancelled, once the client gives up.
                repeat(3) { request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false) }
                request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                errors += "FetchFailed"
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataOnClick(
                        get("/x") {
                            retry = FetchOptions.Retry.ERROR
                            retryInterval = 100.milliseconds
                            retryScaler = 3.0
                            retryMaxWait = 500.milliseconds
                            retryMaxCount = 3
                        },
                    )
                }
            },
            dslCase("get never retried", "get", probe = mapOf("rounds" to 1, "respond" to mapOf("status" to 500)), expect = {
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) { button { dataOnClick(get("/x") { retry = FetchOptions.Retry.NEVER }) } },
            dslCase(
                "get never retried gives up on a request that fails",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "respond" to mapOf("fail" to true),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    // One request and no wait: a request that never reached the server is not retried.
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    errors += "FetchFailed"
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) {
                button {
                    dataOnClick(
                        get("/x") {
                            retry = FetchOptions.Retry.NEVER
                            retryMaxCount = 1
                        },
                    )
                }
            },
            dslCase("get retried always", "get", probe = mapOf("rounds" to 1, "respond" to mapOf("status" to 500)), expect = {
                listens("button", "click")
                listensPlain("document", "visibilitychange")
                timer("setTimeout", 1000)
                request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false)
                request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                errors += "FetchFailed"
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                button {
                    dataOnClick(
                        get("/x") {
                            retry = FetchOptions.Retry.ALWAYS
                            retryMaxCount = 1
                        },
                    )
                }
            },
            // Two clicks on requests that are never answered: by default the second cancels the first.
            dslCase(
                "get cancels the request before it",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "burst" to 2,
                        "respond" to mapOf("hang" to true),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    listensPlain("AbortSignal", "abort")
                    listensPlain("document", "visibilitychange")
                    listensPlain("AbortSignal", "abort")
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false)
                    heard("button", "click", 0)
                },
            ) { button { dataOnClick(get("/x")) } },
            dslCase(
                "get with request cancellation disabled",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "burst" to 2,
                        "respond" to mapOf("hang" to true),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    listensPlain("AbortSignal", "abort")
                    listensPlain("document", "visibilitychange")
                    listensPlain("AbortSignal", "abort")
                    repeat(2) { request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false) }
                    heard("button", "click", 0)
                },
            ) { button { dataOnClick(get("/x") { requestCancellation = FetchOptions.RequestCancellation.DISABLED }) } },
            dslCase("set all", "setAll", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":1,"b":2,"c":3}"""
                storeAfter = """{"a":0,"b":0,"c":3}"""
                heard("button", "click", 0)
            }) {
                button {
                    dataSignals("a" to 1, "b" to 2, "c" to 3)
                    dataOnClick(setAll(0, SignalFilter(exclude = Regex("^c$"))))
                }
            },
            dslCase("toggle all", "toggleAll", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":false,"b":true}"""
                storeAfter = """{"a":true,"b":false}"""
                heard("button", "click", 0)
            }) {
                button {
                    dataSignals("a" to false, "b" to true)
                    dataOnClick(toggleAll())
                }
            },
            dslCase("peek", "peek", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":4}"""
                heard("button", "click", 1)
                probes = listOf(listOf(4))
            }) {
                button {
                    dataSignals("a", "4")
                    dataOnClick("probe(${peek(signal("a"))})")
                }
            },
            dslCase(
                "get retried on error, each option an expression the page computes",
                "get",
                probe = mapOf("rounds" to 1, "respond" to mapOf("status" to 500)),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    store = """{"r":"error","i":100,"s":3,"w":500,"n":3,"h":false,"p":"^q$"}"""
                    timer("setTimeout", 100)
                    timer("setTimeout", 300)
                    timer("setTimeout", 500)
                    // The filter includes no signal, so the query string holds an empty object.
                    repeat(3) { request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false) }
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    errors += "FetchFailed"
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) {
                button {
                    dataSignals("r", "'error'")
                    dataSignals("i", "100")
                    dataSignals("s", "3")
                    dataSignals("w", "500")
                    dataSignals("n", "3")
                    dataSignals("h", "false")
                    dataSignals("p", "'^q$'")
                    dataOnClick(
                        get("/x") {
                            retryExpr = "${'$'}r"
                            retryIntervalExpr = "${'$'}i"
                            retryScalerExpr = "${'$'}s"
                            retryMaxWaitExpr = "${'$'}w"
                            retryMaxCountExpr = "${'$'}n"
                            openWhenHiddenExpr = "${'$'}h"
                            filterSignals = SignalFilter(includeExpr = "${'$'}p")
                        },
                    )
                }
            },
            dslCase("post a form whose content type and selector the page computes", "post", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                listensPlain("f", "submit")
                store = """{"ct":"form","sel":"#f"}"""
                request("POST", "http://localhost/x", "q=y", ACCEPT + ("Content-Type" to "application/x-www-form-urlencoded"))
                heard("button", "click", 0)
                listensPlain("AbortSignal", "abort")
            }) {
                form {
                    id = "f"
                    input {
                        name = "q"
                        value = "y"
                    }
                }
                button {
                    dataSignals("ct", "'form'")
                    dataSignals("sel", "'#f'")
                    dataOnClick(
                        post("/x") {
                            contentTypeExpr = "${'$'}ct"
                            selectorExpr = "${'$'}sel"
                        },
                    )
                }
            },
            dslCase(
                "post filtered by a filter written as an expression, with a string include",
                "post",
                probe =
                    mapOf(
                        "rounds" to 1,
                    ),
                expect = {
                    listens("button", "click")
                    store = """{"a":1,"b":2}"""
                    request("POST", "http://localhost/x", """{"b":2}""", JSON_BODY)
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) {
                button {
                    dataSignals("a" to 1, "b" to 2)
                    dataOnClick(post("/x") { filterSignals = SignalFilter(filterExpr = "{include: '^b$'}") })
                }
            },
            dslCase("set all and toggle all with filters the page computes", "setAll", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a1":1,"a2":2,"b":3,"t":false,"u":false}"""
                storeAfter = """{"a1":0,"a2":0,"b":3,"t":true,"u":false}"""
                heard("button", "click", 0)
            }) {
                button {
                    dataSignals("a1" to 1, "a2" to 2, "b" to 3, "t" to false, "u" to false)
                    dataOnClick(
                        setAll(0, SignalFilter(includeExpr = "'^a'")) + "; " + toggleAll(SignalFilter(filterExpr = "{include: /^t$/}")),
                    )
                }
            },
            dslCase("peek of a function the page holds", "peekExpr", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":4}"""
                heard("button", "click", 1)
                probes = listOf(listOf(4))
            }) {
                button {
                    dataSignals("a", "4")
                    dataOnClick("probe(${peekExpr("() => ${'$'}a")})")
                }
            },
            dslCase("peek of an object literal", "peek", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"a":4}"""
                heard("button", "click", 1)
                probes = listOf(listOf(mapOf("a" to 4)))
            }) {
                button {
                    dataSignals("a", "4")
                    dataOnClick("probe(${peek("{a: ${'$'}a}")})")
                }
            },
            dslCase("expression helpers", "statements", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                store = """{"n":1,"m":5,"on":false,"s":"","t":0}"""
                storeAfter = """{"n":2,"m":4,"on":true,"s":"it's","t":2}"""
                heard("button", "click", 1)
                probes = listOf(listOf(false))
            }) {
                button {
                    dataSignals("n" to 1, "m" to 5, "on" to false, "s" to "", "t" to 0)
                    dataOnClick(
                        statements(
                            increment("n"),
                            decrement("m"),
                            toggle("on"),
                            set("s", "it's"),
                            setExpr("t", "${signal("n")}"),
                            "probe(${not("on")})",
                        ),
                    )
                }
            },
            dslCase("a JavaScript string from js()", "js", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                heard("button", "click", 1)
                probes = listOf(listOf("a'b\"c\\d</script> "))
            }) { button { dataOnClick("probe(${js("a'b\"c\\d</script> ")})") } },
        )

    private val values =
        listOf(
            dslCase("an expression with quotes and markup", "dataText", expect = {
                text("div", "a\"b'c<d>&e")
            }) { div { dataText("'a\"b\\'c<d>&e'") } },
            dslCase("an expression with a character reference in a string", "dataText", expect = {
                text("div", "&amp;")
            }) { div { dataText("'&amp;'") } },
            dslCase("an expression with a backslash before an ampersand", "dataText", expect = {
                text("div", "&amp;")
            }) { div { dataText("'\\&amp;'") } },
            dslCase("an expression with an escaped backslash before an ampersand", "dataText", expect = {
                text("div", "\\&")
            }) { div { dataText("'\\\\&'") } },
            dslCase("a filter whose regex has a backslash before an ampersand", "dataJsonSignals", expect = {
                store = """{"a&b":1,"c":2}"""
                text("pre", "{\"a&b\":1}")
            }) {
                div {
                    dataSignals("{'a&b': 1, c: 2}")
                    pre { dataJsonSignals(SignalFilter(include = Regex("^a\\&b$")), terse = true) }
                }
            },
            dslCase("an expression with a line break", "dataText", expect = { text("div", "a\nb") }) { div { dataText("'a\\nb'\n") } },
            dslCase("an expression with a no-break space", "dataText", expect = { text("div", "a b") }) { div { dataText("'a b'") } },
            dslCase("an expression ending in a backslash in a regex", "dataText", expect = {
                text("div", "true")
            }) { div { dataText("/\\\\/.test('\\\\')") } },
            dslCase("an expression with a script end in a string", "dataText", expect = {
                text("div", "</script>")
            }) { div { dataText("'</script>'") } },
            // The client rewrites a `$` and the name after it as a signal wherever it is outside a string.
            dslCase("an object key holding a dollar stays a key", "set", probe = mapOf("rounds" to 1), expect = {
                listens("button", "click")
                storeAfter = """{"o":{"${'$'}a":1,"_${'$'}x":2}}"""
                heard("button", "click", 0)
            }) { button { dataOnClick(set("o", mapOf("${'$'}a" to 1, "_${'$'}x" to 2))) } },
            // The client cuts an expression into statements at each `;` outside a string, and reads a
            // quote after a `\` as escaped: a value ending in a backslash must not reach past its string.
            dslCase("values ending in a backslash stay inside their strings", "dataSignals", expect = {
                store = """{"a1":"C:\\","a2":";","b1":"a\\'","b2":";","c1":"\\\"","c2":";","d1":"x\\\\","d2":";"}"""
                text("span", "C:\\;")
            }) {
                div { dataSignals("a1" to "C:\\", "a2" to ";") }
                div { dataSignals("b1" to "a\\'", "b2" to ";") }
                div { dataSignals("c1" to "\\\"", "c2" to ";") }
                div { dataSignals("d1" to "x\\\\", "d2" to ";") }
                span { dataText(js("C:\\") + " + " + js(";")) }
            },
            // The client's rewrite of $name and @name( skips strings but knows no regex literal, so a
            // quote or a `$` in one must not hide what follows it. Each button sets its own signal after
            // the filter; each text tests the regex and ends in `;/`, which a literal read too far would eat.
            dslCase("a regex filter hides no signal or action after it", "setAll", probe = mapOf("rounds" to 1), expect = {
                val patterns = filterPatterns.map { it.first }
                for (i in patterns.indices) {
                    listens(if (i == 0) "button" else "button${i + 1}", "click")
                }
                store = "{" + patterns.indices.joinToString(",") { "\"m$it\":\"\"" } + "}"
                storeAfter = "{" + patterns.indices.joinToString(",") { "\"m$it\":\"done\"" } + "}"
                for (i in patterns.indices) heard(if (i == 0) "button" else "button${i + 1}", "click", 0)
                filterPatterns.forEachIndexed { i, (_, sample, matches) ->
                    text(if (i == 0) "span" else "span${i + 1}", "$matches;/")
                    check(sample.isNotEmpty() || !matches)
                }
            }) {
                div {
                    dataSignals(*filterPatterns.indices.map { "m$it" to "" }.toTypedArray())
                    filterPatterns.forEachIndexed { i, (pattern, sample, _) ->
                        button { dataOnClick(setAll(true, SignalFilter(include = Regex(pattern))) + "; " + set("m$i", "done")) }
                        span { dataText(SignalFilter.regexLiteral(Regex(pattern)) + ".test(" + js(sample) + ") + ';/'") }
                    }
                }
            },
        )

    private val aliased =
        listOf(
            dslCase("aliased signals and on", "dataSignals", prefix = "data-star-", expect = {
                listens("button", "click")
                store = """{"fooBar":1}"""
                heard("button", "click", 1, 1)
            }) {
                button {
                    dataSignals("fooBar", "1")
                    dataOnClick("probe(evt)")
                }
            },
            dslCase("aliased ignore", "dataIgnore", prefix = "data-star-", expect = {
                text("span", "old")
                // The bundle reads the prefix: an element outside the ignored one is applied.
                text("p", "on")
            }) {
                div {
                    dataIgnore()
                    span {
                        dataText("'new'")
                        +"old"
                    }
                }
                p { dataText("'on'") }
            },
            dslCase("aliased preserve attr", "dataPreserveAttr", prefix = "data-star-", patch = {
                details {
                    id = "d"
                    dataPreserveAttr("open")
                }
            }, expect = {
                attr("d", "open", "")
            }) {
                details {
                    id = "d"
                    attributes["open"] = ""
                    dataPreserveAttr("open")
                }
            },
            dslCase("aliased json signals", "dataJsonSignals", prefix = "data-star-", expect = {
                store = """{"a":1}"""
                text("pre", "{\"a\":1}")
            }) {
                div {
                    dataSignals("a" to 1)
                    pre { dataJsonSignals(terse = true) }
                }
            },
            dslCase(
                "aliased on signal patch filtered",
                "dataOnSignalPatch",
                prefix = "data-star-",
                probe =
                    mapOf("eval" to "Datastar.mergePatch({a: 2}); Datastar.mergePatch({b: 3})"),
                expect = {
                    listensPlain("document", "datastar-signal-patch")
                    store = """{"a":1,"b":1}"""
                    storeAfter = """{"a":2,"b":3}"""
                    probes = listOf(listOf(mapOf("a" to 2)))
                },
            ) {
                div {
                    dataSignals("a" to 1, "b" to 1)
                    dataOnSignalPatch("probe(patch)", SignalFilter(include = Regex("^a$")))
                }
            },
            dslCase("json signals filtered and terse", "dataJsonSignals", expect = {
                store = """{"a":1,"b":2}"""
                text("pre", "{\"b\":2}")
            }) {
                div {
                    dataSignals("a" to 1, "b" to 2)
                    pre { dataJsonSignals(SignalFilter(include = Regex("^b$")), terse = true) }
                }
            },
            dslCase(
                "an svg element",
                "dataClass",
                key = "isOn",
                expect = { attr("svg", "class", "isOn") },
            ) { svg { dataClass("isOn", "true") } },
        )

    /** What Datastar 1.0.5 does that an older client did otherwise, each as a page or a server sees it. */
    private val since105 =
        listOf(
            dslCase(
                "on debounce does not run once the element is removed",
                "dataOnClick",
                probe = mapOf("rounds" to 1, "between" to "document.querySelector('button').remove()"),
                expect = {
                    listens("button", "click")
                    timer("setTimeout", 500)
                    heard("button", "click", 0)
                    probes = emptyList()
                },
            ) { button { dataOnClick("probe(evt)") { debounce = 500.milliseconds } } },
            dslCase(
                "on signal patch debounce is not restarted by a patch the filter drops",
                "dataOnSignalPatch",
                probe = mapOf("eval" to "Datastar.mergePatch({a: 2}); Datastar.mergePatch({b: 3})"),
                expect = {
                    listensPlain("document", "datastar-signal-patch")
                    timer("setTimeout", 500)
                    store = """{"a":1,"b":1}"""
                    storeAfter = """{"a":2,"b":3}"""
                    probes = listOf(listOf(mapOf("a" to 2)))
                },
            ) {
                div {
                    dataSignals("a" to 1, "b" to 1)
                    dataOnSignalPatch("probe(patch)", SignalFilter(include = Regex("^a$"))) { debounce = 500.milliseconds }
                }
            },
            dslCase(
                "a computed replaced by another wakes what read it",
                "dataComputed",
                key = "x",
                probe = mapOf("rounds" to 1),
                patch = {
                    div {
                        id = "slot"
                        span { dataComputed("x", "${'$'}b") }
                    }
                },
                expect = {
                    listens("button", "click")
                    store = """{"a":1,"b":1,"x":1}"""
                    storeAfter = """{"a":1,"b":5,"x":5}"""
                    heard("button", "click", 0)
                    text("shown", "5")
                },
            ) {
                div {
                    dataSignals("a" to 1, "b" to 1)
                    dataComputed("x", "${'$'}a")
                }
                p {
                    id = "shown"
                    dataText("${'$'}x")
                }
                div { id = "slot" }
                button { dataOnClick("${'$'}b = 5") }
            },
            dslCase(
                "an attribute the client refuses does not stop the ones after it",
                "dataText",
                expect = {
                    errors += "KeyOrValueRequired"
                    text("span", "shown")
                },
            ) {
                // Written by hand: the DSL has no call that writes data-bind with neither a key nor a value.
                div { attributes["data-bind"] = "" }
                span { dataText("'shown'") }
            },
            dslCase(
                "init runs once more for an element a patch moves, not twice",
                "dataInit",
                patch = {
                    div {
                        id = "wrap"
                        p {
                            span {
                                id = "moved"
                                dataInit("probe('i')")
                            }
                        }
                    }
                },
                expect = { probes = listOf(listOf("i"), listOf("i")) },
            ) {
                div {
                    id = "wrap"
                    span {
                        id = "moved"
                        dataInit("probe('i')")
                    }
                }
            },
            dslCase(
                "bind keeps the signal while the input holds what it cannot read",
                "dataBind",
                key = "n",
                probe =
                    mapOf(
                        // happy-dom never reports bad input, so the case says it does, as a browser would for a half-typed number.
                        "eval" to "Object.defineProperty(document.querySelector('input'), 'validity', {value: {badInput: true}})",
                        "set" to listOf(listOf("input", "value", "")),
                        "dispatch" to listOf(listOf("input", "input")),
                        "rounds" to 1,
                    ),
                expect = {
                    listensPlain("input", "input")
                    listensPlain("input", "datastar-prop-change")
                    store = """{"n":5}"""
                    heard("input", "input", 0)
                },
            ) {
                input(type = InputType.number) {
                    dataSignals("n", "5")
                    dataBind("n")
                }
            },
            dslCase(
                "get retried always stops at retryMaxCount over the whole action",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "respond" to
                            mapOf("status" to 200, "headers" to mapOf("Content-Type" to "text/event-stream"), "body" to ": open\n\n"),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    // A stream that ends restores the first wait, so both waits are the same.
                    timer("setTimeout", 100)
                    timer("setTimeout", 100)
                    repeat(2) { request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false) }
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    errors += "FetchFailed"
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) {
                button {
                    dataOnClick(
                        get("/x") {
                            retry = FetchOptions.Retry.ALWAYS
                            retryInterval = 100.milliseconds
                            retryMaxCount = 2
                        },
                    )
                }
            },
            dslCase(
                "get whose stream breaks counts every retry and waits longer each time",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "respond" to mapOf("status" to 200, "headers" to mapOf("Content-Type" to "text/event-stream"), "breaks" to true),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    timer("setTimeout", 100)
                    timer("setTimeout", 200)
                    repeat(2) { request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT, aborted = false) }
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    errors += "FetchFailed"
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) {
                button {
                    dataOnClick(
                        get("/x") {
                            retryInterval = 100.milliseconds
                            retryMaxCount = 2
                        },
                    )
                }
            },
            dslCase(
                "get never retried gives up on a stream that breaks",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "respond" to mapOf("status" to 200, "headers" to mapOf("Content-Type" to "text/event-stream"), "breaks" to true),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    errors += "FetchFailed"
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) { button { dataOnClick(get("/x") { retry = FetchOptions.Retry.NEVER }) } },
            dslCase(
                "get waiting to retry sends nothing once the page is hidden",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "respond" to mapOf("status" to 500),
                        "between" to
                            "Object.defineProperty(document, 'hidden', {value: true, configurable: true}); " +
                            "document.dispatchEvent(new Event('visibilitychange'))",
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    timer("setTimeout", 1000)
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    heard("button", "click", 0)
                    listensPlain("AbortSignal", "abort")
                },
            ) { button { dataOnClick(get("/x") { retry = FetchOptions.Retry.ERROR }) } },
            dslCase(
                "get answered with html reads the header datastar-view-transition-selector",
                "get",
                probe =
                    mapOf(
                        "rounds" to 1,
                        "respond" to
                            mapOf(
                                "status" to 200,
                                "headers" to
                                    mapOf(
                                        "Content-Type" to "text/html",
                                        "datastar-use-view-transition" to "true",
                                        "datastar-view-transition-selector" to "#t",
                                    ),
                                "body" to "<div id=\"t\">new</div>",
                            ),
                    ),
                expect = {
                    listens("button", "click")
                    listensPlain("document", "visibilitychange")
                    request("GET", "http://localhost/x?datastar=%7B%7D", headers = ACCEPT)
                    heard("button", "click", 0)
                    text("t", "new")
                    // The transition is the element's own, which happy-dom has none of, so the document starts none.
                    viewTransitions = 0
                    listensPlain("AbortSignal", "abort")
                },
            ) {
                div {
                    id = "t"
                    +"old"
                }
                button { dataOnClick(get("/x")) }
            },
        )

    @Test
    fun `the client reads what the DSL means`() =
        fixture.check(events + timing + observers + signals + bind + markup + actions + values + aliased + since105)

    @Test
    fun `the cases reach every entry of the catalog`() =
        fixture.checkCoverage(
            pro = false,
            exempt =
                buildMap {
                    for (attribute in listOf("bind", "ref", "indicator")) {
                        val why = "the DSL writes the signal of data-$attribute in the value, so it writes no key and no __case"
                        put("$attribute keyed", why)
                        put("$attribute __case", why)
                        for (case in listOf("camel", "kebab", "snake", "pascal")) put("$attribute __case.$case", why)
                    }
                    val picked =
                        "the DSL picks the __case of a signal name: none for a camelCase name, pascal for one that starts with a capital"
                    for (case in listOf("camel", "kebab", "snake")) {
                        put("signals __case.$case", picked)
                        put("computed __case.$case", picked)
                    }
                },
        )
}
