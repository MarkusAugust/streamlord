package io.github.markusaugust.streamlord.semantics

import io.github.markusaugust.streamlord.analysis.IssueCode

/** IntelliJ's six inspections: each code of the analysis belongs to one, which `@Suppress` names it by, in the IDE and in a build. */
internal enum class Topic(
    val inspection: String,
) {
    INTERPOLATION("KotlinInterpolationInspection"),
    EXPRESSION("DatastarExpressionInspection"),
    ATTRIBUTE("DatastarAttributeInspection"),
    UNKNOWN_SIGNAL("UnknownSignalInspection"),
    KEY_CASE("DatastarKeyCaseInspection"),
    MARKUP("StreamlordMarkupInspection"),
}

/** The inspection that shows [code]. Without an `else`, so a code the analysis gains stops the build until it is placed. */
internal fun topicOf(code: IssueCode): Topic =
    when (code) {
        IssueCode.KOTLIN_INTERPOLATION,
        IssueCode.UNESCAPED_INTERPOLATION,
        IssueCode.UNSAFE_INTERPOLATION,
        IssueCode.INTERPOLATE_TEMPLATE,
        IssueCode.INTERPOLATE_PLACEHOLDERS,
        IssueCode.TRUSTED_OUTSIDE_TEXT,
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
        IssueCode.INDICATOR_SHARED,
        IssueCode.INDICATOR_INVALID_FORM,
        IssueCode.SHOW_WITH_HIDDEN,
        IssueCode.REPEATED_ATTRIBUTE,
        IssueCode.SIGNAL_NAME,
        IssueCode.COMPUTED_VALUE,
        IssueCode.FILTER_PATTERN,
        IssueCode.SIGNAL_NULL,
        IssueCode.MISSING_NONCE,
        IssueCode.INVALID_NONCE,
        IssueCode.UNNEEDED_UNSAFE_EVAL,
        -> Topic.ATTRIBUTE

        IssueCode.UNKNOWN_SIGNAL,
        IssueCode.SIGNAL_NEVER_DECLARED,
        -> Topic.UNKNOWN_SIGNAL

        IssueCode.KEY_CASE,
        IssueCode.KEY_CASE_WIRE,
        IssueCode.SIGNAL_NAME_HYPHEN,
        IssueCode.ATTRIBUTE_NAME_CASE,
        IssueCode.KEY_REFUSED,
        -> Topic.KEY_CASE

        IssueCode.MISSING_ID,
        IssueCode.MODE_NEEDS_SELECTOR,
        IssueCode.SELECTOR_WITHOUT_TRANSITION,
        IssueCode.UNCLOSED,
        IssueCode.STRAY_CLOSE,
        IssueCode.TOP_LEVEL_TEXT,
        IssueCode.BLANK_SELECTOR,
        IssueCode.SELECTOR_NEWLINE,
        IssueCode.SCRIPT_CLOSE,
        IssueCode.EVENT_REFUSED,
        -> Topic.MARKUP
    }
