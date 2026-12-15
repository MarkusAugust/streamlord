package io.github.markusaugust.streamlord.intellij

import io.github.markusaugust.streamlord.intellij.inspections.KotlinInterpolationInspection

/**
 * Whether a value is Streamlord's markup by the type it is declared with, as the inspection judges
 * it. A value that is not markup gets the hint to write it through `interpolate`.
 */
class DeclaredTypeTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "com/acme/Html.kt",
            "package com.acme\n\nclass Html\n\nclass Markup\n\nclass Trusted(val html: String)\n",
        )
        myFixture.enableInspections(KotlinInterpolationInspection())
    }

    /** Whether the inspection asks for `interpolate` around the value `placeholder` in [text]. */
    private fun hinted(
        text: String,
        placeholder: String,
    ): Boolean {
        myFixture.configureByText("Page.kt", text)
        return myFixture.doHighlighting().any { it.text == placeholder && it.inspectionToolId == "KotlinInterpolationInspection" }
    }

    fun `test Streamlord's Html is markup`() {
        assertFalse(
            hinted("package p\n\nimport io.github.markusaugust.streamlord.core.domain.Html\n\nfun f(h: Html) = \"<p>\$h</p>\"\n", "\$h"),
        )
    }

    fun `test Streamlord's Html under another name is markup`() {
        assertFalse(
            hinted(
                "package p\n\nimport io.github.markusaugust.streamlord.core.domain.Html as Page\n\nfun f(h: Page) = \"<p>\$h</p>\"\n",
                "\$h",
            ),
        )
    }

    fun `test Streamlord's Trusted called under another name is markup`() {
        assertFalse(
            hinted(
                "package p\n\nimport io.github.markusaugust.streamlord.core.domain.Trusted as T\n\nfun f(x: String) = \"<p>\${T(x)}</p>\"\n",
                "\${T(x)}",
            ),
        )
    }
}
