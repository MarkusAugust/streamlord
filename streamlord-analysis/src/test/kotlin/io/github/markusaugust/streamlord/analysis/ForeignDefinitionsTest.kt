package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which signals a file declares where the host says that none of the calls declaring them is Streamlord's. */
class ForeignDefinitionsTest {
    /** The issues of a page that reads `$my-value` in a file that [declares] it. */
    private fun codes(declares: String): List<IssueCode> =
        Analyzer()
            .analyzeKotlin(
                Source(
                    "$declares\nfun FlowContent.page() { span { dataText(\"\\\$my-value\") } }\n",
                    SourceLanguage.KOTLIN,
                    modules = Modules.known(core = true, htmlDsl = true),
                    foreign = { name, _ -> name != "dataText" },
                ),
            ).map { it.code }

    @Test
    fun `a call named as one that sends signals declares them, the official sdk's and the project's own alike`() {
        assertEquals(emptyList(), codes("fun f(c: Context) { c.sse.patchSignals(\"{\\\"my-value\\\": 1}\") }"))
        assertEquals(emptyList(), codes("fun FlowContent.f() { div { dataSignals(\"{'my-value': 1}\") } }"))
    }

    @Test
    fun `a set of another api declares none`() {
        assertEquals(listOf(IssueCode.SIGNAL_KEBAB), codes("fun f(h: Headers) { h.apply { set(\"my-value\", 1) } }"))
    }

    @Test
    fun `a dataIgnore of a project without the DSL ignores neither what its element declares nor what it reads`() {
        fun codes(block: String): List<IssueCode> =
            Analyzer()
                .analyzeKotlin(
                    Source(
                        "fun FlowContent.f() {\n$block\n}\n",
                        SourceLanguage.KOTLIN,
                        modules = Modules.known(core = true, htmlDsl = false),
                    ),
                ).map { it.code }
        val read = "val r = \"<p data-text=\\\"\\\$my-x\\\"></p>\""
        assertEquals(listOf(IssueCode.SIGNAL_KEBAB), codes("div { dataIgnore(); $read }"))
        assertEquals(emptyList(), codes("div { dataIgnore(); y.patchSignals(\"{\\\"my-x\\\": 1}\") }\nspan { $read }"))
    }

    @Test
    fun `an interpolate of another object leaves core's name to be used in a fix`() {
        val page = "fun card(name: String) = \"<p>\$name</p>\"\n"

        fun fixes(src: String): List<String> =
            Analyzer()
                .analyzeKotlin(
                    Source(
                        src,
                        SourceLanguage.KOTLIN,
                        modules = Modules.known(core = true, htmlDsl = true),
                        foreign = { name, _ -> name == "interpolate" },
                    ),
                ).flatMap { it.fixes }
                .map { it.title }
        val offered = fixes(page)
        assertEquals(1, offered.count { "interpolate" in it }, offered.toString())
        assertEquals(offered, fixes("import own.Validator\nfun message(v: Validator, t: String) = v.interpolate(t, null)\n$page"))
        // One called by its bare name is what the name means in the file.
        assertEquals(
            emptyList(),
            fixes("import own.interpolate\nfun message(t: String) = interpolate(t, null)\n$page").filter {
                "interpolate" in
                    it
            },
        )
    }
}
