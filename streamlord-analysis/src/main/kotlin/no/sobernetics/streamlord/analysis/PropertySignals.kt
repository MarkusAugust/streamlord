package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex

/*
 * A signal named by the Kotlin property the server reads it into: `dataBind(QuestForm::title)`, and a
 * path of them, `signal(QuestForm::address then Address::city)`. The DSL writes the property's name, so the
 * reference stands where a name in a string would, and is read as one: it declares, reads and is the
 * author's own as `dataBind("title")` is. A property is a name Kotlin checks, so it holds no code.
 */

/** One property reference, `Form::email` or `app.Form::email`, without backticks: a name a signal can have. */
private const val REFERENCE = """[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*::[A-Za-z_][A-Za-z0-9_]*"""

/** A path of property references joined by `then`, as the DSL joins them. */
internal const val PROPERTY_PATH: String = """$REFERENCE(?:\s+then\s+$REFERENCE)*"""

private val WHOLE_PATH = regex(PROPERTY_PATH)
private val ONE_REFERENCE = regex(REFERENCE)

/** The DSL's functions that take a property or a path where they take a signal's name. */
internal val PROPERTY_HELPERS: Set<String> =
    setOf("signal", "set", "setExpr", "increment", "decrement", "toggle", "not", "dataBind", "dataSignals", "dataComputed", "dataIndicator")

/** Whether [text] is all one path of property references. */
internal fun isPropertyPath(text: String): Boolean = WHOLE_PATH.matchEntire(text.trim()) != null

/** The signal a path names, `address.city` for `QuestForm::address then Address::city`. */
internal fun propertyPathName(text: String): String = ONE_REFERENCE.findAll(text).joinToString(".") { it.value.substringAfter("::") }

/**
 * One property a call names a signal by, and where it is written: [owner] is the class as the source
 * names it, without a package, and [property] its name in Kotlin.
 */
@InternalStreamlordApi
public data class PropertyNaming(
    val owner: String,
    val property: String,
    val start: Int,
    val end: Int,
)

/** The properties of the path [text], which starts at [offset] of the source. */
internal fun propertyNamings(
    text: String,
    offset: Int,
): List<PropertyNaming> =
    ONE_REFERENCE
        .findAll(text)
        .map {
            PropertyNaming(
                it.value.substringBefore("::").substringAfterLast('.'),
                it.value.substringAfter("::"),
                offset + it.range.first,
                offset + it.range.last + 1,
            )
        }.toList()

/**
 * Every property a call of the DSL in [src] names a signal by. A file that does not use the DSL names
 * none: `set` and `toggle` are other APIs' names too.
 */
internal fun collectPropertyNamings(
    src: String,
    lex: KotlinLex,
): List<PropertyNaming> {
    if (!fileFacts(src).usesDsl) return emptyList()
    val out = ArrayList<PropertyNaming>()
    for (site in findCallSites(src, PROPERTY_HELPERS, lex)) {
        val first = site.positional.firstOrNull() ?: continue
        val written = uncommented(src, first)
        if (isPropertyPath(written.text)) out += propertyNamings(written.text, written.start)
    }
    return out
}
