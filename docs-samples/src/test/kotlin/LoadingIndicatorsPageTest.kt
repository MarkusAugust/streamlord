import kotlinx.html.div
import kotlinx.html.stream.createHTML
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The loading-indicators page shows each sample in three tabs. A reader copies one, so the three
 * have to be the same markup: the same tags, the same attributes in the same order, since the order
 * is one of the page's rules, and the same text. A value broken over lines reads as it would on one.
 * The Template tabs are read from the guide and the page that goes deeper, in that order.
 */
class LoadingIndicatorsPageTest {
    private val templates =
        Regex("""```html tab="Template" group=markup\n(.*?)\n```""", RegexOption.DOT_MATCHES_ALL)
            .findAll(
                listOf("loading-indicators", "loading-indicators-in-depth")
                    .joinToString("\n") { File("../docs/src/content/docs/$it.md").readText() },
            )
            .map { it.groupValues[1] }
            .toList()

    // The Template tabs in page order: 0 archive, 1 the widget, 2 the table (with the engine's own tags, so
    // compared by eye), 3 the failure, 4 the indicator before data-init, 5 the search
    // form, 6 the live view's command.
    @Test
    fun `the widget is the same in every tab`() {
        assertSame(fromDsl { ordersWidget() }, ordersWidgetHtml, templates[1])
    }

    @Test
    fun `the table is the same from the DSL and the string, escaping included`() {
        val rows = orderBook.page(1, "who", 10)
        for ((page, last) in listOf(1 to 1, 1 to 3, 2 to 3, 3 to 3)) {
            for (sort in listOf("date", "who")) {
                val consumer = createHTML(prettyPrint = false)
                consumer.ordersTable(rows, page, last, sort, 25)
                assertEquals(
                    markup(ordersTableHtml(rows, page, last, sort, 25).text),
                    markup(consumer.finalize()),
                    "page $page of $last, $sort",
                )
            }
        }
    }

    @Test
    fun `the failure is the same in every tab`() {
        val consumer = createHTML(prettyPrint = false)
        consumer.ordersFailed()
        assertEquals(markup(ordersFailedHtml), markup(consumer.finalize()))
        assertEquals(markup(ordersFailedHtml), markup(templates[3]))
    }

    @Test
    fun `the archive button is the same in every tab`() {
        assertSame(fromDsl { archiveOrders() }, archiveOrdersHtml, templates[0])
    }

    @Test
    fun `the indicator before data-init is the same in every tab`() {
        assertSame(fromDsl { ordersOnArrival() }, ordersOnArrivalHtml, templates[4])
    }

    @Test
    fun `the search form is the same in every tab`() {
        assertSame(fromDsl { ordersSearch() }, ordersSearchHtml, templates[5])
    }

    @Test
    fun `the live view command is the same in every tab`() {
        assertSame(fromDsl { tallyCommand() }, tallyCommandHtml, templates[6])
    }

    private fun assertSame(
        dsl: List<String>,
        string: String,
        template: String,
    ) {
        assertEquals(markup(string), dsl, "the DSL tab against the String tab")
        assertEquals(markup(string), markup(template), "the Template tab against the String tab")
    }

    // What the DSL writes inside a wrapping div, so a sample with two elements at the top renders.
    private fun fromDsl(block: kotlinx.html.DIV.() -> Unit): List<String> =
        markup(createHTML(prettyPrint = false).div { block() }).drop(1).dropLast(1)

    /**
     * Markup as a reader of it sees it: each start tag with its attributes in order and unescaped,
     * each end tag, and the text between them with its whitespace collapsed. Quotes are honoured,
     * since a `>` may stand inside an attribute's value.
     */
    private fun markup(html: String): List<String> {
        val tokens = mutableListOf<String>()
        var i = 0
        while (i < html.length) {
            if (html[i] != '<') {
                val end = html.indexOf('<', i).takeIf { it >= 0 } ?: html.length
                val text = html.substring(i, end).replace(Regex("""\s+"""), " ").trim()
                if (text.isNotEmpty()) tokens += unescape(text)
                i = end
                continue
            }
            var j = i + 1
            var quote: Char? = null
            while (j < html.length && (quote != null || html[j] != '>')) {
                if (quote == null && (html[j] == '"' || html[j] == '\'')) {
                    quote = html[j]
                } else if (html[j] == quote) {
                    quote = null
                }
                j++
            }
            tokens += tag(html.substring(i + 1, j))
            i = j + 1
        }
        return tokens
    }

    private fun tag(inside: String): String {
        if (inside.startsWith("/")) return "</${inside.drop(1).trim()}>"
        val name = inside.takeWhile { !it.isWhitespace() }
        val attributes =
            Regex("""([^\s=]+)(?:="([^"]*)")?""")
                .findAll(inside.drop(name.length))
                .map { m -> attribute(m.groupValues[1], m.groups[2]?.value?.let { unescape(it).replace(Regex("""\s+"""), " ") }) }
                .toList()
        return "<$name ${attributes.joinToString(" | ")}>"
    }

    // A boolean attribute reads the same bare, empty or holding its own name, as kotlinx.html writes it.
    private fun attribute(
        name: String,
        value: String?,
    ): String = if (value == null || value == "" || value == name) name else "$name=$value"

    private fun unescape(text: String): String =
        text
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&gt;", ">")
            .replace("&lt;", "<")
            .replace("&amp;", "&")
}
