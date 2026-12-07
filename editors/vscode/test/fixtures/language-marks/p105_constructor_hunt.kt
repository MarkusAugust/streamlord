import org.intellij.lang.annotations.Language
import kotlin.io.println as P105Printed // the class of this name is the file's, the call is the import's
import kotlin.collections.setOf as P105Setted;

val p105n = 1
val p105m = 2

fun p105id(s: String): String = s

fun <A, B> p105pick(
    a: A,
    b: B,
): A = if (b == null) a else a

class P105Plain(val text: String)

// A positional argument after a named one stands at its own place, not at the first.
class P105Named(@Language("HTML") val cell: String, val note: String)

fun p105a(): P105Named = P105Named(cell = "q01 <td>a</td>", "q02 n <b>x</b>") // missed: #347

class P105Third(val a: String, @Language("HTML") val b: String, val c: String)

fun p105a2(): P105Third = P105Third("q03 a <b>x</b>", b = "q04 <b>b</b>", "q05 c <b>x</b>") // missed: #347

// An unmarked vararg before the marked parameter takes every positional argument.
class P105Rest(vararg val rest: String, @Language("HTML") val tail: String = "q06 <p>t</p>")

fun p105b(): List<P105Rest> =
    listOf(
        P105Rest("q07 a <b>x</b>", "q08 b <b>x</b>"),
        P105Rest("q09 a <b>x</b>", "q10 b <b>x</b>", tail = "q11 <p>t</p>"), // missed: #347
        P105Rest(*arrayOf("q12 a <b>x</b>"), "q13 b <b>x</b>"),
    )

// A comma inside type arguments, which separates no arguments; comparisons and char literals of brackets, commas and quotes beside them.
class P105Typed(val any: Any, val text: String, @Language("HTML") val html: String = "q14 <p>d</p>")

fun p105c(): List<P105Typed> =
    listOf(
        P105Typed(mapOf<String, Int>(), "q15 t <b>x</b>"),
        P105Typed(Map<String, Int>::size, "q16 t <b>x</b>"),
        P105Typed(p105pick<String, Int>("q17 a <b>x</b>", 1), "q18 t <b>x</b>"),
        P105Typed(Pair<String, Int>::first, "q19 t <b>x</b>", "q20 <p>legit</p>"), // missed: #347
    )

class P105Compared(val a: Boolean, @Language("HTML") val b: Any, val c: String)

fun p105c2(): P105Compared = P105Compared(p105n < p105m, p105m >= p105n, "q21 c <b>x</b>")

class P105Chars(val c: Char, val d: Char, @Language("HTML") val html: String = "q22 <p>d</p>", val text: String = "q23 t")

fun p105c3(): List<P105Chars> =
    listOf(
        P105Chars('(', ',', "q24 <p>legit</p>"), // missed: #347
        P105Chars('\'', '"', text = "q25 t <b>x</b>"),
        P105Chars('\\', ')', "q26 <p>legit</p>", "q27 t <b>x</b>"), // missed: #347
    )

// An annotation named Language of the scope, not IntelliJ's, marks nothing.
object P105Fake {
    annotation class Language(val value: String, val p105: Int = 0)

    class P105Faked(@Language("HTML", p105 = 1) val html: String)

    fun make(): P105Faked = P105Faked("q28 <b>x</b>")
}

// A member of an implicit receiver, a value of a function type, before the class of the top level.
class P105Called(@Language("HTML") val html: String)

class P105Caller {
    val P105Called: (String) -> Int = { it.length }
}

fun p105e1(): Int = with(P105Caller()) { P105Called("q29 <b>x</b>") }

fun P105Caller.p105e2(): Int = P105Called("q30 <b>x</b>")

fun p105e3(block: P105Caller.() -> Int): Int = P105Caller().block()

fun p105e4(): Int = p105e3 { P105Called("q31 <b>x</b>") }

fun p105e5(): Int = P105Caller().run { P105Called("q32 <b>x</b>") }

fun <T : P105Caller> T.p105e6(): Int = P105Called("q33 <b>x</b>")

fun p105e7(): Int = P105Caller().let { c -> with(c) { P105Called("q34 <b>x</b>") } }

fun p105e8(): P105Called = P105Called("q35 <p>legit</p>") // missed: #347

// A member inherited from a class or an interface the file declares.
class P105Inherited(@Language("HTML") val html: String)

open class P105Base {
    val P105Inherited: (String) -> Int = { it.length }
}

class P105Derived : P105Base() {
    fun make(): Int = P105Inherited("q36 <b>x</b>")
}

fun p105f1(): Int = object : P105Base() {
    fun make(): Int = P105Inherited("q37 <b>x</b>")
}.make()

class P105Faced(@Language("HTML") val html: String)

interface P105Face {
    val P105Faced: (String) -> Int get() = { it.length }
}

class P105FaceImpl : P105Face {
    fun make(): Int = P105Faced("q38 <b>x</b>")
}

class P105FaceBy(f: P105Face) : P105Face by f {
    fun make(): Int = P105Faced("q39 <b>x</b>")
}

class P105Carried(@Language("HTML") val html: String)

open class P105Carrier(val P105Carried: (String) -> Int)

class P105CarrierSub : P105Carrier({ it.length }) {
    fun make(): Int = P105Carried("q40 <b>x</b>")
}

// A companion's value, of the class around the call or of the marked class itself.
class P105Hosted(@Language("HTML") val html: String)

class P105Host {
    companion object {
        val P105Hosted: (String) -> Int = { it.length }
    }

    fun make(): Int = P105Hosted("q41 <b>x</b>")
}

class P105Selfish(@Language("HTML") val html: String) {
    companion object {
        val P105Selfish: (String) -> Int = { it.length }
    }

    fun make(): Int = P105Selfish("q42 <b>x</b>")
}

fun p105g(): P105Selfish = P105Selfish("q43 <p>legit</p>") // missed: #347

// A member declared after the call, which sees it all the same.
class P105Later(@Language("HTML") val html: String)

class P105LaterHost {
    fun make(): Int = P105Later("q44 <b>x</b>")

    init {
        check(P105Later("q45 <b>x</b>") > 0)
    }

    val P105Later: (String) -> Int get() = { it.length }
}

fun p105h(): Int =
    object {
        fun make(): Int = P105Later("q46 <b>x</b>")

        val P105Later: (String) -> Int = { it.length }
    }.make()

// A type alias in a class, of another class, by the marked class's name.
class P105Aliased(@Language("HTML") val html: String)

class P105AliasHost {
    typealias P105Aliased = P105Plain

    fun make(): P105Plain = P105Aliased("q47 <b>x</b>")
}

// An enum entry of the class's name, called by the enum's invoke.
class P105Entry(@Language("HTML") val html: String)

enum class P105Kinds {
    P105Entry,
    Other,
    ;

    operator fun invoke(text: String): Int = text.length

    fun make(): Int = P105Entry("q48 <b>x</b>")
}

// An invoke on the companion, an extension invoke of another object, an annotation between `private` and `constructor`, and a backticked `invoke`.
class P105Opsed(@Language("HTML") val html: String) {
    companion object
}

object P105Ops {
    operator fun P105Opsed.Companion.invoke(text: String): Int = text.length
}

fun p105k(): P105Opsed = with(P105Ops) { P105Opsed("q49 <b>x</b>") } // missed: #347

class P105Shut private @Suppress("q50 P105Shut") constructor(@Language("HTML") val html: String) {
    companion object
}

object P105ShutOps {
    operator fun P105Shut.Companion.invoke(text: String): Int = text.length
}

fun p105k2(): Int = with(P105ShutOps) { P105Shut("q51 <b>x</b>") }

class P105Ticked private @Suppress("q52 P105Ticked") constructor(@Language("HTML") val html: String) {
    companion object {
        operator fun `invoke`(text: String): Int = text.length
    }
}

fun p105k3(): Int = P105Ticked("q53 <b>x</b>")

// A line break before the brackets ends the expression: the brackets are a statement of their own.
class P105Broken(@Language("HTML") val html: String) {
    companion object
}

fun p105l(): Any {
    val c: P105Broken.Companion = P105Broken
    ("q54 <b>x</b>")
    val d: P105Broken
    ("q55 <b>x</b>")
    val e: P105Broken.Companion = if (p105n > 0) P105Broken else P105Broken
    ("q56 <b>x</b>")
    return listOf(c, e)
}

// Values of the class's name that a lambda, a loop, a destructuring or a `when` declares.
class P105Bound(@Language("HTML") val html: String)

val p105fns: List<(String) -> Int> = listOf({ it.length })

fun p105m1(): List<Int> = p105fns.map { P105Bound -> P105Bound("q57 <b>x</b>") }

fun p105m2(): List<Int> = listOf(p105fns.first() to 1).map { (P105Bound, n) -> P105Bound("q58 <b>x</b>") + n }

fun p105m3(): Int {
    var s = 0
    for (P105Bound in p105fns) s += P105Bound("q59 <b>x</b>")
    return s
}

fun p105m4(): Int =
    when (val P105Bound = p105fns.first()) {
        else -> P105Bound("q60 <b>x</b>")
    }

fun p105m5(): Int {
    val (P105Bound, n) = p105fns.first() to 2
    return P105Bound("q61 <b>x</b>") + n
}

fun p105m6(): Int = p105fns.withIndex().sumOf { (i, P105Bound) -> P105Bound("q62 <b>x</b>") + i }

// A nested marked class, called in its outer class where an inherited member of its name is closer.
open class P105CellBase {
    val P105Cell: (String) -> Int = { it.length }
}

class P105Grid {
    class P105Cell(@Language("HTML") val html: String)

    fun make(): P105Cell = P105Cell("q63 <td>legit</td>") // missed: #347

    inner class Row : P105CellBase() {
        fun make(): Int = P105Cell("q64 <b>x</b>")

        fun outer(): Int = this@P105Grid.run { P105Cell("q115 <b>x</b>") }
    }

    class Nested : P105CellBase() {
        fun make(): Int = P105Cell("q65 <b>x</b>")
    }

    fun viaWith(): Int = with(P105CellBase()) { P105Cell("q66 <b>x</b>") }

    fun viaObject(): Int = object : P105CellBase() {
        fun m(): Int = P105Cell("q67 <b>x</b>")
    }.m()
}

// Other marks: `html` in lower case, another language, a parameter of type Any, a prefix.
class P105Lower(@Language("html") val html: String)

fun p105o1(): P105Lower = P105Lower("q68 <b>x</b>") // missed: #347

class P105Json(@Language("JSON") val json: String)

fun p105o2(): P105Json = P105Json("q69 {\"a\": \"<b>x</b>\"}")

class P105AnyMark(@Language("HTML") val html: Any)

fun p105o3(): P105AnyMark = P105AnyMark("q70 <b>x</b>") // missed: #347

class P105Prefixed(@Language("HTML", prefix = "q71 <ul>", suffix = "q72 </ul>") val items: String)

fun p105o4(): P105Prefixed = P105Prefixed("q73 <li>x</li>") // missed: #347

// An import's alias by the class's name, the line ending in a comment or a semicolon.
class P105Printed(@Language("HTML") val html: String)

class P105Setted(@Language("HTML") val html: String)

fun p105p1(): Unit = P105Printed("q74 <b>x</b>")

fun p105p2(): Set<String> = P105Setted("q75 <b>x</b>")

// A data class's copy, called without a receiver in its body.
data class P105Copied(@Language("HTML") val html: String, val note: String = "q76 n") {
    fun again(): P105Copied = copy("q77 <b>x</b>") // missed: #347

    fun other(): P105Copied = copy(note = "q78 n <b>x</b>")

    fun parts(): String = component1() + component2()
}

// A constructor whose marked parameter is second, called with its defaults; `@JvmOverloads` adds overloads for Java alone.
class P105Overloaded
    @JvmOverloads
    constructor(val name: String = "q79 n", @Language("HTML") val html: String = "q80 <p>d</p>")

fun p105r(): List<P105Overloaded> = listOf(P105Overloaded("q81 n <b>x</b>"), P105Overloaded("q82 n <b>x</b>", "q83 <p>legit</p>")) // missed: #347

// An abstract class, constructed by an object only, and an annotation instantiated.
abstract class P105Abstract(@Language("HTML") val html: String)

fun p105s1(): P105Abstract = object : P105Abstract("q84 <p>legit</p>") {} // missed: #347

annotation class P105Annotated(@Language("HTML") val html: String)

annotation class P105Wrapper(val inner: P105Annotated)

@P105Wrapper(P105Annotated("q85 <p>nested</p>")) // missed: #347
fun p105s2(): P105Annotated = P105Annotated("q86 <p>instance</p>") // missed: #347

// A call in a default and in `init`, where a parameter of the class's name is the one meant.
class P105Defaulting(@Language("HTML") val html: String)

class P105DefaultHost(val P105Defaulting: (String) -> Int, val n: Int = P105Defaulting("q87 <b>x</b>"))

fun p105t(x: P105Defaulting = P105Defaulting("q88 <p>legit</p>")): P105Defaulting = x // missed: #347

class P105InitHost(val P105Defaulting: (String) -> Int) {
    val n: Int

    init {
        n = P105Defaulting("q89 <b>x</b>")
    }
}

// Arguments that are no literal of their own, and names that pick the other parameter.
class P105Shaped(@Language("HTML") val html: String, val note: String = "q90 n")

fun p105u(): List<P105Shaped> =
    listOf(
        P105Shaped(p105id("q91 <b>x</b>")),
        P105Shaped(note = p105id("q92 <b>x</b>"), html = "q93 <p>legit</p>"), // missed: #347
        P105Shaped("q94 <b>x</b>".plus("q95 y")),
        P105Shaped(run { "q96 <b>x</b>" }),
        P105Shaped(`note` = "q97 n <b>x</b>", html = "q98 <p>legit</p>"), // missed: #347
        P105Shaped(html = "q99 <p>legit</p>", note = "q100 n <b>x</b>"), // missed: #347
        P105Shaped("q101 <p>legit</p>", "q102 n <b>x</b>"), // missed: #347
        P105Shaped(P105Plain("q103 <b>x</b>").text),
        P105Shaped(listOf("q104 <b>x</b>")[0]),
        P105Shaped(if (p105n > 0) "q105 <p>a</p>" else p105id("q106 <b>x</b>")),
        P105Shaped(note /* the note */ = "q107 n <b>x</b>", html = "q108 <p>legit</p>"), // missed: #347
        P105Shaped(html = "q109 <p>legit</p>", note = mapOf("q110 <b>x</b>" to 1).keys.first()), // missed: #347
    )

val p105raw = """q111 P105Shaped("q112 <b>x</b>")"""

val p105template = "q113 ${P105Shaped("q114 <p>legit</p>").html}"
