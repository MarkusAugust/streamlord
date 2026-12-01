package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A class that is not `@Serializable` is Jackson's, and its signals go by the names Jackson writes:
 * the property's, or the one `@JsonProperty` gives, without the ones `@JsonIgnore` leaves out. Where
 * the project renames them, with `@JsonNaming`, a naming strategy in its code or in Spring's
 * settings, the names are the codec's alone, as for a class the analysis cannot read.
 */
class JacksonSignalNamesTest {
    private val files = LinkedHashMap<String, String>()

    private fun write(
        path: String,
        text: String,
    ) {
        files[path] = text
    }

    /** Each signal finding of the project, as `file: code 'the text it marks'`, a hint marked so. */
    private fun told(): List<String> =
        Analyzer()
            .analyzeProject(MemoryTree(files))
            .filter { it.issue.code == IssueCode.UNKNOWN_SIGNAL || it.issue.code == IssueCode.SIGNAL_NEVER_DECLARED }
            .map { p ->
                val marked = files.getValue(p.path).substring(p.issue.start, p.issue.end)
                "${p.path.substringAfterLast('/')}: ${p.issue.code.id} '$marked'" + if (p.issue.severity == Severity.HINT) " (hint)" else ""
            }

    private val form =
        """
        package app

        data class SearchForm(
            @JsonProperty("q") val query: String = "",
            val pageNo: Int = 0,
            @JsonIgnore val secret: String = "",
            @get:JsonProperty("sort") val order: String = "",
        )
        """.trimIndent()

    private val page =
        """
        package app

        fun Route.search() {
            get("/") { call.respondHtml { body { div { dataSignals(call.streamlord.codec.toJsonValue(SearchForm())) } } } }
        }
        """.trimIndent()

    @Test
    fun `a page declared from a Jackson class declares the names Jackson writes`() {
        write("src/main/kotlin/app/SearchForm.kt", form)
        write("src/main/kotlin/app/Page.kt", page)
        val reads = listOf("q", "pageNo", "sort", "qurey", "query", "secret").joinToString(" + ") { "${'$'}$it" }
        write("src/main/resources/templates/list.html", """<p data-text="$reads"></p>""")
        assertEquals(
            listOf("list.html: unknown-signal '\$qurey'", "list.html: unknown-signal '\$query'", "list.html: unknown-signal '\$secret'"),
            told(),
        )
    }

    @Test
    fun `a Jackson class a handler reads is judged by the names Jackson reads`() {
        write("src/main/kotlin/app/SearchForm.kt", form)
        write("src/main/kotlin/app/Routes.kt", "package app\n\nfun Route.r() { post(\"/s\") { val f = call.readSignals<SearchForm>() } }\n")
        write("src/main/resources/templates/list.html", """<div data-signals="{q: '', sort: ''}"></div>""")
        assertEquals(listOf("SearchForm.kt: signal-never-declared 'pageNo'"), told())
    }

    @Test
    fun `a class that is no class of signals, an enum or one without properties, declares nothing`() {
        write("src/main/kotlin/app/Kinds.kt", "package app\n\nenum class Kind(val label: String) { A(\"a\") }\nclass Empty()\n")
        write("src/main/kotlin/app/Page.kt", "package app\n\nfun p() = div { dataSignals(codec.toJsonValue(Empty())) }\n")
        write("src/main/resources/templates/list.html", """<p data-text="${'$'}label"></p>""")
        assertEquals(listOf("list.html: unknown-signal '\$label'"), told())
    }

    /** The page declared from `F`, and the reads of [names] in a template, with the class [klass] in its own file. */
    private fun pageOf(
        klass: String,
        vararg names: String,
        pagePackage: String = "app",
        imports: String = "",
        others: Map<String, String> = emptyMap(),
    ): List<String> {
        files.clear()
        files += others
        write("src/main/kotlin/app/F.kt", "package app\n\n$klass\n")
        write("src/main/kotlin/app/Page.kt", "package $pagePackage\n$imports\nfun p() = div { dataSignals(codec.toJsonValue(F())) }\n")
        write("src/main/resources/templates/list.html", "<p data-text=\"${names.joinToString(" + ") { "${'$'}$it" }}\"></p>")
        return told()
    }

    @Test
    fun `a class whose names are not all in its constructor is left to the codec`() {
        for (klass in listOf(
            "data class F(val a: String = \"\") {\n    val b: String get() = a\n}",
            "class F() {\n    var b: Int = 0\n}",
            "open class Base(val b: String)\nclass F(val a: String = \"\") : Base(\"x\")",
            "@JsonIgnoreProperties(\"a\")\ndata class F(val a: String = \"\")",
            "data class F(@JsonAlias(\"q\") val a: String = \"\")",
            "data class F(@JsonProperty(access = JsonProperty.Access.READ_ONLY) val a: String = \"\")",
        )) {
            assertEquals(emptyList(), pageOf(klass, "b", "q"), klass)
        }
    }

    @Test
    fun `a class of a kind that holds no signals is no Jackson class`() {
        for (klass in listOf(
            "enum class F(val a: String) { X(\"x\") }",
            "@JvmInline\nvalue class F(val a: String)",
            "annotation class F(val a: String)",
        )) {
            assertEquals(emptyList(), pageOf(klass, "b"), klass)
        }
    }

    @Test
    fun `a Serializable class is kotlinx's however its annotations are written`() {
        for (klass in listOf(
            "@kotlinx.serialization.Serializable\ndata class F(@SerialName(\"q\") val a: String = \"\")",
            "@Serializable\n@Schema(description = \"a (b)\")\ndata class F(@SerialName(\"q\") val a: String = \"\")",
        )) {
            assertEquals(listOf("list.html: unknown-signal '\$a'"), pageOf(klass, "q", "a"), klass)
        }
    }

    @Test
    fun `a JsonProperty names the signal however it is written`() {
        for (klass in listOf(
            "data class F(@JsonProperty(required = true, value = \"q\") val a: String = \"\")",
            "data class F(@JsonProperty(\"q\") @Schema(description = \"x (y)\") val a: String = \"\")",
            "data class F(\n    @JsonProperty(\"q\") // the query\n    val a: String = \"\",\n)",
        )) {
            assertEquals(listOf("list.html: unknown-signal '\$a'"), pageOf(klass, "q", "a"), klass)
        }
    }

    @Test
    fun `a private constructor property is no signal, as Jackson writes none`() {
        assertEquals(
            listOf("list.html: unknown-signal '\$b'"),
            pageOf("class F(val a: String = \"\", private val b: String = \"\")", "a", "b"),
        )
    }

    @Test
    fun `a class is the one the page's package and imports name, and one in a comment is none`() {
        assertEquals(emptyList(), pageOf("data class F(val a: String = \"\")", "q", pagePackage = "web", imports = "import lib.F\n"))
        assertEquals(
            listOf("list.html: unknown-signal '\$q'"),
            pageOf("data class F(val a: String = \"\")", "a", "q", pagePackage = "web", imports = "import app.F\n"),
        )
        assertEquals(emptyList(), pageOf("// was: class F(val old: String)\nclass F<T>(val items: List<T>)", "items"))
    }

    @Test
    fun `an import of a naming strategy for JsonNaming renames nothing else`() {
        write(
            "src/main/kotlin/app/Snake.kt",
            "package app\n\nimport com.fasterxml.jackson.databind.PropertyNamingStrategies\n\n@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)\ndata class Snake(val pageNo: Int = 0)\n",
        )
        write("src/main/resources/templates/other.html", """<div data-signals="{q: ''}"><p data-text="${'$'}qq"></p></div>""")
        assertEquals(listOf("other.html: unknown-signal '\$qq'"), told())
    }

    @Test
    fun `a naming strategy leaves the classes to the codec and checks markup as before`() {
        for ((file, text) in listOf(
            "src/main/resources/application.yml" to "spring.jackson.property-naming-strategy: SNAKE_CASE\n",
            "src/main/kotlin/app/Json.kt" to "package app\n\nval json = Json { namingStrategy = JsonNamingStrategy.SnakeCase }\n",
        )) {
            files.clear()
            write(file, text)
            write("src/main/resources/templates/list.html", """<div data-signals="{query: ''}"><p data-text="${'$'}qurey"></p></div>""")
            assertEquals(listOf("list.html: unknown-signal '\$qurey'"), told(), file)
        }
    }

    @Test
    fun `a JsonNaming in a comment hides no naming strategy in the code after it`() {
        val src =
            "// see @JsonNaming(\n" +
                "val m = mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)\nval s = \")\"\n"
        assertEquals(true, codeRenamesSignals(src, lexKotlin(src)))
    }

    @Test
    fun `a naming strategy of something other than a codec renames no signal`() {
        val db = mapOf("src/main/kotlin/app/Db.kt" to "package app\n\nval cfg = DatabaseConfig { namingStrategy = SnakeCase }\n")
        assertEquals(listOf("list.html: unknown-signal '\$query'"), pageOf("data class F(val a: String = \"\")", "a", "query", others = db))
    }

    @Test
    fun `a constructor is read as code, its strings and default values aside`() {
        assertEquals(emptyList(), pageOf("data class F(val a: String = \"x)\", val b: Int = 0)", "a", "b"))
        assertEquals(
            listOf("list.html: unknown-signal '\$tmp'"),
            pageOf("data class F(val a: Int = run { val tmp: Int = 1; tmp })", "a", "tmp"),
        )
    }

    @Test
    fun `an empty JsonProperty keeps the property's name`() {
        assertEquals(emptyList(), pageOf("data class F(@JsonProperty(\"\") val a: Int = 0)", "a"))
    }

    @Test
    fun `the file's own class is sent before a kotlinx class of its name elsewhere`() {
        files.clear()
        write("src/main/kotlin/app/a/F.kt", "package app.a\n\n@Serializable\ndata class F(val x: Int = 0)\n")
        write("src/main/kotlin/app/b/F.kt", "package app.b\n\n@JsonNaming(SnakeCaseStrategy::class)\ndata class F(val bX: Int = 0)\n")
        write("src/main/kotlin/app/b/Page.kt", "package app.b\n\nfun p() = div { dataSignals(codec.toJsonValue(F())) }\n")
        write("src/main/resources/templates/list.html", "<p data-text=\"${'$'}b_x\"></p>")
        assertEquals(emptyList(), told())
    }

    @Test
    fun `a Jackson class whose extras add no names is read`() {
        for (klass in listOf(
            "@JsonIgnoreProperties(ignoreUnknown = true)\ndata class F(val a: String = \"\")",
            "data class F(val a: String = \"\") {\n    fun twice() = a + a\n\n    companion object {\n        val EMPTY = F()\n    }\n}",
            "data class F(val a: String = \"\") : java.io.Serializable",
        )) {
            assertEquals(listOf("list.html: unknown-signal '\$b'"), pageOf(klass, "a", "b"), klass)
        }
    }

    @Test
    fun `a class a patch sends whose names the codec alone knows sends nothing the check can know, as before`() {
        for ((klass, others) in listOf(
            "data class F(val userName: String = \"\")" to
                mapOf("src/main/resources/application.yml" to "spring.jackson.property-naming-strategy: SNAKE_CASE\n"),
            "@JsonNaming(SnakeCaseStrategy::class)\ndata class F(val userName: String = \"\")" to emptyMap(),
        )) {
            files.clear()
            files += others
            write("src/main/kotlin/app/F.kt", "package app\n\n$klass\n")
            write("src/main/kotlin/app/S.kt", "package app\n\nfun s() { sse.patchSignals(F()) }\n")
            write("src/main/resources/templates/list.html", "<p data-text=\"${'$'}user_name\"></p>")
            assertEquals(listOf("list.html: unknown-signal '\$user_name'"), told(), klass)
        }
    }

    @Test
    fun `an import of a nested class names the class of that package`() {
        files.clear()
        write("src/main/kotlin/model/Outer.kt", "package model\n\nclass Outer {\n    @Serializable\n    data class F(val a: Int = 0)\n}\n")
        write(
            "src/main/kotlin/web/Page.kt",
            "package web\n\nimport model.Outer.F\n\nfun p() = div { dataSignals(codec.toJsonValue(F())) }\n",
        )
        write("src/main/resources/templates/list.html", "<p data-text=\"${'$'}a + ${'$'}zz\"></p>")
        assertEquals(listOf("list.html: unknown-signal '\$zz'"), told())
    }

    @Test
    fun `a body is read as code, and a qualified Jackson annotation in it is one`() {
        for (klass in listOf(
            "data class F(val a: Int = 0) {\n    // see companion object {\n    val extra = 1\n}",
            "data class F(val a: Int = 0) {\n    @com.fasterxml.jackson.annotation.JsonProperty fun extra() = 1\n}",
        )) {
            assertEquals(emptyList(), pageOf(klass, "extra"), klass)
        }
    }

    @Test
    fun `a patch of a class the project does not declare sends nothing the check can know, and turns nothing off`() {
        for (handler in listOf(
            "fun s(dto: UserDto) { patchSignals(dto) }",
            "fun s(node: ObjectNode) { sse.patchSignals(node) }",
            "fun s() { sse.patchSignals(LibraryForm()) }",
        )) {
            files.clear()
            write("src/main/kotlin/app/S.kt", "package app\n\n$handler\n")
            write("src/main/resources/templates/list.html", """<div data-signals="{query: ''}"><p data-text="${'$'}qurey"></p></div>""")
            assertEquals(listOf("list.html: unknown-signal '\$qurey'"), told(), handler)
        }
    }

    @Test
    fun `a class in a subpackage is not taken for one nested in a class`() {
        val project =
            mapOf(
                "src/main/kotlin/model/F.kt" to "package model\n\ndata class F(val title: String = \"\")\n",
                "src/main/kotlin/model/sub/F.kt" to
                    "package model.sub\n\n@JsonNaming(SnakeCaseStrategy::class)\ndata class F(val userName: String = \"\")\n",
            )
        for ((page, expected) in listOf(
            "package web\n\nimport model.sub.F\n\nfun p() = div { dataSignals(codec.toJsonValue(F())) }\n" to emptyList(),
            "package model.sub\n\nfun s() { sse.patchSignals(F()) }\n" to listOf("list.html: unknown-signal '\$user_name'"),
        )) {
            files.clear()
            files += project
            write("src/main/kotlin/web/Page.kt", page)
            write("src/main/resources/templates/list.html", "<p data-text=\"${'$'}user_name\"></p>")
            assertEquals(expected, told(), page)
        }
    }

    @Test
    fun `a patch of a class whose names the codec alone knows leaves a Jackson class unjudged, as before, and a hint says so`() {
        write(
            "src/main/kotlin/app/S.kt",
            "package app\n\ndata class S(val userName: String = \"\")\n\nfun r() { val s = call.readSignals<S>() }\n",
        )
        write(
            "src/main/kotlin/app/Dto.kt",
            "package app\n\n@JsonNaming(SnakeCaseStrategy::class)\ndata class Dto(val userName: String = \"\")\n\nfun s(dto: Dto) { sse.patchSignals(dto) }\n",
        )
        assertEquals(listOf("S.kt: signal-never-declared 'userName' (hint)"), told())
    }

    @Test
    fun `a patch of a project class the check cannot read sets nothing it can know, whatever its kind, as before`() {
        for ((declaration, handler) in listOf(
            "sealed class UiState {\n    data class Loading(val loading: Boolean = true) : UiState()\n}" to
                "fun s(state: UiState) { sse.patchSignals(state) }",
            "interface Counter {\n    val x: Int\n}" to "fun s(c: Counter) { sse.patchSignals(c) }",
            "class State {\n    var x = 0\n}" to "fun s() { sse.patchSignals(State()) }",
            "data class Page<T>(val x: List<T>)" to "fun s(p: Page<Int>) { sse.patchSignals(p) }",
            "abstract class Base(val x: Int)" to "fun s(b: Base) { sse.patchSignals(b) }",
            "@JsonNaming(SnakeCaseStrategy::class)\ndata class O(val userName: String = \"\")\ntypealias Q = O" to
                "fun s(q: Q) { sse.patchSignals(q) }",
        )) {
            files.clear()
            write("src/main/kotlin/app/State.kt", "package app\n\n$declaration\n")
            write("src/main/kotlin/app/S.kt", "package app\n\n$handler\n")
            write("src/main/resources/templates/list.html", "<p data-text=\"${'$'}x + ${'$'}loading + ${'$'}user_name\"></p>")
            assertEquals(
                listOf(
                    "list.html: unknown-signal '\$x'",
                    "list.html: unknown-signal '\$loading'",
                    "list.html: unknown-signal '\$user_name'",
                ),
                told(),
                declaration,
            )
        }
    }

    @Test
    fun `the drift check reads an import of a nested class as the other check does`() {
        write(
            "src/main/kotlin/app/S.kt",
            "package app\n\n@Serializable\ndata class S(val userName: String = \"\")\n\nfun r() { val s = call.readSignals<S>() }\n",
        )
        write("src/main/kotlin/model/Outer.kt", "package model\n\nclass Outer {\n    data class F(val userName: String = \"\")\n}\n")
        write("src/main/kotlin/web/P.kt", "package web\n\nimport model.Outer.F\n\nfun s() { sse.patchSignals(F()) }\n")
        assertEquals(emptyList(), told())
    }

    @Test
    fun `two nested classes of one name in a package are not told apart, so the patch sends nothing, as before`() {
        write("src/main/kotlin/model/Login.kt", "package model\n\nclass LoginPage {\n    data class Form(val title: String = \"\")\n}\n")
        write("src/main/kotlin/model/Signup.kt", "package model\n\nclass SignupPage {\n    class Form {\n        var x = 1\n    }\n}\n")
        write("src/main/kotlin/web/R.kt", "package web\n\nimport model.LoginPage.Form\n\nfun s() { sse.patchSignals(Form()) }\n")
        write("src/main/resources/templates/p.html", "<p data-text=\"${'$'}title\"></p>")
        assertEquals(listOf("p.html: unknown-signal '\$title'"), told())
    }

    @Test
    fun `the drift check takes the file's own class before one a star import names`() {
        write(
            "src/main/kotlin/app/S.kt",
            "package app\n\n@Serializable\ndata class S(val userName: String = \"\")\n\nfun r() { val s = call.readSignals<S>() }\n",
        )
        write("src/main/kotlin/web/Form.kt", "package web\n\ndata class Form(val title: String = \"\")\n")
        write("src/main/kotlin/api/Form.kt", "package api\n\ninterface Form\n")
        write("src/main/kotlin/web/R.kt", "package web\n\nimport api.*\n\nfun s() { sse.patchSignals(Form()) }\n")
        assertEquals(listOf("S.kt: signal-never-declared 'userName'"), told())
    }

    private val jacksonRead = "package app\n\ndata class Form(val title: String = \"\")\n\nfun r() { val f = call.readSignalsOr(Form()) }\n"

    /** What the project says with a Jackson class read, the page that declares `title`'s neighbour, and [file] holding [text]. */
    private fun withWriter(
        file: String,
        text: String,
    ): List<String> {
        files.clear()
        write("src/main/kotlin/app/Form.kt", jacksonRead)
        write(file, text)
        return told()
    }

    @Test
    fun `a Jackson class is left to the codec where signals are written at run time, as it always was, and a hint says so`() {
        for ((file, text) in listOf(
            "src/main/resources/templates/a.html" to "<div th:data-signals=\"${'$'}{signals}\"></div>",
            "src/main/resources/templates/b.html" to "<div th:attr=\"data-signals=${'$'}{signals}\"></div>",
            "src/main/resources/templates/c.peb" to "<div data-signals=\"{{ signals | raw }}\"></div>",
            "src/main/resources/templates/d.jte" to "<div data-signals=\"${'$'}{signals}\"></div>",
            "src/main/resources/templates/e.html" to "<div data-signals=\"[[${'$'}{signals}]]\"></div>",
            "src/main/resources/templates/f.peb" to "<div data-signals:{{ key }}=\"1\"></div>",
            "src/main/resources/templates/g.mustache" to "{{#items}}<div data-signals=\"{{json}}\"></div>{{/items}}",
            "src/main/resources/templates/h.html" to "<div {{#if a}}hidden{{/if}} data-signals=\"{{json}}\"></div>",
            "src/main/resources/templates/i.ftl" to "<input <#if on>checked</#if> data-signals=\"${'$'}{json}\">",
            "src/main/resources/templates/j.jte" to "<div @if(a > 1)hidden@endif data-signals=\"${'$'}{json}\"></div>",
            "src/main/kotlin/app/K1.kt" to "package app\n\nfun p(json: String) = \"<div data-signals=\\\"${'$'}json\\\"></div>\"\n",
            "src/main/kotlin/app/K2.kt" to "package app\n\nfun FlowContent.p(json: String) = div { dataSignals(json) }\n",
            "src/main/kotlin/app/K3.kt" to "package app\n\nfun FlowContent.p() = div { dataSignals(mapper.writeValueAsString(Form())) }\n",
            "src/main/kotlin/app/K4.kt" to "package app\n\nfun FlowContent.p(json: String) = div { attributes[\"data-signals\"] = json }\n",
            "src/main/kotlin/app/P1.kt" to "package app\n\nfun s(json: String) { sse.patchSignals(json) }\n",
            "src/main/kotlin/app/P2.kt" to "package app\n\nfun s() { sse.patchSignals(mapper.writeValueAsString(Form())) }\n",
            "src/main/kotlin/app/P3.kt" to "package app\n\nfun s(json: JsonObject) { sse.patchSignals(json) }\n",
        )) {
            assertEquals(listOf("Form.kt: signal-never-declared 'title' (hint)"), withWriter(file, text), file)
        }
    }

    @Test
    fun `a mention of data-signals that writes none leaves the Jackson class judged`() {
        val never = listOf("Form.kt: signal-never-declared 'title'")
        for ((file, text) in listOf(
            "src/main/resources/templates/a.html" to "<!-- data-signals=\"x\" --><p>Thymeleaf's th:data-signals is not used.</p>",
            "src/main/resources/templates/b.html" to "<style>[data-signals=\"x\"] { color: red }</style>",
            "src/main/resources/templates/c.html" to "<div data-signals=\"{other: 1, total: ${'$'}{n}}\"></div>",
            "src/main/kotlin/app/K.kt" to "package app\n\n// a page could write th:data-signals=\"${'$'}{json}\"\nfun p() = 1\n",
        )) {
            assertEquals(never, withWriter(file, text), file)
        }
    }

    @Test
    fun `a kotlinx class, a lookup and a page's reads are judged as before where signals are written at run time`() {
        files.clear()
        write(
            "src/main/kotlin/app/S.kt",
            "package app\n\n@Serializable\ndata class S(val userName: String = \"\")\n\nfun r() { val s = call.readSignals<S>(); call.readSignals().string(\"questQuery\") }\n",
        )
        write("src/main/resources/templates/a.html", "<div th:data-signals=\"${'$'}{signals}\"><p data-text=\"${'$'}anything\"></p></div>")
        assertEquals(
            listOf(
                "S.kt: signal-never-declared 'userName'",
                "S.kt: signal-never-declared 'questQuery'",
                "a.html: unknown-signal '\$anything'",
            ),
            told(),
        )
    }

    @Test
    fun `a class of the file's own package the check cannot read is the one sent, before a star import's`() {
        files.clear()
        write(
            "src/main/kotlin/app/Form.kt",
            "package app\n\n@JsonNaming(SnakeCaseStrategy::class)\ndata class Form(val userName: String = \"\")\n",
        )
        write("src/main/kotlin/lib/Form.kt", "package lib\n\ndata class Form(val other: String = \"\")\n")
        write("src/main/kotlin/app/Page.kt", "package app\n\nimport lib.*\n\nfun p() = div { dataSignals(codec.toJsonValue(Form())) }\n")
        write("src/main/resources/templates/p.html", "<p data-text=\"${'$'}user_name\"></p>")
        assertEquals(emptyList(), told())
        write("src/main/kotlin/app/Page.kt", "package app\n\nimport lib.*\n\nfun r() { val f = call.readSignals<Form>() }\n")
        write("src/main/resources/templates/p.html", "<div data-signals=\"{other: ''}\"></div>")
        assertEquals(emptyList(), told())
    }

    @Test
    fun `JsonNaming on the class leaves its names to the codec`() {
        write(
            "src/main/kotlin/app/SearchForm.kt",
            "package app\n\n@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)\ndata class SearchForm(val pageNo: Int = 0)\n",
        )
        write("src/main/kotlin/app/Page.kt", page)
        write("src/main/resources/templates/list.html", """<p data-text="${'$'}page_no + ${'$'}anything"></p>""")
        assertEquals(emptyList(), told())
    }

    @Test
    fun `a Jackson naming strategy set in code leaves the Jackson classes' names to the codec`() {
        for ((file, text) in listOf(
            "Mapper.kt" to
                "package app\n\nval mapper = jacksonMapperBuilder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build()\n",
        )) {
            files.clear()
            write("src/main/kotlin/app/SearchForm.kt", form)
            write("src/main/kotlin/app/Page.kt", page)
            write("src/main/kotlin/app/$file", text)
            write("src/main/resources/templates/list.html", """<p data-text="${'$'}page_no + ${'$'}anything"></p>""")
            assertEquals(emptyList(), told(), file)
        }
    }

    @Test
    fun `kotlinx's naming strategy and Jackson's default rename nothing the check reads`() {
        for ((file, text) in listOf(
            "src/main/kotlin/app/Json.kt" to "package app\n\nval json = Json { namingStrategy = JsonNamingStrategy.SnakeCase }\n",
            "src/main/kotlin/app/Mapper.kt" to
                "package app\n\nval m = mapper.setPropertyNamingStrategy(PropertyNamingStrategies.LOWER_CAMEL_CASE)\n",
            "src/main/resources/application.yml" to "spring.jackson.property-naming-strategy: LOWER_CAMEL_CASE\n",
        )) {
            files.clear()
            write("src/main/kotlin/app/SearchForm.kt", form)
            write("src/main/kotlin/app/Page.kt", page)
            write(file, text)
            write("src/main/resources/templates/list.html", """<p data-text="${'$'}q + ${'$'}qurey"></p>""")
            assertEquals(listOf("list.html: unknown-signal '\$qurey'"), told(), file)
        }
    }

    @Test
    fun `a naming strategy in Spring's settings leaves every class's names to the codec`() {
        for ((file, text) in listOf(
            "application.yml" to "spring:\n  jackson:\n    property-naming-strategy: SNAKE_CASE\n",
            "application-dev.properties" to "spring.jackson.property-naming-strategy=SNAKE_CASE\n",
            "application.yaml" to "spring.jackson.propertyNamingStrategy: SNAKE_CASE\n",
        )) {
            files.clear()
            write("src/main/kotlin/app/SearchForm.kt", form)
            write("src/main/kotlin/app/Page.kt", page)
            write("src/main/resources/$file", text)
            write("src/main/resources/templates/list.html", """<p data-text="${'$'}page_no + ${'$'}anything"></p>""")
            assertEquals(emptyList(), told(), file)
        }
    }

    @Test
    fun `settings that rename nothing, or only in a comment, leave the names Jackson's`() {
        write("src/main/kotlin/app/SearchForm.kt", form)
        write("src/main/kotlin/app/Page.kt", page)
        write("src/main/resources/application.yml", "# spring.jackson.property-naming-strategy: SNAKE_CASE\nserver:\n  port: 8080\n")
        write("src/main/resources/templates/list.html", """<p data-text="${'$'}qurey"></p>""")
        assertEquals(listOf("list.html: unknown-signal '\$qurey'"), told())
    }

    @Test
    fun `the settings files are read as settings, and other files of the same kinds are not read`() {
        assertEquals(SourceLanguage.SETTINGS, ProjectFiles.languageOf("src/main/resources/application.yml"))
        assertEquals(SourceLanguage.SETTINGS, ProjectFiles.languageOf("src/main/resources/application-prod.yaml"))
        assertEquals(SourceLanguage.SETTINGS, ProjectFiles.languageOf("config/application.properties"))
        assertEquals(null, ProjectFiles.languageOf("src/main/resources/logback.yml"))
        assertEquals(null, ProjectFiles.languageOf("build/resources/main/application.yml"))
    }
}
