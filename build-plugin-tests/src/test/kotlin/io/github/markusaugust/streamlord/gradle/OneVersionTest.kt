package io.github.markusaugust.streamlord.gradle

import org.gradle.testkit.runner.GradleRunner
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains

/** A project that names Streamlord's libraries of two releases gets every one of them at the newer. */
class OneVersionTest {
    private val project = createTempDirectory("one-version").toFile().canonicalFile

    @AfterTest
    fun clean() {
        project.deleteRecursively()
    }

    // 0.25.0 was published under the old group only, so here it stands for any older release: the
    // platform raises it before anything of it is fetched.
    @Test
    fun `a library of an older release is raised to the release of a newer one`() {
        val own = System.getProperty("own.version")
        val repository = File(System.getProperty("repository")).invariantSeparatorsPath
        project.resolve("settings.gradle.kts").writeText("rootProject.name = \"shop\"\n")
        project.resolve("build.gradle.kts").writeText(
            """
            plugins { `java-library` }
            repositories {
                maven { url = uri("$repository") }
                mavenCentral()
            }
            dependencies {
                implementation("no.sobernetics.streamlord:streamlord-kotlinx-html:$own")
                implementation("no.sobernetics.streamlord:streamlord-ktor:0.25.0")
            }
            """.trimIndent(),
        )
        val insight =
            GradleRunner
                .create()
                .withProjectDir(project)
                .withArguments("dependencyInsight", "--dependency", "streamlord-ktor", "--configuration", "runtimeClasspath")
                .build()
                .output
        assertContains(insight, "no.sobernetics.streamlord:streamlord-ktor:0.25.0 -> $own")
    }
}
