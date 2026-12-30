package no.sobernetics.streamlord.analysis

import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.fixtures.fixtureNames
import no.sobernetics.streamlord.fixtures.fixtureText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every quick fix of the shared fixtures, applied and judged again: the finding it is offered for is gone, and it
 * makes no new one, but for a second mistake it brings to light ([REVEALS]). The other suites hold a fix to the text it writes; this one asks whether the text is right.
 */
class FixesHoldTest {
    private val analyzer = Analyzer()
    private val seen = HashSet<String>()
    private val broken = LinkedHashSet<String>()

    private fun check(
        source: String,
        judge: (String) -> List<Issue>,
    ) {
        val before = judge(source)
        for (issue in before) {
            for (fix in issue.fixes) {
                val after = fix.apply(source)
                if (!seen.add("$source\n$after")) continue
                val left = judge(after).map { it.code to it.message }.toMutableList()
                before.filter { it !== issue }.forEach { left.remove(it.code to it.message) }
                left.removeAll { (code, _) -> code in REVEALS[issue.code].orEmpty() }
                // A mark moves the question to where the value is made, and that may have the same mistake.
                if ("@DatastarExpression" in fix.title) left.removeAll { (_, message) -> "runs the expression of " in message }
                if (left.isNotEmpty()) {
                    broken += "${issue.code.id}: ${issue.message}\n  in   $source\n  fix  ${fix.title}\n  makes $after\n" +
                        left.joinToString("\n") { "  says ${it.first.id}: ${it.second}" }
                }
            }
        }
    }

    @Test
    fun `a fix leaves neither the finding it is offered for nor a new one`() {
        for (file in fixtureNames("$FIXTURES/corpus").filter { it.endsWith(".json") }) {
            val corpus = JsonParser.parseObject(fixtureText("$FIXTURES/corpus/$file"))
            for (case in corpus.array("cases")!!.objects()) {
                check(case.string("source")!!) { corpusIssues(analyzer, corpus.string("kind")!!, case, it) }
            }
        }
        for (case in sharedCases("fixes.json")) {
            check(case.string("source")!!) {
                when (case.string("language")) {
                    "expression" -> analyzer.validateExpression(it)
                    "html" -> analyzer.analyzeHtml(it)
                    else -> analyzer.analyzeKotlin(it)
                }
            }
        }
        for (case in sharedCases("judged-values.json")) {
            val call = case.string("kotlin")
            val value = case.string("value")
            if (call != null) {
                check(judgedCall(call)) { analyzer.analyzeKotlin(it) }
            } else if (value != null) {
                check(judgedPage(case.string("attribute")!!, value).first.text) { analyzer.analyzeHtml(it) }
            }
        }
        assertEquals("", broken.joinToString("\n\n"), "${broken.size} fixes")
    }

    private companion object {
        const val FIXTURES = "editors/vscode/test/fixtures"

        /**
         * What a fix may bring to light: a second mistake the source already held, which the first one hid. A misspelt
         * `retyr: 1` is an option whose value is wrong too, and `"$a-b"` is no signal's name until it is one. A pair is
         * added only where the fixture shows the second mistake is the author's and not the fix's.
         */
        val REVEALS =
            mapOf(
                IssueCode.UNKNOWN_ATTRIBUTE to
                    setOf(
                        IssueCode.INDICATOR_WITHOUT_ACTION,
                        IssueCode.COMPUTED_VALUE,
                        IssueCode.UNKNOWN_MODIFIER,
                        IssueCode.PRO_ATTRIBUTE,
                        IssueCode.BARE_NAME,
                    ),
                IssueCode.UNKNOWN_ACTION to setOf(IssueCode.PRO_ACTION),
                // The indicator that came after the effect comes after the init.
                IssueCode.INDICATOR_LOOP to setOf(IssueCode.INDICATOR_ORDER),
                IssueCode.UNKNOWN_OPTION to setOf(IssueCode.OPTION_VALUE, IssueCode.FILTER_PATTERN),
                // The duration is the author's to choose.
                IssueCode.UNKNOWN_MODIFIER to setOf(IssueCode.MODIFIER_ARGS),
                IssueCode.PREFIX_MISMATCH to setOf(IssueCode.EXPRESSION_SYNTAX, IssueCode.REPEATED_ATTRIBUTE),
                IssueCode.KEY_CASE to setOf(IssueCode.SIGNAL_NULL),
                // The hint of how a key with capitals is written on the wire.
                IssueCode.KEY_CASE_WIRE to setOf(IssueCode.KEY_CASE_WIRE),
                IssueCode.SIGNAL_NAME_HYPHEN to setOf(IssueCode.KEY_CASE_WIRE, IssueCode.KEY_REFUSED, IssueCode.SIGNAL_KEBAB),
                IssueCode.KOTLIN_INTERPOLATION to
                    setOf(
                        // The other signals of the string, which the escape leaves.
                        IssueCode.KOTLIN_INTERPOLATION,
                        IssueCode.EXPRESSION_SYNTAX,
                        IssueCode.INDICATOR_WITHOUT_ACTION,
                        IssueCode.SIGNAL_KEBAB,
                        IssueCode.SIGNAL_NAME,
                        IssueCode.SIGNAL_NOT_READ,
                    ),
            )
    }
}
