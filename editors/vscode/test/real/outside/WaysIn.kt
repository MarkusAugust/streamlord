package page

import kotlinx.html.*
import no.sobernetics.streamlord.html.*

private const val SHOW = "data-show"

@DatastarExpression
fun auth(): Map<String, String> = mapOf("X" to signal("token"))

fun FlowContent.newQuiet(c: Boolean, names: List<String>, @DatastarExpression open: String?, text: String) {
    var quiet = signal("a")
    if (c) quiet = not("a")
    for (n in names) quiet += " && " + signal(n)
    div { dataShow(quiet) }
    val (a, b) = signal("a") to signal("b")
    div { dataShow("$a && $b") }
    div { dataShow(requireNotNull(open)) }
    div { attributes.put("data-text", js(text)) }
    div { attributes += "data-text" to signal("a") }
    button { dataOnClick(get("/a") { headerExprs = auth() + ("Y" to js(text)) }) }
    button { dataOnClick(get("/a") { headerExprs = buildMap { put("X", signal("a")) } - "X" }) }
}

fun FlowContent.newTold(c: Boolean, told1: String, told2: String, told3: String, told4: String, told5: String, told6: Map<String, String>, told7: String) {
    div { attributes.put("data-text", told1) }
    div { attributes += "data-text" to told2 }
    div { attributes[SHOW] = told3 }
    button { dataOnClick(get("/a") { headerExprs = headerExprs + ("X" to told4) }) }
    button { dataOnClick(get("/a") { headerExprs = buildMap { put("X", told5) } }) }
    button { dataOnClick(get("/a") { headerExprs = told6 }) }
    var told = signal("a")
    if (c) told = told7
    div { dataShow(told) }
}
