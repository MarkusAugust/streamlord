import org.intellij.lang.annotations.Language

class P103Row(@Language("HTML") val cell: String, val note: String = "k01 n")

class P103Twin(@Language("HTML") val html: String)

fun P103Twin(n: Int) = P103Twin("k02 <b>$n</b>") // missed: #347

open class P103Base(@Language("HTML") val html: String)

class P103Sub : P103Base("k03 <i>sub</i>") // missed: #347

class P103Box<T>(@Language("HTML") val html: String, val value: T)

class P103Many(@Language("HTML") vararg val parts: String)

class P103Defaulted(@Language("HTML") val html: String = "k04 <p>d</p>", val title: String = "k05 t")

class P103Second(val plain: String) {
    constructor(@Language("HTML") html: String, n: Int) : this("k06 $n")
}

private class P103Private(@Language("HTML") val html: String)

annotation class P103Ann(@Language("HTML") val html: String)

class P103Outer {
    class Nested(@Language("HTML") val html: String)

    inner class Inner(@Language("HTML") val html: String)

    fun make() = Nested("k07 <p>nested</p>") // missed: #347

    fun makeInner() = Inner("k08 <p>inner</p>") // missed: #347
}

typealias P103Alias = P103Row

fun p103calls(n: Int): List<Any> {
    class Local(@Language("HTML") val html: String)
    return listOf(
        P103Row("k09 <td>a</td>"), // missed: #347
        P103Row(note = "k10 n", cell = "k11 <td>b</td>"), // missed: #347
        P103Row("k12 <td>c</td>", "k13 n"), // missed: #347
        P103Twin("k14 <b>t</b>"), // missed: #347
        P103Twin(n),
        P103Box("k15 <p>box</p>", 1), // missed: #347
        P103Box<Int>("k16 <p>typed</p>", 2), // missed: #347
        P103Many("k17 <a>", "k18 </a>"), // missed: #347
        P103Defaulted(),
        P103Defaulted(title = "k19 t2"),
        P103Second("k20 plain"),
        P103Second("k21 <p>second</p>", 1), // missed: #347
        P103Private("k22 <p>private</p>"), // missed: #347
        P103Outer.Nested("k23 <p>qualified</p>"), // missed: #347
        P103Outer().Inner("k24 <p>receiver</p>"), // missed: #347
        P103Alias("k25 <td>alias</td>"),
        Local("k26 <p>local</p>"), // missed: #347
        object : P103Base("k27 <p>object</p>") {}, // missed: #347
        P103Row(cell = if (n > 0) "k28 <td>pos</td>" else "k29 <td>neg</td>"),
        P103Row(cell = "k30 <td>" + n + "k31 </td>"), // missed: #347
        P103Row(
            "k32 <td>lines</td>", // missed: #347
        ),
    )
}

@P103Ann("k33 <p>annotation</p>") // missed: #347
fun p103annotated() = Unit

class P103Field(@field:Language("HTML") val html: String)

class P103Getter(@get:Language("HTML") val html: String)

class P103Plain constructor(@Language("HTML") val html: String)

class P103Internal internal constructor(@Language("HTML") val html: String)

class P103Hidden private constructor(@Language("HTML") val html: String) {
    companion object {
        fun make() = P103Hidden("k38 <p>inside</p>") // missed: #347
    }
}

class P103WithInvoke(@Language("HTML") val html: String) {
    companion object {
        operator fun invoke(n: Int) = P103WithInvoke("k39 <p>$n</p>") // missed: #347
    }
}

fun p103more() =
    listOf(
        P103Field("k34 <p>field</p>"),
        P103Getter("k35 <p>getter</p>"),
        P103Plain("k36 <p>plain</p>"), // missed: #347
        P103Internal("k37 <p>internal</p>"), // missed: #347
        P103WithInvoke(1),
    )
