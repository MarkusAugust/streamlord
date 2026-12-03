package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An editor's answers, gathered by the analysis: it asks, the editor answers, and what the answers lead on to is asked
 * in another round, until nothing new is. Each host answers through this one loop.
 */
class AnswerRoundsTest {
    private val analyzer = Analyzer()
    private val known = Modules.known(core = true, htmlDsl = true)

    /** A member reached through a receiver, which the text alone does not follow, and what it is set to. */
    private val src = "class P {\n    fun outer() = loose()\n}\nfun f(p: P) = \"<p>\${p.outer()}</p>\""
    private val source = Source(src, SourceLanguage.KOTLIN, modules = known)

    private fun answer(q: ValueQuestion): ValueAnswer =
        if (src[q.start] == '$') ValueAnswer("kotlin.String", declaredAt = src.indexOf("outer")) else ValueAnswer("kotlin.String")

    @Test
    fun `what an answer leads on to is asked in the next round, until nothing new is`() {
        val rounds = ArrayList<List<String>>()
        val answers =
            analyzer.answered(source) { asked ->
                rounds += asked.map { src.substring(it.start, it.end) }
                asked.associate { (it.start to it.end) to answer(it) }
            }
        assertEquals(listOf(listOf("\${p.outer()}"), listOf("loose()")), rounds)
        assertEquals(listOf("\${p.outer()}", "loose()"), answers.keys.map { (s, e) -> src.substring(s, e) })
    }

    @Test
    fun `what is answered already is not asked again`() {
        val first = analyzer.valueQuestions(source).single()
        val rounds = ArrayList<List<String>>()
        analyzer.answered(source, known = mapOf((first.start to first.end) to answer(first))) { asked ->
            rounds += asked.map { src.substring(it.start, it.end) }
            asked.associate { (it.start to it.end) to answer(it) }
        }
        assertEquals(listOf(listOf("loose()")), rounds)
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

    @Test
    fun `a value the editor leaves unanswered is not asked again`() {
        val rounds = ArrayList<List<String>>()
        analyzer.answered(source) { asked ->
            rounds += asked.map { src.substring(it.start, it.end) }
            asked.filter { src[it.start] == '$' }.associate { (it.start to it.end) to answer(it) }
        }
        assertEquals(listOf(listOf("\${p.outer()}"), listOf("loose()")), rounds)
    }

    @Test
    fun `an answer is followed three declarations deep at most`() {
        // Each step through a receiver, which the text alone does not follow.
        val chain =
            "class A { fun f1() = B().f2() }\nclass B { fun f2() = C().f3() }\nclass C { fun f3() = D().f4() }\n" +
                "class D { fun f4() = E().f5() }\nclass E { fun f5() = loose() }\nfun f(a: A) = \"<p>\${a.f1()}</p>\""
        val rounds = ArrayList<List<String>>()
        analyzer.answered(Source(chain, SourceLanguage.KOTLIN, modules = known)) { asked ->
            rounds += asked.map { chain.substring(it.start, it.end) }
            asked.associate {
                val name = Regex("""f\d""").find(chain.substring(it.start, it.end))!!.value
                (it.start to it.end) to ValueAnswer("kotlin.String", declaredAt = chain.indexOf("fun $name") + 4)
            }
        }
        assertEquals(listOf(listOf("\${a.f1()}"), listOf("B().f2()"), listOf("C().f3()"), listOf("D().f4()")), rounds)
    }
}
