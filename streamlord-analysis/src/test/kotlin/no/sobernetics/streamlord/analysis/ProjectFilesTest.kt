package no.sobernetics.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectFilesTest {
    @Test
    fun `every extension an engine is named by is read as markup`() {
        val extensions = "jte kte ftl ftlh ftlx vm vtl cshtml razor blade.php gohtml gotmpl tmpl erb ejs".split(' ')
        val named = extensions.filter { ProjectFiles.engineOf("page.$it") != null }
        val unread = named.filter { ProjectFiles.languageOf("src/main/resources/templates/page.$it") != SourceLanguage.HTML }
        assertEquals(emptyList(), unread, "named by an engine, and left out of the files read")
    }
}
