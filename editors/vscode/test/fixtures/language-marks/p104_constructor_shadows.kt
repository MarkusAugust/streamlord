import org.intellij.lang.annotations.Language

// A nested class without the mark shadows the file's marked class of the same name.
class P104Row(@Language("HTML") val cell: String)

class P104Outer {
    class P104Row(val cell: String) {
        fun nestedOnly() = cell
    }

    fun make() = P104Row("A1 x <td>y</td>").nestedOnly()
}

// A local class without the mark shadows it too.
fun p104b() {
    class P104Row(val cell: String) {
        fun localOnly() = cell
    }
    P104Row("B1 x <td>y</td>").localOnly()
}

// A secondary constructor the call means, which marks nothing.
class P104Row2(@Language("HTML") val cell: String) {
    constructor(text: String, n: Int) : this(text.repeat(n))
}

fun p104c(): P104Row2 = P104Row2("C1 x <b>y</b>", 2)

// A private constructor and a companion invoke, the fake-constructor pattern.
class P104Row3 private constructor(@Language("HTML") val cell: String) {
    companion object {
        operator fun invoke(text: String): Int = text.length
    }
}

fun p104d(): Int = P104Row3("D1 x <b>y</b>")

// A companion invoke of another arity beside a public constructor.
class P104Row4(@Language("HTML") val cell: String) {
    companion object {
        operator fun invoke(text: String, n: Int): Int = n
    }
}

fun p104e(): Int = P104Row4("E1 x <b>y</b>", 1)

// A local value of the class's name with an invoke, and a parameter of a function type.
class P104Row6(@Language("HTML") val cell: String)

object P104Maker {
    operator fun invoke(s: String): Int = s.length
}

fun p104g(): Int {
    val P104Row6 = P104Maker
    return P104Row6("G1 x <b>y</b>")
}

fun p104g2(P104Row6: (String) -> Int): Int = P104Row6("G2 x <b>y</b>")

// A companion invoke of the same parameters as a public constructor: the constructor wins.
class P104Row7(@Language("HTML") val cell: String) {
    companion object {
        operator fun invoke(text: String): Int = text.length
    }
}

fun p104h(): P104Row7 = P104Row7("H1 x <b>y</b>") // missed: #347

// A protected constructor of an open class, called from outside, with an invoke beside it.
open class P104Row8 protected constructor(@Language("HTML") val cell: String) {
    companion object {
        operator fun invoke(text: String): Int = text.length
    }
}

fun p104i(): Int = P104Row8("I1 x <b>y</b>")

// A nested marked class, and inside a class nested in the same outer one, an unmarked class of that name.
class P104Shell {
    class Cell(@Language("HTML") val html: String)

    class Inside {
        class Cell(val text: String) {
            fun insideOnly() = text
        }

        fun make() = Cell("J1 x <b>y</b>").insideOnly()
    }
}

// An inner class of a function's local class.
fun p104k(): String {
    class L {
        inner class N(@Language("HTML") val html: String)

        fun make() = N("K1 x <b>y</b>").html // missed: #347
    }
    return L().make()
}

// A sealed hierarchy and a value class.
sealed class P104Sealed(@Language("HTML") val html: String) {
    class One : P104Sealed("L1 x <b>y</b>") // missed: #347
}

@JvmInline
value class P104Markup(@Language("HTML") val html: String)

fun p104l() = P104Markup("L2 x <b>y</b>") // missed: #347

// A generic class whose type parameter's bound is a function type.
class P104Typed<T : (String) -> Unit>(@Language("HTML") val html: String, val t: T)

fun p104m() = P104Typed("M1 x <b>y</b>") { _: String -> } // missed: #347
