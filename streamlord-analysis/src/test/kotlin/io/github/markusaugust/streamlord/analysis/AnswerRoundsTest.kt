package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An editor's answers, gathered by the analysis: it asks once, and the editor answers. Each host answers through this one
 * call. Whose text a value is, is read where the value is written: the declaration an answer names elsewhere leads on to
 * no question.
 */
class AnswerRoundsTest {
    private val analyzer = Analyzer()
    private val known = Modules.known(core = true, htmlDsl = true)

    /** A member reached through a receiver, which the text alone does not follow, and what it is set to. */
    private val src = "class P {\n    fun outer() = loose()\n}\nfun FlowContent.f(p: P) = div { dataOnClick(\"@get('/x/\${p.outer()}')\") }"
    private val source = Source(src, SourceLanguage.KOTLIN, modules = known)

    private fun answer(q: ValueQuestion): ValueAnswer =
        if (src[q.start] == '$') ValueAnswer("kotlin.String", declaredAt = src.indexOf("outer")) else ValueAnswer("kotlin.String")

    @Test
    fun `an answer that names a declaration elsewhere is asked once and leads on to nothing`() {
        val rounds = ArrayList<List<String>>()
        val answers =
            analyzer.answered(source) { asked ->
                rounds += asked.map { src.substring(it.start, it.end) }
                asked.associate { (it.start to it.end) to answer(it) }
            }
        assertEquals(listOf(listOf("\${p.outer()}")), rounds)
        assertEquals(listOf("\${p.outer()}"), answers.keys.map { (s, e) -> src.substring(s, e) })
    }

    @Test
    fun `an editor that answers nothing is asked once`() {
        var rounds = 0
        val answers =
            analyzer.answered(source) {
                rounds++
                emptyMap()
            }
        assertEquals(1, rounds)
        assertEquals(emptyMap(), answers)
    }
}
