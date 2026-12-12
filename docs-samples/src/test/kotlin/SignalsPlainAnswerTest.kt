import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertEquals

/** The element that sets signals in a plain answer, as the signals page shows it in the DSL. */
class SignalsPlainAnswerTest {
    @Test
    fun `the DSL writes an element that sets the page and removes itself`() {
        for (page in listOf(0, 7)) {
            val consumer = createHTML(prettyPrint = false)
            consumer.ordersSignals(page)
            assertEquals(
                "<div hidden data-init=\"\$orders.page = $page; el.remove()\"></div>",
                consumer.finalize().replace("hidden=\"hidden\"", "hidden"),
                "page $page",
            )
        }
    }
}
