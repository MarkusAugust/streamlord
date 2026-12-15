import io.github.markusaugust.streamlord.html.*

fun DIV.quiet() {
    dataOnClick("@post('/x')") { // debounceLeading = true
        once = true
        /* throttleTrailing = true */
    }
}
