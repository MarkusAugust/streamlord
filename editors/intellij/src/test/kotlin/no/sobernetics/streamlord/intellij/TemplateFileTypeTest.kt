package no.sobernetics.streamlord.intellij

import com.intellij.lang.html.HTMLLanguage
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.file.exclude.OverrideFileTypeManager
import com.intellij.openapi.fileTypes.ExactFileNameMatcher
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import no.sobernetics.streamlord.analysis.TemplateEngine
import no.sobernetics.streamlord.intellij.analysis.StreamlordAnalysis
import no.sobernetics.streamlord.intellij.analysis.templateEngine
import no.sobernetics.streamlord.intellij.index.SignalIndex

/**
 * A file's engine is named by its file type, as the plugin of the engine names it, before its name (#517). The names are
 * those of JetBrains' plugins for 2025.3: Blade's `Blade` (com.jetbrains.php.blade), GoLand's `Go Template`
 * (org.jetbrains.plugins.go-template), Ruby's `ERB` (org.jetbrains.plugins.ruby) and EJS's `EJS` (com.jetbrains.lang.ejs).
 */
class TemplateFileTypeTest : StreamlordTestCase() {
    /**
     * A file type of another plugin's, by its [name]. No language's: a language's file type, unregistered when the test
     * ends, would take its language with it.
     */
    private class PluginFileType(
        private val typeName: String,
    ) : FileType {
        override fun getName() = typeName

        override fun getDisplayName() = typeName

        override fun getDescription() = typeName

        override fun getDefaultExtension() = ""

        override fun getIcon() = null

        override fun isBinary() = false
    }

    /** A file type named [name], for the file [fileName] alone where one is given, until the test ends. */
    private fun register(
        name: String,
        fileName: String? = null,
    ): FileType {
        val type = PluginFileType(name)
        val types = FileTypeManager.getInstance() as FileTypeManagerImpl
        types.registerFileType(type, emptyList(), testRootDisposable, DefaultPluginDescriptor("streamlord.test.$name"))
        if (fileName != null) {
            val matcher = ExactFileNameMatcher(fileName)
            runWriteAction { types.associate(type, matcher) }
            Disposer.register(testRootDisposable) { runWriteAction { types.removeAssociation(type, matcher) } }
        }
        return type
    }

    private fun override(
        file: VirtualFile,
        type: FileType?,
    ) {
        val overrides = OverrideFileTypeManager.getInstance()
        runWriteAction {
            if (type == null) overrides.removeFile(file) else overrides.addFile(file, type)
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun reads(
        name: String,
        text: String,
    ) = StreamlordAnalysis.getInstance(project).htmlSignalReferences(myFixture.configureByText(name, text)).map { it.name }

    fun `test a blade, go, erb or ejs file type another plugin names is read with its engine`() {
        for ((type, engine, comment) in listOf(
            Triple("Blade", TemplateEngine.BLADE, "{{--" to "--}}"),
            Triple("Go Template", TemplateEngine.GO, "{{/*" to "*/}}"),
            Triple("ERB", TemplateEngine.ERB, "<%#" to "%>"),
            Triple("EJS", TemplateEngine.ERB, "<%#" to "%>"),
        )) {
            // A name that names no engine, so only the type can.
            val fileName = "page-${type.replace(' ', '-').lowercase()}.html"
            register(type, fileName)
            val (open, close) = comment
            val text = "$open <p data-text=\"\$hidden\"></p> $close<p data-text=\"\$shown\"></p>"
            val read = reads(fileName, text)
            assertEquals(type, myFixture.file.virtualFile.fileType.name)
            assertEquals(type, listOf("shown"), read)
            assertEquals(type, engine, templateEngine(myFixture.file.virtualFile))
            assertEquals(type, listOf("shown"), SignalIndex.getInstance(project).readsIn(myFixture.file).map { it.name })
        }
    }

    // The HTML tree of a template file has HTML's type, as XmlFileImpl gives its language's: the file's type names the engine.
    fun `test the html tree of a file of another plugin's type is read with the file's engine`() {
        val text = "{{-- <p data-text=\"\$hidden\"></p> --}}<p data-text=\"\$shown\"></p>"
        val file = LightVirtualFile("page.html", PluginFileType("Blade"), text)
        val html = object : SingleRootFileViewProvider(psiManager, file, false, HTMLLanguage.INSTANCE) {}.getPsi(HTMLLanguage.INSTANCE)!!
        assertEquals("HTML", html.fileType.name)
        assertEquals(TemplateEngine.BLADE, templateEngine(html))
        assertEquals(listOf("shown"), StreamlordAnalysis.getInstance(project).htmlSignalReferences(html).map { it.name })
    }

    // Overriding a file's type changes no text: the index reads the file again for its new engine all the same.
    fun `test the index reads a file again when its type is overridden`() {
        val razor = register("Razor")
        val page = myFixture.addFileToProject("page.html", "@* <p data-text=\"\$hidden\"></p> *@<p data-text=\"\$shown\"></p>").virtualFile
        val index = SignalIndex.getInstance(project)
        assertEquals(listOf(page), index.readsOf("hidden").map { it.file })
        // The override reparses the file later on the UI thread, as the action Override File Type does.
        override(page, razor)
        try {
            assertEquals("Razor", page.fileType.name)
            assertEmpty(index.readsOf("hidden"))
            assertEquals(listOf(page), index.readsOf("shown").map { it.file })
        } finally {
            override(page, null)
        }
        assertEquals(listOf(page), index.readsOf("hidden").map { it.file })
    }
}
