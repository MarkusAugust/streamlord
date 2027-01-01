@file:Suppress("TooManyFunctions")

package no.sobernetics.streamlord.html

import kotlinx.html.HTMLTag
import no.sobernetics.streamlord.core.domain.AttributeKeys
import no.sobernetics.streamlord.core.domain.CspNonce
import no.sobernetics.streamlord.core.domain.ExpressionGuard
import no.sobernetics.streamlord.core.domain.SignalNames
import no.sobernetics.streamlord.core.json.JsonObject
import no.sobernetics.streamlord.core.json.JsonValue
import no.sobernetics.streamlord.core.json.JsonWriter
import no.sobernetics.streamlord.core.protocol.DatastarAttributes as CoreDatastarAttributes

/**
 * The prefix every Datastar attribute starts with.
 *
 * The standard bundle reads `data-*`. The aliased bundle (`datastar-aliased.js`), built for
 * pages where another library already claims those names, reads `data-star-*` instead. Set
 * [prefix] once at startup to match the bundle you load; every helper in this module and in
 * `streamlord-kotlinx-html-datastar-pro` honours it, and so does the core where it writes an attribute itself
 * (`ExecuteScript`'s `data-effect="el.remove()"`). This object is the same switch as
 * [CoreDatastarAttributes] in `streamlord-core`, kept here so DSL code needs one import.
 */
public object DatastarAttributes {
    /** `"data-"` for the standard bundle, `"data-star-"` for the aliased one. */
    public var prefix: String
        get() = CoreDatastarAttributes.prefix
        set(value) {
            CoreDatastarAttributes.prefix = value
        }

    /** The full attribute name for a Datastar attribute such as `on:click__once`. */
    public fun name(suffix: String): String = CoreDatastarAttributes.name(suffix)

    /**
     * [value] as an attribute value must be handed to kotlinx.html for the browser to read it back
     * exactly. kotlinx.html writes a `\` followed by `&` as a bare `&`, its way of letting a
     * character reference through, so `'\&amp;'` would reach Datastar as `'&'`. Each such pair is
     * therefore handed over as the two references that pass through and decode to it again.
     *
     * That holds for kotlinx.html's stream builders, `appendHTML`, `createHTML` and [elements],
     * which Streamlord renders with. Its DOM builder, `document.create`, sets an attribute as it
     * is handed, and would keep the references as text.
     */
    public fun value(value: String): String = if ("\\&" in value) value.replace("\\&", "\\&#92;\\&amp;") else value

    /** [expression] once [ExpressionGuard] has passed it, as kotlinx.html must be handed it ([value]): how every expression a DSL helper takes is written. */
    public fun expression(expression: String): String = value(ExpressionGuard.check(expression))

    /**
     * Writes the Datastar attribute [suffix] names, `on:click__once` under the [prefix], on [tag],
     * as every DSL helper does. An element holds one attribute of a name, in any capitals, so a
     * second [value] for one it has would replace the first, and a second `dataSignals` leave the
     * signals of the first undeclared: that is refused. The same value given again changes nothing
     * and is let through.
     */
    public fun write(
        tag: HTMLTag,
        suffix: String,
        value: String,
    ) {
        val name = name(suffix)
        check(tag.attributes.none { (written, held) -> written.equals(name, ignoreCase = true) && held != value }) {
            "$name is already written on this <${tag.tagName}>, and an element holds one attribute of a name: " +
                "a second value would replace the first. Write the attribute once."
        }
        tag.attributes[name] = value
    }
}

private fun expr(expression: String): String = DatastarAttributes.expression(expression)

private fun HTMLTag.write(
    suffix: String,
    value: String,
) = DatastarAttributes.write(this, suffix, value)

/*
 * The `data-*` attributes of Datastar 1.0.5 as kotlinx.html extension functions.
 *
 * Every function writes one attribute with the exact key Datastar parses, modifiers included,
 * but [dataOnSignalPatch], whose filter is a second one. kotlinx.html escapes the values for the
 * attribute context.
 *
 * Every expression passes [ExpressionGuard] first. `$` starts a template in Kotlin strings, so
 * `"$count++"` reaches the DSL as `"++"`; the guard throws [InterpolatedExpressionException]
 * at render time instead of letting the browser ignore a broken attribute. Write signals with
 * the helpers in Expressions.kt, or with a `$$"..."` string literal (Kotlin 2.2+), where a
 * single dollar is just a dollar.
 */

// ---- Signals ----------------------------------------------------------------------------------

/**
 * `data-signals="{...}"` from a JavaScript object expression. The keys of the object are used
 * as written, so there is no `case` here: Datastar applies `__case` to a key in the attribute
 * name only.
 */
public fun HTMLTag.dataSignals(
    expression: String,
    ifMissing: Boolean = false,
) {
    write("signals${signalMods(null, ifMissing)}", expr(expression))
}

/**
 * `data-signals="{...}"` from a JSON object, such as a class encoded by your codec with
 * [toJsonValue][no.sobernetics.streamlord.core.port.driven.toJsonValue]:
 *
 * ```kotlin
 * div { dataSignals(call.streamlord.codec.toJsonValue(Form(email = "", firstName = ""))) }
 * ```
 *
 * Each field is a signal named by its key as written, `$email` and `$firstName`, the names
 * `readSignals<Form>()` reads. A field that is `null` declares nothing, because the client
 * removes a signal patched to `null`, and an expression or a `data-bind` that reads it gets `""`,
 * which may come back to the server in place of the null: kotlinx then refuses it for an `Int?`,
 * and Jackson reads it as `null`. Every key is held to what the client can store
 * ([SignalNames]), and a top-level key also to a name it can hold a signal under, so `toString`
 * is refused. A key is written as it stands: an expression reads `first-name` as `$first-name`,
 * and `a b`, which no `$name` reaches, as `$['a b']`.
 */
public fun HTMLTag.dataSignals(
    signals: JsonValue,
    ifMissing: Boolean = false,
) {
    require(signals is JsonObject) { "data-signals takes a JSON object, not ${signals.toJson()}" }
    for ((key, value) in signals) {
        if (key.isEmpty()) throw InvalidKeyException(key, "is blank")
        (SignalNames.keyProblem(key, value is Map<*, *>) ?: SignalNames.pathProblem(key))?.let {
            throw InvalidKeyException(key, "is a key the client cannot hold: $it")
        }
        checkKeys(value, key)
    }
    write("signals${signalMods(null, ifMissing)}", JsonWriter.writeExpression(signals))
}

/**
 * `data-signals:name="expression"`. Dotted names create nested signals. A camelCase [name] is
 * written in kebab-case, which Datastar reads back as the same camelCase signal, and a name with
 * a hyphen is refused, since it would not come back as written; see [Names](https://streamlord.sobernetics.no/signals/#names).
 */
public fun HTMLTag.dataSignals(
    name: String,
    expression: String,
    ifMissing: Boolean = false,
) {
    val (key, mod) = Casing.key(Casing.signalName(name), null, Case.CAMEL)
    write("signals:" + Casing.heldKey(name, Casing.withModifiers(name, key, signalMods(mod, ifMissing))), expr(expression))
}

/**
 * `data-signals` from Kotlin values, serialised with the built-in JSON writer.
 *
 * ```kotlin
 * div { dataSignals("count" to 0, "user" to mapOf("name" to "")) }
 * ```
 *
 * The key of each pair is the signal's name, held to the rules of the keyed form, so a hyphen is
 * refused, and a dotted name nests: `"user.firstName" to ""` declares `$user.firstName`. The keys
 * inside a value are kept as written, since they are data the client merges as it is:
 * `"user" to mapOf("first-name" to "")` declares `$user['first-name']`, which
 * `signal("user['first-name']")` reaches. A key inside a map holding `.` is refused, since the
 * client would store it as one key that `$a.b` does not reach, and so is one it cannot hold with
 * what is under it ([SignalNames]).
 *
 * The client holds no null: `"selected" to null` declares nothing, since a null removes the key,
 * and an expression that reads the signal gets `""`, as it does for a null in a list.
 */
public fun HTMLTag.dataSignals(
    vararg signals: Pair<String, Any?>,
    ifMissing: Boolean = false,
) {
    val named = signals.map { (name, value) -> Casing.signalName(name) to checkKeys(value, name) }
    val nested = SignalNames.nest(named) { name, reason -> throw InvalidKeyException(name, reason) }
    write("signals${signalMods(null, ifMissing)}", JsonWriter.writeExpression(nested))
}

/** [value] itself, once every key in a map in it is one the client can hold. */
private fun checkKeys(
    value: Any?,
    path: String,
): Any? {
    when (value) {
        is Map<*, *> -> {
            for ((k, v) in value) {
                val problem = SignalNames.keyProblem(k.toString(), v is Map<*, *>)
                if (problem != null) throw InvalidKeyException("$path.$k", "is a key the client cannot hold: $problem")
                checkKeys(v, "$path.$k")
            }
        }

        is Iterable<*> -> {
            value.forEachIndexed { i, v -> checkKeys(v, "$path.$i") }
        }

        is Array<*> -> {
            value.forEachIndexed { i, v -> checkKeys(v, "$path.$i") }
        }
    }
    return value
}

/** `data-computed="{name: () => expression}"`: the values are callables. The keys are used as written; see [dataSignals]. */
public fun HTMLTag.dataComputed(expression: String) {
    write("computed", expr(expression))
}

/** `data-computed:name="expression"`, with [name] written as [dataSignals] writes it. */
public fun HTMLTag.dataComputed(
    name: String,
    expression: String,
) {
    val (key, mod) = Casing.key(Casing.signalName(name), null, Case.CAMEL)
    write("computed:" + Casing.heldKey(name, Casing.withModifiers(name, key, caseMod(mod))), expr(expression))
}

/** `data-json-signals`: renders the signal store as JSON into the element. Handy while debugging. */
public fun HTMLTag.dataJsonSignals(
    filter: SignalFilter? = null,
    terse: Boolean = false,
) {
    write(if (terse) "json-signals__terse" else "json-signals", filter?.toJs() ?: "")
}

// ---- Lifecycle --------------------------------------------------------------------------------

/** `data-init="expression"`, run when the element enters the DOM, and again when the attribute's value changes. */
public fun HTMLTag.dataInit(
    expression: String,
    modifiers: InitModifiers.() -> Unit = {},
) {
    write("init${InitModifiers().apply(modifiers).build()}", expr(expression))
}

/** `data-effect="expression"`, run on page load and whenever a signal it reads changes. */
public fun HTMLTag.dataEffect(expression: String) {
    write("effect", expr(expression))
}

// ---- Events -----------------------------------------------------------------------------------

/**
 * `data-on:event="expression"` with optional modifiers. A camelCase [event] such as
 * `widgetLoaded` is written as `widget-loaded__case.camel`, which is how Datastar listens to
 * it; see [Names](https://streamlord.sobernetics.no/signals/#names).
 */
public fun HTMLTag.dataOn(
    event: String,
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
) {
    val mods = OnModifiers().apply(modifiers)
    val (key, mod) = Casing.key(event, mods.case, Case.KEBAB)
    mods.case = mod
    write("on:" + Casing.withModifiers(event, key, mods.build()), expr(expression))
}

public fun HTMLTag.dataOnClick(
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
): Unit = dataOn("click", expression, modifiers)

public fun HTMLTag.dataOnSubmit(
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
): Unit = dataOn("submit", expression, modifiers)

public fun HTMLTag.dataOnChange(
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
): Unit = dataOn("change", expression, modifiers)

public fun HTMLTag.dataOnInput(
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
): Unit = dataOn("input", expression, modifiers)

public fun HTMLTag.dataOnKeydown(
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
): Unit = dataOn("keydown", expression, modifiers)

/**
 * `data-on:datastar-fetch="expression"`: react to fetch lifecycle events. Inside the expression,
 * `evt.detail.type` is one of [FetchEventType].
 */
public fun HTMLTag.dataOnFetch(
    expression: String,
    modifiers: OnModifiers.() -> Unit = {},
): Unit = dataOn("datastar-fetch", expression, modifiers)

/** The `evt.detail.type` values of the `datastar-fetch` event. */
public object FetchEventType {
    public const val STARTED: String = "started"
    public const val FINISHED: String = "finished"
    public const val ERROR: String = "error"
    public const val RETRYING: String = "retrying"
    public const val RETRIES_FAILED: String = "retries-failed"
}

/** `data-on-signal-patch`, with the optional `data-on-signal-patch-filter` companion. */
public fun HTMLTag.dataOnSignalPatch(
    expression: String,
    filter: SignalFilter? = null,
    modifiers: TimingModifiers.() -> Unit = {},
) {
    write("on-signal-patch${TimingModifiers().apply(modifiers).build()}", expr(expression))
    filter?.let { write("on-signal-patch-filter", it.toJs()) }
}

/** `data-on-interval`. */
public fun HTMLTag.dataOnInterval(
    expression: String,
    modifiers: IntervalModifiers.() -> Unit = {},
) {
    write("on-interval${IntervalModifiers().apply(modifiers).build()}", expr(expression))
}

/** `data-on-intersect`. */
public fun HTMLTag.dataOnIntersect(
    expression: String,
    modifiers: IntersectModifiers.() -> Unit = {},
) {
    write("on-intersect${IntersectModifiers().apply(modifiers).build()}", expr(expression))
}

// ---- Binding and references -------------------------------------------------------------------

/** `data-bind="signal"`: two-way binding between an input and a signal. The value keeps its case, so the name is written as it is. */
public fun HTMLTag.dataBind(
    signal: String,
    modifiers: BindModifiers.() -> Unit = {},
) {
    write("bind${BindModifiers().apply(modifiers).build()}", Casing.signalName(signal))
}

/** `data-ref="name"`: expose the element as a signal. */
public fun HTMLTag.dataRef(name: String) {
    write("ref", Casing.signalName(name))
}

/**
 * `data-indicator="signal"`: a boolean signal that is `true` from when a request started by this same
 * element starts until it finishes. It stays `true` when the response is JavaScript or an invalid
 * form stops the request. Datastar's client counts no other, not even one from an element inside
 * it, so put it on the element whose action fetches.
 */
public fun HTMLTag.dataIndicator(signal: String) {
    write("indicator", Casing.signalName(signal))
}

// ---- Display ----------------------------------------------------------------------------------

public fun HTMLTag.dataText(expression: String) {
    write("text", expr(expression))
}

public fun HTMLTag.dataShow(expression: String) {
    write("show", expr(expression))
}

/** `data-class="{name: expression}"`. The keys are used as written; see [dataSignals]. */
public fun HTMLTag.dataClass(expression: String) {
    write("class", expr(expression))
}

/** `data-class:name="expression"`. A camelCase [name] is written as `is-open__case.camel`, so the class stays `isOpen`; see [Names](https://streamlord.sobernetics.no/signals/#names). */
public fun HTMLTag.dataClass(
    name: String,
    expression: String,
    case: Case? = null,
) {
    val (key, mod) =
        Casing.key(
            name,
            case,
            Case.KEBAB,
            "Write it in one case, or, for a class you cannot rename, use the object form, " +
                "dataClass(\"{'$name': ...}\"), whose keys Datastar uses as written",
        )
    write("class:" + Casing.withModifiers(name, key, caseMod(mod)), expr(expression))
}

/** `data-style="{property: expression}"`. */
public fun HTMLTag.dataStyle(expression: String) {
    write("style", expr(expression))
}

/**
 * `data-style:property="expression"`. A camelCase [property] such as `backgroundColor` is written
 * as `background-color`. A custom property keeps its case in CSS, and Datastar cannot set one
 * with capitals, such as `--brandColor`: the browser lowercases the key, and the object form
 * turns each capital into a hyphen. So it is refused; name the property in lowercase.
 */
public fun HTMLTag.dataStyle(
    property: String,
    expression: String,
) {
    if (property.startsWith("--") && property.any { it.isUpperCase() }) {
        throw InvalidKeyException(
            property,
            "is a custom property with capitals, which Datastar cannot set in either form; name it in lowercase",
        )
    }
    write("style:${AttributeKeys.cssProperty(Casing.validate(property))}", expr(expression))
}

/** `data-attr="{name: expression}"`. */
public fun HTMLTag.dataAttr(expression: String) {
    write("attr", expr(expression))
}

/**
 * `data-attr:name="expression"`, with [name] as HTML has it: `dataAttr("aria-label", ...)`. The
 * browser lowercases an attribute name, so a capital is refused: an attribute that really has
 * capitals, such as SVG's `viewBox`, takes the object form, `dataAttr("{viewBox: ...}")`.
 */
public fun HTMLTag.dataAttr(
    name: String,
    expression: String,
) {
    write("attr:${Casing.attributeKey(name, "dataAttr")}", expr(expression))
}

// ---- Morphing and walker control --------------------------------------------------------------

/** `data-ignore`: Datastar leaves this subtree alone. `self` limits it to the element itself. */
public fun HTMLTag.dataIgnore(self: Boolean = false) {
    write(if (self) "ignore__self" else "ignore", "")
}

/**
 * `data-ignore-morph`: a patch leaves this element and its children as they are, as long as the
 * element in the patch has the attribute too.
 */
public fun HTMLTag.dataIgnoreMorph() {
    write("ignore-morph", "")
}

/** `data-preserve-attr="open class"`: keep these attributes through a morph. */
public fun HTMLTag.dataPreserveAttr(vararg names: String) {
    write("preserve-attr", DatastarAttributes.value(names.joinToString(" ")))
}

/**
 * `data-nonce="..."` on the `<html>` element switches the Datastar client into CSP mode:
 * expressions are compiled through nonce-bearing script elements instead of `eval`.
 */
public fun HTMLTag.dataNonce(nonce: String) {
    write("nonce", CspNonce.checked(nonce))
}

// ---- helpers ----------------------------------------------------------------------------------

private fun caseMod(case: Case?): String = case?.let { "__case.${it.wire}" } ?: ""

private fun signalMods(
    case: Case?,
    ifMissing: Boolean,
): String =
    buildString {
        case?.let { append("__case.").append(it.wire) }
        if (ifMissing) append("__ifmissing")
    }
