package no.sobernetics.streamlord.maven

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** The check's jar as the Maven plugin it is, in a Spring Boot project: what Maven says and how it ends. */
class MavenPluginTest {
    private val project = createTempDirectory("maven-plugin").toFile().canonicalFile

    // A signal read with a hyphen: a warning, which fails no build.
    private val page = "package page\n\nfun kotlinx.html.HTMLTag.page() { attributes[\"data-text\"] = \"\\${'$'}my-name\" }\n"
    private val wrong = "package page\n\nfun kotlinx.html.HTMLTag.wrong() { attributes[\"data-text\"] = \"1 +\" }\n"

    private class Ran(
        val exit: Int,
        val output: String,
    )

    private fun write(
        path: String,
        text: String,
    ) = project.resolve(path).apply { parentFile.mkdirs() }.writeText(text)

    private fun pom(
        configuration: String = "",
        kotlin: String = "",
        more: String = "",
        build: String = "<sourceDirectory>src/main/kotlin</sourceDirectory>",
    ) = write(
        "pom.xml",
        """
        <project xmlns="http://maven.apache.org/POM/4.0.0">
          <modelVersion>4.0.0</modelVersion>
          <parent>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-parent</artifactId>
            <version>3.5.9</version>
            <relativePath/>
          </parent>
          <groupId>shop</groupId>
          <artifactId>shop</artifactId>
          <version>1</version>
          <properties>
            <java.version>17</java.version>
            <kotlin.version>${System.getProperty("kotlin.old")}</kotlin.version>
          </properties>
          <repositories><repository><id>tested</id><url>${File(System.getProperty("repository")).toURI()}</url></repository></repositories>
          <pluginRepositories>
            <pluginRepository><id>tested</id><url>${File(System.getProperty("repository")).toURI()}</url></pluginRepository>
          </pluginRepositories>
          <dependencies>
            <dependency>
              <groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-stdlib</artifactId>
            </dependency>
            <dependency>
              <groupId>no.sobernetics.streamlord</groupId><artifactId>streamlord-core</artifactId>
              <version>${System.getProperty("own.version")}</version>
            </dependency>
            <dependency>
              <groupId>no.sobernetics.streamlord</groupId><artifactId>streamlord-kotlinx-html</artifactId>
              <version>${System.getProperty("own.version")}</version>
            </dependency>
          </dependencies>
          <build>
            $build
            <plugins>
              <plugin>
                <groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-maven-plugin</artifactId>
                <executions>
                  <execution><id>compile</id><phase>process-sources</phase><goals><goal>compile</goal></goals>$kotlin</execution>
                </executions>
              </plugin>
              <plugin>
                <groupId>no.sobernetics.streamlord</groupId><artifactId>streamlord-check</artifactId>
                <version>${System.getProperty("own.version")}</version>
                <configuration>$configuration</configuration>
                <executions><execution><goals><goal>check</goal></goals></execution></executions>
              </plugin>
              $more
            </plugins>
          </build>
        </project>
        """.trimIndent(),
    )

    private val mavens = System.getProperty("mavens").split(File.pathSeparator)

    private fun maven(
        vararg arguments: String,
        home: String = mavens.first(),
    ): Ran {
        val script = File(home, "bin/mvn").apply { setExecutable(true) }
        val command =
            listOf(
                script.path,
                "-B",
                "-e",
                "-s",
                project.resolve("settings.xml").path,
                "-Dmaven.repo.local=${System.getProperty("maven.repository")}",
                "-Dstyle.color=never",
            )
        // Not the settings of whoever runs the tests.
        write("settings.xml", "<settings/>")
        val process =
            ProcessBuilder(command + arguments)
                .directory(project)
                .redirectErrorStream(true)
                .apply { environment()["JAVA_HOME"] = System.getProperty("java.home") }
                .start()
        val output = process.inputReader().readText()
        return Ran(process.waitFor(), output)
    }

    @AfterTest
    fun clean() {
        project.deleteRecursively()
    }

    @Test
    fun `verify fails with what is found, by file and line, in Maven 3 and 4`() {
        pom()
        write("src/main/kotlin/page/Page.kt", wrong)
        for (home in mavens) {
            val failed = maven("verify", home = home)
            assertEquals(1, failed.exit, failed.output)
            assertContains(failed.output, Regex("""(?m)^\[ERROR] src/main/kotlin/page/Page\.kt:3:\d+: error: .*\[expression-syntax]$"""))
            assertContains(failed.output, "Streamlord found mistakes in the markup.")
        }
    }

    @Test
    fun `a value is judged by its type, and skip leaves the check out`() {
        write("src/main/kotlin/page/Page.kt", page)
        write("src/main/kotlin/shop/Rows.kt", "package shop\n\nfun size() = 3\n")
        write(
            "src/main/kotlin/page/Size.kt",
            "package page\n\nimport shop.size\n\nfun kotlinx.html.HTMLTag.rows() { attributes[\"data-on:click\"] = \"go(${'$'}{size()})\" }\n",
        )
        pom()
        val ran = maven("verify")
        assertEquals(0, ran.exit, ran.output)
        val report = project.resolve("target/streamlord/main.txt").readLines()
        assertEquals(listOf("src/main/kotlin/page/Page.kt:3"), report.map { it.substringBeforeLast(": warning").substringBeforeLast(':') })
        write("src/main/kotlin/page/Wrong.kt", wrong)
        assertEquals(1, maven("verify").exit)
        assertEquals(0, maven("verify", "-Dstreamlord.skip=true").exit)
    }

    @Test
    fun `every finding is in the JSON report, -Dstreamlord-fix makes the one right fix, and explain prints a code's entry`() {
        val space = "package page\n\nfun kotlinx.html.HTMLTag.go() { attributes[\"data-on:click\"] = \"@get ('/rides')\" }\n"
        write("src/main/kotlin/page/Page.kt", space)
        pom()
        assertEquals(1, maven("verify").exit)
        val json = project.resolve("target/streamlord/main.jsonl").readLines()
        assertContains(json.single(), "\"code\":\"action-space\"")
        assertContains(json.single(), "\"file\":\"src/main/kotlin/page/Page.kt\"")

        val fixed = maven("verify", "-Dstreamlord.fix")
        assertEquals(0, fixed.exit, fixed.output)
        assertContains(
            fixed.output,
            Regex("""(?m)^\[INFO] src/main/kotlin/page/Page\.kt:3:\d+: fixed: Remove the space \[action-space]$"""),
        )
        assertEquals(space.replace("@get (", "@get("), project.resolve("src/main/kotlin/page/Page.kt").readText())

        for (home in mavens) {
            val explained = maven("-q", "streamlord:explain", "-Dstreamlord.code=action-space", home = home)
            assertEquals(0, explained.exit, explained.output)
            assertContains(explained.output, "action-space\nhttps://streamlord.sobernetics.no/messages/#action-space\n")
            assertContains(explained.output, "<!-- right -->")
            val none = maven("streamlord:explain", "-Dstreamlord.code=no-such-code", home = home)
            assertEquals(1, none.exit)
            assertContains(none.output, "no-such-code is no code of the check")
        }
    }

    @Test
    fun `pages and templates below the main folder are checked, and so is a folder Kotlin alone is told of`() {
        write("src/main/kotlin/page/Page.kt", page)
        for ((path, text) in mapOf("src/main/jte/page.html" to "<b data-text='1 +'></b>\n", "code/page/Wrong.kt" to wrong)) {
            pom(
                kotlin = "<configuration><sourceDirs><d>src/main/kotlin</d><d>code</d></sourceDirs></configuration>",
            )
            project.resolve("code").mkdirs()
            write(path, text)
            assertContains(maven("verify").output, "[ERROR] $path:")
            project.resolve(path).delete()
        }
    }

    @Test
    fun `code that was not compiled is no clean code`() {
        write("src/main/kotlin/page/Page.kt", page)
        pom()
        assertContains(maven("streamlord:check").output, "has not been compiled")
        // Kotlin's plugin looks in src/main/java alone where nothing else is said.
        pom(build = "")
        val ran = maven("verify")
        assertEquals(1, ran.exit, ran.output)
        assertContains(ran.output, "has not been compiled")
    }

    @Test
    fun `what is generated is known, its signals too, and not judged`() {
        val helper =
            "<plugin><groupId>org.codehaus.mojo</groupId><artifactId>build-helper-maven-plugin</artifactId><executions><execution>" +
                "<phase>initialize</phase><goals><goal>add-source</goal></goals>" +
                "<configuration><sources><source>target/generated-sources/made</source></sources></configuration></execution></executions></plugin>"
        val made =
            "package page\n\nfun rows() = \"x\"\n\n" +
                "fun kotlinx.html.HTMLTag.made() { attributes[\"data-signals:shop-count\"] = \"1\"; attributes[\"data-text\"] = \"1 +\" }\n"
        val both = "<configuration><sourceDirs><d>src/main/kotlin</d><d>target/generated-sources/made</d></sourceDirs></configuration>"
        write("target/generated-sources/made/page/Made.kt", made)
        write(
            "src/main/kotlin/page/Page.kt",
            "package page\n\nfun kotlinx.html.HTMLTag.page() { attributes[\"data-on:click\"] = \"go('${'$'}{rows()}')\" }\n",
        )
        write("src/main/resources/page.html", "<b data-signals='{own: 1}' data-text='${'$'}shopCount + ${'$'}own'></b>\n")
        pom(kotlin = both, more = helper)
        val ran = maven("verify")
        assertContains(ran.output, "[unsafe-interpolation]")
        assertContains(ran.output, "1 finding")
        val report = project.resolve("target/streamlord/main.txt").readLines()
        assertEquals(1, report.size, report.joinToString("\n"))
    }

    @Test
    fun `a licence from the module's own folder leaves its tests and its other folders out`() {
        write("LICENSE", "MIT\n")
        write("docs/page.html", "<b data-text='1 +'></b>\n")
        write("src/main/kotlin/page/Page.kt", page)
        pom(
            build =
                "<sourceDirectory>src/main/kotlin</sourceDirectory><resources><resource><directory>${'$'}{project.basedir}</directory>" +
                    "<includes><include>LICENSE</include></includes></resource></resources>",
        )
        val ran = maven("verify")
        assertEquals(0, ran.exit, ran.output)
        val report = project.resolve("target/streamlord/main.txt").readLines()
        assertEquals(1, report.size, report.joinToString("\n"))
    }

    @Test
    fun `a Kotlin file among the resources is no part of the code`() {
        write("src/main/resources/samples/Show.kt", "import com.acme.Missing\nfun show(q: String) = q.length\n")
        pom()
        val alone = maven("verify")
        assertEquals(0, alone.exit, alone.output)
        write("src/main/kotlin/page/Page.kt", wrong)
        val ran = maven("verify")
        assertContains(ran.output, "[ERROR] src/main/kotlin/page/Page.kt:3:")
        assertContains(ran.output, "Streamlord found mistakes in the markup.")
    }

    @Test
    fun `a source folder of the build's own choosing is code, whatever the packages in it are named`() {
        write("src/shop/build/Page.kt", wrong.replace("package page", "package shop.build"))
        write("src/shop/resources/Other.kt", "package shop.resources\n\nval x = 1\n")
        write("pages/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        pom(build = "<sourceDirectory>src</sourceDirectory><resources><resource><directory>pages</directory></resource></resources>")
        val ran = maven("verify")
        assertContains(ran.output, "[ERROR] src/shop/build/Page.kt:3:")
        assertContains(ran.output, "1 finding")
        assertContains(ran.output, "Streamlord found mistakes in the markup.")
    }

    @Test
    fun `Kotlin the build does not compile is no part of the code, wherever below the main folder it lies`() {
        write("src/main/samples/Show.kt", "import com.acme.Missing\nfun show(q: String) = q.length\n")
        write("src/main/kotlin/page/Page.kt", wrong)
        pom()
        val ran = maven("verify")
        assertContains(ran.output, "[ERROR] src/main/kotlin/page/Page.kt:3:")
        assertContains(ran.output, "1 finding")
        assertContains(ran.output, "Streamlord found mistakes in the markup.")
    }

    // As an extension Kotlin's plugin compiles src/main/kotlin with nothing said of it, and names it to Maven; one before 2.3, below the floor, does neither.
    @Test
    fun `a folder Kotlin's plugin compiles on its own is code, in a build and for the goal alone`() {
        write("src/main/kotlin/shop/build/Page.kt", wrong.replace("package page", "package shop.build"))
        pom(build = "")
        val pom = project.resolve("pom.xml")
        val plugin = "kotlin-maven-plugin</artifactId>"
        val extended = pom.readText().replace(plugin, "$plugin<extensions>true</extensions>")
        pom.writeText(extended.replace(System.getProperty("kotlin.old"), "2.2.21"))
        assertContains(maven("verify").output, "has not been compiled")
        pom.writeText(extended.replace(System.getProperty("kotlin.old"), System.getProperty("kotlin.new")))
        for (goal in listOf("verify", "streamlord:check")) {
            assertContains(maven(goal).output, "[ERROR] src/main/kotlin/shop/build/Page.kt:3:", message = goal)
        }
    }

    @Test
    fun `a folder that holds the code and the resources is read by the names in it`() {
        write("src/main/x/kotlin/page/Page.kt", page)
        write("src/main/x/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        pom(
            build =
                "<sourceDirectory>src/main/x/kotlin</sourceDirectory>" +
                    "<resources><resource><directory>src/main/x/resources</directory></resource></resources>",
        )
        val ran = maven("verify")
        assertEquals(0, ran.exit, ran.output)
    }

    @Test
    fun `nothing of the check is in the application`() {
        val boot =
            "<plugin><groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId>" +
                "<configuration><mainClass>page.PageKt</mainClass></configuration></plugin>"
        write("src/main/kotlin/page/Page.kt", page + "\nfun main() = println(\"x\")\n")
        pom(more = boot)
        val ran = maven("verify")
        assertEquals(0, ran.exit, ran.output)
        val jars =
            java.util.zip.ZipFile(project.resolve("target/shop-1.jar")).use { jar ->
                jar
                    .entries()
                    .toList()
                    .map { it.name }
                    .filter { it.startsWith("BOOT-INF/lib/") && it.endsWith(".jar") }
            }
        assertContains(jars, "BOOT-INF/lib/streamlord-core-${System.getProperty("own.version")}.jar")
        assertEquals(emptyList(), jars.filter { "analysis" in it || "streamlord-check" in it || "caffeine" in it })
    }

    @Test
    fun `a check that could not run is no finding, and neither is a Java that did not start`() {
        write("src/main/kotlin/page/Page.kt", page)
        for (heap in listOf("16m", "512 mb")) {
            pom("<maxHeapSize>$heap</maxHeapSize>")
            val ran = maven("verify")
            assertEquals(1, ran.exit)
            assertContains(ran.output, "Streamlord could not check all of the code.", message = heap)
        }
    }
}
