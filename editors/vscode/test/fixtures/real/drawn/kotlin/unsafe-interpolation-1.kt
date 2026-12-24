import no.sobernetics.streamlord.html.*
fun f(r: String) = elements { div { dataOnClick("""@get('/x', {retry: '${r}'})""") } }
