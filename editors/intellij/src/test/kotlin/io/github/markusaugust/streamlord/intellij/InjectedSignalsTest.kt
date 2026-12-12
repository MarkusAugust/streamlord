package io.github.markusaugust.streamlord.intellij

import com.intellij.testFramework.LightProjectDescriptor
import io.github.markusaugust.streamlord.intellij.analysis.StreamlordAnalysis
import org.jetbrains.kotlin.psi.KtFile

/**
 * HTML in a Kotlin string is not checked, but its signals are found: in a literal the Kotlin plugin injects HTML into by a
 * mark written in another file too, which the text of this file cannot see (#347).
 */
class InjectedSignalsTest : StreamlordTestCase() {
    // The Kotlin plugin asks of a parameter of Java's whether it is a java.lang.String.
    override fun getProjectDescriptor(): LightProjectDescriptor = StreamlordJdkProject

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "org/intellij/lang/annotations/Language.java",
            "package org.intellij.lang.annotations;\npublic @interface Language { String value(); }\n",
        )
    }

    fun `test a signal is found in a literal handed to a parameter marked as HTML in another file`() {
        myFixture.addFileToProject(
            "o/Layout.kt",
            "package o\nimport org.intellij.lang.annotations.Language\nfun card(@Language(\"HTML\") body: String) = body\n",
        )
        val file =
            myFixture.configureByText(
                "P.kt",
                "import o.card\nval page = card(\"Total <b data-text='\\${'$'}totl'></b>\")\n",
            ) as KtFile
        val analysis = StreamlordAnalysis.getInstance(project)
        assertEquals(listOf("totl"), inBackground { analysis.streamlordSignalReferences(file).map { it.name } })
    }
}
