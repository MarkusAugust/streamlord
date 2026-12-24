package no.sobernetics.streamlord.html

import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.input
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/*
 * A signal named by the Kotlin property the server reads it into. Each form writes exactly what the
 * form with the name as a string writes, so the client reads one signal either way, and the tests
 * hold the two to each other rather than to a second spelling of the output.
 */

private enum class Mood { CALM, ANGRY }

private data class Address(
    val city: String = "",
)

private data class Form(
    val email: String = "",
    val agree: Boolean = false,
    val age: Int = 0,
    val address: Address? = null,
)

private data class PageSignals(
    val title: String = "",
    val count: Int = 0,
    val total: Long = 0,
    val price: Double = 0.0,
    val open: Boolean = false,
    val busy: Boolean = false,
    val mood: Mood = Mood.CALM,
    val heroName: String = "",
    val form: Form = Form(),
    val draft: Form? = null,
    val _menuOpen: Boolean = false,
)

private data class Refused(
    val constructor: String = "",
    val foo__bar: String = "",
)

class PropertySignalsTest {
    @Test
    fun `a property names the signal it is read into`() {
        assertEquals(signal("title"), signal(PageSignals::title))
        assertEquals(signal("heroName"), signal(PageSignals::heroName))
        assertEquals(signal("_menuOpen"), signal(PageSignals::_menuOpen))
    }

    @Test
    fun `a path of properties names a nested signal, through a nullable one too`() {
        assertEquals(signal("form.email"), signal(PageSignals::form then Form::email))
        assertEquals(signal("draft.email"), signal(PageSignals::draft then Form::email))
        assertEquals(signal("form.address.city"), signal(PageSignals::form then Form::address then Address::city))
        assertEquals("form.address.city", (PageSignals::form then Form::address then Address::city).name)
    }

    @Test
    fun `set takes a value of the property's type`() {
        assertEquals(set("title", "Gorvek"), set(PageSignals::title, "Gorvek"))
        assertEquals(set("count", 3), set(PageSignals::count, 3))
        assertEquals(set("total", 3L), set(PageSignals::total, 3L))
        assertEquals(set("price", 2.5), set(PageSignals::price, 2.5))
        assertEquals(set("open", true), set(PageSignals::open, true))
        assertEquals(set("mood", Mood.ANGRY), set(PageSignals::mood, Mood.ANGRY))
        assertEquals(set("form.email", "a@b.c"), set(PageSignals::form then Form::email, "a@b.c"))
        assertEquals(set("form.age", 40), set(PageSignals::form then Form::age, 40))
        assertEquals(set("form.agree", false), set(PageSignals::form then Form::agree, false))
        assertEquals(set("form.address.city", "Bonereach"), set(PageSignals::form then Form::address then Address::city, "Bonereach"))
    }

    @Test
    fun `a string set by property is written as the same safe literal`() {
        assertEquals("${'$'}title = 'it\\x27s \\x22here\\x22'", set(PageSignals::title, "it's \"here\""))
    }

    @Test
    fun `setExpr, increment, decrement, toggle and not take a property or a path`() {
        assertEquals(setExpr("count", "${'$'}count * 2"), setExpr(PageSignals::count, "${'$'}count * 2"))
        assertEquals(setExpr("form.age", "0"), setExpr(PageSignals::form then Form::age, "0"))
        assertEquals(increment("count"), increment(PageSignals::count))
        assertEquals(increment("price"), increment(PageSignals::price))
        assertEquals(increment("form.age"), increment(PageSignals::form then Form::age))
        assertEquals(decrement("total"), decrement(PageSignals::total))
        assertEquals(decrement("form.age"), decrement(PageSignals::form then Form::age))
        assertEquals(toggle("open"), toggle(PageSignals::open))
        assertEquals(toggle("form.agree"), toggle(PageSignals::form then Form::agree))
        assertEquals(not("open"), not(PageSignals::open))
        assertEquals(not("form.agree"), not(PageSignals::form then Form::agree))
    }

    @Test
    fun `the attributes that name a signal take a property or a path`() {
        val byName =
            elements {
                div {
                    dataSignals("heroName", "''")
                    dataSignals("count", "0", ifMissing = true)
                    dataSignals("form.email", "''")
                    dataComputed("total", "${'$'}count * 2")
                    dataComputed("form.age", "1")
                    input { dataBind("title") }
                    input { dataBind("heroName") }
                    input { dataBind("form.email") }
                    input {
                        dataBind("open") {
                            prop = "checked"
                            events = listOf("change")
                        }
                    }
                    button { dataIndicator("busy") }
                    button { dataIndicator("form.agree") }
                }
            }
        val byProperty =
            elements {
                div {
                    dataSignals(PageSignals::heroName, "''")
                    dataSignals(PageSignals::count, "0", ifMissing = true)
                    dataSignals(PageSignals::form then Form::email, "''")
                    dataComputed(PageSignals::total, "${'$'}count * 2")
                    dataComputed(PageSignals::form then Form::age, "1")
                    input { dataBind(PageSignals::title) }
                    input { dataBind(PageSignals::heroName) }
                    input { dataBind(PageSignals::form then Form::email) }
                    input {
                        dataBind(PageSignals::open) {
                            prop = "checked"
                            events = listOf("change")
                        }
                    }
                    button { dataIndicator(PageSignals::busy) }
                    button { dataIndicator(PageSignals::form then Form::agree) }
                }
            }
        assertEquals(byName, byProperty)
    }

    @Test
    fun `a property the client cannot hold as a signal is refused as its name would be`() {
        for (property in listOf(Refused::constructor, Refused::foo__bar)) {
            assertFailsWith<InvalidKeyException> { elements { input { dataBind(property) } } }
            assertFailsWith<InvalidKeyException> { elements { div { dataSignals(property, "''") } } }
            assertEquals(
                runCatching { elements { input { dataBind(property.name) } } }.exceptionOrNull()?.message,
                runCatching { elements { input { dataBind(property) } } }.exceptionOrNull()?.message,
            )
        }
    }
}
