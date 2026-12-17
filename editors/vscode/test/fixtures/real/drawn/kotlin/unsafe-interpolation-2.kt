import no.sobernetics.streamlord.html.*
object Routes { val save = load() }
fun f() = elements { div { dataOnClick("@post('${Routes.save}')") } }
