package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/** A comma in the type after `as` or `is` separates no arguments, as Kotlin reads a type there (#445). */
class CastCommaTest {
    private val ours = "import io.github.markusaugust.streamlord.core.domain.*\n"

    private fun codes(body: String): List<String> =
        Analyzer().analyzeKotlin(Source(ours + body, SourceLanguage.KOTLIN, modules = Modules.FROM_IMPORTS)).map { it.code.id }
}
