import no.sobernetics.streamlord.html.*
fun f(q: String) = elements { div { dataOnClick("${setExpr("x", q)}") } }
