package no.sobernetics.streamlord.html

/**
 * The String is a Datastar expression, code the browser runs: what a function returns, what a property holds, or what a
 * parameter is given. A component library marks its own helpers with it:
 *
 * ```kotlin
 * @DatastarExpression
 * fun load(): String = statements(set("page", 1), get("/heroes"))
 *
 * fun FlowContent.runOnce(@DatastarExpression expression: String) {
 *     div { dataInit(expression) }
 * }
 * ```
 *
 * The editors and the check in the build then take `dataOnClick(load())` as it stands. What a marked function returns, and
 * what a marked parameter is given, they judge as they judge an argument of `dataOnClick`: a value from outside in it is
 * still told of. The annotation changes nothing as the page is built.
 *
 * On a property of the constructor, write `class Table(@param:DatastarExpression val busy: String)`: what the constructor is given
 * is judged, and the property is an expression.
 *
 * Mark an expression, `signal("loading")`, and not the name of a signal, `"loading"`, nor a function that writes HTML.
 */
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.VALUE_PARAMETER,
)
public annotation class DatastarExpression
