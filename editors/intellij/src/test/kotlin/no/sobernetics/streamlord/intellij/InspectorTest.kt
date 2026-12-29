package no.sobernetics.streamlord.intellij

import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import no.sobernetics.streamlord.analysis.DatastarFrame
import no.sobernetics.streamlord.analysis.Requests
import no.sobernetics.streamlord.analysis.RunningServer
import no.sobernetics.streamlord.analysis.SavedRequest
import no.sobernetics.streamlord.core.json.JsonParser
import no.sobernetics.streamlord.intellij.inspector.InspectorPanel
import no.sobernetics.streamlord.intellij.inspector.InspectorState
import no.sobernetics.streamlord.intellij.inspector.RequestStore
import no.sobernetics.streamlord.intellij.inspector.RunningServers
import no.sobernetics.streamlord.intellij.inspector.StreamClient
import no.sobernetics.streamlord.intellij.settings.StreamlordSettings
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ListCellRenderer
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.plaf.FontUIResource
import javax.swing.text.JTextComponent
import kotlin.test.assertFailsWith

class InspectorTest : BasePlatformTestCase() {
    /** Where the requests of a test run; ended with the test. */
    private val background = CoroutineScope(SupervisorJob())

    override fun tearDown() {
        try {
            background.cancel()
        } finally {
            super.tearDown()
        }
    }

    private fun RequestStore.save(request: SavedRequest) = apply(saving(request))

    private fun RequestStore.delete(name: String) = apply(deleting(name))

    private fun RequestStore.defineVariables(keys: List<String>) = apply(definingVariables(keys)).let { it.first!! to it.second }

    private fun RequestStore.useBaseUrl(url: String) = apply(usingBaseUrl(url)).let { it.first!! to it.second }

    /** Write [text] to [path] in the project, as a person or another tool would have. */
    private fun write(
        path: String,
        text: String,
    ): VirtualFile =
        WriteCommandAction.writeCommandAction(project).compute<VirtualFile, Throwable> {
            val base = RequestStore.getInstance(project).baseDir()!!
            val dir = VfsUtil.createDirectoryIfMissing(base, path.substringBeforeLast('/'))!!
            val name = path.substringAfterLast('/')
            (dir.findChild(name) ?: dir.createChildData(this, name)).also { VfsUtil.saveText(it, text) }
        }

    // The project is shared with the other tests, which read these files.
    private fun remove(path: String) =
        WriteCommandAction.runWriteCommandAction(project) {
            RequestStore
                .getInstance(project)
                .baseDir()
                ?.findFileByRelativePath(path)
                ?.delete(this)
        }

    private fun entry(
        name: String,
        url: String,
    ) =
        "{\n      \"name\": \"$name\",\n      \"url\": \"$url\",\n      \"method\": \"GET\",\n      \"signals\": \"\",\n      \"headers\": \"\"\n    }"

    /** What the panel tells the user in text that cannot be edited. */
    private fun notes(panel: InspectorPanel) =
        UIUtil.findComponentsOfType(panel, JBTextArea::class.java).filter { !it.isEditable }.map { it.text }

    private fun areas(panel: InspectorPanel) = UIUtil.findComponentsOfType(panel, JBTextArea::class.java).filter { !it.isEditable }

    /** The one area that tells the user exactly [text]. */
    private fun telling(
        panel: InspectorPanel,
        text: String,
    ): JBTextArea {
        val found = areas(panel).filter { it.text == text }
        assertEquals(notes(panel).toString(), 1, found.size)
        return found.single()
    }

    // An area that holds nothing is not shown, so it takes no room in the form.
    private fun assertNoEmptyAreaShows(panel: InspectorPanel) =
        assertEquals(emptyList<String>(), areas(panel).filter { it.text.isEmpty() && it.isVisible }.map { it.toString() })

    private fun aboutTheRequestsFile(text: String) =
        "is not read" in text || "is not a requests file" in text || "is not valid JSON" in text

    /** What the panel says in text components that cannot be edited: an error line is one. */
    private fun texts(panel: InspectorPanel) =
        UIUtil.findComponentsOfType(panel, JTextComponent::class.java).filter { !it.isEditable }.map { it.text }

    /** Give [panel] a size and lay out everything in it, as a window would have. */
    private fun layOut(
        panel: InspectorPanel,
        width: Int,
        height: Int = 700,
    ) {
        fun all(c: Container) {
            // A window marks what it lays out valid, and a size that changes then invalidates the layouts above it; here each pass asks anew.
            c.invalidate()
            c.doLayout()
            for (child in c.components) if (child is Container) all(child)
        }
        panel.setSize(width, height)
        // Wrapped text knows its height only once it has its width, so one pass is not enough.
        repeat(4) { all(panel) }
    }

    private fun boundsIn(
        panel: InspectorPanel,
        c: java.awt.Component,
    ): Rectangle = SwingUtilities.convertRectangle(c.parent, c.bounds, panel)

    /** Whether the panel shows the marker of an edited request: the label and everything it stands in is visible. */
    private fun modifiedShows(panel: InspectorPanel) =
        UIUtil.findComponentsOfType(panel, JBLabel::class.java).any { label ->
            label.text == "● modified" &&
                generateSequence<java.awt.Component>(label) { it.parent }.takeWhile { it !== panel }.all { it.isVisible }
        }

    /**
     * What is out of place in the form of [panel] as it is laid out: a button, a field or the request list that does
     * not lie wholly inside the panel's width, an action button outside the form, and a field under an action button.
     */
    private fun outside(panel: InspectorPanel): List<String> {
        val buttons = UIUtil.findComponentsOfType(panel, JButton::class.java).filter { it.text in FORM_BUTTONS }
        assertEquals(FORM_BUTTONS, buttons.map { it.text }.sorted())
        val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single()
        val list = UIUtil.findComponentsOfType(panel, JComboBox::class.java).single { it.getItemAt(0) !is String }
        val areas = UIUtil.findComponentsOfType(form(panel), JBTextArea::class.java).filter { it.isEditable }
        assertEquals(2, areas.size)
        val fields =
            listOf("the URL field" to url, "the signals field" to areas[0], "the headers field" to areas[1])
                .map { (name, c) -> name to (SwingUtilities.getAncestorOfClass(JScrollPane::class.java, c) ?: c) }
        val form = form(panel).bounds
        val actions = buttons.filter { it.text in ACTION_BUTTONS }
        return (buttons.map { it.text to it } + fields + ("the request list" to list)).mapNotNull { (name, c) ->
            val b = boundsIn(panel, c)
            if (b.width > 0 && b.x >= 0 && b.x + b.width <= panel.width) null else "$name at x ${b.x} to ${b.x + b.width}"
        } +
            actions.mapNotNull { c ->
                val b = boundsIn(panel, c)
                if (b.height > 0 && form.contains(b)) null else "${c.text} at $b outside the form at $form"
            } +
            fields.flatMap { (name, c) ->
                actions.filter { boundsIn(panel, it).intersects(boundsIn(panel, c)) }.map { "$name under ${it.text}" }
            }
    }

    /** The scroll pane of the event list; asked for before the first event, while the list holds its note. */
    private fun events(panel: InspectorPanel): JScrollPane =
        UIUtil.findComponentsOfType(panel, JScrollPane::class.java).single { pane ->
            UIUtil.findComponentsOfType(pane, JLabel::class.java).any { it.text.startsWith("No events yet") }
        }

    private fun showError(
        panel: InspectorPanel,
        message: String,
        define: List<String>? = null,
        useBaseUrl: String? = null,
    ) {
        panel.javaClass
            .getDeclaredMethod("error", String::class.java, List::class.java, String::class.java)
            .apply { isAccessible = true }
            .invoke(panel, message, define, useBaseUrl)
    }

    /** The line of the error [message] in the event list. */
    private fun errorLine(
        events: JScrollPane,
        message: String,
    ): JTextArea {
        val found = UIUtil.findComponentsOfType(events, JTextArea::class.java).filter { !it.isEditable && it.text == message }
        assertEquals("no error line that is text: $message", 1, found.size)
        return found.single()
    }

    private fun links(events: JScrollPane) = UIUtil.findComponentsOfType(events, ActionLink::class.java).map { it.text }

    private fun pump(
        body: java.io.InputStream,
        handlers: StreamClient.Handlers,
        aborted: java.util.concurrent.atomic.AtomicBoolean,
    ) = runBlocking { StreamClient.pump(body, handlers, aborted) }

    /** Wait for what the panel reads off the UI thread, letting the UI thread take the result. */
    private fun await(job: Job) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(5)
        }
        assertTrue("the panel did not finish reading", job.isCompleted && !job.isCancelled)
    }

    /** What an answer does: the status, and the URL it came from. The tool window's queue does not run in a test. */
    private fun setStatus(
        panel: InspectorPanel,
        text: String,
        status: StreamClient.Status?,
        url: String?,
    ) {
        panel.javaClass
            .getDeclaredMethod("setStatus", String::class.java, StreamClient.Status::class.java, String::class.java)
            .apply { isAccessible = true }
            .invoke(panel, text, status, url)
    }

    /** The form above the event list: the fields and the row of action buttons. */
    private fun form(panel: InspectorPanel) = (panel.layout as BorderLayout).getLayoutComponent(BorderLayout.NORTH) as JComponent

    private fun button(
        panel: InspectorPanel,
        text: String,
    ) = UIUtil.findComponentsOfType(panel, JButton::class.java).single { it.text == text }

    /** The line under the URL field that shows the URL as it is sent, [text] being what it shows. */
    private fun preview(
        panel: InspectorPanel,
        text: String,
    ): JTextArea {
        val found =
            UIUtil
                .findComponentsOfType(
                    form(panel),
                    JTextArea::class.java,
                ).filter { !it.isEditable && it.text == text }
        assertEquals("no preview that is text: $text in ${texts(panel)}", 1, found.size)
        return found.single()
    }

    private fun tabLeaves(text: JTextComponent) {
        for (keys in listOf(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS)) {
            assertEquals(text.parent.getFocusTraversalKeys(keys), text.getFocusTraversalKeys(keys))
        }
    }

    fun `test the client reads a datastar stream as the browser would`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = CopyOnWriteArrayList<String>()
        server.createContext("/api/feed") { exchange ->
            seen +=
                exchange.requestMethod + " " + exchange.requestURI.toString() + " " + exchange.requestHeaders.getFirst("Datastar-Request")
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                out.write(
                    "event: datastar-patch-elements\nid: 7\ndata: selector #a\ndata: elements <div>\ndata: elements </div>\n\n"
                        .toByteArray(),
                )
                out.write("id: fp\n\n: ping\n\n".toByteArray())
                out.write("event: datastar-patch-signals\ndata: signals {\"n\":1}\n\n".toByteArray())
            }
        }
        server.createContext("/plain") { exchange ->
            seen += "accept " + exchange.requestHeaders.getFirst("Accept")
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.responseHeaders.add("datastar-selector", "#x")
            val body = "hello".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val frames = CopyOnWriteArrayList<DatastarFrame>()
            val comments = CopyOnWriteArrayList<String>()
            val statuses = CopyOnWriteArrayList<StreamClient.Status>()
            val done = CountDownLatch(1)
            val client = StreamClient(background)
            client.open(
                "$base/api/feed",
                "GET",
                "{\"q\":\"a b\"}",
                mapOf("X-A" to "1"),
                object : StreamClient.Handlers {
                    override fun onStatus(
                        status: StreamClient.Status,
                        http: String?,
                        contentType: String?,
                    ) {
                        statuses += status
                        if (status == StreamClient.Status.CLOSED) done.countDown()
                    }

                    override fun onFrame(frame: DatastarFrame) {
                        frames += frame
                    }

                    override fun onQuiet(text: String) {
                        comments += text
                    }

                    override fun onError(message: String) = fail(message)
                },
            )
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(StreamClient.Status.CONNECTING, StreamClient.Status.OPEN, StreamClient.Status.CLOSED), statuses)
            assertEquals("GET /api/feed?datastar=%7B%22q%22%3A%22a+b%22%7D true", seen.single())
            assertEquals(2, frames.size)
            assertEquals(mapOf("selector" to "#a", "elements" to "<div>\n</div>"), frames[0].args)
            assertEquals("7", frames[0].id)
            assertEquals(listOf("id: fp", ": ping"), comments)
            assertEquals("{\"n\":1}", frames[1].args["signals"])

            val nonSse = CountDownLatch(1)
            val plain =
                java.util.concurrent.atomic
                    .AtomicReference<StreamClient.NonSseResponse>()
            client.open(
                "$base/plain",
                "POST",
                "{}",
                emptyMap(),
                object : StreamClient.Handlers {
                    override fun onNonSse(response: StreamClient.NonSseResponse) {
                        plain.set(response)
                        nonSse.countDown()
                    }
                },
            )
            assertTrue(nonSse.await(10, TimeUnit.SECONDS))
            assertEquals("hello", plain.get().body)
            assertEquals("200 OK", plain.get().http)
            assertEquals(mapOf("datastar-selector" to "#x"), plain.get().headers)
            assertEquals("accept text/event-stream, text/html, application/json", seen.last())

            val failed = CountDownLatch(1)
            var error: String? = null
            client.open(
                "http://127.0.0.1:1/x",
                "GET",
                "{}",
                emptyMap(),
                object : StreamClient.Handlers {
                    override fun onError(message: String) {
                        error = message
                        failed.countDown()
                    }
                },
            )
            assertTrue(failed.await(10, TimeUnit.SECONDS))
            assertEquals("Connection refused at 127.0.0.1:1. Is the server running?", error)
        } finally {
            server.stop(0)
        }
    }

    /** The cases of the VS Code extension's `streamClient.test.ts`: what arrives is what the curl line shows. */
    fun `test the client sends what the curl line shows`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = CopyOnWriteArrayList<Pair<String, String>>()
        server.createContext("/") { exchange ->
            val uri = exchange.requestURI
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            seen += (uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")) to body
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write("event: datastar-patch-signals\ndata: signals {}\n\n".toByteArray()) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"

            fun send(r: SavedRequest): Pair<Pair<String, String>?, String?> {
                val before = seen.size
                val done = CountDownLatch(1)
                var error: String? = null
                StreamClient(background).open(
                    r.url,
                    r.method,
                    r.signals,
                    Requests.parseHeaderLines(r.headers),
                    object : StreamClient.Handlers {
                        override fun onStatus(
                            status: StreamClient.Status,
                            http: String?,
                            contentType: String?,
                        ) {
                            if (status == StreamClient.Status.CLOSED) done.countDown()
                        }

                        override fun onError(message: String) {
                            error = message
                            done.countDown()
                        }
                    },
                )
                assertTrue(done.await(10, TimeUnit.SECONDS))
                return seen.getOrNull(before) to error
            }

            fun curlParts(line: String): Pair<String, String> {
                val url = Regex("""^curl -N -X \S+ '([^']*)'""").find(line)!!.groupValues[1]
                val data = Regex("""--data-raw '((?:[^']|'\\'')*)'$""").find(line)?.groupValues?.get(1) ?: ""
                return url.removePrefix(base) to data.replace("'\\''", "'")
            }

            val signals = " { \"n\" : 1.0, \"s\": \"\\u00e9 x\" } "
            for (r in listOf(
                SavedRequest("", "$base/api/feed?flag&q=a%20b+c&datastar=old", "GET", signals, "X-A: 1"),
                SavedRequest("", "$base/api/feed?q=1", "POST", signals, ""),
                SavedRequest("", "$base/api/feed", "DELETE", "", ""),
            )) {
                val (got, error) = send(r)
                assertNull(error)
                assertEquals(r.method, curlParts(Requests.toCurl(r)), got)
            }

            assertEquals("/s%C3%B8k", send(SavedRequest("", "$base/s\u00f8k", "POST", "", "")).first?.first)
            assertEquals(
                null to "Not an absolute URL: /api/feed. Start it with http:// or https://, or with {{baseUrl}}.",
                send(SavedRequest("", "/api/feed", "GET", "", "")),
            )
            assertEquals(
                null to "The URL still holds {id}. Fill in the path parameter before sending.",
                send(SavedRequest("", "$base/users/{id}", "GET", "", "")),
            )
            val (blank, notJson) = send(SavedRequest("", "$base/api/feed", "POST", "\u00a0", ""))
            assertNull(blank)
            assertTrue(notJson, notJson!!.startsWith("Signals are not valid JSON: "))
            assertEquals(
                null to "The header Host is the HTTP client's own and cannot be set here.",
                send(SavedRequest("", "$base/api/feed", "GET", "", "Host: elsewhere")),
            )
        } finally {
            server.stop(0)
        }
    }

    fun `test saved requests live in the project and recent ones in the workspace`() {
        val store = RequestStore.getInstance(project)
        assertEquals(emptyList<SavedRequest>(), store.saved())
        store.save(SavedRequest("counter", "{{baseUrl}}/api/counter", "GET", "", ""))
        store.save(SavedRequest("Add", "{{baseUrl}}/api/add", "POST", "{\"n\": 1}", "X-A: 1"))
        assertEquals(listOf("Add", "counter"), store.saved().map { it.name })
        val file = store.requestsFile()!!
        assertTrue(file.path.endsWith("/.streamlord/inspector.json"))
        val text = String(file.contentsToByteArray())
        assertTrue(text, text.contains("\"version\": 1"))
        store.delete("COUNTER")
        assertEquals(listOf("Add"), store.saved().map { it.name })

        val state = InspectorState.getInstance(project)
        state.addRecent(SavedRequest("", "/a", "GET", "", ""))
        state.addRecent(SavedRequest("", "/b", "GET", "", ""))
        assertEquals(listOf("GET /b", "GET /a"), state.recent().map { it.name })
        assertEquals("/b", state.lastUsed()?.url)

        val baseUrl = store.environment().vars.single()
        assertEquals("http://localhost:8080", baseUrl.value)
    }

    fun `test variables come from the env file, which is judged and extended`() {
        val store = RequestStore.getInstance(project)
        assertEquals(
            Requests.Environment(
                listOf(Requests.Variable("baseUrl", "http://localhost:8080", Requests.VariableSource.DEFAULT)),
                emptyList(),
            ),
            store.environment(),
        )
        val (file, extended) = store.defineVariables(listOf("signals"))
        try {
            assertTrue(extended)
            assertTrue(file.path.endsWith("/.streamlord/env.json"))
            assertEquals("{\n  \"baseUrl\": \"http://localhost:8080\",\n  \"signals\": {}\n}\n", String(file.contentsToByteArray()))
            assertEquals(
                listOf(
                    Requests.Variable("baseUrl", "http://localhost:8080", Requests.VariableSource.ENV),
                    Requests.Variable("signals", "{}", Requests.VariableSource.ENV),
                ),
                store.environment().vars,
            )
            WriteCommandAction.runWriteCommandAction(project) { VfsUtil.saveText(file, "{\"csrf\": \"x\"}") }
            assertEquals(
                Requests.Environment(
                    listOf(Requests.Variable("baseUrl", "http://localhost:8080", Requests.VariableSource.DEFAULT)),
                    listOf(".streamlord/env.json is not valid: \"csrf\" is not a known key. Use baseUrl, signals, headers or params."),
                ),
                store.environment(),
            )
        } finally {
            WriteCommandAction.runWriteCommandAction(project) { file.delete(this) }
        }
    }

    fun `test variables follow what an open editor holds, saved or not`() {
        val store = RequestStore.getInstance(project)
        val (file, _) = store.defineVariables(emptyList())
        val documents = FileDocumentManager.getInstance()
        try {
            val document = documents.getDocument(file)!!
            WriteCommandAction.runWriteCommandAction(project) { document.setText("{\"baseUrl\": \"http://unsaved:2\"}") }
            val baseUrl = store.environment().vars.single()
            assertEquals("http://unsaved:2", baseUrl.value)
            store.defineVariables(listOf("signals"))
            assertEquals("{\"baseUrl\": \"http://unsaved:2\",\n  \"signals\": {}\n}", document.text)
            assertEquals("{\n  \"baseUrl\": \"http://localhost:8080\"\n}\n", String(file.contentsToByteArray()))
        } finally {
            documents.saveAllDocuments()
            WriteCommandAction.runWriteCommandAction(project) { file.delete(this) }
        }
    }

    fun `test routes get a gutter marker`() {
        myFixture.configureByText(
            "Api.kt",
            """
            fun Route.api() {
              route("/api") {
                get("/counter") { }
              }
            }
            @RequestMapping("/x")
            class C {
              @PostMapping("/y")
              fun y() = 1
            }
            """.trimIndent(),
        )
        val texts = myFixture.findAllGutters().mapNotNull { it.tooltipText }.sorted()
        assertEquals(listOf("Open in Stream Inspector · GET /api/counter", "Open in Stream Inspector · POST /x/y"), texts)
    }

    // A tooltip is HTML, and the requests file's path is the project's shared settings: text there.
    fun `test the Save tooltip shows the requests file path as text`() {
        val settings = StreamlordSettings.getInstance(project)
        val before = settings.state.requestsFile
        settings.state.requestsFile = "<b>x</b>/inspector.json"
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            val tip = button(panel, "Save").toolTipText
            assertFalse(tip, "<b>" in tip)
            assertTrue(tip, "&lt;b&gt;x&lt;/b&gt;" in tip)
        } finally {
            settings.state.requestsFile = before
        }
    }

    // The gutter's tooltip is HTML, and a route's path is the project's code: a cloned project's `get("/<b>x</b>")` is text there.
    fun `test a route's tooltip shows its path as text`() {
        myFixture.configureByText("Api.kt", "fun Route.api() {\n  get(\"/<b>x</b>\") { }\n}")
        val tooltip = myFixture.findAllGutters().mapNotNull { it.tooltipText }.single { "Stream Inspector" in it }
        assertEquals("Open in Stream Inspector · GET /&lt;b&gt;x&lt;/b&gt;", tooltip)
    }

    /** A process the test writes the output of, as a run configuration's would arrive. */
    private class FakeProcess : ProcessHandler() {
        override fun destroyProcessImpl() = notifyProcessTerminated(0)

        override fun detachProcessImpl() = notifyProcessDetached()

        override fun detachIsDefault() = false

        override fun getProcessInput(): java.io.OutputStream? = null

        fun print(text: String) = notifyTextAvailable(text, ProcessOutputTypes.STDOUT)
    }

    fun `test a server the project starts says where it listens and what went wrong`() {
        val servers = RunningServers()
        var changes = 0
        servers.onChange(testRootDisposable) { changes++ }
        val process = FakeProcess()
        servers.track("Orders (dev)", process)
        process.startNotify()
        process.print("\u001B[32m INFO\u001B[0;39m Starting Application\n2026-10-06 INFO Tomcat started on port 90")
        assertEquals(null, servers.current())
        process.print("90 (http) with context path '/'\n")
        assertEquals(RunningServer("http://localhost:9090", "Orders (dev)"), servers.current())
        val since = System.currentTimeMillis()
        process.print("INFO all is well\n\u001B[33m WARN\u001B[0;39m Resolved [MissingServletRequestParameterException]\n")
        assertEquals(listOf(" WARN Resolved [MissingServletRequestParameterException]"), servers.problemsSince(since))
        process.destroyProcess()
        process.waitFor()
        assertEquals(null, servers.current())
        assertEquals(2, changes)
    }

    // The list steps through its items by their number, so it is never opened without one.
    fun `test no list of variables is offered where none fits`() {
        val token = Requests.Variable("token", "abc", Requests.VariableSource.DEFAULT)
        assertNull(Requests.variableCompletions("{{", 2, Requests.Field.URL, emptyList()))
        assertNull(Requests.variableCompletions("{{zz", 4, Requests.Field.URL, listOf(token)))
    }

    fun `test output that does not end its line is kept to its start, and the next line is read`() {
        val servers = RunningServers()
        val run = RunningServers.Run("Orders (dev)")
        repeat(200) { servers.read(run, "#".repeat(8192)) }
        assertTrue("${run.partial.length} characters kept", run.partial.length <= 20_000)
        servers.read(run, "\nTomcat started on port 9090 (http) with context path '/'\n")
        assertEquals("http://localhost:9090", run.url)
    }

    // A folder of the file's name is a file that cannot be read, as one the user may not read is, or one deleted outside the IDE.
    fun `test a requests file or a variables file that cannot be read is said, and a save is refused`() {
        val store = RequestStore.getInstance(project)
        for (path in listOf(Requests.REQUESTS_FILE, Requests.ENV_FILE)) {
            WriteCommandAction.runWriteCommandAction(project) { VfsUtil.createDirectoryIfMissing(store.baseDir()!!, path) }
            try {
                val panel = InspectorPanel(project, testRootDisposable)
                await(panel.pushRequests(null))
                assertEquals(notes(panel).toString(), 1, notes(panel).count { it.startsWith("$path cannot be read: ") })
                if (path == Requests.REQUESTS_FILE) {
                    val refused = assertFailsWith<IllegalStateException> { store.save(SavedRequest("feed", "/feed", "GET", "", "")) }
                    assertTrue(refused.message, refused.message!!.startsWith("$path cannot be read: "))
                }
            } finally {
                remove(path)
            }
        }
    }

    fun `test a running server is the baseUrl unless the env file sets one`() {
        val process = FakeProcess()
        RunningServers.getInstance(project).track("Orders (dev)", process)
        process.startNotify()
        process.print("Tomcat started on port 9090 (http) with context path '/'\n")
        val store = RequestStore.getInstance(project)
        try {
            assertEquals(
                Requests.Variable("baseUrl", "http://localhost:9090", Requests.VariableSource.RUNNING, "Orders (dev)"),
                store.environment().vars.single(),
            )
            val (file, changed) = store.useBaseUrl("http://localhost:9103")
            assertTrue(changed)
            FileDocumentManager.getInstance().saveAllDocuments()
            assertEquals("{\n  \"baseUrl\": \"http://localhost:9103\"\n}\n", String(file.contentsToByteArray()))
            assertEquals(
                Requests.VariableSource.ENV,
                store
                    .environment()
                    .vars
                    .single()
                    .source,
            )
            WriteCommandAction.runWriteCommandAction(project) { file.delete(this) }
        } finally {
            process.destroyProcess()
            process.waitFor()
        }
    }

    fun `test the client tries the IPv6 loopback when localhost refuses`() {
        /*
         * Another program can bind the server's port on 127.0.0.1 by number while the test runs, as OrbStack
         * does for a container's port. The client then rightly takes that program's answer and has nothing to
         * fall back from (#524), so a port found taken that way is given up for another.
         */
        repeat(5) {
            val server =
                try {
                    HttpServer.create(InetSocketAddress(java.net.InetAddress.getByName("::1"), 0), 0)
                } catch (_: java.io.IOException) {
                    return // No IPv6 loopback on this machine, so nothing to fall back to.
                }
            server.createContext("/v6") { exchange ->
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { it.write("event: datastar-patch-signals\ndata: signals {\"v6\":true}\n\n".toByteArray()) }
            }
            server.start()
            try {
                val frames = CopyOnWriteArrayList<DatastarFrame>()
                val errors = CopyOnWriteArrayList<String>()
                val done = CountDownLatch(1)
                StreamClient(background).open(
                    "http://localhost:${server.address.port}/v6",
                    "GET",
                    "{}",
                    emptyMap(),
                    object : StreamClient.Handlers {
                        override fun onFrame(frame: DatastarFrame) {
                            frames += frame
                        }

                        override fun onError(message: String) {
                            errors += message
                        }

                        override fun onStatus(
                            status: StreamClient.Status,
                            http: String?,
                            contentType: String?,
                        ) {
                            if (status == StreamClient.Status.CLOSED) done.countDown()
                        }
                    },
                )
                assertTrue(done.await(10, TimeUnit.SECONDS))
                val taken = runCatching { java.net.Socket().use { it.connect(InetSocketAddress("127.0.0.1", server.address.port), 1000) } }
                if (frames.isEmpty() && taken.isSuccess) return@repeat
                assertEquals(emptyList<String>(), errors)
                assertEquals(listOf("{\"v6\":true}"), frames.map { it.args["signals"] })
                return
            } finally {
                server.stop(0)
            }
        }
        fail("Another program listened on 127.0.0.1 at every port the IPv6 server took")
    }

    /**
     * A connection that is never answered times out, and says so; refused would send the user looking
     * for a server that is not running when one may hold the port and not answer.
     */
    fun `test a connection that times out says it timed out`() {
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        val held = mutableListOf<java.io.Closeable>()

        /** Whether a connect to [port] times out; a connect that succeeds is kept open in [held]. */
        fun timesOut(port: Int): Boolean {
            val socket = java.net.Socket()
            return try {
                socket.connect(InetSocketAddress(loopback, port), 300)
                held += socket
                false
            } catch (_: java.net.SocketTimeoutException) {
                socket.close()
                true
            } catch (_: java.net.ConnectException) {
                socket.close()
                false
            }
        }
        try {
            // macOS lets a connect to a socket bound and not listening time out; Linux refuses it.
            val bound = java.net.Socket()
            held += bound
            bound.bind(InetSocketAddress(loopback, 0))
            var port = bound.localPort
            if (!timesOut(port)) {
                // Linux drops a connect to a listener whose queue is full, which macOS refuses.
                val full = java.net.ServerSocket(0, 1, loopback).also { held += it }
                port = full.localPort
                if ((1..50).none { timesOut(port) }) fail("No connect to a full listener timed out")
            }
            val failed = CountDownLatch(1)
            var error: String? = null
            StreamClient(background, java.time.Duration.ofSeconds(1)).open(
                "http://localhost:$port/x",
                "GET",
                "{}",
                emptyMap(),
                object : StreamClient.Handlers {
                    override fun onError(message: String) {
                        error = message
                        failed.countDown()
                    }
                },
            )
            assertTrue(failed.await(30, TimeUnit.SECONDS))
            assertEquals("Connection timed out at localhost:$port.", error)
        } finally {
            held.forEach { it.close() }
        }
    }

    private fun readRequest(socket: java.net.Socket) {
        val input = socket.getInputStream().bufferedReader()
        var line = input.readLine()
        while (!line.isNullOrEmpty()) line = input.readLine()
    }

    private fun send(
        socket: java.net.Socket,
        text: String,
    ) = socket.getOutputStream().run {
        write(text.toByteArray())
        flush()
    }

    /** Closed with a reset, as a server that aborts the connection or whose process dies closes it. */
    private fun reset(socket: java.net.Socket) {
        socket.setSoLinger(true, 0)
        socket.close()
    }

    private val sseChunked = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
    private val oneEvent = "event: datastar-patch-signals\ndata: signals {\"n\":1}\n\n"

    private fun chunk(text: String) = "${Integer.toHexString(text.toByteArray().size)}\r\n$text\r\n"

    /** What the inspector shows for [url]: the frames that came and the errors, once the request has closed. */
    private fun outcome(
        url: String,
        client: StreamClient = StreamClient(background),
    ): String {
        val frames = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        val closed = CountDownLatch(1)
        client.open(
            url,
            "GET",
            "{}",
            emptyMap(),
            object : StreamClient.Handlers {
                override fun onFrame(frame: DatastarFrame) {
                    frames += frame.args["signals"] ?: frame.event
                }

                override fun onError(message: String) {
                    errors += message
                }

                override fun onStatus(
                    status: StreamClient.Status,
                    http: String?,
                    contentType: String?,
                ) {
                    if (status == StreamClient.Status.CLOSED) closed.countDown()
                }
            },
        )
        assertTrue("$url did not close", closed.await(30, TimeUnit.SECONDS))
        return "frames $frames, errors $errors"
    }

    /**
     * Each way a request fails is said in the words the two editors share, and says what happened:
     * a server that took the connection is there, and a stream cut short did not end.
     */
    fun `test each way a request fails says what happened`() {
        FailingServers().use { servers ->
            val closes = servers.serve { readRequest(it) }
            val resets =
                servers.serve {
                    readRequest(it)
                    reset(it)
                }
            val endsMidStream =
                servers.serve {
                    readRequest(it)
                    send(it, sseChunked + chunk(oneEvent))
                    Thread.sleep(300)
                }
            val resetsMidStream =
                servers.serve {
                    readRequest(it)
                    send(it, sseChunked + chunk(oneEvent))
                    Thread.sleep(300)
                    reset(it)
                }
            // No length and no chunks: the close is the only end such a stream has.
            val endsByClose =
                servers.serve {
                    readRequest(it)
                    send(it, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n$oneEvent")
                    Thread.sleep(300)
                }
            // A server without TLS answers what it cannot read at once, as Tomcat and Netty do.
            val plain =
                servers.serve {
                    it.getInputStream().read(ByteArray(4096))
                    send(it, "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                }
            // Another service on the port, which answers in a protocol of its own.
            val notHttp =
                servers.serve {
                    readRequest(it)
                    send(it, "SSH-2.0-OpenSSH_9.6\r\n")
                }
            val expected =
                linkedMapOf(
                    "http://no-such-host.invalid:8080/x" to "frames [], errors [Host not found: no-such-host.invalid.]",
                    "http://127.0.0.1:$notHttp/x" to
                        "frames [], errors [The server at 127.0.0.1:$notHttp answered with something that is not HTTP.]",
                    "http://127.0.0.1:$closes/x" to
                        "frames [], errors [The server at 127.0.0.1:$closes closed the connection without answering.]",
                    "http://127.0.0.1:$resets/x" to
                        "frames [], errors [The server at 127.0.0.1:$resets closed the connection without answering.]",
                    "http://127.0.0.1:$endsMidStream/x" to
                        "frames [{\"n\":1}], errors [The server at 127.0.0.1:$endsMidStream closed the connection " +
                        "before the response ended.]",
                    "http://127.0.0.1:$resetsMidStream/x" to
                        "frames [{\"n\":1}], errors [The server at 127.0.0.1:$resetsMidStream closed the connection " +
                        "before the response ended.]",
                    "http://127.0.0.1:$endsByClose/x" to "frames [{\"n\":1}], errors []",
                    "https://127.0.0.1:$plain/x" to
                        "frames [], errors [The server at 127.0.0.1:$plain answered without TLS. Is the URL meant to start with http://?]",
                )
            assertEquals(
                expected.map { (url, says) -> "$url: $says" }.joinToString("\n"),
                expected.keys.joinToString("\n") { "$it: ${outcome(it)}" },
            )
        }
    }

    /**
     * Once the connection is open, only the server or Stop ends the request: a stream may be quiet,
     * and its head slow, for far longer than a connection may take to open.
     */
    fun `test a slow head and a quiet stream are waited for`() {
        FailingServers().use { servers ->
            val slowHead =
                servers.serve {
                    readRequest(it)
                    Thread.sleep(1500)
                    send(it, sseChunked + chunk(oneEvent) + "0\r\n\r\n")
                }
            val quiet =
                servers.serve {
                    readRequest(it)
                    send(it, sseChunked + chunk(oneEvent))
                    Thread.sleep(1500)
                    send(it, chunk(oneEvent.replace("1", "2")) + "0\r\n\r\n")
                }
            val client = StreamClient(background, java.time.Duration.ofMillis(500))
            assertEquals("frames [{\"n\":1}], errors []", outcome("http://127.0.0.1:$slowHead/x", client))
            assertEquals("frames [{\"n\":1}, {\"n\":2}], errors []", outcome("http://127.0.0.1:$quiet/x", client))
        }
    }

    /**
     * A listener whose queue is full: macOS resets a connect to it, so a server is there and busy, not
     * missing. macOS chooses which connect it resets, so a real listener cannot make the test certain;
     * the failure here is the one the JDK throws for such a connect, recorded from it. A reset after
     * the connection opened is a real socket in the test of each way a request fails, and says the
     * server closed it.
     */
    fun `test a connection reset as it opens says something listens there`() {
        val reset = java.net.SocketException("Connection reset by peer (connect failed)")
        assertEquals(
            "Connection reset at 127.0.0.1:9 as it opened. Something listens there but did not take the connection.",
            StreamClient.describe(StreamClient.connectFailed(reset, "http://127.0.0.1:9/x")),
        )
    }

    /**
     * The test platform trusts every certificate, and the IDE asks the user about one it does not, so
     * the client here trusts the JDK's own store, as when the user declines.
     */
    fun `test a certificate that is not trusted says so`() {
        val dir =
            java.nio.file.Files
                .createTempDirectory("streamlord-tls")
        try {
            val store = dir.resolve("self-signed.p12").toString()
            val keytool =
                java.nio.file.Path
                    .of(System.getProperty("java.home"), "bin", "keytool")
                    .toString()
            val made =
                ProcessBuilder(
                    listOf(keytool, "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-dname", "CN=localhost", "-validity", "2") +
                        listOf("-storetype", "PKCS12", "-keystore", store, "-storepass", "changeit"),
                ).redirectErrorStream(true).start()
            assertEquals(made.inputStream.bufferedReader().readText(), 0, made.waitFor())
            val password = "changeit".toCharArray()
            val keys =
                java.security.KeyStore
                    .getInstance("PKCS12")
                    .apply {
                        java.io
                            .File(store)
                            .inputStream()
                            .use { load(it, password) }
                    }
            val keyManagers =
                javax.net.ssl.KeyManagerFactory
                    .getInstance(
                        javax.net.ssl.KeyManagerFactory
                            .getDefaultAlgorithm(),
                    ).apply { init(keys, password) }
                    .keyManagers
            val tls =
                javax.net.ssl.SSLContext
                    .getInstance("TLS")
                    .apply { init(keyManagers, null, null) }
            tls.serverSocketFactory.createServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
                Thread { runCatching { server.accept().use { (it as javax.net.ssl.SSLSocket).startHandshake() } } }.apply {
                    isDaemon = true
                    start()
                }
                val url = "https://127.0.0.1:${server.localPort}/x"
                val jdkTrust =
                    javax.net.ssl.SSLContext
                        .getInstance("TLS")
                        .apply { init(null, null, null) }
                assertEquals(
                    "frames [], errors [The certificate of 127.0.0.1:${server.localPort} is not trusted.]",
                    outcome(url, StreamClient(background, tls = jdkTrust)),
                )
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    /**
     * A connection hands over bytes in whatever pieces it likes, so a character can arrive in two
     * reads, and the server may send a byte that is not UTF-8 at all. The browser's decoder keeps
     * the one and replaces the other; the stream carries on either way.
     */
    fun `test a character split between reads, and a byte that is not UTF-8, reach the frame`() {
        val bytes =
            "event: datastar-patch-elements\ndata: elements <p>blåbær \uD83E\uDED0</p>\n\n".toByteArray() +
                "event: datastar-patch-signals\ndata: signals {\"s\":\"".toByteArray() +
                byteArrayOf(0xFF.toByte()) +
                "\"}\n\n".toByteArray()
        val frames = pumped(bytes)
        assertEquals(listOf("datastar-patch-elements", "datastar-patch-signals"), frames.map { it.event })
        assertEquals("<p>blåbær \uD83E\uDED0</p>", frames[0].args["elements"])
        assertEquals("{\"s\":\"\uFFFD\"}", frames[1].args["signals"])
    }

    /** A byte order mark opens the body, not the first field's name. */
    fun `test a byte order mark at the start of the stream is not part of the event name`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bytes = bom + "event: datastar-patch-signals\ndata: signals {}\n\n".toByteArray()
        assertEquals(listOf("datastar-patch-signals"), pumped(bytes).map { it.event })
    }

    /** By status and Content-Type, as the client reads a response, not by what the body looks like. */
    fun `test a response is read as a stream as the client reads it`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/no-type") { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write("data: x\n\n".toByteArray()) }
        }
        server.createContext("/missing") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(404, 0)
            exchange.responseBody.use { it.write("data: x\n\n".toByteArray()) }
        }
        server.createContext("/big") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out -> repeat(2048) { out.write(ByteArray(1024) { 'x'.code.toByte() }) } }
        }
        server.createContext("/exact") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out -> repeat(1024) { out.write(ByteArray(1024) { 'x'.code.toByte() }) } }
        }
        // Two values: fetch joins them, so the second makes this HTML and not a stream.
        server.createContext("/two-types") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write("data: x\n\n".toByteArray()) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"

            fun open(path: String): Pair<List<DatastarFrame>, StreamClient.NonSseResponse?> {
                val frames = CopyOnWriteArrayList<DatastarFrame>()
                val nonSse =
                    java.util.concurrent.atomic
                        .AtomicReference<StreamClient.NonSseResponse>()
                val done = CountDownLatch(1)
                StreamClient(background).open(
                    "$base$path",
                    "GET",
                    "{}",
                    emptyMap(),
                    object : StreamClient.Handlers {
                        override fun onStatus(
                            status: StreamClient.Status,
                            http: String?,
                            contentType: String?,
                        ) {
                            if (status == StreamClient.Status.CLOSED) done.countDown()
                        }

                        override fun onFrame(frame: DatastarFrame) {
                            frames += frame
                        }

                        override fun onNonSse(response: StreamClient.NonSseResponse) = nonSse.set(response)
                    },
                )
                assertTrue(done.await(10, TimeUnit.SECONDS))
                return frames to nonSse.get()
            }
            assertEquals(listOf("message"), open("/no-type").first.map { it.event })
            val (missingFrames, missing) = open("/missing")
            assertEquals(emptyList<DatastarFrame>(), missingFrames)
            assertTrue(missing!!.http.startsWith("404"))
            assertEquals("Not read: the client reads no body with a 404, and a stream may never end.", missing.body)
            assertEquals("x".repeat(Requests.NON_STREAM_LIMIT) + Requests.NON_STREAM_CUT, open("/big").second!!.body)
            assertEquals("x".repeat(Requests.NON_STREAM_LIMIT), open("/exact").second!!.body)
            val (twoFrames, two) = open("/two-types")
            assertEquals(emptyList<DatastarFrame>(), twoFrames)
            assertEquals("text/event-stream, text/html", two!!.contentType)
        } finally {
            server.stop(0)
        }
    }

    /** Comments after the last message come back when the stream ends, through the parser's finish. */
    fun `test the comments that end a stream after its last message are shown`() {
        val comments = CopyOnWriteArrayList<String>()
        pump(
            "data: x\n\n: bye\n".byteInputStream(),
            object : StreamClient.Handlers {
                override fun onQuiet(text: String) {
                    comments += text
                }
            },
            java.util.concurrent.atomic
                .AtomicBoolean(false),
        )
        assertEquals(listOf(": bye"), comments)
    }

    /** Every frame [StreamClient.pump] reads from [bytes], handed over one byte per read. */
    private fun pumped(bytes: ByteArray): List<DatastarFrame> {
        val trickle =
            object : java.io.InputStream() {
                private var next = 0

                override fun read(): Int = if (next < bytes.size) bytes[next++].toInt() and 0xFF else -1

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (len == 0) return 0
                    val c = read()
                    if (c < 0) return -1
                    b[off] = c.toByte()
                    return 1
                }
            }
        val frames = CopyOnWriteArrayList<DatastarFrame>()
        pump(
            trickle,
            object : StreamClient.Handlers {
                override fun onFrame(frame: DatastarFrame) {
                    frames += frame
                }
            },
            java.util.concurrent.atomic
                .AtomicBoolean(false),
        )
        return frames
    }

    fun `test a save over a requests file that is not JSON is refused, so nothing in it is lost`() {
        val store = RequestStore.getInstance(project)
        store.save(SavedRequest("a", "/a", "GET", "", ""))
        val file = store.requestsFile()!!
        // A byte order mark and a trailing comma: the file is not JSON, and would read as empty.
        val broken = "\uFEFF" + String(file.contentsToByteArray()).replace("}\n  ]", "},\n  ]")
        WriteCommandAction.runWriteCommandAction(project) { VfsUtil.saveText(file, broken) }
        try {
            val read = store.read()
            assertEquals(emptyList<SavedRequest>(), read.requests)
            assertTrue(read.error!!, read.error!!.startsWith(".streamlord/inspector.json is not valid JSON"))
            val e = assertFailsWith<IllegalStateException> { store.save(SavedRequest("b", "/b", "GET", "", "")) }
            assertTrue(e.message!!, "not lost" in e.message!!)
            assertEquals(broken, String(file.contentsToByteArray()))
        } finally {
            // The project is shared with the other tests, which read this file.
            WriteCommandAction.runWriteCommandAction(project) { VfsUtil.saveText(file, "{\"version\": 1, \"requests\": []}\n") }
        }
    }

    fun `test a requests file path that leaves the project falls back to the default, and a save says so`() {
        val store = RequestStore.getInstance(project)
        val settings = StreamlordSettings.getInstance(project)
        settings.state.requestsFile = "../elsewhere/inspector.json"
        try {
            assertEquals(Requests.REQUESTS_FILE, store.requestsPath())
            val e = assertFailsWith<IllegalStateException> { store.save(SavedRequest("a", "/a", "GET", "", "")) }
            assertTrue(e.message!!, "leaves the project" in e.message!!)
        } finally {
            settings.state.requestsFile = Requests.REQUESTS_FILE
        }
    }

    fun `test a save and a delete keep what else a hand-written requests file holds`() {
        val store = RequestStore.getInstance(project)
        val file = write(Requests.REQUESTS_FILE, HAND_WRITTEN)
        try {
            assertEquals(listOf("feed", "plain"), store.saved().map { it.name })
            assertEquals(listOf("Request 2 in .streamlord/inspector.json is not read: it has no \"url\"."), store.read().skipped)

            store.save(SavedRequest("alpha", "/a", "GET", "", ""))
            val withAlpha =
                HAND_WRITTEN.replace(
                    "    {\n      \"name\": \"feed\"",
                    "    ${entry("alpha", "/a")},\n    {\n      \"name\": \"feed\"",
                )
            assertEquals(withAlpha, String(file.contentsToByteArray()))

            val feed = store.saved().single { it.name == "feed" }
            assertEquals(SavedRequest("feed", "{{baseUrl}}/feed", "POST", "{ \"search\": \"ash\", \"n\": 1.0 }", "X-Id: 7"), feed)
            store.save(feed.copy(url = "{{baseUrl}}/feed2"))
            val withFeed2 = withAlpha.replace("\"url\": \"{{baseUrl}}/feed\"", "\"url\": \"{{baseUrl}}/feed2\"")
            assertEquals(withFeed2, String(file.contentsToByteArray()))

            store.delete("PLAIN")
            assertEquals(
                withFeed2.replace(",\n    { \"name\": \"plain\", \"url\": \"http://h/feed\" }", ""),
                String(file.contentsToByteArray()),
            )
            store.delete("alpha")
            store.delete("feed")
            val left =
                "{\n  \"version\": 1,\n  \"team\": \"blue\",\n  \"requests\": [\n    { \"name\": \"no url here\" }\n  ]\n}\n"
            assertEquals(left, String(file.contentsToByteArray()))
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test a save of an unchanged request leaves the file as it is, bytes and stamp`() {
        val store = RequestStore.getInstance(project)
        val file = write(Requests.REQUESTS_FILE, HAND_WRITTEN)
        try {
            val stamp = file.modificationStamp
            for (request in store.saved()) store.save(request)
            assertEquals(HAND_WRITTEN, String(file.contentsToByteArray()))
            assertEquals(stamp, file.modificationStamp)
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test a delete of a name that is not saved leaves the file as it is, and creates none`() {
        val store = RequestStore.getInstance(project)
        remove(Requests.REQUESTS_FILE)
        store.delete("nowhere")
        assertNull(store.requestsFile())

        val file = write(Requests.REQUESTS_FILE, HAND_WRITTEN)
        try {
            val stamp = file.modificationStamp
            store.delete("nowhere")
            assertEquals(HAND_WRITTEN, String(file.contentsToByteArray()))
            assertEquals(stamp, file.modificationStamp)
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test a requests file that is a list is not written over`() {
        val store = RequestStore.getInstance(project)
        val list = "[{\"name\": \"a\", \"url\": \"/a\"}]\n"
        val file = write(Requests.REQUESTS_FILE, list)
        val reason = ".streamlord/inspector.json is not a requests file: it must be an object with a \"requests\" list."
        try {
            assertEquals(reason, store.read().error)
            assertEquals(emptyList<SavedRequest>(), store.saved())
            val saved = assertFailsWith<IllegalStateException> { store.save(SavedRequest("b", "/b", "GET", "", "")) }
            assertEquals("$reason Fix the file before saving, so the requests in it are not lost.", saved.message)
            val deleted = assertFailsWith<IllegalStateException> { store.delete("a") }
            assertEquals("$reason Fix the file before saving, so the requests in it are not lost.", deleted.message)
            assertEquals(list, String(file.contentsToByteArray()))
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test the variables file cannot be made the requests file`() {
        val store = RequestStore.getInstance(project)
        val settings = StreamlordSettings.getInstance(project)
        val variables = "{\n  \"baseUrl\": \"http://localhost:9090\"\n}\n"
        val env = write(Requests.ENV_FILE, variables)
        remove(Requests.REQUESTS_FILE)
        val refused = "The requests file cannot be .streamlord/env.json: that file holds the variables. Nothing was saved."
        try {
            for (path in listOf(
                ".streamlord/env.json",
                "./.streamlord/env.json",
                ".Streamlord/ENV.json",
                ".streamlord/./env.json",
                ".streamlord//env.json",
            )) {
                settings.state.requestsFile = path
                assertEquals(Requests.REQUESTS_FILE, store.requestsPath())
                val saved = assertFailsWith<IllegalStateException> { store.save(SavedRequest("a", "/a", "GET", "", "")) }
                assertEquals(refused, saved.message)
                val deleted = assertFailsWith<IllegalStateException> { store.delete("a") }
                assertEquals(refused, deleted.message)
                assertEquals(variables, String(env.contentsToByteArray()))
                assertNull(store.requestsFile())
            }
        } finally {
            settings.state.requestsFile = Requests.REQUESTS_FILE
            remove(Requests.ENV_FILE)
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test the panel names the entries of the requests file that are not read`() {
        write(Requests.REQUESTS_FILE, "{\"requests\": [7, {\"name\": \"feed\", \"url\": \"/feed\"}, {\"name\": \"no url\"}]}")
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(null))
            val skipped =
                "Request 1 in .streamlord/inspector.json is not read: it is not an object.\n" +
                    "Request 3 in .streamlord/inspector.json is not read: it has no \"url\"."
            assertTrue(telling(panel, skipped).isVisible)
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test the panel says why a requests file is not read`() {
        write(Requests.REQUESTS_FILE, "[]")
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(null))
            val reason = ".streamlord/inspector.json is not a requests file: it must be an object with a \"requests\" list."
            assertTrue(telling(panel, reason).isVisible)
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test the panel says nothing about a requests file that reads cleanly`() {
        write(Requests.REQUESTS_FILE, "{\"requests\": [{\"name\": \"feed\", \"url\": \"/feed\"}, {\"name\": \"no url\"}]}")
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(null))
            val area = telling(panel, "Request 2 in .streamlord/inspector.json is not read: it has no \"url\".")
            assertTrue(area.isVisible)

            // Once the file is put right, what was said about it goes, and the area with it.
            write(Requests.REQUESTS_FILE, "{\"requests\": [{\"name\": \"feed\", \"url\": \"/feed\"}]}")
            await(panel.pushRequests(null))
            assertFalse(notes(panel).toString(), notes(panel).any(::aboutTheRequestsFile))
            assertEquals("", area.text)
            assertFalse(area.isVisible)
            assertNoEmptyAreaShows(panel)

            remove(Requests.REQUESTS_FILE)
            val fresh = InspectorPanel(project, testRootDisposable)
            await(fresh.pushRequests(null))
            assertFalse(notes(fresh).toString(), notes(fresh).any(::aboutTheRequestsFile))
            assertNoEmptyAreaShows(fresh)
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    // The default file is what the list then shows, and nothing else said so before a Save was refused.
    fun `test the panel says first when the setting names a path with a problem`() {
        val store = RequestStore.getInstance(project)
        val settings = StreamlordSettings.getInstance(project)
        val problem = "The requests file ../elsewhere/inspector.json leaves the project: use a path without .. in it."
        val skipped = "Request 1 in .streamlord/inspector.json is not read: it is not an object."
        write(Requests.REQUESTS_FILE, "{\"requests\": [7, {\"name\": \"feed\", \"url\": \"/feed\"}]}")
        try {
            assertNull(store.requestsPathProblem())
            settings.state.requestsFile = "../elsewhere/inspector.json"
            assertEquals(problem, store.requestsPathProblem())
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(null))
            val area = telling(panel, "$problem The default file is shown.\n$skipped")
            assertTrue(area.isVisible)

            write(Requests.REQUESTS_FILE, "[]")
            await(panel.pushRequests(null))
            val reason = ".streamlord/inspector.json is not a requests file: it must be an object with a \"requests\" list."
            assertEquals("$problem The default file is shown.\n$reason", area.text)

            remove(Requests.REQUESTS_FILE)
            await(panel.pushRequests(null))
            assertEquals("$problem The default file is shown.", area.text)
            assertTrue(area.isVisible)

            settings.state.requestsFile = ".streamlord/./env.json"
            assertEquals("The requests file cannot be .streamlord/env.json: that file holds the variables.", store.requestsPathProblem())
            await(panel.pushRequests(null))
            assertEquals(
                "The requests file cannot be .streamlord/env.json: that file holds the variables. The default file is shown.",
                area.text,
            )

            settings.state.requestsFile = ""
            assertNull(store.requestsPathProblem())
            await(panel.pushRequests(null))
            assertEquals("", area.text)
            assertFalse(area.isVisible)
        } finally {
            settings.state.requestsFile = Requests.REQUESTS_FILE
            remove(Requests.REQUESTS_FILE)
        }
    }

    // IntelliJ's message alert, its default on every OS, reads a message as HTML, and a saved name comes from a file the project shares.
    fun `test the Delete dialog shows a saved name as text`() {
        val name = "<b>x</b><img src='http://127.0.0.1:1/d'>"
        val forged = SavedRequest(name, "/a", "GET", "", "")
        RequestStore.getInstance(project).save(forged)
        val asked = ArrayList<String>()
        val dialog =
            TestDialogManager.setTestDialog { message ->
                asked += message
                Messages.NO
            }
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(forged))
            button(panel, "Delete").doClick()
            val message = asked.single()
            // HTML on both paths, so the name is escaped on each: the alert reads every message as HTML, and the dialog one that opens with <html>.
            assertTrue(message, message.startsWith("<html>"))
            assertFalse(message, "<b>" in message || "<img" in message)
            assertTrue(message, StringUtil.escapeXmlEntities(name) in message)
        } finally {
            TestDialogManager.setTestDialog(dialog)
            remove(Requests.REQUESTS_FILE)
        }
    }

    // Swing renders a label whose text starts with <html> as HTML and fetches its images; an event name or a saved name must not.
    fun `test the panel shows server text and shared names as text, never as Swing HTML`() {
        val store = RequestStore.getInstance(project)
        store.save(SavedRequest("<html><b>x</b><img src='http://127.0.0.1:1/beacon'>", "/a", "GET", "", ""))
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        // The name of a data line is the server's too: `data: <html><img src=...> v` names a row of the card.
        val frame =
            DatastarFrame(
                "<html><b>forged</b><img src='http://127.0.0.1:1/b'>",
                "1",
                null,
                mapOf("elements" to "<p>x</p>", "<html><img src='http://127.0.0.1:1/k'>" to "v"),
                "",
                0L,
            )
        panel.javaClass
            .getDeclaredMethod("addFrame", DatastarFrame::class.java)
            .apply { isAccessible = true }
            .invoke(panel, frame)
        panel.javaClass
            .getDeclaredMethod(
                "addQuiet",
                String::class.java,
            ).apply { isAccessible = true }
            .invoke(panel, "<html><img src='x'>")
        // The request list, not the method list beside it.
        val list =
            UIUtil.findComponentsOfType(panel, JComboBox::class.java).first { combo ->
                (0 until combo.itemCount).any { combo.getItemAt(it).toString().startsWith("<html>") }
            }

        @Suppress("UNCHECKED_CAST")
        val renderer = list.renderer as ListCellRenderer<Any>
        // One component renders every entry in turn, so what it shows is read as each is rendered.
        val rendered =
            (0 until list.itemCount).map {
                val c = renderer.getListCellRendererComponent(JList<Any>(), list.getItemAt(it), it, false, false) as JLabel
                c.text to c.getClientProperty("html")
            }
        assertTrue(rendered.any { it.first.startsWith("<html>") })
        for ((text, html) in rendered) assertNull(text, html)
        val labels = UIUtil.findComponentsOfType(panel, JLabel::class.java)
        assertTrue(labels.any { it.text.startsWith("<html>") })
        for (c in labels) assertNull(c.text, c.getClientProperty("html"))
    }

    fun `test the signal store follows the client, leaf by leaf and reading the flag as the client reads it`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }

        fun patch(
            signals: String,
            onlyIfMissing: String? = null,
        ) {
            val args = listOfNotNull("signals" to signals, onlyIfMissing?.let { "onlyIfMissing" to it }).toMap()
            apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, args, "", 0L))
        }
        patch("""{"user":{"name":"a"},"list":[1,2]}""")
        patch("""{"user":{"name":"b","age":1},"list":{"0":9,"2":3}}""", "true ")
        val store = UIUtil.findComponentsOfType(panel, JBTextArea::class.java).single { it.text.startsWith("{\n") }
        assertEquals("""{"user":{"name":"a","age":1},"list":[1,2,3]}""", JsonParser.parse(store.text).toJson())
    }

    fun `test a patch that fails partway leaves the keys before it in the store, as the client does`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }

        fun patch(signals: String) =
            apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to signals), "", 0L))
        patch("""{"a":[1,2]}""")
        val store = UIUtil.findComponentsOfType(panel, JBTextArea::class.java).single { it.text.startsWith("{\n") }
        patch("""{"b":1,"a":{"0":7,"length":-1},"c":2}""")
        assertEquals("""{"a":[7,2],"b":1}""", JsonParser.parse(store.text).toJson())
        val labels = texts(panel)
        // The client leaves its batch open after a throw, so the bindings on the page stop
        // redrawing (measured in Chrome).
        val expected =
            "The signal store cannot take this patch: Invalid array length -1 in a signal patch. " +
                "Datastar's client throws on it too, and the bindings already on the page then stop redrawing until it is reloaded, " +
                "though the signals still change, element patches still land and new bindings show the current value."
        assertTrue(labels.toString(), expected in labels)
        patch("""{"d":3}""")
        assertEquals("""{"a":[7,2],"b":1,"d":3}""", JsonParser.parse(store.text).toJson())
    }

    // The client nests as deep as a stream says, and the VS Code inspector folds such a patch (port.test.ts).
    fun `test a patch nested deeper than the SDK reads from a request is folded as the client folds it`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }
        val deep = "{\"a\":".repeat(200) + "1" + "}".repeat(200)
        apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to deep), "", 0L))
        val store = UIUtil.findComponentsOfType(panel, JBTextArea::class.java).singleOrNull { it.text.startsWith("{\n") }
        assertEquals(JsonParser.parse(deep, Int.MAX_VALUE), store?.text?.let { JsonParser.parse(it, Int.MAX_VALUE) })
    }

    // Past the depth the inspector folds the store is left as it was, with a word why, and the IDE reports no error.
    fun `test a patch too deep to fold leaves the store and says so`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }
        val deep = "{\"a\":".repeat(200_000) + "1" + "}".repeat(200_000)
        apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to deep), "", 0L))
        assertTrue(texts(panel).toString(), texts(panel).any { "the client takes" in it && "left as it was" in it })
    }

    // A patch Streamlord refuses on purpose says so, and nothing about the page standing still.
    fun `test a patch Streamlord refuses on purpose says so`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }

        fun patch(signals: String) =
            apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to signals), "", 0L))

        fun labels() = texts(panel)
        patch("""{"a":[1]}""")
        val store = UIUtil.findComponentsOfType(panel, JBTextArea::class.java).single { it.text.startsWith("{\n") }
        patch("""{"b":1,"o":{"__proto__":{"x":1}},"c":2}""")
        assertEquals("""{"a":[1],"b":1,"o":{}}""", JsonParser.parse(store.text).toJson())
        val proto =
            "Streamlord refuses this signal patch on purpose: A key named __proto__ whose value is an object with keys mostly " +
                "makes Datastar's client throw at that key, and the bindings on the page then stop redrawing. Otherwise the client " +
                "gives the object holding the key a foreign prototype, which then throws on some later keys, replaces the object on " +
                "a later patch, or with a second __proto__ writes into String.prototype. Streamlord does not model it and refuses " +
                "the patch. " +
                "The store shown keeps the keys before it."
        assertTrue(labels().toString(), proto in labels())
        patch("""{"a":{"20000":1}}""")
        val slots =
            "Streamlord refuses this signal patch on purpose: Signal patch index 20000 is more than 10000 past the end of an array " +
                "of 1: the client takes it, and Streamlord does not fill memory with the empty slots. The store shown keeps the keys before it."
        assertTrue(labels().toString(), slots in labels())
        assertEquals("""{"a":[1],"b":1,"o":{}}""", JsonParser.parse(store.text).toJson())
    }

    // The trim itself is held in streamlord-analysis's RequestsTest; here, that the panel reads onlyIfMissing through it.
    fun `test onlyIfMissing is trimmed as JavaScript trims it`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }

        fun patch(
            signals: String,
            onlyIfMissing: String,
        ) {
            val args = mapOf("signals" to signals, "onlyIfMissing" to onlyIfMissing)
            apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, args, "", 0L))
        }
        patch("""{"a":1}""", "")
        patch("""{"a":2,"b":2}""", "\uFEFFtrue\u2028")
        patch("""{"b":3,"c":3}""", "\u001Ctrue")
        val store = UIUtil.findComponentsOfType(panel, JBTextArea::class.java).single { it.text.startsWith("{\n") }
        assertEquals("""{"a":1,"b":3,"c":3}""", JsonParser.parse(store.text).toJson())
    }

    /** What the panel does with a frame that arrives: the store after it, then its card, as the stream's handler does. */
    private fun receive(
        panel: InspectorPanel,
        frame: DatastarFrame,
    ) {
        for (step in listOf("applyFrame", "addFrame")) {
            panel.javaClass
                .getDeclaredMethod(step, DatastarFrame::class.java)
                .apply { isAccessible = true }
                .invoke(panel, frame)
        }
    }

    private fun signalPatch(signals: String) = DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to signals), "", 0L)

    /** The label that says where the replay of the store is: live, or at an event. */
    private fun replayAt(panel: InspectorPanel) =
        UIUtil.findComponentsOfType(panel, JBLabel::class.java).single { it.text == "Live" || it.text.startsWith("At event #") }.text

    /** The card the store shown is the one after, and what its header says first, or null when no card is marked. */
    private fun marked(panel: InspectorPanel): String? {
        val card =
            panel.javaClass
                .getDeclaredField("marked")
                .apply { isAccessible = true }
                .get(panel) as JComponent? ?: return null
        val list = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, card) as JScrollPane?
        assertTrue(
            "the marked card is in the event list",
            list != null && UIUtil.findComponentsOfType(list, JLabel::class.java).any { it.text == "datastar-patch-signals" },
        )
        return UIUtil.findComponentsOfType(card, JLabel::class.java).first().text
    }

    // The same control as VS Code's: Back, Forward and Live, the place said beside them, and the event it is at marked in the list.
    fun `test Back, Forward and Live step the signal store through the events, and a new event leaves it where it is`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val events = events(panel)
        val store = areas(panel).single { it.text == "{}" }
        val back = button(panel, "Back")
        val forward = button(panel, "Forward")
        val live = button(panel, "Live")
        assertEquals(listOf(false, false, false), listOf(back, forward, live).map { it.isEnabled })
        assertEquals("Live", replayAt(panel))
        receive(panel, signalPatch("""{"n":1,"gone":true}"""))
        receive(panel, DatastarFrame("datastar-patch-elements", null, null, mapOf("elements" to "<p>x</p>"), "", 0L))
        receive(panel, signalPatch("""{"n":2,"gone":null}"""))
        assertEquals("""{"n":2}""", JsonParser.parse(store.text).toJson())
        assertEquals(listOf(true, false, false), listOf(back, forward, live).map { it.isEnabled })
        assertNull(marked(panel))

        back.doClick()
        assertEquals("""{"n":2}""", JsonParser.parse(store.text).toJson())
        assertEquals("At event #3, the newest", replayAt(panel))
        assertEquals("#3", marked(panel))
        back.doClick()
        assertEquals("""{"n":1,"gone":true}""", JsonParser.parse(store.text).toJson())
        assertEquals("#2", marked(panel))
        back.doClick()
        assertEquals("At event #1, 2 newer", replayAt(panel))
        assertEquals(listOf(false, true, true), listOf(back, forward, live).map { it.isEnabled })

        // A new event is kept and said, and the store shown stays at the one before it.
        receive(panel, signalPatch("""{"n":3}"""))
        assertEquals("""{"n":1,"gone":true}""", JsonParser.parse(store.text).toJson())
        assertEquals("At event #1, 3 newer", replayAt(panel))
        assertEquals("#1", marked(panel))
        forward.doClick()
        assertEquals("At event #2, 2 newer", replayAt(panel))
        live.doClick()
        assertEquals("""{"n":3}""", JsonParser.parse(store.text).toJson())
        assertEquals("Live", replayAt(panel))
        assertNull(marked(panel))
        assertEquals(listOf(true, false, false), listOf(back, forward, live).map { it.isEnabled })

        // Each is a button: Tab reaches it, and Space presses it.
        for (b in listOf(back, forward, live)) assertTrue(b.text, b.isFocusable && b.toolTipText.isNotEmpty())
        assertTrue(UIUtil.findComponentsOfType(events, JLabel::class.java).any { it.text == "#4" })
    }

    fun `test Reset signals and Clear take the replay back to live, and Clear numbers the events from one again`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val store = areas(panel).single { it.text == "{}" }
        receive(panel, signalPatch("""{"a":1}"""))
        button(panel, "Back").doClick()
        button(panel, "Reset signals").doClick()
        assertEquals("{}", JsonParser.parse(store.text).toJson())
        assertEquals("Live", replayAt(panel))
        assertNull(marked(panel))
        receive(panel, signalPatch("""{"b":2}"""))
        button(panel, "Back").doClick()
        assertEquals("""{"b":2}""", JsonParser.parse(store.text).toJson())
        button(panel, "Clear").doClick()
        assertEquals("Live", replayAt(panel))
        assertFalse(button(panel, "Back").isEnabled)
        assertEquals("""{"b":2}""", JsonParser.parse(store.text).toJson())
        receive(panel, signalPatch("""{"c":3}"""))
        button(panel, "Back").doClick()
        assertEquals("#1", marked(panel))
        assertEquals("At event #1, the newest", replayAt(panel))
    }

    // Each width in a panel of its own: the Variables box beside the store keeps the widest width it was laid out at, as it did before the replay.
    fun `test the replay buttons and where it is go on to more lines in a narrow panel at a zoom`() {
        zoom(InspectorPanel(project, testRootDisposable), 1.75f)
        val found =
            listOf(1575, 805, 630, 480, 320).flatMap { width ->
                val panel = InspectorPanel(project, testRootDisposable)
                receive(panel, signalPatch("""{"a":1}"""))
                button(panel, "Back").doClick()
                SwingUtilities.updateComponentTreeUI(panel)
                layOut(panel, width, 1225)
                val parts =
                    listOf("Back", "Forward", "Live").map { button(panel, it) } +
                        UIUtil.findComponentsOfType(panel, JBLabel::class.java).single { it.text.startsWith("At event #") }
                parts.mapNotNull { c ->
                    val b = boundsIn(panel, c)
                    val name = (c as? JButton)?.text ?: (c as JLabel).text
                    if (b.width > 0 && b.x >= 0 && b.x + b.width <= panel.width) null else "$name at x ${b.x} to ${b.x + b.width} of $width"
                }
            }
        assertEquals(emptyList<String>(), found)
    }

    // The request sends a param encoded, and the line under the URL is there to show what is sent.
    fun `test the line under the URL shows a param as the request sends it`() {
        write(Requests.ENV_FILE, "{\"baseUrl\":\"http://h:1\",\"params\":{\"id\":\"4 2/x\"}}")
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(SavedRequest("", "{{baseUrl}}/feed/{{id}}", "GET", "", "")))
            await(panel.pushRequests(null))

            val line = preview(panel, "http://h:1/feed/4%202%2Fx")
            assertTrue(line.lineWrap)
            assertTrue(line.isVisible)
            tabLeaves(line)

            val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single { it.text == "{{baseUrl}}/feed/{{id}}" }
            url.text = "{{baseUrl}}/feed/{{nowhere}}/{{signals}}?id={{ id }}"
            assertEquals("http://h:1/feed/{{nowhere}}/{{signals}}?id=4%202%2Fx", line.text)
            assertTrue(line.isVisible)

            // The IDE renders a tooltip as HTML whatever it starts with, and the URL is typed or comes from a shared file.
            url.text = "{{baseUrl}}/feed/<b>bold</b>"
            assertEquals("http://h:1/feed/<b>bold</b>", line.text)
            assertNull(line.toolTipText)
            val tooltips = UIUtil.findComponentsOfType(panel, JComponent::class.java).mapNotNull { it.toolTipText }
            assertEquals(emptyList<String>(), tooltips.filter { "bold" in it || "http://h:1" in it })

            url.text = "http://h:1/feed"
            assertEquals("", line.text)
            assertFalse(line.isVisible)
            assertFalse(texts(panel).toString(), texts(panel).any { it.startsWith("http://h:1/feed") })
        } finally {
            remove(Requests.ENV_FILE)
        }
    }

    fun `test a long preview goes on to more lines inside the panel`() {
        write(Requests.ENV_FILE, "{\"baseUrl\":\"http://h:1\"}")
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            val long = "http://h:1" + "/part".repeat(38)
            assertEquals(200, long.length)
            await(panel.pushRequests(SavedRequest("", "{{baseUrl}}" + "/part".repeat(38), "GET", "", "")))
            layOut(panel, 360)
            val line = preview(panel, long)
            val bounds = boundsIn(panel, line)
            assertTrue("$bounds in 360", bounds.width > 0 && bounds.x >= 0 && bounds.x + bounds.width <= panel.width)
            val oneLine = line.getFontMetrics(line.font).height
            assertTrue("${line.height} high, a line is $oneLine", line.height >= 2 * oneLine)
            assertEquals(emptyList<String>(), outside(panel))
        } finally {
            remove(Requests.ENV_FILE)
        }
    }

    // A URL is typed or comes from a shared file, and the IDE renders every tooltip as HTML.
    fun `test the tooltip of the status shows the URL that was sent as text`() {
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        val status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "idle" }
        setStatus(panel, "open · 200 OK", StreamClient.Status.OPEN, "http://h/x?a=1&lt=2<b>")
        assertEquals("open · 200 OK", status.text)
        assertEquals("open · 200 OK<br>http://h/x?a=1&amp;lt=2&lt;b&gt;", status.toolTipText)

        // The tooltip is of the status that shows: the URL of an earlier request does not stay on it.
        setStatus(panel, "error", null, null)
        assertEquals("error", status.toolTipText)

        // A content type is the server's text, as much as the URL is the file's.
        setStatus(panel, "open · 200 OK · text/<i>\"x\"</i>&", StreamClient.Status.OPEN, "http://h/\"q\"&amp;")
        assertEquals("open · 200 OK · text/&lt;i&gt;&quot;x&quot;&lt;/i&gt;&amp;<br>http://h/&quot;q&quot;&amp;amp;", status.toolTipText)
        setStatus(panel, "idle", null, null)
        assertEquals("idle", status.toolTipText)
    }

    // A status with a content type is longer than the row has room for in a narrow panel, and the buttons are what is clicked.
    fun `test a long status gives way to the action buttons`() {
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        val status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "idle" }
        val statuses =
            listOf(
                "open · 200 OK · text/event-stream; charset=utf-8" to StreamClient.Status.OPEN,
                "error · 500 Internal Server Error · application/problem+json; charset=utf-8" to null,
            )
        val found = ArrayList<String>()
        for ((text, kind) in statuses) {
            setStatus(panel, text, kind, "http://h/x")
            val whole = status.getFontMetrics(status.font).stringWidth(text)
            for (width in listOf(360, 460, 900, 1200, 360)) {
                layOut(panel, width)
                val at = "at $width with ${text.substringBefore(' ')}"
                val form = form(panel).bounds
                val label = boundsIn(panel, status)
                found += outside(panel).map { "$it $at" }
                if (label.width <= 0 || label.x < 0 || !form.contains(label)) found += "the status at $label outside the form at $form $at"
                // Cut only where a line of the form is too short for it: under the buttons, on a line of its own, where they leave no room.
                if (label.width <
                    minOf(whole, form.width)
                ) {
                    found +=
                        "the status is ${label.width} wide and its text $whole, in a form of ${form.width} $at"
                }
                if (width == 1200) {
                    if (label.width < whole) found += "the status is ${label.width} wide and its text $whole $at"
                    val row = ACTION_BUTTONS.map { boundsIn(panel, button(panel, it)) }
                    if (row.map { it.y }.distinct().size != 1) found += "the action buttons stand on lines ${row.map { it.y }} $at"
                    if (row.any { label.x < it.x + it.width }) found += "the status at $label is not right of the buttons $row $at"
                }
                for (name in ACTION_BUTTONS) {
                    val button = button(panel, name)
                    val b = boundsIn(panel, button)
                    val own = button.bounds
                    val room = button.parent.size
                    if (own.x < 0 || own.y < 0 || own.x + own.width > room.width || own.y + own.height > room.height) {
                        found += "$name at $own is cut by its row of ${room.width} by ${room.height} $at"
                    }
                    if (label.x < b.x + b.width &&
                        label.y < b.y + b.height
                    ) {
                        found += "the status at $label is not right of or below $name at $b $at"
                    }
                }
            }
        }
        assertEquals("", found.joinToString("\n"))

        setStatus(panel, "idle", null, null)
        layOut(panel, 900)
        val idle = boundsIn(panel, status)
        val right = form(panel).x + form(panel).width
        assertTrue("$idle, the form ends at $right", right - (idle.x + idle.width) in 0..16)
        val connect = boundsIn(panel, button(panel, "Connect"))
        assertTrue("$idle beside $connect", idle.y + idle.height / 2 in connect.y..connect.y + connect.height)
    }

    fun `test Stop is enabled only while a request is connecting or open`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val stop = button(panel, "Stop")
        assertFalse(stop.isEnabled)
        await(panel.pushRequests(null))
        assertFalse(stop.isEnabled)

        setStatus(panel, "connecting", StreamClient.Status.CONNECTING, "http://h/x")
        assertTrue(stop.isEnabled)
        setStatus(panel, "open · 200 OK", StreamClient.Status.OPEN, "http://h/x")
        assertTrue(stop.isEnabled)
        setStatus(panel, "closed", StreamClient.Status.CLOSED, "http://h/x")
        assertFalse(stop.isEnabled)
        setStatus(panel, "open · 200 OK", StreamClient.Status.OPEN, "http://h/x")
        setStatus(panel, "error", null, null)
        assertFalse(stop.isEnabled)
    }

    /** What a zoom of the IDE does to [panel]: every scaled size and the theme's fonts grow by [factor], and the UI is updated. */
    private fun zoom(
        panel: InspectorPanel,
        factor: Float,
    ) {
        val keys = listOf("Label.font", "TextArea.font", "TextField.font", "Button.font", "ComboBox.font", "Panel.font")
        val base = keys.associateWith { UIManager.getFont(it) }
        JBUIScale.setUserScaleFactor(factor)
        for ((key, font) in base) UIManager.put(key, FontUIResource(font.deriveFont(font.size2D * factor)))
        Disposer.register(testRootDisposable) {
            JBUIScale.setUserScaleFactor(1f)
            for ((key, font) in base) UIManager.put(key, font)
        }
        SwingUtilities.updateComponentTreeUI(panel)
    }

    private fun frame(panel: InspectorPanel) {
        val frame =
            DatastarFrame(
                "datastar-patch-elements",
                null,
                null,
                mapOf("selector" to "#counter", "elements" to "<p class=\"counter__number\">9</p><p class=\"lt-paragraph\">Counting.</p>"),
                "",
                0L,
            )
        panel.javaClass
            .getDeclaredMethod("addFrame", DatastarFrame::class.java)
            .apply { isAccessible = true }
            .invoke(panel, frame)
    }

    /** The scroll pane of the event list once it holds the event of [frame]. */
    private fun withEvent(panel: InspectorPanel): JScrollPane =
        UIUtil.findComponentsOfType(panel, JScrollPane::class.java).first { pane ->
            UIUtil.findComponentsOfType(pane, JLabel::class.java).any { it.text == "datastar-patch-elements" }
        }

    /** What is out of size in the event list: text larger or smaller than the theme's labels, and an event name that is not bold. */
    private fun offSize(panel: InspectorPanel): List<String> {
        val size = UIManager.getFont("Label.font").size2D
        val events = withEvent(panel)
        val name = UIUtil.findComponentsOfType(events, JLabel::class.java).single { it.text == "datastar-patch-elements" }
        val texts = UIUtil.findComponentsOfType(events, JTextArea::class.java) + UIUtil.findComponentsOfType(events, JLabel::class.java)
        return texts
            .filter {
                kotlin.math.abs(it.font.size2D - size) > 0.5f
            }.map { "${(it as? JLabel)?.text ?: (it as JTextArea).text} at ${it.font.size2D}, not $size" } +
            listOfNotNull("the event name is not bold".takeIf { !name.font.isBold })
    }

    /** Every scaled size grows by [factor] until the test ends, as at a zoom of the IDE. */
    private fun scaled(factor: Float) {
        JBUIScale.setUserScaleFactor(factor)
        Disposer.register(testRootDisposable) { JBUIScale.setUserScaleFactor(1f) }
    }

    fun `test the events are read in the theme's size at a zoom`() {
        scaled(1.75f)
        val panel = InspectorPanel(project, testRootDisposable)
        frame(panel)
        assertEquals(emptyList<String>(), offSize(panel))
    }

    fun `test the events take the new size when the IDE is zoomed after they came`() {
        val panel = InspectorPanel(project, testRootDisposable)
        frame(panel)
        zoom(panel, 1.75f)
        assertEquals(emptyList<String>(), offSize(panel))
        val events = withEvent(panel)
        val mono = UIUtil.findComponentsOfType(events, JTextArea::class.java).map { it.font.family }.distinct()
        assertEquals(listOf(java.awt.Font.MONOSPACED), mono)
    }

    fun `test the text fields have room around their text at any zoom`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val list = events(panel)
        // The fields of the form and of the store and variables beside the events; the text of an event is laid out by its card.
        val fields =
            UIUtil.findComponentsOfType(panel, JTextArea::class.java).filter {
                it.font.family == java.awt.Font.MONOSPACED && !SwingUtilities.isDescendingFrom(it, list)
            }
        assertEquals(4, fields.size)

        fun cramped() =
            fields.filter { it.insets.left < JBUI.scale(6) || it.insets.top < JBUI.scale(4) }.map { "${it.text} with ${it.insets}" }
        assertEquals(emptyList<String>(), cramped())
        zoom(panel, 1.75f)
        assertEquals(emptyList<String>(), cramped())
    }

    /** What is out of place in the event list of [panel]: a card's parts that overlap, and text past the right edge of the list. */
    private fun cardsOutside(panel: InspectorPanel): List<String> {
        val list = withEvent(panel)
        val edge = list.viewport.width
        val texts =
            UIUtil.findComponentsOfType(list.viewport, JLabel::class.java) +
                UIUtil.findComponentsOfType(list.viewport, JTextArea::class.java)
        val bounds =
            texts
                .filter {
                    it.isVisible && it.width > 0
                }.associateWith { SwingUtilities.convertRectangle(it.parent, it.bounds, list.viewport.view) }
        val past =
            bounds
                .filter { (_, b) ->
                    b.x < 0 || b.x + b.width > edge
                }.map { (c, b) ->
                    "${(c as? JLabel)?.text ?: (c as JTextArea).text.take(20)} at x ${b.x} to ${b.x + b.width} of $edge"
                }
        val labels = bounds.filterKeys { it is JLabel }.entries.toList()
        val overlaps =
            labels.flatMapIndexed { i, (a, ab) ->
                labels
                    .drop(i + 1)
                    .filter { (_, bb) ->
                        ab.intersects(bb)
                    }.map { (b, _) -> "${(a as JLabel).text} over ${(b as JLabel).text}" }
            }
        return past + overlaps
    }

    fun `test the form and the events fit a narrow panel at a zoom`() {
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        frame(panel)
        zoom(panel, 1.75f)
        setStatus(panel, "open · 200 OK · text/event-stream; charset=utf-8", StreamClient.Status.OPEN, "http://h/x")
        val found =
            listOf(1575, 805, 630, 480).flatMap { width ->
                // The widths and the height of a panel at 100 %, grown by the zoom, and one narrower still.
                layOut(panel, width, 1225)
                val list = withEvent(panel).viewport
                val line = list.getFontMetrics(UIManager.getFont("Label.font")).height
                val low = "the events are ${list.height} high, under four lines of $line".takeIf { list.height < 4 * line }
                // The label of the request list stands by the list, not between it and the buttons that went under it.
                val label = boundsIn(panel, UIUtil.findComponentsOfType(panel, JLabel::class.java).single { it.text == "Request:" })
                val choices =
                    boundsIn(panel, UIUtil.findComponentsOfType(panel, JComboBox::class.java).single { it.getItemAt(0) !is String })
                val apart =
                    "the label at $label beside the list at $choices".takeIf {
                        label.centerY < choices.y ||
                            label.centerY > choices.maxY
                    }
                (outside(panel) + cardsOutside(panel) + listOfNotNull(low, apart)).map { "$it of $width" }
            }
        assertEquals(emptyList<String>(), found)
    }

    // A note is prose and breaks between words, as VS Code shows it; the body and the headers are the server's text and break where the line ends.
    fun `test the note on a response that is no stream breaks between words`() {
        val panel = InspectorPanel(project, testRootDisposable)
        panel.javaClass
            .getDeclaredMethod("addNonSse", StreamClient.NonSseResponse::class.java, List::class.java)
            .apply { isAccessible = true }
            .invoke(panel, StreamClient.NonSseResponse("404 Not Found", "", "", emptyMap()), emptyList<String>())
        val note = UIUtil.findComponentsOfType(panel, JTextArea::class.java).single { it.text.startsWith("The server sent no body") }
        assertTrue("the note breaks words apart", note.wrapStyleWord)
        assertFalse("the note is set in the code face", note.font.family == java.awt.Font.MONOSPACED)
    }

    fun `test the signal store keeps room for several lines at a zoom`() {
        val panel = InspectorPanel(project, testRootDisposable)
        zoom(panel, 1.75f)
        layOut(panel, 1100)
        val store = UIUtil.findComponentsOfType(panel, JTextArea::class.java).single { !it.isEditable && it.text == "{}" }
        val pane = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, store) as JScrollPane
        val line = store.getFontMetrics(store.font).height
        assertTrue("${pane.viewport.height} for lines of $line", pane.viewport.height >= 5 * line)
    }

    fun `test the modified marker asks for the width of its text in the font it has`() {
        val feed = SavedRequest("feed", "{{baseUrl}}/feed", "GET", "", "")
        RequestStore.getInstance(project).save(feed)
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(feed))
            val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single { it.text == feed.url }
            url.text = "${feed.url}/2"
            val marker = UIUtil.findComponentsOfType(panel, JBLabel::class.java).single { it.text == "● modified" }
            val shown = marker.preferredSize
            assertTrue("$shown", shown.width >= marker.getFontMetrics(marker.font).stringWidth("● modified"))

            url.text = feed.url
            assertFalse(modifiedShows(panel))
            assertEquals(shown, marker.preferredSize)

            marker.font = marker.font.deriveFont(marker.font.size2D * 2)
            val larger = marker.preferredSize
            assertTrue("$larger after $shown", larger.width > shown.width)
            assertTrue("$larger", larger.width >= marker.getFontMetrics(marker.font).stringWidth("● modified"))
            url.text = "${feed.url}/2"
            assertEquals(larger, marker.preferredSize)
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test the status stands at the right end of the action row`() {
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        val status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "idle" }

        layOut(panel, 900)
        val wide = boundsIn(panel, status)
        val right = form(panel).x + form(panel).width
        assertTrue("$wide, the form ends at $right", right - (wide.x + wide.width) in 0..16)
        val connect = boundsIn(panel, button(panel, "Connect"))
        assertTrue("$wide beside $connect", wide.y + wide.height / 2 in connect.y..connect.y + connect.height)

        layOut(panel, 360)
        val narrow = boundsIn(panel, status)
        assertTrue("$narrow in 360", narrow.width > 0 && narrow.x >= 0 && narrow.x + narrow.width <= panel.width)
    }

    fun `test the form holds its buttons and fields apart whichever width came first`() {
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        val found =
            listOf(360, 460, 900, 360, 900, 460, 360).mapIndexedNotNull { step, width ->
                layOut(panel, width)
                outside(panel).takeIf { it.isNotEmpty() }?.let { "step ${step + 1}, $width wide: $it" }
            }
        assertEquals(emptyList<String>(), found)
    }

    // The note stands in an empty list only: the first event takes its place, and no event takes the place of another.
    fun `test the first event takes the place of the note, and no later one takes a line away`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val events = events(panel)
        val list = UIUtil.findComponentsOfType(events, JLabel::class.java).single { it.text.startsWith("No events yet") }.parent

        fun labels() = UIUtil.findComponentsOfType(events, JLabel::class.java).map { it.text }

        fun comment(text: String) {
            panel.javaClass
                .getDeclaredMethod("addQuiet", String::class.java)
                .apply { isAccessible = true }
                .invoke(panel, text)
        }

        fun frame(event: String) {
            panel.javaClass
                .getDeclaredMethod("addFrame", DatastarFrame::class.java)
                .apply { isAccessible = true }
                .invoke(panel, DatastarFrame(event, null, null, mapOf("elements" to "<p>x</p>"), "", 0L))
        }

        comment(": first comment")
        assertEquals(1, list.componentCount)
        assertFalse(labels().toString(), labels().any { it.startsWith("No events yet") })
        frame("first-frame")
        assertEquals(2, list.componentCount)
        assertTrue(labels().toString(), labels().any { it.endsWith(": first comment") } && "first-frame" in labels())

        button(panel, "Clear").doClick()
        assertEquals(listOf("Cleared."), labels())
        showError(panel, "an error")
        assertEquals(1, list.componentCount)
        assertFalse(labels().toString(), "Cleared." in labels())
        comment(": after the error")
        assertEquals(2, list.componentCount)
        errorLine(events, "an error")
        assertTrue(labels().toString(), labels().any { it.endsWith(": after the error") })

        button(panel, "Clear").doClick()
        comment(": after Clear")
        assertEquals(1, list.componentCount)
        assertEquals(listOf(true), labels().map { it.endsWith(": after Clear") })

        // A comment and an id in one message are two lines of one entry.
        button(panel, "Clear").doClick()
        comment(": c\nid: 7")
        assertEquals(1, list.componentCount)
        assertEquals(listOf(true, true), labels().let { listOf(it[0].endsWith("  : c"), it[1] == "id: 7") })

        // Each line added is one line more, whatever stood alone before it.
        val adds = listOf<() -> Unit>({ comment("a") }, { comment("b") }, { frame("c") }, { showError(panel, "d") }, { comment("e") })
        for (start in adds) {
            button(panel, "Clear").doClick()
            start()
            for ((n, add) in adds.withIndex()) {
                add()
                assertEquals(n + 2, list.componentCount)
            }
        }
    }

    fun `test a long line is shown cut, in the event and in the signal store`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val long = "{\"html\":\"" + "x".repeat(1_200_000) + "\"}"
        val frame = DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to long), "", 0L)
        for (step in listOf("applyFrame", "addFrame")) {
            panel.javaClass
                .getDeclaredMethod(step, DatastarFrame::class.java)
                .apply { isAccessible = true }
                .invoke(panel, frame)
        }
        assertEquals(1, areas(panel).count { it.text == long.take(10_000) + "\n\n(cut at 10,000 characters)" })
        val store = areas(panel).single { it.text.startsWith("{\n") }.text
        assertTrue(store.take(200), store.length < 20_000 && "\n\n(cut at 10,000 characters)\n}" in store)
    }

    fun `test every line of the event list starts at its left edge`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val events = events(panel)
        val note = UIUtil.findComponentsOfType(events, JLabel::class.java).single { it.text.startsWith("No events yet") }
        val list = note.parent
        layOut(panel, 460)
        assertEquals(0, SwingUtilities.convertRectangle(list, note.bounds, events.viewport).x)

        // The note gives way to the first event, so it is measured alone and the other four together.
        panel.javaClass
            .getDeclaredMethod("addFrame", DatastarFrame::class.java)
            .apply { isAccessible = true }
            .invoke(panel, DatastarFrame("datastar-patch-elements", "1", null, mapOf("elements" to "<p>x</p>"), "", 0L))
        panel.javaClass
            .getDeclaredMethod("addQuiet", String::class.java)
            .apply { isAccessible = true }
            .invoke(panel, ": a comment")
        showError(panel, "an error without a link")
        showError(panel, "an error with a link", listOf("id"))
        layOut(panel, 460)
        assertEquals(4, list.componentCount)
        assertEquals(listOf(0, 0, 0, 0), list.components.map { SwingUtilities.convertRectangle(list, it.bounds, events.viewport).x })
        val texts = listOf("an error without a link", "an error with a link").map { errorLine(events, it) }
        assertEquals(1, texts.map { SwingUtilities.convertRectangle(it.parent, it.bounds, events.viewport).x }.distinct().size)
    }

    // A tool window is often narrower than the row of action buttons, and the form is no wider than the panel.
    fun `test the form fits a narrow panel, and its action buttons share a line in a wide one`() {
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        val found =
            listOf(900, 460, 360).flatMap { width ->
                layOut(panel, width)
                outside(panel).map { "$it of $width" }
            }
        assertEquals(emptyList<String>(), found)
        layOut(panel, 900)
        val lines = ACTION_BUTTONS.map { boundsIn(panel, button(panel, it)).y }
        assertEquals(lines.toString(), 1, lines.distinct().size)
    }

    // The marker holds its place whether it shows or not, so a click meant for Save does not land on Delete.
    fun `test Save and Delete stay where they are when the modified marker comes and goes`() {
        val feed = SavedRequest("feed", "{{baseUrl}}/feed", "GET", "", "")
        RequestStore.getInstance(project).save(feed)
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(feed))
            val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single { it.text == feed.url }

            fun buttons() =
                listOf("Save", "Delete").map { text ->
                    boundsIn(panel, UIUtil.findComponentsOfType(panel, JButton::class.java).single { it.text == text })
                }
            for (width in listOf(900, 460, 360)) {
                layOut(panel, width)
                assertFalse(modifiedShows(panel))
                val before = buttons()
                assertEquals("at $width", emptyList<String>(), outside(panel))

                url.text = "${feed.url}/2"
                layOut(panel, width)
                assertTrue(modifiedShows(panel))
                assertEquals("edited, at $width", before, buttons())

                url.text = feed.url
                layOut(panel, width)
                assertFalse(modifiedShows(panel))
                assertEquals("put back, at $width", before, buttons())
            }
        } finally {
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test an error in the event list is text that wraps, with its link beside it`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val events = events(panel)

        // A message is someone else's text as much as an event name is: never Swing HTML.
        val markup = "<html><b>bold</b><img src='http://127.0.0.1:1/beacon'> could not be reached"
        showError(panel, markup)
        val line = errorLine(events, markup)
        assertTrue(line.lineWrap)
        assertTrue(line.wrapStyleWord)
        tabLeaves(line)
        assertEquals(emptyList<String>(), links(events))

        showError(panel, "{{id}} is not set. Add it to params in .streamlord/env.json.", listOf("id"))
        tabLeaves(errorLine(events, "{{id}} is not set. Add it to params in .streamlord/env.json."))
        assertEquals(listOf("Add to .streamlord/env.json"), links(events))

        showError(panel, "Could not reach http://localhost:8080/feed.", emptyList())
        errorLine(events, "Could not reach http://localhost:8080/feed.")
        assertTrue(links(events).toString(), "Edit variables" in links(events))

        showError(panel, "Could not reach http://localhost:8080/x.", null, "http://localhost:9090")
        errorLine(events, "Could not reach http://localhost:8080/x.")
        assertTrue(links(events).toString(), "Use http://localhost:9090 in .streamlord/env.json" in links(events))
        assertEquals(3, links(events).size)
    }

    // An error is read whole in the list: it goes on to more lines, and the list never scrolls sideways.
    fun `test a long error is laid out no wider than the event list, on more lines than one`() {
        val panel = InspectorPanel(project, testRootDisposable)
        val events = events(panel)
        assertTrue((events.viewport.view as? Scrollable)?.scrollableTracksViewportWidth == true)

        val long = "long ".repeat(59) + "words"
        assertEquals(300, long.length)
        showError(panel, long)
        showError(panel, "$long.", listOf("id"))
        for (width in listOf(460, 360, 900, 360)) {
            layOut(panel, width)
            val viewport = events.viewport
            assertTrue("${viewport.width}", viewport.width in 1..width)
            assertTrue("${viewport.view.width} in ${viewport.width}", viewport.view.width <= viewport.width)
            for (line in listOf(errorLine(events, long), errorLine(events, "$long."))) {
                val bounds = SwingUtilities.convertRectangle(line.parent, line.bounds, viewport)
                assertTrue("$bounds in ${viewport.width}", line.width > 0 && bounds.x >= 0 && bounds.x + bounds.width <= viewport.width)
                val oneLine = line.getFontMetrics(line.font).height
                assertTrue("${line.height} high at $width, a line is $oneLine", line.height >= 2 * oneLine)
            }
        }
    }

    // Reading a file is not work for the UI thread: the form is there at once, and the list follows.
    fun `test the panel fills the form at once and reads the saved requests off the UI thread`() {
        RequestStore.getInstance(project).save(SavedRequest("feed", "{{baseUrl}}/feed", "GET", "", ""))
        val panel = InspectorPanel(project, testRootDisposable)

        fun names() =
            UIUtil
                .findComponentsOfType(panel, JComboBox::class.java)
                .flatMap { combo -> (0 until combo.itemCount).map { combo.getItemAt(it).toString() } }
        val job = panel.pushRequests(SavedRequest("feed", "{{baseUrl}}/feed", "GET", "", ""))
        assertTrue(UIUtil.findComponentsOfType(panel, JBTextField::class.java).any { it.text == "{{baseUrl}}/feed" })
        assertFalse(names().toString(), "feed" in names())

        await(job)
        assertTrue(names().toString(), "feed" in names())
    }

    // A save is planned in the background and written on the UI thread: what changed in between is not written over.
    fun `test a file changed after a save was planned is left as it is`() {
        val store = RequestStore.getInstance(project)
        store.save(SavedRequest("feed", "/feed", "GET", "", ""))
        val planned = store.saving(SavedRequest("count", "/count", "GET", "", ""))
        store.save(SavedRequest("pulled", "/pulled", "GET", "", ""))

        try {
            store.apply(planned)
            fail("the save wrote over a file that had changed")
        } catch (e: IllegalStateException) {
            assertEquals("${Requests.REQUESTS_FILE} changed in the meantime. Try again.", e.message)
        }
        assertEquals(listOf("feed", "pulled"), store.saved().map { it.name })
    }

    fun `test the variables file edited after a change was planned is left as it is`() {
        val store = RequestStore.getInstance(project)
        val (file, _) = store.defineVariables(emptyList())
        try {
            val planned = store.usingBaseUrl("http://localhost:9103")
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            WriteCommandAction.runWriteCommandAction(project) { document.setText("""{"baseUrl": "http://typed"}""") }

            try {
                store.apply(planned)
                fail("the change wrote over text typed since")
            } catch (e: IllegalStateException) {
                assertEquals("${Requests.ENV_FILE} changed in the meantime. Try again.", e.message)
            }
            assertEquals("""{"baseUrl": "http://typed"}""", document.text)
        } finally {
            WriteCommandAction.runWriteCommandAction(project) { file.delete(this) }
        }
    }

    // The stream is open and silent when its scope ends: the read under way is interrupted, which is no failure.
    fun `test an open stream ends quietly when its scope does`() {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        val serving =
            Thread {
                runCatching {
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        var line = input.readLine()
                        while (!line.isNullOrEmpty()) line = input.readLine()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n".toByteArray())
                            flush()
                        }
                        Thread.sleep(30_000)
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        try {
            val open = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val errors = java.util.concurrent.CopyOnWriteArrayList<String>()
            val scope = CoroutineScope(SupervisorJob())
            StreamClient(scope).open(
                "http://127.0.0.1:${server.localPort}/silent",
                "GET",
                "{}",
                emptyMap(),
                object : StreamClient.Handlers {
                    override fun onStatus(
                        status: StreamClient.Status,
                        http: String?,
                        contentType: String?,
                    ) {
                        if (status == StreamClient.Status.OPEN) open.countDown()
                        if (status == StreamClient.Status.CLOSED) closed.countDown()
                    }

                    override fun onError(message: String) {
                        errors += message
                    }
                },
            )
            assertTrue(open.await(10, TimeUnit.SECONDS))
            Thread.sleep(200)
            scope.cancel()
            assertTrue(closed.await(10, TimeUnit.SECONDS))
            assertEquals(emptyList<String>(), errors)
        } finally {
            serving.interrupt()
            server.close()
        }
    }

    // The server takes the connection and never answers, so the request is waiting when its scope ends.
    fun `test a request waiting for the server ends quietly when its scope does`() {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        try {
            val connecting = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val errors = java.util.concurrent.CopyOnWriteArrayList<String>()
            val scope = CoroutineScope(SupervisorJob())
            StreamClient(scope).open(
                "http://127.0.0.1:${server.localPort}/never",
                "GET",
                "{}",
                emptyMap(),
                object : StreamClient.Handlers {
                    override fun onStatus(
                        status: StreamClient.Status,
                        http: String?,
                        contentType: String?,
                    ) {
                        if (status == StreamClient.Status.CONNECTING) connecting.countDown()
                        if (status == StreamClient.Status.CLOSED) closed.countDown()
                    }

                    override fun onError(message: String) {
                        errors += message
                    }
                },
            )
            assertTrue(connecting.await(10, TimeUnit.SECONDS))
            Thread.sleep(300)
            scope.cancel()
            assertTrue(closed.await(10, TimeUnit.SECONDS))
            assertEquals(emptyList<String>(), errors)
        } finally {
            server.close()
        }
    }

    /** The tool window's queue as a test holds it: what it is given runs on the UI thread, or waits in [held] while [holding]. */
    private class Queue {
        @Volatile var holding = false
        val held = CopyOnWriteArrayList<Runnable>()

        /** Run what waits, in the order it came, and let what comes after run as it comes. */
        fun release() {
            holding = false
            val waiting = held.toList()
            held.clear()
            waiting.forEach { it.run() }
        }
    }

    /** Let the tool window's queue run, as it does in the IDE; in a test it drops what it is given. */
    private fun toolWindowRuns(): Queue {
        val queue = Queue()
        val manager =
            object : ToolWindowHeadlessManagerImpl(project) {
                override fun invokeLater(runnable: Runnable) {
                    if (queue.holding) queue.held += runnable else ApplicationManager.getApplication().invokeLater(runnable)
                }
            }
        project.replaceService(ToolWindowManager::class.java, manager, testRootDisposable)
        return queue
    }

    /** Run the UI thread until [done] or [seconds] have passed, and say whether it is done. */
    private fun within(
        seconds: Long,
        done: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + seconds * 1000
        while (!done() && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(5)
        }
        return done()
    }

    /** Run the UI thread until [done], or fail with [what]. */
    private fun until(
        what: () -> String,
        seconds: Long = 10,
        done: () -> Boolean,
    ) = assertTrue(what(), within(seconds, done))

    /** Run the UI thread for [millis], so what is on its way arrives. */
    private fun settle(millis: Long = 300) {
        val deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(5)
        }
    }

    /** The names of the saved requests in the request list, in its order. */
    private fun savedNames(panel: InspectorPanel): List<String> {
        val list = UIUtil.findComponentsOfType(panel, JComboBox::class.java).single { it.getItemAt(0) !is String }
        return (1 until list.itemCount).map { list.getItemAt(it).toString() }.filter { !it.startsWith("recent: ") }
    }

    /** The lines of text in the event list, newest first. */
    private fun lines(events: JScrollPane) = UIUtil.findComponentsOfType(events, JTextArea::class.java).filter { !it.isEditable }

    /** The requests file as the store writes it, holding feed; [typed] is it with an entry typed and not saved. */
    private val written = "{\n  \"version\": 1,\n  \"requests\": [\n    ${entry("feed", "/feed")}\n  ]\n}\n"

    private val typed = written.replace(entry("feed", "/feed"), "${entry("feed", "/feed")},\n    ${entry("typed", "/typed")}")

    /** Drop what is typed in the editor of [file] and not saved, so the next test reads the file. */
    private fun forget(file: VirtualFile) {
        val documents = FileDocumentManager.getInstance()
        documents.getCachedDocument(file)?.let { documents.reloadFromDisk(it) }
    }

    fun `test the saved requests follow what an open editor holds of the requests file, saved or not`() {
        val store = RequestStore.getInstance(project)
        val file = write(Requests.REQUESTS_FILE, written)
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        try {
            assertEquals(listOf("feed"), store.saved().map { it.name })
            WriteCommandAction.runWriteCommandAction(project) { document.setText(typed) }
            assertEquals(listOf("feed", "typed"), store.saved().map { it.name })
            WriteCommandAction.runWriteCommandAction(project) { document.setText("""{"requests": [{"name": "typed", "url": "/typed"}]}""") }
            assertEquals(listOf("typed"), store.saved().map { it.name })
        } finally {
            forget(file)
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test a save and a delete change the open editor of the requests file, keeping what is typed there and leaving the disk alone`() {
        val store = RequestStore.getInstance(project)
        val file = write(Requests.REQUESTS_FILE, written)
        val documents = FileDocumentManager.getInstance()
        val document = documents.getDocument(file)!!
        try {
            WriteCommandAction.runWriteCommandAction(project) { document.setText(typed) }
            val a = SavedRequest("a", "/a", "GET", "", "")
            store.save(a)
            val withA = Requests.saveRequest(typed, a, Requests.REQUESTS_FILE).text!!
            assertEquals(withA, document.text)
            assertEquals(written, String(file.contentsToByteArray()))
            assertTrue(documents.isDocumentUnsaved(document))

            store.delete("feed")
            val withoutFeed = Requests.removeRequest(withA, "feed", Requests.REQUESTS_FILE).text!!
            assertEquals(withoutFeed, document.text)
            store.delete("typed")
            assertEquals(Requests.removeRequest(withoutFeed, "typed", Requests.REQUESTS_FILE).text, document.text)
            assertFalse(document.text, "\"typed\"" in document.text)
            assertEquals(written, String(file.contentsToByteArray()))
        } finally {
            forget(file)
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test a save into the open editor of the requests file is one edit that can be undone`() {
        val store = RequestStore.getInstance(project)
        val file = write(Requests.REQUESTS_FILE, written)
        try {
            myFixture.openFileInEditor(file)
            val document = myFixture.editor.document
            WriteCommandAction.runWriteCommandAction(project) { document.setText(typed) }
            store.save(SavedRequest("a", "/a", "GET", "", ""))
            assertTrue(document.text, "\"a\"" in document.text)
            val editor = FileEditorManager.getInstance(project).getSelectedEditor(file)!!
            UndoManager.getInstance(project).undo(editor)
            assertEquals(typed, document.text)
        } finally {
            forget(file)
            FileEditorManager.getInstance(project).closeFile(file)
            remove(Requests.REQUESTS_FILE)
        }
    }

    fun `test the requests file typed in after a save was planned is left as it is`() {
        val store = RequestStore.getInstance(project)
        val file = write(Requests.REQUESTS_FILE, written)
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        try {
            val planned = store.saving(SavedRequest("a", "/a", "GET", "", ""))
            WriteCommandAction.runWriteCommandAction(project) { document.setText(typed) }
            val e = assertFailsWith<IllegalStateException> { store.apply(planned) }
            assertEquals("${Requests.REQUESTS_FILE} changed in the meantime. Try again.", e.message)
            assertEquals(typed, document.text)
            assertEquals(written, String(file.contentsToByteArray()))
        } finally {
            forget(file)
            remove(Requests.REQUESTS_FILE)
        }
    }

    /** The setting, and the file it names: written as the default, as a path of its own, and as that path spelt otherwise. */
    private val requestsPaths =
        listOf(
            Requests.REQUESTS_FILE to Requests.REQUESTS_FILE,
            "requests/inspector.json" to "requests/inspector.json",
            "./requests/inspector.json" to "requests/inspector.json",
            "requests//inspector.json" to "requests/inspector.json",
        )

    fun `test the request list follows the requests file as it is typed, however the settings write its path`() {
        toolWindowRuns()
        val settings = StreamlordSettings.getInstance(project)
        val found = ArrayList<String>()
        try {
            for ((setting, path) in requestsPaths) {
                settings.state.requestsFile = setting
                val file = write(path, written)
                try {
                    val panel = InspectorPanel(project, testRootDisposable)
                    await(panel.pushRequests(null))
                    if (savedNames(panel) != listOf("feed")) found += "$setting reads ${savedNames(panel)}"
                    val document = FileDocumentManager.getInstance().getDocument(file)!!
                    WriteCommandAction.runWriteCommandAction(project) { document.setText(typed) }
                    if (!within(3) { savedNames(panel) == listOf("feed", "typed") }) found += "$setting as typed lists ${savedNames(panel)}"
                } finally {
                    forget(file)
                    remove(path)
                }
            }
        } finally {
            settings.state.requestsFile = Requests.REQUESTS_FILE
            remove("requests")
        }
        assertEquals("", found.joinToString("\n"))
    }

    fun `test the request list follows a change on disk, however the settings write its path`() {
        toolWindowRuns()
        val settings = StreamlordSettings.getInstance(project)
        val found = ArrayList<String>()
        try {
            for ((setting, path) in requestsPaths) {
                settings.state.requestsFile = setting
                write(path, written)
                try {
                    val panel = InspectorPanel(project, testRootDisposable)
                    await(panel.pushRequests(null))
                    if (savedNames(panel) != listOf("feed")) found += "$setting reads ${savedNames(panel)}"
                    write(path, typed)
                    if (!within(3) { savedNames(panel) == listOf("feed", "typed") }) {
                        found +=
                            "$setting after a change on disk lists ${savedNames(panel)}"
                    }
                } finally {
                    remove(path)
                }
            }
        } finally {
            settings.state.requestsFile = Requests.REQUESTS_FILE
            remove("requests")
        }
        assertEquals("", found.joinToString("\n"))
    }

    /** A server that opens a stream on each request and holds it until the client closes it. */
    private class Streaming : AutoCloseable {
        private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        private val sockets = CopyOnWriteArrayList<java.net.Socket>()
        private val byPath = java.util.concurrent.ConcurrentHashMap<String, java.net.Socket>()
        val port = server.localPort

        /** The path of each request without its query, in the order they came. */
        val paths = CopyOnWriteArrayList<String>()

        /** Break the connection of the request to [path], as a network that fails does: the client reads an error, not an end. */
        fun drop(path: String) {
            byPath[path]?.apply {
                setSoLinger(true, 0)
                close()
            }
        }

        init {
            Thread {
                runCatching {
                    while (true) {
                        val socket = server.accept()
                        sockets += socket
                        Thread {
                            runCatching {
                                val input = socket.getInputStream().bufferedReader()
                                var line = input.readLine()
                                val path =
                                    line
                                        .orEmpty()
                                        .split(' ')
                                        .getOrElse(1) { "" }
                                        .substringBefore('?')
                                byPath[path] = socket
                                paths += path
                                while (!line.isNullOrEmpty()) line = input.readLine()
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n: open\n\n".toByteArray())
                                    flush()
                                }
                                // Held open until the client closes it, which ends the read.
                                input.readText()
                            }
                        }.apply {
                            isDaemon = true
                            start()
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        }

        override fun close() {
            sockets.forEach { runCatching { it.close() } }
            server.close()
        }
    }

    // The earlier stream's close is held until what came after it is done, as a slow close of a stream may come.
    fun `test an earlier request does not speak for the one after it`() {
        val queue = toolWindowRuns()
        Streaming().use { server ->
            write(Requests.ENV_FILE, """{"baseUrl": "http://127.0.0.1:${server.port}"}""")
            try {
                val panel = InspectorPanel(project, testRootDisposable)
                await(panel.pushRequests(null))
                val events = events(panel)
                val status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "idle" }
                val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single()
                val stop = button(panel, "Stop")
                val found = ArrayList<String>()

                fun open() {
                    url.text = "{{baseUrl}}/feed"
                    button(panel, "Connect").doClick()
                    until({ "the stream does not open: ${status.text}" }) { status.text.startsWith("open") }
                    settle(100)
                    queue.holding = true
                }

                fun heldClose(what: String) {
                    if (!within(5) { queue.held.isNotEmpty() }) found += "$what: the earlier stream told nothing as it closed"
                    settle(200)
                    queue.release()
                    settle(100)
                }

                open()
                val before = lines(events).toSet()
                url.text = "{{nope}}/x"
                button(panel, "Connect").doClick()
                until({ "the new request shows no error line" }) { lines(events).any { it !in before } }
                heldClose("Connect")
                if (status.text != "error" || status.toolTipText != "error<br>{{nope}}/x") {
                    found += "after Connect the status is ${status.text} with the tooltip ${status.toolTipText}"
                }
                if (stop.isEnabled) found += "after Connect Stop is enabled"

                open()
                stop.doClick()
                heldClose("Stop")
                if (status.text != "idle" ||
                    status.toolTipText != "idle"
                ) {
                    found += "after Stop the status is ${status.text} with the tooltip ${status.toolTipText}"
                }
                if (stop.isEnabled) found += "after Stop Stop is enabled"
                assertEquals("", found.joinToString("\n"))
            } finally {
                queue.release()
                remove(Requests.ENV_FILE)
                InspectorState.getInstance(project).loadState(InspectorState.State())
            }
        }
    }

    /** A panel over a server that streams, with what the tests of more than one request look at. */
    private inner class Streams(
        val server: Streaming,
    ) {
        val panel = InspectorPanel(project, testRootDisposable)
        val events: JScrollPane
        val status: JLabel
        val url: JBTextField
        val stop: JButton

        init {
            await(panel.pushRequests(null))
            events = events(panel)
            status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "idle" }
            url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single()
            stop = button(panel, "Stop")
        }

        fun connect(path: String) {
            url.text = "{{baseUrl}}$path"
            button(panel, "Connect").doClick()
        }

        /** Connect to [path] and wait until its stream is open. */
        fun open(path: String) {
            connect(path)
            until({ "$path does not open: ${status.text} ${status.toolTipText}" }) { isOpen(path) }
            settle(100)
        }

        fun isOpen(path: String) = status.text.startsWith("open") && status.toolTipText.endsWith("<br>http://127.0.0.1:${server.port}$path")
    }

    /** Run [test] over a server that streams, with the env file pointing at it. */
    private fun streams(test: (Streams, Queue) -> Unit) {
        val queue = toolWindowRuns()
        Streaming().use { server ->
            write(Requests.ENV_FILE, """{"baseUrl": "http://127.0.0.1:${server.port}"}""")
            try {
                test(Streams(server), queue)
            } finally {
                queue.release()
                remove(Requests.ENV_FILE)
                InspectorState.getInstance(project).loadState(InspectorState.State())
            }
        }
    }

    /** Wait, without running the UI thread, until the queue holds something or [seconds] have passed. */
    private fun heldWithin(
        queue: Queue,
        seconds: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + seconds * 1000
        while (queue.held.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        // What else the same close tells comes right after.
        Thread.sleep(200)
        return queue.held.isNotEmpty()
    }

    fun `test Stop and Connect stop a request still being prepared`() =
        streams { s, _ ->
            s.open("/feed")
            // Stop is enabled by the stream that is open, and clicked before the request after it is prepared.
            s.connect("/stopped")
            s.stop.doClick()
            settle(500)
            val found = ArrayList<String>()
            if (s.status.text != "idle" ||
                s.status.toolTipText != "idle"
            ) {
                found += "after Stop the status is ${s.status.text} ${s.status.toolTipText}"
            }

            s.open("/feed")
            s.connect("/first")
            s.connect("/second")
            if (!within(5) { s.isOpen("/second") }) found += "the second Connect does not open: ${s.status.text} ${s.status.toolTipText}"
            settle(300)
            if (s.server.paths != listOf("/feed", "/feed", "/second")) found += "the server was sent ${s.server.paths}"
            assertEquals("", found.joinToString("\n"))
        }

    // Stop and the next Connect are clicked before the UI thread runs again, so the variables of the first are not read back yet.
    fun `test a request stopped or replaced while its variables are read shows no error`() =
        streams { s, _ ->
            val found = ArrayList<String>()
            s.open("/feed")
            var before = lines(s.events).toSet()
            s.url.text = "{{nope}}/x"
            button(s.panel, "Connect").doClick()
            s.stop.doClick()
            settle(500)
            if (s.status.text != "idle" ||
                s.status.toolTipText != "idle"
            ) {
                found += "after Stop the status is ${s.status.text} ${s.status.toolTipText}"
            }
            lines(s.events).filter { it !in before }.map { it.text }.let {
                if (it.isNotEmpty()) {
                    found +=
                        "after Stop the event list shows $it"
                }
            }

            s.open("/feed")
            before = lines(s.events).toSet()
            s.url.text = "{{nope}}/x"
            button(s.panel, "Connect").doClick()
            s.connect("/b")
            if (!within(5) { s.isOpen("/b") }) found += "the second Connect does not open: ${s.status.text} ${s.status.toolTipText}"
            settle(300)
            if (!s.isOpen("/b")) found += "after the second Connect the status is ${s.status.text} ${s.status.toolTipText}"
            lines(s.events).filter { it !in before }.map { it.text }.let {
                if (it.isNotEmpty()) {
                    found +=
                        "after the second Connect the event list shows $it"
                }
            }
            assertEquals("", found.joinToString("\n"))
        }

    // The earlier stream's close is held until the request after it is open, as a slow close of a stream may come.
    fun `test a later request that is open keeps its status when the earlier stream's close comes after it`() =
        streams { s, queue ->
            s.open("/feed")
            val before = lines(s.events).toSet()
            queue.holding = true
            s.connect("/b")
            // The UI thread does not run meanwhile, so only the earlier stream's close can come.
            val closed = heldWithin(queue, 5)
            val earlier = queue.held.toList()
            queue.held.clear()
            queue.holding = false
            until({ "/b does not open: ${s.status.text} ${s.status.toolTipText}" }) { s.isOpen("/b") }
            earlier.forEach { it.run() }
            settle(200)
            val found = ArrayList<String>()
            if (!closed) found += "the earlier stream told nothing as it closed"
            if (!s.isOpen("/b")) found += "the status is ${s.status.text} with the tooltip ${s.status.toolTipText}"
            if (!s.stop.isEnabled) found += "Stop is disabled"
            val shown = lines(s.events).filter { it !in before }.map { it.text }
            if (shown.isNotEmpty()) found += "the event list shows $shown"
            assertEquals("", found.joinToString("\n"))
        }

    fun `test a later request that is open keeps its status when the earlier stream's error comes after it`() =
        streams { s, queue ->
            s.open("/feed")
            val before = lines(s.events).toSet()
            queue.holding = true
            s.server.drop("/feed")
            val failed = heldWithin(queue, 5)
            val earlier = queue.held.toList()
            queue.held.clear()
            queue.holding = false
            s.open("/b")
            earlier.forEach { it.run() }
            settle(200)
            val found = ArrayList<String>()
            if (!failed) found += "the earlier stream told nothing as it broke"
            if (!s.isOpen("/b")) found += "the status is ${s.status.text} with the tooltip ${s.status.toolTipText}"
            if (!s.stop.isEnabled) found += "Stop is disabled"
            val shown = lines(s.events).filter { it !in before }.map { it.text }
            if (shown.isNotEmpty()) found += "the event list shows $shown"
            assertEquals("", found.joinToString("\n"))
        }

    fun `test an error that keeps a request from being sent or ends it says error, with the URL of that request`() {
        toolWindowRuns()
        // A port no test server can take, which refuses every connection: a free one found and let go may be another's by then.
        val port = 1

        // [sent] is the URL as filled in, or as written when filling it in is what failed.
        class Case(
            val what: String,
            val env: String,
            val url: String,
            val sent: String,
            val says: String,
            val signals: String = "",
            val headers: String = "",
        )
        val h = """{"baseUrl": "http://h:1"}"""
        val closed = """{"baseUrl": "http://127.0.0.1:$port"}"""
        val cases =
            listOf(
                Case("an env file that is not valid", "[]", "{{baseUrl}}/x?a=1&b=2", "{{baseUrl}}/x?a=1&b=2", "env.json is not valid"),
                Case("a variable that is unknown", h, "{{nope}}/x", "{{nope}}/x", "{{nope}} is not set"),
                Case(
                    "a variable that is misplaced",
                    h,
                    "{{baseUrl}}/x",
                    "{{baseUrl}}/x",
                    "belongs in the URL field",
                    signals = "{{baseUrl}}",
                ),
                Case(
                    "a variable that is not set",
                    """{"baseUrl": "http://h:1", "params": {"id": ""}}""",
                    "{{baseUrl}}/x/{{id}}",
                    "{{baseUrl}}/x/{{id}}",
                    "{{id}} is empty",
                ),
                Case("signals that are not valid JSON", h, "{{baseUrl}}/x", "http://h:1/x", "Signals are not valid JSON", signals = "{"),
                Case("a URL that cannot be sent", h, "{{baseUrl}}/x?filter[name]=1", "http://h:1/x?filter[name]=1", "The URL holds ["),
                Case(
                    "a header the HTTP client will not set",
                    closed,
                    "{{baseUrl}}/x",
                    "http://127.0.0.1:$port/x",
                    "The header Expect is the HTTP client's own",
                    headers = "Expect: 100-continue",
                ),
                Case("a failed connection", closed, "{{baseUrl}}/x", "http://127.0.0.1:$port/x", "Connection refused"),
            )
        val panel = InspectorPanel(project, testRootDisposable)
        await(panel.pushRequests(null))
        val events = events(panel)
        val status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "idle" }
        val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single()
        val (signals, headers) = UIUtil.findComponentsOfType(form(panel), JBTextArea::class.java).filter { it.isEditable }
        val stop = button(panel, "Stop")
        val found = ArrayList<String>()
        try {
            for (c in cases) {
                write(Requests.ENV_FILE, c.env)
                url.text = c.url
                signals.text = c.signals
                headers.text = c.headers
                setStatus(panel, "open · 200 OK", StreamClient.Status.OPEN, "http://h/old")
                val before = lines(events).toSet()
                button(panel, "Connect").doClick()
                until({ "${c.what} shows no error line" }) { lines(events).any { it !in before } }
                // A connection that failed is closed after its error is told.
                settle()
                val line = lines(events).filter { it !in before }.joinToString(" | ") { it.text }
                if (c.says !in line) found += "${c.what}: the error line says $line"
                val tooltip = "error<br>${StringUtil.escapeXmlEntities(c.sent)}"
                if (status.text != "error" || status.toolTipText != tooltip) {
                    found += "${c.what}: the status is ${status.text} with the tooltip ${status.toolTipText}, not $tooltip"
                }
                if (stop.isEnabled) found += "${c.what}: Stop is enabled"
            }
        } finally {
            remove(Requests.ENV_FILE)
            InspectorState.getInstance(project).loadState(InspectorState.State())
        }
        assertEquals("", found.joinToString("\n"))
    }

    fun `test an error that is not about the request leaves the status of an open stream as it was`() {
        // What the panel does later on the UI thread runs, so a status it sets there is seen.
        toolWindowRuns()
        val settings = StreamlordSettings.getInstance(project)
        write(Requests.REQUESTS_FILE, written)
        // Not a JSON object, so neither Edit variables nor Use baseUrl can change it.
        write(Requests.ENV_FILE, "[]")
        val input = TestDialogManager.setTestInputDialog { "a" }
        val dialog = TestDialogManager.setTestDialog(TestDialog.YES)
        try {
            val panel = InspectorPanel(project, testRootDisposable)
            await(panel.pushRequests(SavedRequest("feed", "/feed", "GET", "", "")))
            val events = events(panel)
            val editVariables = UIUtil.findComponentsOfType(panel, ActionLink::class.java).single { it.text == "Edit variables" }
            showError(panel, "The server is elsewhere.", useBaseUrl = "http://localhost:9")
            val useBaseUrl =
                UIUtil.findComponentsOfType(events, ActionLink::class.java).single {
                    it.text ==
                        "Use http://localhost:9 in ${Requests.ENV_FILE}"
                }
            // A path that leaves the project: Save and Delete are refused, and the default file is still read.
            settings.state.requestsFile = "../elsewhere/inspector.json"
            val apply = panel.javaClass.getDeclaredMethod("applyFrame", DatastarFrame::class.java).apply { isAccessible = true }

            fun patch(signals: String) =
                apply.invoke(panel, DatastarFrame("datastar-patch-signals", null, null, mapOf("signals" to signals), "", 0L))
            val url = UIUtil.findComponentsOfType(panel, JBTextField::class.java).single()
            val failures =
                listOf<Pair<String, () -> Unit>>(
                    "a Save that fails" to { button(panel, "Save").doClick() },
                    "a Delete that fails" to { button(panel, "Delete").doClick() },
                    "Copy as curl with a variable not set" to {
                        url.text = "{{nope}}/x"
                        button(panel, "Copy as curl").doClick()
                    },
                    "Edit variables that fails" to { editVariables.doClick() },
                    "Use baseUrl that fails" to { useBaseUrl.doClick() },
                    "a signal patch the signal store cannot take" to {
                        patch("""{"a":[1,2]}""")
                        patch("""{"b":1,"a":{"0":7,"length":-1},"c":2}""")
                    },
                )
            val status = UIUtil.findComponentsOfType(form(panel), JLabel::class.java).single { it.text == "error" || it.text == "idle" }
            val stop = button(panel, "Stop")
            val found = ArrayList<String>()
            for ((what, fail) in failures) {
                setStatus(panel, "open · 200 OK", StreamClient.Status.OPEN, "http://h/feed")
                val before = lines(events).toSet()
                fail()
                until({ "$what shows no error line" }) { lines(events).any { it !in before } }
                settle(100)
                if (status.text != "open · 200 OK" || status.toolTipText != "open · 200 OK<br>http://h/feed") {
                    found += "$what: the status is ${status.text} with the tooltip ${status.toolTipText}"
                }
                if (!stop.isEnabled) found += "$what: Stop is disabled"
            }
            assertEquals("", found.joinToString("\n"))
        } finally {
            TestDialogManager.setTestInputDialog(input)
            TestDialogManager.setTestDialog(dialog)
            settings.state.requestsFile = Requests.REQUESTS_FILE
            remove(Requests.ENV_FILE)
            remove(Requests.REQUESTS_FILE)
        }
    }

    private companion object {
        val FORM_BUTTONS = listOf("Clear", "Connect", "Copy as curl", "Delete", "Reset signals", "Save", "Stop")
        val ACTION_BUTTONS = listOf("Connect", "Stop", "Clear", "Reset signals", "Copy as curl")

        /** A requests file as a person writes one: members and an entry the inspector does not know, and a layout of its own. */
        val HAND_WRITTEN =
            """
            {
              "version": 1,
              "team": "blue",
              "requests": [
                {
                  "name": "feed",
                  "url": "{{baseUrl}}/feed",
                  "method": "POST",
                  "signals": { "search": "ash", "n": 1.0 },
                  "headers": { "X-Id": "7" },
                  "note": "written by hand"
                },
                { "name": "no url here" },
                { "name": "plain", "url": "http://h/feed" }
              ]
            }
            """.trimIndent() + "\n"
    }
}
