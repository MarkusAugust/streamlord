package no.sobernetics.streamlord.semantics

import no.sobernetics.streamlord.html.DatastarExpression
import no.sobernetics.streamlord.html.get
import no.sobernetics.streamlord.html.signal
import no.sobernetics.streamlord.html.statements
import org.intellij.lang.annotations.Language

/** Declarations a case reads from this module's own class files, as it does a library's. */
@Language("HTML")
fun compiledBanner(): String = load()

@Language("JavaScript")
fun compiledScript(): String = load()

/** No language, and text that would declare a function of its own if it were read as code. */
@Language("\")\nfun x() = \"<b></b>\" //")
fun compiledOdd(): String = load()

fun compiledText(): String = load()

class Compiled(
    // A mark on the parameter alone, where compilers before 2.4 put one by default.
    @param:Language("HTML") val given: String,
    @Language("HTML") escaped: String,
) {
    @Language("HTML")
    val body: String = load()

    /** Of the parameter's name, and no property the constructor declares. */
    val escaped: String = escaped.replace("<", "&lt;")

    val own: String
        @Language("HTML")
        get() = load()

    val text: String = load()

    /** The mark is on the function, and says nothing of the text it gives. */
    @Language("HTML")
    val giver: () -> String = { load() }

    @Language("HTML")
    val view: View = View()

    /** A mark on the delegate counts as the property's, as it does where the source is read. */
    @delegate:Language("HTML")
    val late: String by lazy { load() }
}

class View {
    operator fun invoke(): String = load()
}

open class Held<T>(
    @get:Language("HTML") val held: T,
)

private fun load() = ""

/** An enum of a library that writes its entry's name. */
enum class CompiledPriority { LOW, HIGH }

/** An enum of a library whose entry writes text of its own. */
enum class CompiledLoud {
    A {
        override fun toString() = load()
    },
    B,
}

/** A component library's helpers, compiled: what they mark is read from the class file. */
class CompiledWidget(
    private val name: String,
    @param:DatastarExpression val held: String,
    @DatastarExpression given: String,
) {
    @DatastarExpression
    val busy: String = signal(name)

    val plain: String = name

    /** Of the marked parameter's name, which the class file cannot tell from one the constructor declares. */
    val given: String = name

    @DatastarExpression
    fun load(vararg updates: String): String = statements(*updates, get("/x"))

    fun runOnce(
        title: String,
        @DatastarExpression expression: String,
    ): String = title + expression
}
