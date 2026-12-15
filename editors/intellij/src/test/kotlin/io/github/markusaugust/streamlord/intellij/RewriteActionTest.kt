package io.github.markusaugust.streamlord.intellij

import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection

private const val Q = "\"\"\""
private const val IMPORTS =
    "import io.github.markusaugust.streamlord.core.domain.Trusted\n" +
        "import io.github.markusaugust.streamlord.core.domain.interpolate\n\n" +
        "class LayoutContext(val pageId: String, val sectionId: String, val streamId: String)\n\n"
private const val SIGNATURE = "fun pageHtml(k: LayoutContext, pageStyle: String? = null, mainHtml: String): String =\n    "

/** The literal of the case that found the defects, with each value written as given. */
private fun widget(
    root: String,
    css: String,
    content: String,
    body: String,
    events: String,
): String =
    "$Q\n    <div id=\"$root\" data-theme=\"light\" data-ui-boundary=\"\">\n        <style>$css</style>\n" +
        "        <div id=\"$content\">\n            $body\n        </div>\n        <div id=\"$events\" hidden></div>\n    </div>\n    $Q.trimIndent()"

private const val CSS = "\${pageStyle.orEmpty()}"

/** The widget with each value marked where it stands but the CSS, which interpolate would refuse marked and which stays as it was. */
private val MARKED = widget("\${+k.pageId}", CSS, "\${+k.sectionId}", "\${+mainHtml}", "\${+k.streamId}")

/**
 * The rewrite to `interpolate` as the author reaches it: from the caret in each value of a literal
 * with a trim call and a value in a style, which it leaves as it was, and as a context action anywhere
 * in an HTML string whose values interpolate keeps, where no warning stands.
 */
class RewriteActionTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(KotlinInterpolationInspection())
    }

    fun `test no rewrite is offered where no value of the string is escaped`() {
        myFixture.configureByText("Total.kt", "fun total(count: Int): String = \"<p>to<caret>tal \$count</p>\"")
        assertEmpty(myFixture.availableIntentions.filter { it.text.startsWith("Mark the values with + in interpolate { }") })
    }
}
