package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The DSL names a signal by the Kotlin property the server reads it into, `dataBind(QuestForm::title)`,
 * as well as by its name in a string. The analysis reads both forms alike: a page that binds a property
 * declares the signal it names, a helper given one is the author's own, and a property its codec writes
 * under another name is refused, since the signal the DSL names is then not the one the server reads.
 */
class PropertySignalsTest {
    private val files = LinkedHashMap<String, String>()

    private fun write(
        path: String,
        text: String,
    ) {
        files[path] = text
    }

    /** Each finding of the project with one of [codes], as `file: code 'the text it marks'`. */
    private fun told(vararg codes: IssueCode): List<String> =
        Analyzer()
            .analyzeProject(MemoryTree(files))
            .filter { it.issue.code in codes }
            .map { p ->
                val marked = files.getValue(p.path).substring(p.issue.start, p.issue.end)
                "${p.path.substringAfterLast('/')}: ${p.issue.code.id} '$marked'"
            }

    private val form =
        """
        package app

        data class Address(val city: String = "")

        data class QuestForm(
            val title: String = "",
            val count: Int = 0,
            val open: Boolean = false,
            val address: Address = Address(),
        )
        """.trimIndent()

    private val page =
        """
        package app

        import no.sobernetics.streamlord.html.*

        fun FlowContent.quest() {
            div {
                dataSignals(QuestForm::count, "0")
                input { dataBind(QuestForm::title) }
                input { dataBind(QuestForm::address then Address::city) }
                button { dataIndicator(QuestForm::open) }
            }
        }
        """.trimIndent()

    @Test
    fun `a page that names a signal by a property declares it`() {
        write("src/main/kotlin/app/QuestForm.kt", form)
        write("src/main/kotlin/app/Page.kt", page)
        write("src/main/resources/templates/quest.html", "<p data-text=\"\$title + \$address.city + \$count + \$open + \$titel\"></p>")
        assertEquals(listOf("quest.html: unknown-signal '\$titel'"), told(IssueCode.UNKNOWN_SIGNAL))
    }

    @Test
    fun `a handler reading the class finds each property a page binds by reference`() {
        write("src/main/kotlin/app/QuestForm.kt", form)
        write("src/main/kotlin/app/Page.kt", page)
        write("src/main/kotlin/app/Routes.kt", "package app\n\nfun Route.r() { post(\"/q\") { val f = call.readSignals<QuestForm>() } }\n")
        assertEquals(emptyList(), told(IssueCode.SIGNAL_NEVER_DECLARED, IssueCode.UNKNOWN_SIGNAL))
    }

    @Test
    fun `an assignment by property creates the signal, as one by name does`() {
        write("src/main/kotlin/app/QuestForm.kt", form)
        write(
            "src/main/kotlin/app/Page.kt",
            """
            package app

            import no.sobernetics.streamlord.html.*

            fun FlowContent.quest() {
                button { dataOnClick(statements(set(QuestForm::title, "Gorvek"), toggle(QuestForm::open))) }
            }
            """.trimIndent(),
        )
        write("src/main/resources/templates/quest.html", "<p data-text=\"\$title + \$open\"></p>")
        assertEquals(emptyList(), told(IssueCode.UNKNOWN_SIGNAL))
    }

    @Test
    fun `the declarations of a file name each property a call binds, where it is written`() {
        val declared =
            signalDeclarations(Source(page, SourceLanguage.KOTLIN))
                .map { page.substring(it.start, it.end) to it.name }
        assertEquals(
            listOf(
                "QuestForm::count" to "count",
                "QuestForm::title" to "title",
                "QuestForm::address then Address::city" to "address.city",
                "QuestForm::open" to "open",
            ),
            declared.filter { it.first.contains("::") },
        )
    }

    @Test
    fun `a helper given a property is the author's own inside a template`() {
        val src =
            """
            import no.sobernetics.streamlord.html.*

            data class Form(val email: String = "")
            data class QuestForm(val count: Int = 0, val form: Form = Form())

            fun FlowContent.f() {
                span { dataText("${'$'}{signal(QuestForm::count)} * 2") }
                span { dataText("${'$'}{signal(QuestForm::form then Form::email)}.length") }
                button { dataOnClick("${'$'}{increment(QuestForm::count)}; ${'$'}{set(QuestForm::form then Form::email, "")}") }
            }
            """.trimIndent()
        assertEquals(emptyList(), Analyzer().analyzeKotlin(src).map { src.substring(it.start, it.end) to it.code })
    }

    @Test
    fun `a property its codec writes under another name is refused where the DSL names it`() {
        write(
            "src/main/kotlin/app/Search.kt",
            """
            package app

            @Serializable
            data class Search(@SerialName("page_no") val page: Int = 0, val query: String = "")

            data class Filter(@JsonProperty("q") val text: String = "", val sort: String = "")
            """.trimIndent(),
        )
        write(
            "src/main/kotlin/app/Page.kt",
            """
            package app

            import no.sobernetics.streamlord.html.*

            fun FlowContent.search() {
                input { dataBind(Search::query) }
                input { dataBind(Search::page) }
                input { dataBind(Filter::sort) }
                span { dataText(signal(Filter::text)) }
            }
            """.trimIndent(),
        )
        assertEquals(
            listOf("Page.kt: signal-property-renamed 'Search::page'", "Page.kt: signal-property-renamed 'Filter::text'"),
            told(IssueCode.SIGNAL_PROPERTY_RENAMED),
        )
    }
}
