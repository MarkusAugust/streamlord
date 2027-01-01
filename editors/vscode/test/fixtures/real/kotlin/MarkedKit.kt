package kit

import kotlinx.html.*
import no.sobernetics.streamlord.html.*

class MarkedTable(val id: String) {
    @DatastarExpression
    val markedBusy: String = signal("$id.busy")

    @DatastarExpression
    fun markedLoad(@DatastarExpression vararg updates: String): String = statements(*updates, get("/tables/$id"))
}

fun FlowContent.markedOnce(@DatastarExpression expression: String) {
    div { dataInit(expression) }
}
