import kotlinx.html.*

fun FlowContent.card() {
    div {
        attributes["data-on:click"] = "@clipbord('x')"
        attributes["data-persist"] = ""
    }
}
