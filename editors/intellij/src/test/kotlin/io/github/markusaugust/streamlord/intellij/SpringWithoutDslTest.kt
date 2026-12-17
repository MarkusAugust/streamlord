package io.github.markusaugust.streamlord.intellij

import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** A Spring project without streamlord-kotlinx-html: no template writes the DSL's calls into it, which would not compile. */
class SpringWithoutDslTest : BasePlatformTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = CoreSpringProject

    fun `test the endpoint template, which patches with the DSL, is not offered`() {
        assertEquals(emptyList<String>(), streamlordTemplates(myFixture, "Top.kt", "<caret>spr\n"))
        assertEquals(emptyList<String>(), streamlordTemplates(myFixture, "Web.kt", "class Web {\n    <caret>spr\n}\n"))
    }
}
