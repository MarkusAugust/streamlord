package no.sobernetics.streamlord.html.pro

import kotlinx.html.DIV
import kotlinx.html.div
import kotlinx.html.input
import no.sobernetics.streamlord.html.DatastarAttributes
import no.sobernetics.streamlord.html.InvalidKeyException
import no.sobernetics.streamlord.html.SignalFilter
import no.sobernetics.streamlord.html.elements
import no.sobernetics.streamlord.html.signal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ProDslTest {
    @Test
    fun `pro attributes render their documented names and modifiers`() {
        val html =
            elements {
                div {
                    dataAnimate("r", "${'$'}size * 2")
                    dataMatchMedia("isDark", "prefers-color-scheme: dark")
                    dataOnRaf("${'$'}t++") {
                        throttle = 16.milliseconds
                        throttleTrailing = true
                    }
                    dataOnResize("${'$'}w = el.clientWidth") {
                        debounce = 100.milliseconds
                        debounceLeading = true
                    }
                    dataPersist()
                    dataPersist("draft", SignalFilter.include("^form"), session = true)
                    dataQueryString(SignalFilter.exclude("^_"), omitEmpty = true, history = true)
                    dataReplaceUrl("`/page${'$'}{${'$'}page}`")
                    dataScrollIntoView(ScrollBehavior.SMOOTH, HorizontalAlign.CENTER, VerticalAlign.START, focus = true)
                    dataViewTransition(signal("name"))
                }
                input { dataCustomValidity("${'$'}a === ${'$'}b ? '' : 'Values must match.'") }
            }
        assertEquals(
            """<div data-animate:r="${'$'}size * 2" data-match-media:is-dark="'prefers-color-scheme: dark'" """ +
                """data-on-raf__throttle.16ms.trailing="${'$'}t++" data-on-resize__debounce.100ms.leading="${'$'}w = el.clientWidth" """ +
                """data-persist="" data-persist:draft__session="{include: /^form/}" """ +
                """data-query-string__filter__history="{exclude: /^_/}" data-replace-url="`/page${'$'}{${'$'}page}`" """ +
                """data-scroll-into-view__smooth__hcenter__vstart__focus="" data-view-transition="${'$'}name"></div>""" +
                """<input data-custom-validity="${'$'}a === ${'$'}b ? '' : 'Values must match.'">""",
            html,
        )
    }

    @Test
    fun `animate takes the object form and its modifiers`() {
        assertEquals(
            """<div data-animate="{r: String(${'$'}size * 2), cx: String(${'$'}x)}" """ +
                """data-animate:stroke-width__duration.250ms__delay.50ms__ease.inoutcubic__loop__pingpong="${'$'}w"></div>""",
            elements {
                div {
                    dataAnimate("{r: String(${'$'}size * 2), cx: String(${'$'}x)}")
                    dataAnimate("stroke-width", signal("w")) {
                        duration = 250.milliseconds
                        delay = 50.milliseconds
                        ease = Easing.IN_OUT_CUBIC
                        loop = true
                        pingpong = true
                    }
                }
            },
        )
        assertEquals(
            """<div data-animate__ease.outbounce="{r: '1'}"></div>""",
            elements { div { dataAnimate("{r: '1'}") { ease = Easing.OUT_BOUNCE } } },
        )
    }

    @Test
    fun `an animated attribute with a capital is refused`() {
        val e = assertFailsWith<InvalidKeyException> { elements { div { dataAnimate("strokeWidth", "${'$'}w") } } }
        assertTrue(e.message!!.endsWith("write stroke-width."), e.message)
    }

    @Test
    fun `raf and resize take the timing and view transition of on`() {
        assertEquals(
            """<div data-on-raf__delay.1000ms__debounce.20ms.leading.notrailing__throttle.16ms__viewtransition="${'$'}t++" """ +
                """data-on-resize__delay.5ms__throttle.100ms.noleading.trailing__viewtransition="${'$'}w = el.clientWidth"></div>""",
            elements {
                div {
                    dataOnRaf("${'$'}t++") {
                        delay = 1.seconds
                        debounce = 20.milliseconds
                        debounceLeading = true
                        debounceNoTrailing = true
                        throttle = 16.milliseconds
                        viewTransition = true
                    }
                    dataOnResize("${'$'}w = el.clientWidth") {
                        delay = 5.milliseconds
                        throttle = 100.milliseconds
                        throttleNoLeading = true
                        throttleTrailing = true
                        viewTransition = true
                    }
                }
            },
        )
    }

    @Test
    fun `match media quotes the query as a JavaScript string`() {
        assertEquals(
            """<div data-match-media:narrow="'(max-width: 600px) and (orientation: \x27portrait\x27)'"></div>""",
            elements { div { dataMatchMedia("narrow", "(max-width: 600px) and (orientation: 'portrait')") } },
        )
    }

    @Test
    fun `persist writes its key in kebab-case like the other raw keys`() {
        assertEquals("""<div data-persist:my-key=""></div>""", elements { div { dataPersist("myKey") } })
        // A storage key is no CSS property: a vendor's prefix gets no hyphen before it.
        assertEquals("""<div data-persist:ms-token=""></div>""", elements { div { dataPersist("msToken") } })
    }

    @Test
    fun `pro attributes honour the aliased prefix`() {
        DatastarAttributes.prefix = "data-star-"
        try {
            assertEquals(
                """<div data-star-persist:k="" data-star-query-string__history="" data-star-scroll-into-view__smooth="" data-star-on-raf="x()"></div>""",
                elements {
                    div {
                        dataPersist("k")
                        dataQueryString(history = true)
                        dataScrollIntoView(ScrollBehavior.SMOOTH)
                        dataOnRaf("x()")
                    }
                },
            )
        } finally {
            DatastarAttributes.prefix = "data-"
        }
    }

    @Test
    fun `pro actions`() {
        assertEquals("""@clipboard('Hello, world!')""", clipboard("Hello, world!"))
        assertEquals("""@clipboard('SGVsbG8=', true)""", clipboard("SGVsbG8=", isBase64 = true))
        assertEquals("@clipboard((${'$'}code))", clipboardExpr(signal("code")))
        assertEquals("@clipboard(('a', true), true)", clipboardExpr("'a', true", isBase64 = true))
        assertEquals("@fit((${'$'}sliderValue), 0, 100, 0, 255)", fit(signal("sliderValue"), 0, 100, 0, 255))
        assertEquals("@fit((${'$'}x), 0, 1, 0, 1, true)", fit(signal("x"), 0, 1, 0, 1, shouldClamp = true))
        assertEquals("@fit((${'$'}x), 0, 1, 0, 1, false, true)", fit(signal("x"), 0, 1, 0, 1, shouldRound = true))
        assertEquals(
            "@fit((${'$'}x), (${'$'}lo), (${'$'}hi), (0), (${'$'}max * 2), true)",
            fitExpr(signal("x"), signal("lo"), signal("hi"), "0", "${signal("max")} * 2", shouldClamp = true),
        )
        assertFailsWith<IllegalArgumentException> { fitExpr(signal("x"), "", "1", "0", "1") }
        assertEquals(
            """@intl('number', (1000000), {style: 'currency', currency: 'USD'})""",
            intl(
                IntlType.NUMBER,
                "1000000",
                options = mapOf("style" to "currency", "currency" to "USD"),
            ),
        )
        assertEquals("""@intl('datetime', (new Date()), {}, 'de-AT')""", intl(IntlType.DATETIME, "new Date()", "de-AT"))
        assertEquals("""@intl('number', (${'$'}n))""", intl(IntlType.NUMBER, signal("n")))
        // The client reads options.unit and options.type without a guard, so these always get an object.
        assertEquals("""@intl('relativeTime', (-3), {})""", intl(IntlType.RELATIVE_TIME, "-3"))
        assertEquals("""@intl('displayNames', ('nb'), {}, 'en')""", intl(IntlType.DISPLAY_NAMES, "'nb'", "en"))
        assertEquals(
            """@intl('displayNames', ('nb'), {type: 'language'})""",
            intl(IntlType.DISPLAY_NAMES, "'nb'", options = mapOf("type" to "language")),
        )
        assertEquals(
            """@intl('list', (${'$'}items), {type: 'conjunction'}, ['nb', 'en'])""",
            intl(
                IntlType.LIST,
                signal("items"),
                "nb",
                "en",
                options = mapOf("type" to "conjunction"),
            ),
        )
    }

    // The free attributes' rules: Pro wrote 500 microseconds as 0ms, and a flag without its duration vanished.
    @Test
    fun `pro durations follow the rules of the free ones`() {
        for (wait in listOf(500.microseconds, (-1).milliseconds, 30.days)) {
            assertFailsWith<IllegalArgumentException>("$wait") { elements { div { dataOnResize("x()") { debounce = wait } } } }
            assertFailsWith<IllegalArgumentException>("$wait") { elements { div { dataOnRaf("x()") { throttle = wait } } } }
        }
        for (wait in listOf(500.microseconds, (-1).milliseconds, 30.days)) {
            assertFailsWith<IllegalArgumentException>("$wait") { elements { div { dataAnimate("r", "1") { duration = wait } } } }
            assertFailsWith<IllegalArgumentException>("$wait") { elements { div { dataAnimate("{r: '1'}") { delay = wait } } } }
        }
        assertFailsWith<IllegalArgumentException> { elements { div { dataOnResize("x()") { debounceLeading = true } } } }
        assertFailsWith<IllegalArgumentException> { elements { div { dataOnRaf("x()") { throttleTrailing = true } } } }
        assertFailsWith<IllegalArgumentException> { elements { div { dataOnRaf("x()") { debounceNoTrailing = true } } } }
    }

    @Test
    fun `a media query signal must be a name a reference reaches`() {
        assertFailsWith<InvalidKeyException> { elements { div { dataMatchMedia("über", "(max-width: 600px)") } } }
    }

    @Test
    fun `a second value for a pro attribute the element has is refused`() {
        val helpers =
            mapOf<String, DIV.(String) -> Unit>(
                "dataAnimate(expression)" to { dataAnimate("{r: '$it'}") },
                "dataAnimate(attribute, expression)" to { dataAnimate("r", "'$it'") },
                "dataCustomValidity" to { dataCustomValidity("'$it'") },
                "dataMatchMedia" to { dataMatchMedia("wide", "(min-width: ${it.length}0${it}px)") },
                "dataOnRaf" to { dataOnRaf("$it()") },
                "dataOnResize" to { dataOnResize("$it()") },
                "dataPersist" to { dataPersist(filter = SignalFilter.include(it)) },
                "dataPersist(key)" to { dataPersist("k", SignalFilter.include(it)) },
                "dataQueryString" to { dataQueryString(SignalFilter.include(it)) },
                "dataReplaceUrl" to { dataReplaceUrl("'/$it'") },
                "dataViewTransition" to { dataViewTransition("'$it'") },
            )
        for ((name, helper) in helpers) {
            assertFailsWith<IllegalStateException>(name) {
                elements {
                    div {
                        helper("a")
                        helper("b")
                    }
                }
            }
        }
        assertEquals(
            """<div data-persist="" data-persist:draft=""></div>""",
            elements {
                div {
                    dataPersist()
                    dataPersist("draft")
                    dataPersist()
                }
            },
        )
    }
}
