package no.sobernetics.streamlord.intellij

import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.util.PathUtil
import kotlinx.html.TagConsumer
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.html.Casing
import no.sobernetics.streamlord.intellij.analysis.StreamlordLibrary
import no.sobernetics.streamlord.intellij.kit.CompiledTable
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * A module with the Kotlin standard library, Streamlord's core and DSL, and kotlinx.html: the
 * project of a Streamlord user, in which the DSL's names are Streamlord's. One object, so every
 * test class on it shares the light project.
 */
object StreamlordProject : LibrariesProject(
    "kotlin-stdlib" to jarOf(KotlinVersion::class.java),
    "streamlord-core" to jarOf(ElementPatchMode::class.java),
    "streamlord-kotlinx-html" to jarOf(Casing::class.java),
    "kotlinx-html" to jarOf(TagConsumer::class.java),
)

/** The Kotlin standard library and kotlinx.html, and nothing of Streamlord. */
object KotlinxHtmlProject : LibrariesProject(
    "kotlin-stdlib" to jarOf(KotlinVersion::class.java),
    "kotlinx-html" to jarOf(TagConsumer::class.java),
)

/** A Ktor user without the DSL: the standard library, streamlord-core and streamlord-ktor. */
object CoreKtorProject : LibrariesProject(
    "kotlin-stdlib" to jarOf(KotlinVersion::class.java),
    "streamlord-core" to jarOf(ElementPatchMode::class.java),
    "streamlord-ktor" to { markerJar(StreamlordLibrary.KTOR)!! },
)

/** A Spring user without the DSL: the standard library, streamlord-core and streamlord-spring. */
object CoreSpringProject : LibrariesProject(
    "kotlin-stdlib" to jarOf(KotlinVersion::class.java),
    "streamlord-core" to jarOf(ElementPatchMode::class.java),
    "streamlord-spring" to { markerJar(StreamlordLibrary.SPRING)!! },
)

/** Every module of Streamlord the plugin knows, with kotlinx.html. */
object AllModulesProject : LibrariesProject(
    *StreamlordProject.libraries.toTypedArray(),
    "streamlord-ktor" to { markerJar(StreamlordLibrary.KTOR)!! },
    "streamlord-spring" to { markerJar(StreamlordLibrary.SPRING)!! },
)

/** A light module with the jars of [libraries], found when the module is made. */
abstract class LibrariesProject(
    vararg libraries: Pair<String, () -> File>,
) : LightProjectDescriptor() {
    val libraries: List<Pair<String, () -> File>> = libraries.toList()

    override fun getModuleTypeId(): String = "JAVA_MODULE"

    override fun configureModule(
        module: Module,
        model: ModifiableRootModel,
        contentEntry: ContentEntry,
    ) {
        super.configureModule(module, model, contentEntry)
        for ((name, jar) in libraries) {
            val file = jar()
            PsiTestUtil.addLibrary(model, name, file.parent, file.name)
        }
    }
}

private fun jarOf(type: Class<*>): () -> File = { File(PathUtil.getJarPathForClass(type)) }

/** [StreamlordProject] with a component library of its own, `kit`, compiled into a jar. */
object CompiledKitProject : LibrariesProject(
    *StreamlordProject.libraries.toTypedArray(),
    "kit" to {
        val classes = CompiledTable::class.java
        val root = File(PathManager.getResourceRoot(classes.classLoader, classes.name.replace('.', '/') + ".class")!!)
        val folder = classes.packageName.replace('.', '/')
        File.createTempFile("kit", ".jar").also { jar ->
            jar.deleteOnExit()
            JarOutputStream(jar.outputStream()).use { out ->
                val module =
                    root
                        .resolve("META-INF")
                        .listFiles()
                        .orEmpty()
                        .filter { it.extension == "kotlin_module" }
                for (f in root
                    .resolve(folder)
                    .listFiles()
                    .orEmpty()
                    .toList() + module) {
                    out.putNextEntry(JarEntry(f.relativeTo(root).invariantSeparatorsPath))
                    out.write(f.readBytes())
                }
            }
        }
    },
)

/** The jar or folder that holds [library]'s marker class on the test's class path, found by its class file. */
fun markerJar(library: StreamlordLibrary): File? =
    PathManager
        .getResourceRoot(StreamlordProject::class.java.classLoader, library.marker.replace('.', '/') + ".class")
        ?.let { File(it) }

/** [StreamlordProject] with the JDK the tests run on, so Java's own classes resolve. */
object StreamlordJdkProject : LibrariesProject(*StreamlordProject.libraries.toTypedArray()) {
    private val home: String = System.getProperty("java.home")

    override fun getSdk(): Sdk {
        VfsRootAccess.allowRootAccess(ApplicationManager.getApplication(), home)
        return JavaSdk.getInstance().createJdk("tests", home, false)
    }
}

/** A platform test in [StreamlordProject]. */
abstract class StreamlordTestCase : BasePlatformTestCase() {
    /** What [block] gives in a read action off the UI thread, where the platform runs highlighting, hover and spelling. */
    protected fun <T> inBackground(block: () -> T): T =
        ApplicationManager
            .getApplication()
            .executeOnPooledThread<T> { ReadAction.nonBlocking<T>(block).executeSynchronously() }
            .get()

    override fun getProjectDescriptor(): LightProjectDescriptor = StreamlordProject
}

/** The Streamlord templates offered where a key is typed at the caret, as Tab finds them. */
fun streamlordTemplates(
    fixture: CodeInsightTestFixture,
    name: String,
    text: String,
): List<String> {
    fixture.configureByText(name, text)
    return streamlordTemplates(fixture)
}

/** The Streamlord templates offered at the caret of the file open in [fixture]. */
fun streamlordTemplates(fixture: CodeInsightTestFixture): List<String> =
    TemplateManagerImpl
        .listApplicableTemplates(TemplateActionContext.expanding(fixture.file, fixture.editor))
        .filter { it.groupName == "Streamlord" }
        .map { it.key }
        .sorted()
