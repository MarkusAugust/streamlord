package io.github.markusaugust.streamlord.check

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The program as a build runs it: a process of its own, by what it prints, what it writes and how it ends. */
class CheckTest {
    private val project = createTempDirectory("check").toFile().canonicalFile

    private class Ran(
        val exit: Int,
        val out: String,
        val err: String,
    )

    private val libraries: String = System.getProperty("checked")

    private fun write(
        path: String,
        text: String,
    ) = project.resolve(path).apply { parentFile.mkdirs() }.writeText(text)

    private fun run(vararg arguments: String): Ran {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val command =
            listOf(java, "-Xmx512m", "-cp", System.getProperty("program"), "io.github.markusaugust.streamlord.check.Check")
        val out = project.resolve("out.txt")
        val err = project.resolve("err.txt")
        val process =
            ProcessBuilder(command + arguments)
                .directory(project)
                .redirectOutput(out)
                .redirectError(err)
                .start()
        return Ran(process.waitFor(), out.readText(), err.readText())
    }

    private fun check(vararg arguments: String) = run("--source", "src/main/kotlin", "--classpath", libraries, *arguments)

    @AfterTest
    fun clean() {
        project.deleteRecursively()
    }

    private val rows = "package shop\ndata class Row(val count: Int, val label: String)\nfun rows(): List<Row> = emptyList()\n"

    @Test
    fun `a value is judged by the type it has in another file`() {
        write("src/main/kotlin/shop/Rows.kt", rows)
        write(
            "src/main/kotlin/page/Page.kt",
            "package page\nimport shop.rows\nfun f() = \"\"\"<p>${'$'}{rows().first().count} ${'$'}{rows().first().label}</p>\"\"\"\n",
        )
        assertEquals(0, check().exit)
        val strict = check("--strict")
        assertEquals(1, strict.exit, strict.err)
        val found = strict.out.trim().lines()
        assertEquals(2, found.size, strict.out)
        assertEquals("1 finding", found[0])
        assertContains(
            found[1],
            Regex("""^src/main/kotlin/page/Page\.kt:3:\d+: warning: .*rows\(\)\.first\(\)\.label.*\[unescaped-interpolation]"""),
        )
    }

    @Test
    fun `an error fails the check, and the report holds what does not fail it too`() {
        write("src/main/kotlin/Page.kt", "fun f(q: String) = \"<p>${'$'}q</p>\"\nfun g() = \"<b data-text='1 +'></b>\"\n")
        val ran = check("--report", "build/reports/streamlord.txt")
        assertEquals(1, ran.exit, ran.err)
        assertEquals(
            2,
            ran.out
                .trim()
                .lines()
                .size,
            ran.out,
        )
        val report = project.resolve("build/reports/streamlord.txt").readLines()
        assertEquals(listOf("1", "2"), report.map { it.split(":")[1] })
    }

    @Test
    fun `Kotlin code the walk of the folders passes over ends the check with 2`() {
        write("code/app/resources/A.kt", "package app.resources\nfun a() = 1\n")
        write("code/resources/B.kt", "package resources\nfun b() = 1\n")
        write("code/out/C.kt", "package out\nfun c() = \"<b data-text='1 +'></b>\"\n")
        val ran = run("--source", "code", "--classpath", libraries)
        assertEquals(2, ran.exit, ran.out + ran.err)
        assertContains(ran.err, "C.kt")
    }

    @Test
    fun `an annotation silences the messages of what it stands on, by the name IntelliJ knows them by`() {
        val suppress = "@Suppress(\"KotlinInterpolationInspection\")"
        write(
            "src/main/kotlin/Page.kt",
            "fun a(q: String) = \"<p>${'$'}q</p>\"\n$suppress\nfun b(q: String) = \"<p>${'$'}q</p>\"\n" +
                "$suppress\nclass C(val q: String) { fun c() = \"<p>${'$'}q</p>\" }\n" +
                "fun d(q: String): String {\n    $suppress\n    val one = \"<p>${'$'}q</p>\"\n" +
                "    val two = \"<b>${'$'}q</b>\"\n    return one + two\n}\n" +
                "$suppress\nfun e() = \"<b data-text='1 +'></b>\"\n" +
                "@Suppress(\"unused\", \"DatastarExpressionInspection\")\nfun f() = \"<b data-text='1 +'></b>\"\n",
        )
        write("src/main/kotlin/Whole.kt", "@file:Suppress(\"KotlinInterpolationInspection\")\n\nfun g(q: String) = \"<p>${'$'}q</p>\"\n")
        val ran = check("--strict", "--report", "report.txt")
        val found =
            project
                .resolve("report.txt")
                .readLines()
                .map {
                    it
                        .substringAfterLast('/')
                        .split(":")
                        .take(2)
                        .joinToString(":")
                }
        assertEquals(listOf("Page.kt:1", "Page.kt:9", "Page.kt:13"), found, ran.out + ran.err)
        assertEquals(1, ran.exit)
    }

    @Test
    fun `an annotation the text alone cannot place is placed by Kotlin's tree`() {
        val suppress = "@Suppress(\"KotlinInterpolationInspection\")"
        write(
            "src/main/kotlin/Page.kt",
            "fun a(q: String, rows: List<Int>) {\n    for (r in rows) $suppress println(\"<p>${'$'}q</p>\")\n" +
                "    println(\"<b>${'$'}q</b>\")\n}\n" +
                "fun b(q: String) = mapOf($suppress \"<p>${'$'}q</p>\" to 1, \"<b>${'$'}q</b>\" to 2)\n",
        )
        val ran = check("--strict", "--report", "report.txt")
        val found = project.resolve("report.txt").readLines().map { it.split(":").take(3).joinToString(":") }
        val bold = { line: Int ->
            "src/main/kotlin/Page.kt:$line:" +
                (project.resolve("src/main/kotlin/Page.kt").readLines()[line - 1].lastIndexOf("${'$'}q") + 1)
        }
        assertEquals(listOf(bold(3), bold(5)), found, ran.out + ran.err)
    }

    @Test
    fun `a file with a byte order mark or the line ends of Windows is answered as any other`() {
        write("src/main/kotlin/shop/Rows.kt", rows)
        val page = "package page%s\nimport shop.rows\nfun f() = \"\"\"<p>${'$'}{rows().first().count}</p>\"\"\"\n"
        write("src/main/kotlin/page/Crlf.kt", page.format("1").replace("\n", "\r\n"))
        write("src/main/kotlin/page/Bom.kt", "" + page.format("2"))
        val ran = check("--report", "report.txt")
        assertEquals("", project.resolve("report.txt").readText(), ran.err)
    }

    @Test
    fun `a call that only shares a name with one of Streamlord's is none of it`() {
        write(
            "src/main/kotlin/Mail.kt",
            "class Mail { fun patchElements(text: String) {} }\nclass Row(val name: String)\n" +
                "fun f(m: Mail, r: Row) { m.patchElements(\"Hi ${'$'}{r.name}\") }\n",
        )
        val ran = check("--strict")
        assertEquals("", ran.out)
        assertEquals(0, ran.exit, ran.err)
    }

    @Test
    fun `a literal handed to a marked parameter of another file is HTML`() {
        write(
            "src/main/kotlin/out/Out.kt",
            "package out\nimport org.intellij.lang.annotations.Language\nfun show(@Language(\"HTML\") s: String) = s\n",
        )
        write("src/main/kotlin/Page.kt", "import out.show\nfun f(q: String) = show(\"now <b>${'$'}q</b>\")\n")
        assertContains(check("--strict").out, "[unescaped-interpolation]")
    }

    @Test
    fun `generated code is resolved and not judged, and folders that are not there are passed over`() {
        write("build/generated/Gen.kt", "package gen\nfun count(): Int = 1\nfun wrong() = \"<b data-text='1 +'></b>\"\n")
        write("src/main/kotlin/Page.kt", "fun f() = \"\"\"<p>${'$'}{gen.count()}</p>\"\"\"\n")
        val ran = check("--resolve", "build/generated", "--source", "src/main/resources", "--report", "report.txt")
        assertEquals(0, ran.exit, ran.out + ran.err)
        assertEquals("", project.resolve("report.txt").readText())
    }

    @Test
    fun `markup in the resources is judged with the Kotlin that reads its signals`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/resources/templates/page.html", "<button data-on:click=\"1 +\">x</button>\n")
        val ran = check("--source", "src/main/resources")
        assertEquals(1, ran.exit, ran.err)
        assertContains(ran.out, "src/main/resources/templates/page.html:1:")
    }

    @Test
    fun `the arguments may stand in a file, one to a line`() {
        write("src/main/kotlin/Page.kt", "fun g() = \"<b data-text='1 +'></b>\"\n")
        write("args.txt", "--source\nsrc/main/kotlin\n--classpath\n$libraries\n")
        assertEquals(1, run("@args.txt").exit)
    }

    @Test
    fun `a call of the DSL is judged where the module has it, and not where it has nothing of Streamlord`() {
        write(
            "src/main/kotlin/Page.kt",
            "import io.github.markusaugust.streamlord.html.dataOnClick\nimport kotlinx.html.BUTTON\n" +
                "fun BUTTON.f() { dataOnClick(\"1 +\") }\n",
        )
        assertContains(check().out, "[expression-syntax]")
        write("src/main/kotlin/Page.kt", "fun dataOnClick(s: String) = s\nfun f() = dataOnClick(\"1 +\")\n")
        val without = libraries.split(File.pathSeparator).filter { "streamlord" !in it }.joinToString(File.pathSeparator)
        val ran = run("--source", "src/main/kotlin", "--classpath", without)
        assertEquals(0, ran.exit, ran.out + ran.err)
    }

    @Test
    fun `a package named as build output is checked, and markup below such a folder of the resources is not`() {
        val mistake = "fun g() = \"<b data-text='1 +'></b>\"\n"
        write("src/main/kotlin/com/acme/adapter/out/Page.kt", "package com.acme.adapter.out\n$mistake")
        write("src/main/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val found =
            check("--source", "src/main/resources")
                .out
                .trim()
                .lines()
                .drop(1)
        assertEquals(
            listOf("src/main/kotlin/com/acme/adapter/out/Page.kt:2:"),
            found.map {
                it.substring(
                    0,
                    it.indexOf(':', it.indexOf(':') + 1) + 1,
                )
            },
        )
    }

    @Test
    fun `a Kotlin file the build leaves out makes no code folder of the resources it lies among`() {
        write("src/main/kotlin/Page.kt", "fun ok() = 1\n")
        write("src/main/resources/samples/Show.kt", "import com.acme.Missing\nfun show(q: String) = q.length\n")
        write("src/main/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val ran = check("--source", "src/main/resources", "--exclude", "src/main/resources/samples/Show.kt")
        assertEquals(0, ran.exit, ran.out + ran.err)
    }

    @Test
    fun `a signal of generated code is known, and Java beside the Kotlin is resolved`() {
        write("build/generated/Gen.kt", "fun start() = \"<div data-signals:query='0'></div>\"\n")
        write("src/main/java/shop/Shop.java", "package shop;\npublic class Shop { public int getStaff() { return 2; } }\n")
        write(
            "src/main/kotlin/Page.kt",
            "fun f(s: shop.Shop) = \"<p data-text='\\${'$'}query'>${'$'}{s.staff}</p>\"\n",
        )
        val ran = check("--resolve", "build/generated", "--resolve", "src/main/java", "--report", "report.txt")
        assertEquals("", project.resolve("report.txt").readText(), ran.err)
    }

    @Test
    fun `a file Kotlin did not read is judged by its text, and the check does not pass`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/kotlin/Shout.KT", "fun g() = \"<b data-text='1 +'></b>\"\n")
        val ran = check()
        assertEquals(2, ran.exit, ran.err)
        assertContains(ran.out, "Shout.KT:1:")
        assertContains(ran.err, "Shout.KT")
    }

    @Test
    fun `an import that names nothing proves that the check is given too little`() {
        val whole =
            mapOf(
                "Html" to "import io.github.markusaugust.streamlord.html.dataOnClick",
                "Star" to "import kotlinx.html.*",
                "Own" to "import lib.Row",
            )
        for ((name, import) in whole) {
            write("src/main/kotlin/Page.kt", "$import\nfun g() = \"<b data-text='1 +'></b>\"\n")
            val left = libraries.split(File.pathSeparator).filter { "html" !in File(it).name }.joinToString(File.pathSeparator)
            val ran = run("--source", "src/main/kotlin", "--classpath", left)
            assertEquals(2, ran.exit, name + ran.out + ran.err)
            assertContains(ran.err, import.removePrefix("import "))
            assertContains(ran.out, "[expression-syntax]")
        }
        // Of every kind an import may have, where what it names is there.
        write(
            "src/main/java/j/Outer.java",
            "package j;\npublic class Outer { public static int count() { return 1; } public static class In {} public enum E { A } }\n",
        )
        write(
            "src/main/kotlin/Page.kt",
            "import j.Outer.In\nimport j.Outer.E.A\nimport j.Outer.count\nimport j.Outer.*\nimport kotlin.collections.map as each\n" +
                "import kotlin.math.PI\nimport java.util.Map.Entry\nimport kotlinx.html.*\nimport own.Names.first\nimport own.Alias\nimport kotlin.Int.Companion.MAX_VALUE\n",
        )
        write("src/main/kotlin/own/Names.kt", "package own\nobject Names { val first = 1 }\ntypealias Alias = String\n")
        val ran = check("--resolve", "src/main/java")
        assertEquals(0, ran.exit, ran.err)
        assertEquals("", ran.err)
    }

    @Test
    fun `markup a comment or an annotation further out marks is judged, whoever it is handed to`() {
        write(
            "src/main/kotlin/Page.kt",
            "import org.intellij.lang.annotations.Language\nfun wrap(s: String) = \"<main>\" + s + \"</main>\"\n" +
                "@Language(\"HTML\") fun card() = wrap(\"Hi <b data-text='1 +'></b>\")\n" +
                "class Page { val body: String\n    init {\n        // language=HTML\n        body = wrap(\"Hi <b data-text='1 +'></b>\")\n    } }\n",
        )
        assertEquals(2, check().out.lines().count { "[expression-syntax]" in it })
    }

    @Test
    fun `a file too deep for Kotlin's analysis or of another encoding stops no other file's findings`() {
        write("src/main/kotlin/Page.kt", "fun g() = \"<b data-text='1 +'></b>\"\n")
        write("src/main/kotlin/Deep.kt", "fun deep(q: String) = \"<p>${'$'}q</p>\" + " + "q + ".repeat(1800) + "q\n")
        val deep = check()
        assertContains(deep.out, "Page.kt:1:", message = deep.err)
        project.resolve("src/main/kotlin/Wide.kt").writeText("val x = 1\n", Charsets.UTF_16)
        val wide = check()
        assertEquals(2, wide.exit)
        assertContains(wide.err, "Wide.kt")
        assertContains(wide.out, "Page.kt:1:")
    }

    @Test
    fun `a source set or a project may be given whole, its build output apart`() {
        write("src/main/kotlin/com/acme/out/Page.kt", "package com.acme.out\nfun g() = \"<b data-text='1 +'></b>\"\n")
        write("src/main/resources/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        write("build/generated/x.html", "<b data-text='1 +'></b>\n")
        for (root in listOf("src/main", "src", ".")) {
            val ran = run("--source", root, "--classpath", libraries)
            assertEquals(
                listOf("1 finding", "src/main/kotlin/com/acme/out/Page.kt"),
                ran.out
                    .trim()
                    .lines()
                    .map { it.substringBefore(':') },
                root + ran.err,
            )
        }
    }

    @Test
    fun `a folder the build names as code or as resources is read as that, whatever the folders in it are named`() {
        write("src/shop/build/Page.kt", "package shop.build\nfun g() = \"<b data-text='1 +'></b>\"\n")
        write("src/shop/resources/Other.kt", "package shop.resources\nval x = 1\n")
        write("pages/kotlin/page.html", "<b data-text='2 +'></b>\n")
        write("pages/static/dist/lib.html", "<b data-text='1 +'></b>\n")
        val ran = run("--code", "src", "--resources", "pages", "--classpath", libraries)
        assertEquals(
            listOf("2 findings", "src/shop/build/Page.kt", "pages/kotlin/page.html"),
            ran.out
                .trim()
                .lines()
                .map { it.substringBefore(':') },
            ran.err,
        )
        assertEquals(1, ran.exit, ran.err)
    }

    @Test
    fun `a package named as a folder of a project changes nothing of how a source folder is read`() {
        write("src/main/kotlin/resources/R.kt", "package resources\nval x = 1\n")
        write("src/main/kotlin/web/java/J.kt", "package web.java\nval y = 1\n")
        write("src/main/kotlin/adapter/out/Page.kt", "package adapter.out\nfun g() = \"<b data-text='1 +'></b>\"\n")
        val ran = check()
        assertContains(ran.out, "src/main/kotlin/adapter/out/Page.kt:2:", message = ran.err)
    }

    @Test
    fun `a file the build leaves out is neither resolved nor judged`() {
        write("src/main/kotlin/Page.kt", "val x = same()\nfun same() = 1\n")
        write("src/main/kotlin/Later.kt", "import io.later.Api\nfun same() = \"<b data-text='1 +'></b>\"\n")
        assertEquals(2, check().exit)
        val ran = check("--exclude", "src/main/kotlin/Later.kt")
        assertEquals(0, ran.exit, ran.out + ran.err)
        assertEquals("", ran.err)
    }

    @Test
    fun `an import of what a compiler plugin adds to a class of the code is no missing one`() {
        write("src/main/java/j/Lombok.java", "package j;\npublic class Lombok {}\n")
        write("src/main/kotlin/ser/Row.kt", "package ser\nclass Row\ndata object Only\n")
        write(
            "src/main/kotlin/Page.kt",
            "import ser.Row.Companion.serializer\nimport ser.Only.serializer as only\nimport j.Lombok.builder\n",
        )
        val ran = check("--resolve", "src/main/java")
        assertEquals(0, ran.exit, ran.err)
    }

    @Test
    fun `another prefix than data- is read, and a report that cannot be written hides no finding`() {
        write("src/main/kotlin/Page.kt", "fun g() = \"<b sl-text='1 +' data-text='2 +'></b>\"\n")
        assertContains(check("--prefix", "sl-").out, ":1:")
        assertEquals(1, check("--prefix", "sl-").out.lines().count { "[expression-syntax]" in it })
        project.resolve("file").writeText("")
        val ran = check("--report", "file/report.txt")
        assertEquals(2, ran.exit)
        assertContains(ran.out, "Page.kt:1:")
    }

    @Test
    fun `a check that cannot run ends with 2 and never passes`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("empty.txt", "--source\nsrc/main/kotlin\n--classpath\n\n--strict\n")
        val source = arrayOf("--source", "src/main/kotlin")
        for (arguments in listOf(
            arrayOf("--source", "src/nowhere", "--classpath", libraries),
            arrayOf(*source, "--classpath", libraries + File.pathSeparator + "nowhere.jar"),
            // The DSL without core, which it cannot be used without.
            arrayOf(
                *source,
                "--classpath",
                libraries.split(File.pathSeparator).filter { "streamlord-core" !in it }.joinToString(File.pathSeparator),
            ),
            // Without Kotlin's own library no type is known, and without one no call is Streamlord's.
            source,
            arrayOf(*source, "--classpath", "nowhere/classes"),
            arrayOf("@empty.txt"),
            arrayOf(*source, "--classpath", libraries, "--report", "--strict"),
            arrayOf(*source, "--classpath", libraries, "--prefix", "data"),
            arrayOf(*source, "--classpath", libraries, "--source", "src/main"),
            arrayOf("--sauce", "src/main/kotlin"),
            arrayOf("--source"),
            arrayOf(),
        )) {
            val ran = run(*arguments)
            assertEquals(2, ran.exit, arguments.joinToString(" ").take(200) + "\n" + ran.out + ran.err)
            assertEquals("", ran.out)
            assertTrue(ran.err.startsWith("streamlord-check"), ran.err)
        }
    }

    @Test
    fun `a folder that cannot be read ends the check with 2`() {
        write("src/main/kotlin/Page.kt", "val x = 1\n")
        write("src/main/kotlin/shut/Page.kt", "val y = 1\n")
        val shut = project.resolve("src/main/kotlin/shut")
        // A root user, as in some containers, reads it all the same.
        if (!shut.setReadable(false) || shut.listFiles() != null) return
        try {
            assertEquals(2, check().exit)
        } finally {
            shut.setReadable(true)
        }
    }
}
