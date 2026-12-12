@file:Suppress("FileWide")

package suppress.layouts

import kotlin.properties.Delegates

// SuppressionFasitTest: placements. Each `@Suppress` here is read both ways, by the text and by Kotlin's parser.

@Suppress("TopFun")
fun top(a: Int): Int = a + 1

@Suppress("BodyOnNextLine")
fun bodyNext(a: Int): Int
{
    return a
}

@Suppress("ExpressionOverLines")
fun chained(xs: List<Int>) =
    xs
        .map { it + 1 }
        ?.filter { it > 2 }
        ?: emptyList()

@Suppress("Elvis")
fun elvis(x: String?) = x
    ?: "none"

@Suppress("Binary")
fun binary(a: Int, b: Int) = a +
    b

@Suppress("TypeOnNextLine")
fun typed(a: Int):
    Int = a

@Suppress("Generic")
fun <T : Comparable<T>> generic(a: T, b: T): T where T : Any = if (a > b) a else b

@Suppress("Getter")
val held: Int
    get() = 1

@Suppress("GetterAndSetter")
var both: Int = 0
    private get
    set(value) {
        field = value
    }

@Suppress("Lazy")
val lazily by lazy {
    1
}

@Suppress("Observed")
var observed: Int by Delegates.observable(0) { _, _, _ -> }

@Suppress("Alias")
typealias Rows = List<Map<String, Int>>

@Suppress("ClassWithSupertypes")
class Child(
    val a: Int,
) : Comparable<Child>,
    Runnable {
    override fun compareTo(other: Child) = a - other.a

    override fun run() {}
}

@Suppress("ClassBodyNextLine")
class Later
{
    @Suppress("Init")
    init {
        println()
    }

    @Suppress("Secondary")
    constructor(a: Int) : this() {
        println(a)
    }

    constructor()

    @Suppress("Member")
    private fun member(
        @Suppress("Param") a: Int = listOf(1, 2).sumOf { it },
        b: Int,
    ) = a + b
}

class Primary private @Suppress("PrimaryCtor") constructor(
    val a: Int,
) {
    companion object
}

@Suppress("EnumClass")
enum class Kind(
    val n: Int,
) {
    @Suppress("Entry")
    ONE(1),
    TWO(2),
    ;

    @Suppress("EnumMember")
    fun twice() = n * 2
}

@Suppress("Object")
object Single {
    @Suppress("Const")
    const val NAME = "single"
}

fun statements(xs: List<Int>, flag: Boolean): Int {
    @Suppress("Local")
    val local = xs
        .sum()

    @Suppress("IfStatement")
    if (flag) {
        println(1)
    } else {
        println(2)
    }

    @Suppress("WhenStatement")
    when (local) {
        0 -> println("zero")
        else -> println("more")
    }

    @Suppress("TryStatement")
    try {
        println(3)
    } catch (e: Exception) {
        println(4)
    } finally {
        println(5)
    }

    @Suppress("CallStatement")
    println(
        local,
    )

    @Suppress("ChainStatement")
    xs
        .map { it * 2 }
        .forEach { println(it) }

    @Suppress("AssignmentStatement")
    var counter = 0
    counter++
    @Suppress("AfterIncrement")
    println(counter)

    val sameLine = @Suppress("SameLine") xs.first() + 1
    val sameLineCall = listOf(@Suppress("Argument") xs.last(), 2)
    val inParens = (@Suppress("InParens") xs.size)
    val indexed = xs[@Suppress("Index") 0]
    println(@Suppress("Trailing") xs.map { it } )
    val lambda = { x: Int ->
        @Suppress("LambdaStatement")
        x + 1
    }
    val branch =
        when (flag) {
            true ->
                @Suppress("WhenBranch")
                1
            false -> @Suppress("WhenBranchSameLine") 2
        }
    for (@Suppress("LoopVar") x in xs) @Suppress("LoopBody") println(x)
    @Suppress("SameLineStatement") println(1) + 2
    @Suppress("SameLineChain") xs.first().plus(1) * 3
    @Suppress("SameLineNot") !flag && flag
    @Suppress("ReturnStatement")
    return sameLine + sameLineCall.size + inParens + indexed + lambda(1) + branch
}

fun objects() =
    object : Runnable {
        @Suppress("ObjectMember")
        override fun run() {}
    }

@Suppress("Several", "Names")
@Deprecated("old")
internal fun several() = Unit

@Suppress("Interface")
fun interface Pick {
    fun pick(): Int
}

@kotlin.Suppress("Qualified")
fun qualified() = Unit
