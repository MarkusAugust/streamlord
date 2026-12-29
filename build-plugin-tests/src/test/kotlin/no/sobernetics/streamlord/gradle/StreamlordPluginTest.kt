package no.sobernetics.streamlord.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** The plugin as a project applies it: what the build says and does. */
class StreamlordPluginTest {
    private val project = createTempDirectory("gradle-plugin").toFile().canonicalFile

    // A signal read with a hyphen: a warning, which fails no build.
    private val page = "fun kotlinx.html.HTMLTag.page() { attributes[\"data-text\"] = \"\\${'$'}my-name\" }\n"

    private fun write(
        path: String,
        text: String,
    ) = project.resolve(path).apply { parentFile.mkdirs() }.writeText(text)

    private fun quoted(property: String) =
        System.getProperty(property).split(File.pathSeparator).joinToString {
            "\"${File(it).invariantSeparatorsPath}\""
        }

    private fun build(
        more: String = "",
        applied: Boolean = true,
        kotlin: String = System.getProperty("kotlin.new"),
        plugins: String = "id(\"org.jetbrains.kotlin.jvm\") version \"$kotlin\"",
        program: String = "streamlord { program.setFrom(files(${quoted("program")})) }",
    ) = write(
        "build.gradle.kts",
        """
        plugins {
            $plugins
            ${if (applied) "id(\"no.sobernetics.streamlord\")" else ""}
        }
        repositories { mavenCentral() }
        dependencies { implementation(files(${quoted("libraries")})) }
        ${if (applied) program else ""}
        $more
        """.trimIndent(),
    )

    private fun runner(vararg arguments: String): GradleRunner =
        GradleRunner
            .create()
            .withProjectDir(project)
            .withPluginClasspath(listOf(File(System.getProperty("plugin"))))
            .withArguments(listOf(*arguments, "--configuration-cache", "--stacktrace"))

    private fun BuildResult.outcome() = task(":streamlordCheck")?.outcome

    @BeforeTest
    fun settings() {
        write("settings.gradle.kts", "rootProject.name = \"shop\"\n")
        write("gradle.properties", "org.gradle.jvmargs=-Xmx768m\n")
    }

    @AfterTest
    fun clean() {
        project.deleteRecursively()
    }

    @Test
    fun `check fails with what is found, by file and line, and passes where it is put right`() {
        build()
        write("src/main/kotlin/Page.kt", page + "fun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n")
        val failed = runner("check").buildAndFail()
        assertEquals(TaskOutcome.FAILED, failed.outcome())
        assertContains(failed.output, Regex("""(?m)^src/main/kotlin/Page\.kt:2:\d+: error: .*\[expression-syntax]$"""))
        assertContains(failed.output, "Streamlord found mistakes in the markup.")

        write("src/main/kotlin/Page.kt", page)
        assertEquals(TaskOutcome.SUCCESS, runner("check").build().outcome())
        val again = runner("check").build()
        assertEquals(TaskOutcome.UP_TO_DATE, again.outcome())
        assertContains(again.output, "Reusing configuration cache.")
        assertContains(project.resolve("build/reports/streamlord/main.txt").readText(), "[signal-kebab]")
    }

    @Test
    fun `every finding is in the JSON report, and --fix makes the one right fix and is never taken from the cache`() {
        build()
        val space = "fun kotlinx.html.HTMLTag.go() { attributes[\"data-on:click\"] = \"@get ('/rides')\" }\n"
        write("src/main/kotlin/Page.kt", page + space)
        val failed = runner("check").buildAndFail()
        assertContains(failed.output, "[action-space]")
        assertContains(failed.output, "as JSON in ")
        val json = project.resolve("build/reports/streamlord/main.jsonl").readLines()
        assertEquals(2, json.size, json.joinToString("\n"))
        assertContains(json[0], "\"code\":\"signal-kebab\"")
        assertContains(json[1], "\"code\":\"action-space\"")
        assertContains(json[1], "\"certain\":true")

        val fixed = runner("streamlordCheck", "--fix").build()
        assertEquals(TaskOutcome.SUCCESS, fixed.outcome(), fixed.output)
        assertContains(fixed.output, Regex("""(?m)^src/main/kotlin/Page\.kt:2:\d+: fixed: Remove the space \[action-space]$"""))
        assertEquals(page + space.replace("@get (", "@get("), project.resolve("src/main/kotlin/Page.kt").readText())
        // The same inputs with --fix again run, since a run that fixes is never the answer to them.
        write("src/main/kotlin/Page.kt", page + space)
        assertEquals(TaskOutcome.SUCCESS, runner("streamlordCheck", "--fix").build().outcome())
        assertEquals(page + space.replace("@get (", "@get("), project.resolve("src/main/kotlin/Page.kt").readText())
    }

    @Test
    fun `streamlordExplain prints a code's entry, and needs a code that is one`() {
        build()
        val ran = runner("-q", "streamlordExplain", "--code", "action-space").build()
        assertContains(ran.output, "https://streamlord.sobernetics.no/messages/#action-space")
        assertContains(ran.output, "<!-- wrong -->")
        val none = runner("streamlordExplain", "--code", "no-such-code").buildAndFail()
        assertContains(none.output, "no-such-code is no code of the check")
    }

    @Test
    fun `nothing of the plugin is on the project's class paths`() {
        val print =
            "val paths = mapOf(\"compile\" to configurations.compileClasspath, \"runtime\" to configurations.runtimeClasspath, " +
                "\"test\" to configurations.testRuntimeClasspath).mapValues { files(it.value) }\n" +
                "tasks.register(\"paths\") { val all = paths; doLast { all.forEach { (n, p) -> p.forEach { println(\"path ${'$'}n ${'$'}{it.name}\") } } } }"

        fun paths(applied: Boolean): List<String> {
            build(print, applied)
            val found =
                runner("paths")
                    .build()
                    .output
                    .lines()
                    .filter { it.startsWith("path ") }
            assertContains(found.joinToString(), "streamlord-core")
            return found
        }
        assertEquals(paths(applied = false), paths(applied = true))
    }

    @Test
    fun `generated and Java code is known and not judged, and a file the build leaves out is not read`() {
        build(
            """
            val generate = tasks.register("generate") {
                val out = layout.buildDirectory.dir("generated/pages")
                outputs.dir(out)
                doLast {
                    out.get().file("Made.kt").asFile.writeText("package made\nfun count() = 3\nfun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n")
                }
            }
            kotlin.sourceSets.main { kotlin.srcDir(generate); kotlin.exclude("**/Draft.kt") }
            """.trimIndent(),
        )
        write("src/main/java/shop/Row.java", "package shop; public class Row { public int size() { return 1; } }\n")
        write("src/main/kotlin/Draft.kt", "fun kotlinx.html.HTMLTag.draft() { attributes[\"data-text\"] = \"1 +\" }\n")
        write(
            "src/main/kotlin/Page.kt",
            "import made.count\nimport shop.Row\n" +
                "fun kotlinx.html.HTMLTag.page(r: Row) { attributes[\"data-on:click\"] = \"go(${'$'}{count()}, ${'$'}{r.size()})\" }\n",
        )
        val ran = runner("check").build()
        assertEquals(TaskOutcome.SUCCESS, ran.outcome(), ran.output)
        assertEquals("", project.resolve("build/reports/streamlord/main.txt").readText())
    }

    @Test
    fun `what kapt generates is known and not judged`() {
        build(
            "dependencies { implementation(\"com.google.dagger:dagger:2.60.1\") }\n" +
                "dependencies { add(\"kapt\", \"com.google.dagger:dagger-compiler:2.60.1\") }\n" +
                // Dagger, 2.60.1 and 2.61 alike, reads the metadata of Kotlin 2.4 at most.
                "kotlin { compilerOptions { languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4) } }",
            plugins =
                System.getProperty("kotlin.new").let {
                    "id(\"org.jetbrains.kotlin.jvm\") version \"$it\"\nid(\"org.jetbrains.kotlin.kapt\") version \"$it\""
                },
        )
        write(
            "src/main/kotlin/shop/Shop.kt",
            "package shop\nimport dagger.Component\nimport dagger.Module\nimport dagger.Provides\n" +
                "@Module class Names { @Provides fun name(): String = \"x\" }\n@Component(modules = [Names::class]) interface Shop { fun name(): String }\n",
        )
        write(
            "src/main/kotlin/page/Page.kt",
            "package page\nimport shop.DaggerShop\n" +
                "fun kotlinx.html.HTMLTag.page() { attributes[\"data-on:click\"] = \"go('${'$'}{DaggerShop.create().name()}')\" }\n",
        )
        val failed = runner("check").buildAndFail()
        assertContains(failed.output, Regex("""page/Page\.kt:3:\d+: warning: .*\[unsafe-interpolation]"""))
        assertContains(failed.output, "1 finding")
    }

    @Test
    fun `everything below the main source set is checked, whatever the folder is named`() {
        for (path in listOf("resources/templates/page.html", "webapp/page.html", "jte/page.html")) {
            build()
            write("src/main/$path", "<b data-text='1 +'></b>\n")
            assertContains(runner("check").buildAndFail().output, "src/main/$path:1:")
            project.resolve("src").deleteRecursively()
        }
    }

    @Test
    fun `what is generated into a build folder that was moved, and generated resources, are not judged`() {
        build(
            """
            layout.buildDirectory = file("out")
            fun generated(name: String, file: String, text: String) = tasks.register(name) {
                val out = layout.buildDirectory.dir("made/${'$'}name")
                outputs.dir(out)
                doLast { out.get().file(file).asFile.writeText(text) }
            }
            kotlin.sourceSets.main { kotlin.srcDir(generated("pages", "Made.kt", "fun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n")) }
            sourceSets.main { resources.srcDir(generated("web", "index.html", "<b data-text='1 +'></b>\n")) }
            """.trimIndent(),
        )
        write("src/main/kotlin/Page.kt", page)
        assertEquals(TaskOutcome.SUCCESS, runner("check").build().outcome())
    }

    @Test
    fun `a folder of resources among the code, and a resource the build leaves out, are no trouble`() {
        build("sourceSets.main { resources.srcDir(\"src/main/kotlin/res\"); resources.exclude(\"**/draft.html\") }")
        write("src/main/kotlin/Page.kt", page)
        write("src/main/kotlin/res/page.html", "<b data-text='1'></b>\n")
        write("src/main/resources/draft.html", "<b data-text='1 +'></b>\n")
        val ran = runner("check").build()
        assertEquals(TaskOutcome.SUCCESS, ran.outcome(), ran.output)
    }

    @Test
    fun `a source folder of the build's own choosing is code, whatever the packages in it are named`() {
        build("kotlin.sourceSets.main { kotlin.setSrcDirs(listOf(\"src\")) }\nsourceSets.main { resources.setSrcDirs(listOf(\"pages\")) }")
        write("src/shop/build/Page.kt", "package shop.build\n\nfun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n")
        write("src/shop/resources/Other.kt", "package shop.resources\n\nval x = 1\n")
        write("pages/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val output = runner("check").buildAndFail().output
        assertContains(output, "src/shop/build/Page.kt:3:")
        assertContains(output, "1 finding")
        assertContains(output, "Streamlord found mistakes in the markup.")
    }

    @Test
    fun `a folder that holds the code and the resources is read by the names in it`() {
        val layouts =
            mapOf(
                "src" to "kotlin.setSrcDirs(listOf(\"src\")) }\nsourceSets.main { resources.setSrcDirs(listOf(\"src/resources\"))",
                "src/main/x" to
                    "kotlin.setSrcDirs(listOf(\"src/main/x/kotlin\")) }\nsourceSets.main { resources.setSrcDirs(listOf(\"src/main/x/resources\"))",
            )
        for ((folder, layout) in layouts) {
            build("kotlin.sourceSets.main { $layout }")
            write("$folder/kotlin/Page.kt", page)
            write("$folder/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
            val ran = runner("check").build()
            assertEquals(TaskOutcome.SUCCESS, ran.outcome(), ran.output)
            project.resolve("src").deleteRecursively()
        }
    }

    private fun link(
        path: String,
        to: String,
    ) {
        val link = project.resolve(path).apply { parentFile.mkdirs() }
        Files.createSymbolicLink(link.toPath(), link.parentFile.toPath().relativize(project.resolve(to).toPath()))
    }

    @Test
    fun `a second name of a file that is left out leaves the file itself in`() {
        build("sourceSets.main { resources.exclude(\"**/*.kt\", \"p.html\") }")
        write(
            "src/main/kotlin/samples/Page.kt",
            "package samples\nfun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n",
        )
        write("src/main/webapp/p.html", "<b data-text='2 +'></b>\n")
        link("src/main/docs/code", "src/main/kotlin")
        link("src/main/resources/samples", "src/main/kotlin/samples")
        link("src/main/resources/p.html", "src/main/webapp/p.html")
        val output = runner("check").buildAndFail().output
        assertContains(output, "src/main/kotlin/samples/Page.kt:2:")
        assertContains(output, "src/main/webapp/p.html:1:")
        assertContains(output, "2 findings")
    }

    @Test
    fun `a Kotlin file among the resources is no part of the code`() {
        build()
        write(
            "src/main/kotlin/Page.kt",
            "fun show(q: Any) = q.toString()\nfun kotlinx.html.HTMLTag.page(q: String) { attributes[\"data-on:click\"] = \"go('${'$'}{show(q)}')\" }\n",
        )
        write("src/main/resources/samples/Show.kt", "import com.acme.Missing\nfun show(q: String) = q.length\n")
        assertContains(runner("check").buildAndFail().output, "src/main/kotlin/Page.kt:2:")
    }

    @Test
    fun `a script is no code of the module, wherever it lies`() {
        build()
        write("src/main/kotlin/Page.kt", page)
        for (path in listOf(
            "src/main/kotlin/seed.kts",
            "src/main/resources/scripts/seed.kts",
            "src/main/scripts/seed.main.kts",
        )) {
            write(path, "println(1)\n")
        }
        assertEquals(TaskOutcome.SUCCESS, runner("streamlordCheck", "-x", "compileKotlin").build().outcome())
    }

    @Test
    fun `beside a file only the compilation is told of nothing else is read`() {
        build("tasks.compileKotlin { source(\"extra\") }")
        write("extra/Page.kt", "fun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n")
        write("extra/views/page.html", "<b data-text='1 +'></b>\n")
        val output = runner("check").buildAndFail().output
        assertContains(output, "extra/Page.kt:1:")
        assertContains(output, "1 finding")
    }

    @Test
    fun `pages another task writes into the main folder are there when they are checked`() {
        build(
            """
            val bundle = tasks.register("bundle") {
                val out = layout.projectDirectory.dir("src/main/resources/static")
                outputs.dir(out)
                doLast { out.file("index.html").asFile.writeText("<b data-text='1 +'></b>\n") }
            }
            tasks.processResources { dependsOn(bundle) }
            """.trimIndent(),
        )
        assertContains(runner("check").buildAndFail().output, "src/main/resources/static/index.html:1:")
    }

    @Test
    fun `a report from the build cache names the files of its own module`() {
        write(
            "settings.gradle.kts",
            "rootProject.name = \"shop\"\ninclude(\"a\", \"b\")\nbuildCache { local { directory = file(\"cache\") } }\n",
        )
        build()
        val module = project.resolve("build.gradle.kts").readText()
        write("build.gradle.kts", "")
        for (name in listOf("a", "b")) {
            write("$name/build.gradle.kts", module)
            write("$name/src/main/kotlin/Page.kt", page)
        }
        runner("a:check", "--build-cache").build()
        runner("b:check", "--build-cache").build()
        for (name in listOf(
            "a",
            "b",
        )) {
            assertContains(
                project.resolve("$name/build/reports/streamlord/main.txt").readText(),
                Regex("^$name/src/main/kotlin/Page.kt:1:"),
            )
        }
    }

    @Test
    fun `a project without Kotlin for the JVM is told that nothing would be checked`() {
        build(plugins = "java")
        assertContains(
            runner("check").buildAndFail().output,
            "Streamlord checks Kotlin/JVM projects, and root project 'shop' has no org.jetbrains.kotlin.jvm",
        )
    }

    @Test
    fun `a check that ran out of memory is no finding`() = couldNotRun("16m")

    @Test
    fun `a Java that did not start is no finding`() = couldNotRun("512 mb")

    // Each heap in a project of its own. Run one after the other in one project, the second once reported the first's
    // heap and "Reusing configuration cache"; seen once, not reproduced. Its own project has no cache to reuse (#498).
    private fun couldNotRun(heap: String) {
        build("streamlord { maxHeapSize = \"$heap\" }")
        write("src/main/kotlin/Page.kt", page)
        val output = runner("check").buildAndFail().output
        assertContains(output, "Streamlord could not check all of the code.")
        assertContains(output, "maxHeapSize in streamlord { }, which is $heap")
    }

    @Test
    fun `the program is the published one of the plugin's version unless the project says otherwise`() {
        build(program = "repositories { maven(\"${File(System.getProperty("repository")).toURI()}\") }")
        write("src/main/kotlin/Page.kt", "fun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n")
        assertContains(runner("check").buildAndFail().output, "src/main/kotlin/Page.kt:1:")
    }

    @Test
    fun `a project with nothing to check passes`() {
        build()
        assertEquals(TaskOutcome.SUCCESS, runner("check").build().outcome())
    }

    @Test
    fun `it runs on the oldest Gradle it is said to`() {
        build(kotlin = System.getProperty("kotlin.old"))
        write("src/main/kotlin/Page.kt", page)
        assertEquals(TaskOutcome.SUCCESS, runner("check").withGradleVersion(System.getProperty("gradle.oldest")).build().outcome())
    }
}
