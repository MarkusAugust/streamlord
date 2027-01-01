package page

import kotlinx.html.FlowContent
import kotlinx.html.button
import kotlinx.html.div
import no.sobernetics.streamlord.html.DatastarExpression
import no.sobernetics.streamlord.html.dataOnClick
import no.sobernetics.streamlord.html.dataShow
import no.sobernetics.streamlord.html.get
import no.sobernetics.streamlord.html.js
import no.sobernetics.streamlord.html.not
import no.sobernetics.streamlord.html.signal

private const val SHOW = "data-show"

@DatastarExpression
fun auth(): Map<String, String> = mapOf("X" to signal("token"))

fun FlowContent.newQuiet(
    c: Boolean,
    names: List<String>,
    @DatastarExpression open: String?,
    text: String,
) {
    var quiet = signal("a")
    if (c) quiet = not("a")
    for (n in names) quiet += " && " + signal(n)
    div { dataShow(quiet) }
    div { dataShow("$quiet = 1") }
    val (a, b) = signal("a") to signal("b")
    div { dataShow("$a && $b") }
    div { dataShow(requireNotNull(open)) }
    div { attributes.put("data-text", js(text)) }
    div { attributes += "data-text" to signal("a") }
    button { dataOnClick(get("/a") { headerExprs = auth() + ("Y" to js(text)) }) }
    button { dataOnClick(get("/a") { headerExprs = buildMap { put("X", signal("a")) } - "X" }) }
}

fun FlowContent.newTold(
    c: Boolean,
    told1: String,
    told2: String,
    told3: String,
    told4: String,
    told5: String,
    told6: Map<String, String>,
    told7: String,
) {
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

fun FlowContent.shadowed(
    c: Boolean,
    told8: String,
) {
    var told8 = told8
    if (c) told8 = signal("a")
    div { dataShow(told8) }
}
