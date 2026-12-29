package no.sobernetics.streamlord.html

import kotlinx.html.HTMLTag
import kotlin.reflect.KProperty1

/*
 * Signals named by the Kotlin property the server reads them into.
 *
 * A page names a signal and a handler reads it into a class, and the two must agree. `dataBind("titel")`
 * compiles and binds the field to a signal the server never reads. `dataBind(QuestSignals::title)`
 * does not compile unless the class has the property, and a rename in the IDE renames both.
 *
 * Each function here writes exactly what the same function with the name as a string writes, so the
 * client reads one signal either way. The name is the property's name in Kotlin: a codec that writes
 * the property under another name, by `@SerialName`, `@JsonProperty` or a naming strategy, does not
 * read the signal these write. The check refuses the first two; see
 * [Signals from properties](https://streamlord.sobernetics.no/signals/#signals-from-properties).
 *
 * Where a value goes with the name, its type is the property's: `set(QuestSignals::count, "x")`
 * does not compile. There is one `set` per type a signal can hold as one value, a string, a boolean,
 * a number or an enum, and none for any type, since Kotlin would take `Any` for it and let every
 * value through. For a list, a map or a class of your own, use [setExpr] with the property.
 */

/**
 * The path to a nested signal, made with [then] from properties: `QuestSignals::form then Form::email` is
 * `form.email`. [V] is the type of the last property, so the functions that take a value or need a
 * number or a boolean check it as they do for one property.
 */
public class SignalPath<out V> internal constructor(
    /** The dotted name, `form.email`, as `signal("form.email")` takes it. */
    public val name: String,
) {
    override fun equals(other: Any?): Boolean = other is SignalPath<*> && other.name == name

    override fun hashCode(): Int = name.hashCode()

    override fun toString(): String = "SignalPath($name)"
}

/** `outer.inner`: the signal [inner] inside the signal this property names. A nullable property may lead on. */
public infix fun <T, V> KProperty1<*, T?>.then(inner: KProperty1<T, V>): SignalPath<V> = SignalPath("$name.${inner.name}")

/** The path one level deeper: `QuestSignals::form then Form::address then Address::city` is `form.address.city`. */
public infix fun <T, V> SignalPath<T?>.then(inner: KProperty1<T, V>): SignalPath<V> = SignalPath("$name.${inner.name}")

// ---- Expressions ------------------------------------------------------------------------------

/** `$name` for the signal [property] names: `signal(QuestSignals::title)` is `$title`. */
public fun signal(property: KProperty1<*, *>): String = signal(property.name)

/** `$form.email` for the nested signal [path] names. */
public fun signal(path: SignalPath<*>): String = signal(path.name)

/** `$name = 'value'`, as [set] by name writes it. */
public fun set(
    property: KProperty1<*, String?>,
    value: String,
): String = set(property.name, value)

/** `$name = true`. */
public fun set(
    property: KProperty1<*, Boolean?>,
    value: Boolean,
): String = set(property.name, value)

/** `$name = 3`. */
public fun set(
    property: KProperty1<*, Int?>,
    value: Int,
): String = set(property.name, value)

/** `$name = 3`. */
public fun set(
    property: KProperty1<*, Long?>,
    value: Long,
): String = set(property.name, value)

/** `$name = 2.5`. */
public fun set(
    property: KProperty1<*, Double?>,
    value: Double,
): String = set(property.name, value)

/** `$name = 'NAME'`: an enum by its name, as a codec writes it. */
public fun <E : Enum<E>> set(
    property: KProperty1<*, E?>,
    value: E,
): String = set(property.name, value)

/** `$form.email = 'value'`. */
public fun set(
    path: SignalPath<String?>,
    value: String,
): String = set(path.name, value)

/** `$form.agree = true`. */
public fun set(
    path: SignalPath<Boolean?>,
    value: Boolean,
): String = set(path.name, value)

/** `$form.age = 3`. */
public fun set(
    path: SignalPath<Int?>,
    value: Int,
): String = set(path.name, value)

/** `$form.age = 3`. */
public fun set(
    path: SignalPath<Long?>,
    value: Long,
): String = set(path.name, value)

/** `$form.price = 2.5`. */
public fun set(
    path: SignalPath<Double?>,
    value: Double,
): String = set(path.name, value)

/** `$form.mood = 'NAME'`. */
public fun <E : Enum<E>> set(
    path: SignalPath<E?>,
    value: E,
): String = set(path.name, value)

/** `$name = expression`, with a raw JavaScript expression on the right, for a value of any type. */
public fun setExpr(
    property: KProperty1<*, *>,
    expression: String,
): String = setExpr(property.name, expression)

/** `$form.email = expression`. */
public fun setExpr(
    path: SignalPath<*>,
    expression: String,
): String = setExpr(path.name, expression)

/** `$name++`, for a number. */
public fun increment(property: KProperty1<*, Number?>): String = increment(property.name)

/** `$form.age++`, for a number. */
public fun increment(path: SignalPath<Number?>): String = increment(path.name)

/** `$name--`, for a number. */
public fun decrement(property: KProperty1<*, Number?>): String = decrement(property.name)

/** `$form.age--`, for a number. */
public fun decrement(path: SignalPath<Number?>): String = decrement(path.name)

/** `$name = !$name`, for a boolean. */
public fun toggle(property: KProperty1<*, Boolean?>): String = toggle(property.name)

/** `$form.agree = !$form.agree`, for a boolean. */
public fun toggle(path: SignalPath<Boolean?>): String = toggle(path.name)

/** `!$name`, for a boolean. */
public fun not(property: KProperty1<*, Boolean?>): String = not(property.name)

/** `!$form.agree`, for a boolean. */
public fun not(path: SignalPath<Boolean?>): String = not(path.name)

// ---- Attributes -------------------------------------------------------------------------------

/** `data-signals:name="expression"` for the signal [property] names, as [dataSignals] by name writes it. */
public fun HTMLTag.dataSignals(
    property: KProperty1<*, *>,
    expression: String,
    ifMissing: Boolean = false,
) {
    dataSignals(property.name, expression, ifMissing)
}

/** `data-signals:form.email="expression"` for the nested signal [path] names. */
public fun HTMLTag.dataSignals(
    path: SignalPath<*>,
    expression: String,
    ifMissing: Boolean = false,
) {
    dataSignals(path.name, expression, ifMissing)
}

/** `data-computed:name="expression"` for the signal [property] names. */
public fun HTMLTag.dataComputed(
    property: KProperty1<*, *>,
    expression: String,
) {
    dataComputed(property.name, expression)
}

/** `data-computed:form.total="expression"` for the nested signal [path] names. */
public fun HTMLTag.dataComputed(
    path: SignalPath<*>,
    expression: String,
) {
    dataComputed(path.name, expression)
}

/** `data-bind="name"`: binds the element to the signal [property] names. */
public fun HTMLTag.dataBind(
    property: KProperty1<*, *>,
    modifiers: BindModifiers.() -> Unit = {},
) {
    dataBind(property.name, modifiers)
}

/** `data-bind="form.email"`: binds the element to the nested signal [path] names. */
public fun HTMLTag.dataBind(
    path: SignalPath<*>,
    modifiers: BindModifiers.() -> Unit = {},
) {
    dataBind(path.name, modifiers)
}

/** `data-indicator="name"`, for a boolean: `true` from when a request this element starts begins until it finishes. */
public fun HTMLTag.dataIndicator(property: KProperty1<*, Boolean?>) {
    dataIndicator(property.name)
}

/** `data-indicator="form.sending"`, for a boolean. */
public fun HTMLTag.dataIndicator(path: SignalPath<Boolean?>) {
    dataIndicator(path.name)
}
