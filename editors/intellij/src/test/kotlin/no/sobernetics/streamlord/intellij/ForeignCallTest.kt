package no.sobernetics.streamlord.intellij

import com.intellij.psi.PsiManager
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import org.jetbrains.kotlin.psi.KtFile

/** A call that is somebody else's is read so wherever it bears on the file, with an issue of its own or not. */
class ForeignCallTest : StreamlordTestCase() {
    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "other/Own.kt",
            "package other\n" +
                "fun dataIgnore() {}\n" +
                "class Script { fun executeScript(script: String) {} }\n" +
                "class Feed { fun patchSignals(block: Feed.() -> Unit) {}\n    fun set(name: String, value: Int) {} }\n",
        )
    }

    private fun codes(kotlin: String): List<String> {
        val file = myFixture.configureByText("Own.kt", kotlin) as KtFile
        return inBackground { StreamlordAnalysis.getInstance(project).kotlinIssues(file) }
            .flatMap { it.issues }
            .map { "${it.code.id} ${file.text.substring(it.start, it.end)}" }
    }

    fun `test a dataIgnore of the project's own ignores its element too`() {
        val kotlin =
            "import no.sobernetics.streamlord.html.dataText\nimport kotlinx.html.*\nimport other.dataIgnore\n" +
                "fun FlowContent.f() { div { dataIgnore(); dataText(\"a +\") } }\n"
        assertEquals(emptyList<String>(), codes(kotlin))
    }

    fun `test somebody else's call defines no signal`() {
        val kotlin =
            "import no.sobernetics.streamlord.html.dataText\nimport kotlinx.html.*\nimport other.Feed\n" +
                "fun f(feed: Feed) { feed.patchSignals { set(\"my-value\", 1) } }\n" +
                "fun FlowContent.g() { span { dataText(\"\\\$my-value\") } }\n"
        assertEquals(listOf("signal-kebab"), codes(kotlin).map { it.substringBefore(' ') })
    }

    fun `test the official sdk's call defines signals as Streamlord's does`() {
        myFixture.addFileToProject(
            "dev/datastar/kotlin/sdk/ServerSentEventGenerator.kt",
            "package dev.datastar.kotlin.sdk\nclass ServerSentEventGenerator { fun patchSignals(signals: String) {} }",
        )
        val kotlin =
            "import dev.datastar.kotlin.sdk.ServerSentEventGenerator\nimport no.sobernetics.streamlord.html.dataText\n" +
                "import kotlinx.html.*\n" +
                "fun f(sse: ServerSentEventGenerator) { sse.patchSignals(\"{\\\"my-value\\\": 1}\") }\n" +
                "fun FlowContent.g() { span { dataText(\"\\\$my-value\") } }\n"
        assertEquals(emptyList<String>(), codes(kotlin))
    }

    fun `test the official sdk's call defines signals where its type comes from another file`() {
        myFixture.addFileToProject(
            "dev/datastar/kotlin/sdk/ServerSentEventGenerator.kt",
            "package dev.datastar.kotlin.sdk\nclass ServerSentEventGenerator { fun patchSignals(signals: String) {} }",
        )
        myFixture.addFileToProject(
            "own/Sse.kt",
            "package own\nimport dev.datastar.kotlin.sdk.ServerSentEventGenerator\nfun sse(b: ServerSentEventGenerator.() -> Unit) {}\n",
        )
        val kotlin =
            "import no.sobernetics.streamlord.html.dataText\nimport kotlinx.html.*\nimport own.sse\n" +
                "fun f() = sse { patchSignals(\"{\\\"my-value\\\": 1}\") }\nfun FlowContent.g() { span { dataText(\"\\\$my-value\") } }\n"
        assertEquals(emptyList<String>(), codes(kotlin))
    }

    fun `test a script on a stream through an alias, an interface of another file or a type parameter is judged`() {
        myFixture.addFileToProject(
            "wrap/Wrap.kt",
            "package wrap\nimport no.sobernetics.streamlord.core.port.driving.DatastarStream\n" +
                "typealias Ds = DatastarStream\ninterface Mine : DatastarStream\n",
        )
        val kotlin =
            "import no.sobernetics.streamlord.core.port.driving.DatastarStream\nimport wrap.*\n" +
                "suspend fun f(a: Ds, b: Mine, q: String) { a.executeScript(\"go('\$q')\"); b.executeScript(\"go('\$q')\") }\n" +
                "suspend fun <T : DatastarStream> g(c: T, q: String) = c.executeScript(\"go('\$q')\")\n"
        assertEquals(List(3) { "unsafe-interpolation \$q" }, codes(kotlin))
    }

    fun `test a signal's text in a script sent inside respondDatastar is judged as one sent on a stream`() {
        // Ktor's call and Streamlord's two calls on it, as a route has them; the module has no Ktor of its own.
        myFixture.addFileToProject(
            "ktor/Calls.kt",
            "package no.sobernetics.streamlord.ktor\nimport no.sobernetics.streamlord.core.application.Signals\n" +
                "import no.sobernetics.streamlord.core.port.driving.DatastarStream\nclass ApplicationCall\n" +
                "suspend fun ApplicationCall.readSignals(): Signals = TODO()\n" +
                "suspend fun ApplicationCall.respondDatastar(block: suspend DatastarStream.() -> Unit) {}\n",
        )
        val kotlin =
            "import no.sobernetics.streamlord.ktor.*\nimport no.sobernetics.streamlord.core.port.driving.DatastarStream\n" +
                "suspend fun quests(call: ApplicationCall) {\n    val title = call.readSignals().string(\"title\").orEmpty().trim()\n" +
                "    call.respondDatastar {\n        executeScript(\"say('Hi \$title')\")\n" +
                "        executeScript(\"say('Hi \${call.readSignals().string(\"title\")}')\")\n    }\n}\n" +
                "suspend fun DatastarStream.greet(name: String) = executeScript(\"say('Hi \$name')\")\n"
        assertEquals(
            listOf(
                "unsafe-interpolation \$title",
                "unsafe-interpolation \${call.readSignals().string(\"title\")}",
                "unsafe-interpolation \$name",
            ),
            codes(kotlin),
        )
    }

    fun `test a script on a class that overrides Streamlord's executeScript is judged as Streamlord's`() {
        val kotlin =
            "import no.sobernetics.streamlord.core.port.driving.DatastarStream\n" +
                "abstract class Logged : DatastarStream {\n" +
                "    override suspend fun executeScript(script: String, autoRemove: Boolean, attributes: Map<String, String>, " +
                "eventId: String?, retry: kotlin.time.Duration?) {}\n}\n" +
                "suspend fun f(s: Logged, q: String) = s.executeScript(\"go('\$q')\")\n"
        assertEquals(listOf("unsafe-interpolation \$q"), codes(kotlin))
    }

    fun `test a script the official sdk sends is given its advice where the file imports neither library`() {
        myFixture.addFileToProject(
            "dev/datastar/kotlin/sdk/ServerSentEventGenerator.kt",
            "package dev.datastar.kotlin.sdk\nclass ServerSentEventGenerator { fun executeScript(script: String) {} }",
        )
        myFixture.addFileToProject(
            "own/Gen.kt",
            "package own\nimport dev.datastar.kotlin.sdk.ServerSentEventGenerator\nfun gen() = ServerSentEventGenerator()\n",
        )
        val file = myFixture.configureByText("Own.kt", "import own.gen\nfun f(q: String) = gen().executeScript(\"go('\$q')\")\n") as KtFile
        val told = inBackground { StreamlordAnalysis.getInstance(project).kotlinIssues(file) }.flatMap { it.issues }
        assertEquals(listOf("unsafe-interpolation"), told.map { it.code.id })
        assertTrue(told.single().message, told.single().message.startsWith("Put \$q in a signal"))
    }

    fun `test a script held whole in a val is read where Kotlin finds the val`() {
        myFixture.addFileToProject("shop/Rows.kt", "package shop\nclass Row(val count: Int, val label: String)\n")
        val kotlin =
            "import no.sobernetics.streamlord.core.port.driving.DatastarStream\nimport shop.Row\n" +
                "suspend fun f(s: DatastarStream, q: String, r: Row) {\n    val script = \"go('\${r.label}', \${r.count})\"\n" +
                "    s.executeScript(script)\n    val format = \"go('%s')\".format(q)\n    s.executeScript(format)\n}\n"
        assertEquals(listOf("unsafe-interpolation \${r.label}", "unsafe-interpolation q"), codes(kotlin))
    }

    fun `test a script held in a val with trimIndent is read as one written in the call is`() {
        val kotlin =
            "import no.sobernetics.streamlord.core.port.driving.DatastarStream\n" +
                "suspend fun f(s: DatastarStream, q: String) {\n    val raw =\n        \"\"\"\n        box.value = '\$q'\n" +
                "        \"\"\".trimIndent()\n    s.executeScript(raw)\n}\n"
        assertEquals(listOf("unsafe-interpolation \$q"), codes(kotlin))
    }

    fun `test a script the official sdk sends is given its advice in a file that imports Streamlord too`() {
        myFixture.addFileToProject(
            "dev/datastar/kotlin/sdk/blocking/ServerSentEventGenerator.kt",
            "package dev.datastar.kotlin.sdk.blocking\nenum class Mode { OUTER, INNER }\nclass ServerSentEventGenerator {\n" +
                "    fun executeScript(script: String) {}\n    fun patchElements(elements: String, mode: Mode = Mode.OUTER) {}\n}\n",
        )
        // Streamlord's patchElements refuses this mode without a selector; the SDK's is not judged by Streamlord's rules.
        val kotlin =
            "import dev.datastar.kotlin.sdk.blocking.*\n" +
                "import no.sobernetics.streamlord.core.port.driving.DatastarStream\n" +
                "fun official(g: ServerSentEventGenerator, q: String) = g.executeScript(\"go('\$q')\")\n" +
                "fun markup(sse: () -> ServerSentEventGenerator) = sse().patchElements(\"<p>Hi</p>\", mode = Mode.INNER)\n" +
                "suspend fun ours(s: DatastarStream, q: String) = s.executeScript(\"go('\$q')\")\n"
        val file = myFixture.configureByText("Mixed.kt", kotlin) as KtFile
        val told = inBackground { StreamlordAnalysis.getInstance(project).kotlinIssues(file) }.flatMap { it.issues }

        // The function a finding stands in, and the first word of its advice.
        fun where(at: Int) = kotlin.substring(kotlin.lastIndexOf("fun ", at) + 4).substringBefore('(')
        assertEquals(listOf("official Put", "ours Write"), told.map { "${where(it.start)} ${it.message.substringBefore(' ')}" })
    }

    fun `test a call is whose its declaration is, however it is inherited`() {
        val stream = "import no.sobernetics.streamlord.core.port.driving.DatastarStream\n"
        val own = "interface Feed { fun patchElements(elements: String, selector: String) }\n"
        val cases =
            listOf(
                // Streamlord's, through a class of the project's own that delegates to it.
                Triple(stream + "class Logged(val to: DatastarStream) : DatastarStream by to\n", "Logged", false),
                // Streamlord's, through a class of the project's own that overrides it: the build's check reads it so.
                Triple(
                    stream +
                        "abstract class Over : DatastarStream { override suspend fun patchElements(elements: String, selector: String?, " +
                        "mode: no.sobernetics.streamlord.core.domain.ElementPatchMode, " +
                        "namespace: no.sobernetics.streamlord.core.domain.ElementNamespace, useViewTransition: Boolean, " +
                        "viewTransitionSelector: String?, eventId: String?, retry: kotlin.time.Duration?) {} }\n",
                    "Over",
                    false,
                ),
                // The project's own, through two supertypes of which one overrides the other's.
                Triple(
                    own + "interface A : Feed\ninterface B : Feed { override fun patchElements(elements: String, selector: String) {} }\n" +
                        "interface C : A, B\n",
                    "C",
                    true,
                ),
                // The project's own, through a generic supertype.
                Triple(
                    "open class Sink<T> { fun patchElements(elements: T, selector: T) {} }\nclass Strings : Sink<String>()\n",
                    "Strings",
                    true,
                ),
                // Of a package that only begins as Streamlord's.
                Triple("import no.sobernetics.streamlordish.Ish\n", "Ish", true),
            )
        myFixture.addFileToProject(
            "ish/Ish.kt",
            "package no.sobernetics.streamlordish\nclass Ish { fun patchElements(elements: String, selector: String) {} }",
        )
        for ((declared, type, foreign) in cases) {
            val file =
                myFixture.configureByText(
                    "Own.kt",
                    declared + "fun f(s: $type) { s.patchElements(\"plain text\", \"#\") }\n",
                ) as KtFile
            val at = file.text.lastIndexOf("patchElements")
            val read = inBackground { StreamlordAnalysis.getInstance(project).sourceIn(file).foreign("patchElements", at) }
            assertEquals(type, foreign, read)
        }
    }

    fun `test moving a file resolves its calls where the platform holds the write lock`() {
        val file =
            myFixture.addFileToProject(
                "from/Page.kt",
                "package from\nimport no.sobernetics.streamlord.html.*\nimport kotlinx.html.*\n" +
                    "fun FlowContent.f() { span { dataText(\"\\\$count\"); dataSignals(\"count\" to 1) } }\n",
            )
        val to = myFixture.tempDirFixture.findOrCreateDir("to")
        MoveFilesOrDirectoriesProcessor(
            project,
            arrayOf(file),
            PsiManager.getInstance(project).findDirectory(to)!!,
            false,
            false,
            null,
            null,
        ).run()
        assertNotNull(to.findChild("Page.kt"))
    }
}
