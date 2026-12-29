package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.InternalStreamlordApi

/** IntelliJ's six inspections: each code of the analysis belongs to one, which `@Suppress` names it by, in every editor and in a build. */
@InternalStreamlordApi
public enum class Topic(
    public val inspection: String,
) {
    INTERPOLATION("KotlinInterpolationInspection"),
    EXPRESSION("DatastarExpressionInspection"),
    ATTRIBUTE("DatastarAttributeInspection"),
    UNKNOWN_SIGNAL("UnknownSignalInspection"),
    KEY_CASE("DatastarKeyCaseInspection"),
    MARKUP("StreamlordMarkupInspection"),
}

/** The inspection that shows [code]. Without an `else`, so a code the analysis gains stops the build until it is placed. */
@InternalStreamlordApi
public fun topicOf(code: IssueCode): Topic =
    when (code) {
        IssueCode.KOTLIN_INTERPOLATION,
        IssueCode.UNSAFE_INTERPOLATION,
        IssueCode.VALUE_AS_EXPRESSION,
        -> Topic.INTERPOLATION

        IssueCode.EXPRESSION_SYNTAX,
        IssueCode.EMPTY_EXPRESSION,
        IssueCode.ONE_VALUE,
        IssueCode.UNKNOWN_ACTION,
        IssueCode.ACTION_SPACE,
        IssueCode.PRO_ACTION,
        IssueCode.SIGNAL_KEBAB,
        IssueCode.LITERAL_REWRITTEN,
        IssueCode.SIGNAL_NOT_READ,
        IssueCode.STATEMENT_SPLIT,
        IssueCode.SCOPE_NAME,
        IssueCode.BARE_NAME,
        IssueCode.UNKNOWN_OPTION,
        IssueCode.OPTION_VALUE,
        IssueCode.ACTION_ARITY,
        IssueCode.ACTION_ARGUMENT,
        IssueCode.FETCH_EVENT_TYPE,
        -> Topic.EXPRESSION

        IssueCode.UNKNOWN_ATTRIBUTE,
        IssueCode.UNKNOWN_MODIFIER,
        IssueCode.MODIFIER_ARGS,
        IssueCode.MISSING_KEY,
        IssueCode.UNEXPECTED_KEY,
        IssueCode.WRONG_ELEMENT,
        IssueCode.SIGNAL_NAME_EXPECTED,
        IssueCode.UNEXPECTED_VALUE,
        IssueCode.MISSING_VALUE,
        IssueCode.KEY_AND_VALUE,
        IssueCode.MISSING_KEY_OR_VALUE,
        IssueCode.PRO_ATTRIBUTE,
        IssueCode.PREFIX_MISMATCH,
        IssueCode.INDICATOR_WITHOUT_ACTION,
        IssueCode.INDICATOR_ORDER,
        IssueCode.INDICATOR_LOOP,
        IssueCode.INDICATOR_SHARED,
        IssueCode.INDICATOR_INVALID_FORM,
        IssueCode.SHOW_WITH_HIDDEN,
        IssueCode.REPEATED_ATTRIBUTE,
        IssueCode.SIGNAL_NAME,
        IssueCode.COMPUTED_VALUE,
        IssueCode.OBJECT_EXPECTED,
        IssueCode.UNKNOWN_EVENT,
        IssueCode.FILTER_PATTERN,
        IssueCode.SIGNAL_NULL,
        IssueCode.MISSING_NONCE,
        IssueCode.INVALID_NONCE,
        IssueCode.UNNEEDED_UNSAFE_EVAL,
        -> Topic.ATTRIBUTE

        IssueCode.UNKNOWN_SIGNAL,
        IssueCode.SIGNAL_NEVER_DECLARED,
        IssueCode.SIGNAL_PROPERTY_RENAMED,
        -> Topic.UNKNOWN_SIGNAL

        IssueCode.KEY_CASE,
        IssueCode.KEY_CASE_WIRE,
        IssueCode.SIGNAL_NAME_HYPHEN,
        IssueCode.ATTRIBUTE_NAME_CASE,
        IssueCode.KEY_REFUSED,
        -> Topic.KEY_CASE

        IssueCode.MODE_NEEDS_SELECTOR,
        IssueCode.SELECTOR_WITHOUT_TRANSITION,
        IssueCode.BLANK_SELECTOR,
        IssueCode.SELECTOR_NEWLINE,
        IssueCode.SELECTOR_ELEMENT,
        IssueCode.SCRIPT_CLOSE,
        IssueCode.EVENT_REFUSED,
        IssueCode.STRAY_TEMPLATE_END,
        -> Topic.MARKUP
    }

/**
 * Of [issues], those no `@Suppress` in this Kotlin file silences: one silences each issue in what it stands on, by the name of
 * the inspection IntelliJ shows the issue with. Where it stands, [Source.suppressed] says, and where the host cannot say, the
 * text as far as Kotlin's grammar proves it from the text. In markup, those no `<!--suppress ... -->` silences, as IntelliJ
 * reads one ([markupUnsuppressed]).
 */
internal fun Source.unsuppressed(issues: List<Issue>): List<Issue> {
    if (language == SourceLanguage.HTML) return markupUnsuppressed(this, issues)
    if (language != SourceLanguage.KOTLIN || "Suppress" !in text) return issues
    val suppressions by lazy(LazyThreadSafetyMode.NONE) { suppressions(text) }
    return issues.filterNot { issue ->
        val inspection = topicOf(issue.code).inspection
        suppressed(issue.start, inspection)
            ?: suppressions.any { s -> issue.start in s.start until s.end && s.names.any { it.equals(inspection, ignoreCase = true) } }
    }
}
