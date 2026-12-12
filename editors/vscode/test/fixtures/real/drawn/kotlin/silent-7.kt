import io.github.markusaugust.streamlord.html.*
fun f() = elements { div { dataOnFetch("evt.detail.type === '${FetchEventType.STARTED}' && (${set("busy", true)})") { window = true } } }
