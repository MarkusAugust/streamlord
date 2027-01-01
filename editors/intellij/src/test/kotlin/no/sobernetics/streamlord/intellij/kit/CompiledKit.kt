package no.sobernetics.streamlord.intellij.kit

import kotlinx.html.FlowContent
import kotlinx.html.div
import no.sobernetics.streamlord.html.DatastarExpression
import no.sobernetics.streamlord.html.dataInit
import no.sobernetics.streamlord.html.get
import no.sobernetics.streamlord.html.signal

/** A component library as a project has it, compiled: the tests put this package in a jar. */
class CompiledTable(
    @param:DatastarExpression val shown: String,
) {
    @DatastarExpression
    val busy = signal("busy")

    val plain = signal("busy")

    @DatastarExpression
    fun load(): String = get("/x")
}

fun FlowContent.runCompiled(
    title: String,
    @DatastarExpression expression: String,
) = div {
    +title
    dataInit(expression)
}
