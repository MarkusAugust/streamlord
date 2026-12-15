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
}
