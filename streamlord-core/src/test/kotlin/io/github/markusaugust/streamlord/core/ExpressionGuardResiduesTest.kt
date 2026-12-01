package io.github.markusaugust.streamlord.core

import io.github.markusaugust.streamlord.core.domain.ExpressionGuard
import io.github.markusaugust.streamlord.core.domain.InterpolatedExpressionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Residues of an eaten signal that are only operators or an operator with a missing side, and expressions that are neither. */
class ExpressionGuardResiduesTest {
    @Test
    fun `residues of eaten signals are refused`() {
        for ((residue, written) in listOf(
            ";" to "\$a;\$b",
            "@post('/x');  = true" to "@post('/x'); \$done = true",
            " in " to "\$key in \$map",
            "typeof " to "typeof \$x",
            "void " to "void \$x",
            "x in" to "x in \$map",
            "instanceof Foo" to "\$x instanceof Foo",
            "+ 1" to "\$a + 1",
            "- 1" to "\$a - 1",
            "`total: \${}`" to "`total: \${\$n}`",
        )) {
            assertFailsWith<InterpolatedExpressionException>(
                "should refuse what $written becomes: \"$residue\"",
            ) { ExpressionGuard.check(residue) }
        }
    }

    // JavaScript takes both, and Datastar 1.0.5 hands an expression to Function as it is; the guard
    // refuses them for what an eaten signal leaves, so the refusal says how to write them instead.
    @Test
    fun `an empty array slot and a sign set apart are refused with how to write them`() {
        val slot = "has a dangling ',' with nothing to apply it to"
        val sign = "which needs something on its left; a signed number is written against its sign,"
        for ((written, reason) in listOf(
            "[, 1]" to "$slot; an empty array slot is written `[undefined, 1]`",
            "[1, , 2]" to "$slot; an empty array slot is written `[undefined, 1]`",
            "f(, 1)" to slot,
            "f(1, , 2)" to slot,
            "{a: 1, , b: 2}" to slot,
            "- 1" to "starts with '-', $sign `-1`",
            "+ 1" to "starts with '+', $sign `+1`",
        )) {
            val message = assertFailsWith<InterpolatedExpressionException>(written) { ExpressionGuard.check(written) }.message
            assertEquals("Datastar expression \"$written\" $reason.", message?.substringBefore(" This is what"))
        }
    }

    @Test
    fun `literals are read as JavaScript reads them`() {
        for (ok in listOf(
            "/'/.test(\$s) && \$t == 'x'",
            "\$s.replace(/\"/g, '')",
            "'//not a comment' + \$a",
            "if (\$a) { \$b = 1; }",
            "\$a; \$b",
            "typeof \$x === 'string'",
            "\$key in \$map",
            "-1",
            "+\$n",
            "\$items.renew",
            "`total: \${\$n}`",
            "\$msg = 'Use \${} for templates'",
            "\$a = 1; .5 + \$b",
            "return /;?\$/.test(\$v)",
        )) {
            assertEquals(ok, ExpressionGuard.check(ok))
        }
    }
}
