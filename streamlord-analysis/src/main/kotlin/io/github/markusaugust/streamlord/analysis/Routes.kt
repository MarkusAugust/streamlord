package io.github.markusaugust.streamlord.analysis

import io.github.markusaugust.streamlord.core.InternalStreamlordApi
import io.github.markusaugust.streamlord.core.client.regex

/*
 * Finds HTTP routes in Kotlin source for the "Open in Stream Inspector" gutter entry.
 * Ktor: `route("/api") { get("/x") { } }`, verbs without a path inherit the enclosing route.
 * Spring: `@RequestMapping("/api")` on the class, `@GetMapping("/x")` and friends on methods.
 */

@InternalStreamlordApi
public enum class Framework { KTOR, SPRING }

@InternalStreamlordApi
public data class Route(
    val method: String,
    val path: String,
    /** Source offset of the verb or annotation, for the marker position. */
    val offset: Int,
    val framework: Framework,
    /** Query parameters the handler reads: Spring's `@RequestParam`, Ktor's `queryParameters["x"]`. */
    val query: List<RouteParam> = emptyList(),
    /** Headers the handler reads by name: Spring's `@RequestHeader("X-Id")`. */
    val headers: List<RouteParam> = emptyList(),
)

/**
 * One parameter a handler reads. [required] when the framework refuses the request without it:
 * a Spring parameter with no `required = false`, no `defaultValue` and a type that is not
 * nullable. Ktor reads a query parameter as nullable, so none it reads is required.
 */
@InternalStreamlordApi
public data class RouteParam(
    val name: String,
    val required: Boolean,
)

private val SPRING_MAPPINGS =
    mapOf(
        "GetMapping" to "GET",
        "PostMapping" to "POST",
        "PutMapping" to "PUT",
        "PatchMapping" to "PATCH",
        "DeleteMapping" to "DELETE",
        "RequestMapping" to null,
    )

// `map.get("key")` and `client.post("https://...")` have the shape of a route and are none, and
// neither is the DSL's `post("/x")`, an action handed to an attribute. A verb counts when it is
// not called on a receiver, stands in no argument list, and takes its handler as a lambda. The
// path may be followed by more arguments, a lambda among them: `sse("/t", serialize = { }) { }`.
private val KTOR_VERB = regex("""\b(route|get|post|put|patch|delete|sse)\s*""")
private val KTOR_PATH = regex("""\(\s*"([^"\n]*)"""")
private val SPRING_ANNOTATION =
    regex("""@(RequestMapping|GetMapping|PostMapping|PutMapping|PatchMapping|DeleteMapping)\b""")

private val MODIFIERS = setOf("public", "internal", "private", "protected", "open", "final", "abstract", "sealed", "data", "inner")
private val DECLARATIONS = setOf("class", "interface", "object", "fun", "val", "var", "typealias")
private val CLASS_KEYWORD = regex("""\b(?:class|interface)\b""")
private val WORD = regex("""\w+""")
private val NAMED_PATH = regex("""(?:value|path)\s*=\s*(?:\[\s*)?"([^"]*)"""")
private val POSITIONAL_PATH = regex("""^\s*(?:\[\s*)?"([^"]*)"""")
private val REQUEST_METHOD = regex("""RequestMethod\.([A-Z]+)""")
private val SLASHES = regex("""/{2,}""")

@InternalStreamlordApi
public fun findRoutes(src: String): List<Route> =
    lexKotlin(src).let { lex -> (findKtorRoutes(src, lex.mask) + findSpringRoutes(src, lex)).sortedBy { it.offset } }

private fun joinPath(
    prefix: String,
    path: String,
): String {
    // Spring and Ktor both accept a mapping without its leading slash, `@RequestMapping("api")`,
    // and the inspector puts the path straight after {{baseUrl}}: http://localhost:8080api.
    val joined = SLASHES.replace("/$prefix/$path", "/")
    return if (joined.length > 1) joined.removeSuffix("/") else joined
}

private class Frame(
    val prefix: String,
    val depth: Int,
)

private fun findKtorRoutes(
    src: String,
    mask: BooleanArray,
): List<Route> {
    val routes = ArrayList<Route>()
    val stack = ArrayList<Frame>()
    // The parentheses open in each block: a call inside one is an argument, not a statement.
    val parens = arrayListOf(0)
    var depth = 0
    var i = 0
    while (i < src.length) {
        val c = src[i]
        if (!mask[i]) {
            i++
            continue
        }
        if (c == '(' || c == ')') {
            parens[parens.size - 1] = maxOf(0, parens.last() + if (c == '(') 1 else -1)
            i++
            continue
        }
        if (c == '{') {
            depth++
            parens += 0
            i++
            continue
        }
        if (c == '}') {
            depth--
            if (parens.size > 1) parens.removeAt(parens.size - 1)
            while (stack.isNotEmpty() && stack.last().depth > depth) stack.removeAt(stack.size - 1)
            i++
            continue
        }
        if (!c.isIdentStart() || (i > 0 && src[i - 1].isIdentPart())) {
            i++
            continue
        }
        val call = if (parens.last() == 0) ktorCall(src, mask, i) else null
        if (call == null || src.getOrNull(codeBefore(src, mask, i)) == '.') {
            i++
            continue
        }
        val prefix = stack.lastOrNull()?.prefix ?: ""
        val (name, path, open) = call
        if (name == "route") {
            stack += Frame(joinPath(prefix, path), depth + 1)
        } else if (path.isNotEmpty() || stack.isNotEmpty()) {
            val full = joinPath(prefix, path)
            val query = ktorQuery(src, mask, open, full)
            // An SSE route answers a GET.
            val method = if (name == "sse") "GET" else name.uppercase()
            routes += Route(method, full, i, Framework.KTOR, query = query)
        }
        depth++
        parens += 0
        i = open + 1
    }
    return routes
}

/**
 * The verb at [at] when it takes a handler: its name, its path, empty when it has none, and where
 * the handler's `{` stands. The arguments after the path are skipped whole, whatever they hold.
 */
private fun ktorCall(
    src: String,
    mask: BooleanArray,
    at: Int,
): Triple<String, String, Int>? {
    val verb = KTOR_VERB.matchAt(src, at) ?: return null
    var k = verb.range.last + 1
    var path = ""
    if (k < src.length && src[k] == '(') {
        path = KTOR_PATH.matchAt(src, k)?.groupValues?.get(1) ?: return null
        var depth = 0
        while (k < src.length) {
            if (mask[k] && src[k] == '(') depth++
            if (mask[k] && src[k] == ')' && --depth == 0) break
            k++
        }
        k++
        while (k < src.length && src[k].isWhitespace()) k++
    }
    return if (k < src.length && mask[k] && src[k] == '{') Triple(verb.groupValues[1], path, k) else null
}

private val KTOR_QUERY = regex("""\b(?:queryParameters|parameters)\s*(?:\[\s*"([^"\n]+)"\s*]|\.get\(\s*"([^"\n]+)"\s*\))""")
private val PATH_NAME = regex("""\{([A-Za-z_][A-Za-z0-9_]*)""")

/**
 * The query parameters read in the handler whose body opens at [open], in the order they are
 * read. `call.parameters` holds the path parameters too, so a name the path declares is not one.
 */
private fun ktorQuery(
    src: String,
    mask: BooleanArray,
    open: Int,
    path: String,
): List<RouteParam> {
    var depth = 0
    var close = src.length
    for (k in open until src.length) {
        if (!mask[k]) continue
        if (src[k] == '{') {
            depth++
        } else if (src[k] == '}' && --depth == 0) {
            close = k
            break
        }
    }
    val inPath = PATH_NAME.findAll(path).map { it.groupValues[1] }.toSet()
    return KTOR_QUERY
        .findAll(src.substring(open, close))
        .filter { mask[open + it.range.first] }
        .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        .filter { it !in inPath }
        .distinct()
        .map { RouteParam(it, required = false) }
        .toList()
}

private fun annotationPath(args: String): String =
    NAMED_PATH.find(args)?.groupValues?.get(1) ?: POSITIONAL_PATH.find(args)?.groupValues?.get(1) ?: ""

private fun annotationMethod(args: String): String? = REQUEST_METHOD.find(args)?.groupValues?.get(1)

/** The offset of `class` or `interface` when what follows [from] is the rest of a class header, else -1. */
private fun annotatedClass(
    src: String,
    mask: BooleanArray,
    types: IntArray,
    from: Int,
): Int {
    var i = from
    while (true) {
        while (i < src.length && (!mask[i] || src[i].isWhitespace())) i++
        if (i < src.length && src[i] == '@') {
            i = annotationEnd(src, mask, types, i)
            continue
        }
        val word = WORD.matchAt(src, i)?.value
        if (word == "class" || word == "interface") return i
        if (word == null || word !in MODIFIERS) return -1
        i += word.length
    }
}

private class ClassBody(
    val keyword: Int,
    val open: Int,
    val close: Int,
)

/** Every class and interface with a body. A header ends at the first top level `{`, or at the next declaration when the class has none. */
private fun classBodies(
    src: String,
    mask: BooleanArray,
): List<ClassBody> {
    val bodies = ArrayList<ClassBody>()
    for (m in CLASS_KEYWORD.findAll(src)) {
        val at = m.range.first
        if (!mask[at] || src.regionMatches(at - 2, "::", 0, 2)) continue
        var parens = 0
        var open = -1
        var i = m.range.last + 1
        while (i < src.length && open < 0) {
            val c = src[i]
            if (!mask[i]) {
                i++
                continue
            }
            if (c == '(') {
                parens++
            } else if (c == ')') {
                parens--
            } else if (c == '{' && parens == 0) {
                open = i
            } else if (parens == 0 && c.isIdentStart() && !src[i - 1].isIdentPart()) {
                val word = WORD.matchAt(src, i)?.value ?: ""
                if (word in DECLARATIONS) break
                i += maxOf(0, word.length - 1)
            }
            i++
        }
        if (open < 0) continue
        var depth = 0
        var close = src.length
        for (k in open until src.length) {
            if (!mask[k]) continue
            if (src[k] == '{') {
                depth++
            } else if (src[k] == '}' && --depth == 0) {
                close = k
                break
            }
        }
        bodies += ClassBody(at, open, close)
    }
    return bodies
}

private fun findSpringRoutes(
    src: String,
    lex: KotlinLex,
): List<Route> {
    val routes = ArrayList<Route>()
    val mask = lex.mask
    val types = typeBrackets(src, mask, lex.comments)
    val bodies = classBodies(src, mask)
    // A method takes the mapping of the class it stands in, and only that one: a class without
    // @RequestMapping has no prefix, and Spring does not join the mapping of an enclosing class.
    val prefixes = HashMap<Int, String>()
    for (m in SPRING_ANNOTATION.findAll(src)) {
        val at = m.range.first
        if (!mask[at]) continue
        val name = m.groupValues[1]
        val end = annotationEnd(src, mask, types, at)
        val args =
            src
                .substring(m.range.last + 1, end)
                .trim()
                .removePrefix("(")
                .removeSuffix(")")
        val target = annotatedClass(src, mask, types, end)
        if (target >= 0) {
            if (name == "RequestMapping") prefixes[target] = annotationPath(args)
            continue
        }
        val owner = bodies.lastOrNull { it.open < at && at < it.close }
        val prefix = owner?.let { prefixes[it.keyword] } ?: ""
        val method = if (name == "RequestMapping") annotationMethod(args) ?: "GET" else SPRING_MAPPINGS[name] ?: "GET"
        val params = handlerParameters(src, mask, types, end).mapNotNull { springParam(src, mask, types, it) }
        routes +=
            Route(
                method,
                joinPath(prefix, annotationPath(args)),
                at,
                Framework.SPRING,
                query = params.filter { it.first == "RequestParam" }.map { it.second },
                headers = params.filter { it.first == "RequestHeader" }.map { it.second },
            )
    }
    return routes
}

/**
 * The parameters of the function the mapping at [from] annotates, each as written, or none when
 * the next thing in the code is not a function. Split at the top level only: `Map<String, String>`
 * and `@RequestParam(required = false)` hold commas and parentheses of their own.
 */
private fun handlerParameters(
    src: String,
    mask: BooleanArray,
    types: IntArray,
    from: Int,
): List<IntRange> {
    var i = from
    while (i < src.length) {
        if (mask[i]) {
            if (src[i] == '{' || src[i] == '}') return emptyList()
            if (src.startsWith("fun", i) && !src[i - 1].isIdentPart() && !src.getOrElse(i + 3) { ' ' }.isIdentPart()) break
        }
        i++
    }
    while (i < src.length && !(mask[i] && src[i] == '(')) i++
    if (i >= src.length) return emptyList()
    val params = ArrayList<IntRange>()
    var depth = 0
    var start = i + 1
    while (i < src.length) {
        // A type's brackets, `Map<String, Int>`, part no parameters.
        if (types[i] > i) i = types[i]
        if (mask[i]) {
            when (src[i]) {
                '(', '[', '{' -> {
                    depth++
                }

                ')', ']', '}' -> {
                    if (--depth == 0) {
                        params += start until i
                        break
                    }
                }

                ',' -> {
                    if (depth == 1) {
                        params += start until i
                        start = i + 1
                    }
                }
            }
        }
        i++
    }
    return params.filter { r -> r.any { !src[it].isWhitespace() } }
}

private val PARAM_ANNOTATION = regex("""@(RequestParam|RequestHeader)\b""")
private val DECLARATION = regex("""(?s)^(?:\w+\s+)*(\w+)\s*:\s*([^=]+?)\s*(?:=.*)?$""")
private val NAMED_ARG = regex("""(?:value|name)\s*=\s*"([^"]*)"""")
private val NOT_REQUIRED = regex("""required\s*=\s*false|defaultValue\s*=""")

/** Every parameter, in a type that takes them all. */
private val ALL_OF_THEM = regex("""^(?:[\w.]*\.)?(?:Map|MultiValueMap|HttpHeaders)\b""")

/** A `@RequestParam` or `@RequestHeader` parameter: which of the two, its name on the wire and whether it is required. */
private fun springParam(
    src: String,
    mask: BooleanArray,
    types: IntArray,
    range: IntRange,
): Pair<String, RouteParam>? {
    // Each annotation read to its end: the parameter's mark and its arguments, and what is left the declaration.
    var annotation: MatchResult? = null
    var args = ""
    val rest = StringBuilder()
    var k = range.first
    while (k <= range.last) {
        val end = if (src[k] == '@' && mask[k]) annotationEnd(src, mask, types, k) else k
        if (end == k) {
            rest.append(src[k++])
            continue
        }
        PARAM_ANNOTATION.matchAt(src, k)?.let {
            annotation = it
            args =
                src
                    .substring(it.range.last + 1, end)
                    .trim()
                    .removePrefix("(")
                    .removeSuffix(")")
        }
        rest.append(' ')
        k = end
    }
    val mark = annotation ?: return null
    val declaration = DECLARATION.find(rest.trim()) ?: return null
    val type = declaration.groupValues[2].trim()
    if (ALL_OF_THEM.containsMatchIn(type)) return null
    val name =
        NAMED_ARG.find(args)?.groupValues?.get(1)
            ?: POSITIONAL_PATH.find(args)?.groupValues?.get(1)
            ?: declaration.groupValues[1]
    val required = !NOT_REQUIRED.containsMatchIn(args) && !type.endsWith("?")
    return mark.groupValues[1] to RouteParam(name, required)
}
