import io.github.markusaugust.streamlord.html.*
fun f(q: String) = elements { div { dataOnClick("${setExpr("x", q)}") } }
