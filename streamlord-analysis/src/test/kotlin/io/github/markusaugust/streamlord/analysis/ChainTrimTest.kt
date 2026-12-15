package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** A trim call after one literal of a `+` chain trims that literal alone, as Kotlin binds it. */
class ChainTrimTest {
    private val analyzer = Analyzer()
    private val q = "\"\"\""

    private fun judged(src: String): List<Pair<String, IssueCode>> =
        analyzer.analyzeKotlin(src).map { src.substring(it.start, it.end) to it.code }
}
