package page

import kit.*
import kotlinx.html.*
import no.sobernetics.streamlord.html.*

fun FlowContent.quietPage(table: MarkedTable) {
    div { dataShow(table.markedBusy) }
    button { dataOnClick(table.markedLoad(set("markedPage", 1))) }
    markedOnce(table.markedLoad())
}

fun FlowContent.toldPage(table: MarkedTable, fromOutside: String) {
    markedOnce(fromOutside)
    button { dataOnClick(table.markedLoad(fromOutside)) }
}

fun ownHelper(part: String): String = part

fun FlowContent.fixPage() {
    button { dataOnClick(ownHelper("a")) }
}
