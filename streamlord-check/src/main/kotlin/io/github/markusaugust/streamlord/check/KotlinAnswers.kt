package io.github.markusaugust.streamlord.check

import com.intellij.openapi.util.Disposer
import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.Issue
import io.github.markusaugust.streamlord.analysis.Modules
import io.github.markusaugust.streamlord.analysis.Source
import io.github.markusaugust.streamlord.semantics.LanguageMarks
import io.github.markusaugust.streamlord.semantics.foreign
import io.github.markusaugust.streamlord.semantics.markedHtml
import io.github.markusaugust.streamlord.semantics.valueAnswers
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.standalone.buildStandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtLibraryModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSdkModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSourceModule
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import java.io.File
import java.nio.file.Path

private const val CORE = "io/github/markusaugust/streamlord/core/domain/Trusted"
private const val HTML = "io/github/markusaugust/streamlord/html/JsLiteral"

/** [sources] as Kotlin is given them: whole folders, or file by file where some are [excluded]. */
private fun rootsOf(
    sources: List<File>,
    excluded: Set<File>,
): List<Path> {
    val folders = sources.map { it.canonicalFile }
    if (excluded.isEmpty()) return folders.map(File::toPath)
    return folders.flatMap { it.walkTopDown() }.filter { it.isFile && it !in excluded }.map(File::toPath)
}

/** What Kotlin knows of the code in [sources], compiled against [classPath] and the JDK this runs on. */
internal class KotlinAnswers(
    sources: List<File>,
    excluded: Set<File>,
    classPath: List<File>,
) {
    private val analyzer = Analyzer()

    private val files: Map<String, KtFile>

    init {
        // Set before the platform is touched: it starts a window toolkit otherwise.
        System.setProperty("java.awt.headless", "true")
        val session =
            buildStandaloneAnalysisAPISession(Disposer.newDisposable()) {
                buildKtModuleProvider {
                    platform = JvmPlatforms.defaultJvmPlatform
                    val jdk =
                        addModule(
                            buildKtSdkModule {
                                addBinaryRootsFromJdkHome(File(System.getProperty("java.home")).toPath(), isJre = false)
                                platform = JvmPlatforms.defaultJvmPlatform
                                libraryName = "JDK"
                            },
                        )
                    val libraries =
                        addModule(
                            buildKtLibraryModule {
                                addBinaryRoots(classPath.map { it.absoluteFile.toPath() })
                                platform = JvmPlatforms.defaultJvmPlatform
                                libraryName = "libraries"
                            },
                        )
                    addModule(
                        buildKtSourceModule {
                            addSourceRoots(rootsOf(sources, excluded))
                            addRegularDependency(jdk)
                            addRegularDependency(libraries)
                            platform = JvmPlatforms.defaultJvmPlatform
                            moduleName = "main"
                        },
                    )
                }
            }
        files =
            session.modulesWithFiles.values
                .flatten()
                .filterIsInstance<KtFile>()
                .associateBy { File(it.virtualFilePath).canonicalPath }
        // A class of the library itself: Unit and its like the analysis knows without it.
        if (files.isNotEmpty() && !sees("kotlin/KotlinVersion")) {
            throw UsageException("the class path has no Kotlin standard library, so it cannot be what the code is compiled against")
        }
        if (files.isNotEmpty() && sees(HTML) && !sees(CORE)) {
            throw UsageException("the class path has streamlord-html and not the streamlord-core it is built on")
        }
    }

    /** Which of Streamlord's modules the code can use, by a public class each has had since 0.10.0, and core's `Html`, which came in 0.16.0. */
    private val modules: Modules by lazy {
        Modules.known(
            core = sees(CORE),
            htmlDsl = sees(HTML),
            coreHtml = sees("io/github/markusaugust/streamlord/core/domain/Html"),
        )
    }

    private fun sees(name: String): Boolean {
        val id = ClassId.fromString(name)
        return analyze(files.values.first()) { contextOf<KaSession>().findClass(id) != null }
    }

    private val failed = LinkedHashSet<File>()

    private val asked = HashSet<File>()

    /** The files of which Kotlin told nothing, or not all that was asked: the text decided there, as it does in `checkProject`. */
    val unanswered: Set<File> get() = failed

    /**
     * Notes each Kotlin file in [folders] that was never told of: the walk passed over the folder it is in, as one of build output. A
     * script Kotlin's parser reads too, and it is no code of the module.
     */
    fun notePassedOver(folders: List<File>) {
        for ((path, _) in files) {
            val file = File(path)
            if (file.extension == "kt" && file !in asked &&
                folders.any(file::startsWith)
            ) {
                failed(file, "it lies in a folder that is taken for build output, and was not read")
            }
        }
    }

    /** Whether the code of [at] silences [issue] where it stands. */
    fun suppresses(
        at: File,
        issue: Issue,
    ): Boolean = files[at.canonicalPath]?.let { suppressed(it, issue) } == true

    /** [source], the text of [at], with what Kotlin knows of it. */
    fun told(
        at: File,
        source: Source,
    ): Source {
        asked += at.canonicalFile
        val file = files[at.canonicalPath] ?: return source.also { failed(at, "Kotlin's parser did not read it") }
        // An answer is asked for by where a value stands.
        if (file.text != source.text) return source.also { failed(at, "Kotlin's parser read another text") }
        return try {
            missing(file)?.let { failed(at, "$it is imported, and neither the class path nor a folder has it") }
            val foreign = answers(at, file, false, KaSession::foreign)
            val known =
                source.copy(
                    modules = modules,
                    foreign = { _, start -> foreign(start) },
                    markedHtml = LanguageMarks(file).let { marks -> answers(at, file, null) { f, start -> markedHtml(f, start, marks) } },
                )
            val values = analyzer.answered(known) { asked -> analyze(file) { contextOf<KaSession>().valueAnswers(file, asked) } }
            known.copy(valueAnswer = { start, end -> values[start to end] })
        } catch (e: Exception) {
            source.also { failed(at, "Kotlin's analysis failed", e) }
        } catch (e: StackOverflowError) {
            source.also { failed(at, "the code is too deep for Kotlin's analysis") }
        }
    }

    /** The first import of [file] that names nothing. Code that compiles has none, so the program was given less than the code needs. */
    private fun missing(file: KtFile): String? =
        analyze(file) {
            file.importDirectives.firstNotNullOfOrNull { import ->
                val name = import.importedFqName ?: return@firstNotNullOfOrNull null
                import.importPath?.pathStr.takeUnless { contextOf<KaSession>().names(import, name) }
            }
        }

    private fun KaSession.names(
        import: KtImportDirective,
        name: FqName,
    ): Boolean {
        if (import.isAllUnder && findPackage(name) != null) return true
        // What a compiler plugin adds to a class of the code, `serializer` to one, is in no source: the class says it is there.
        if (generateSequence(name) { it.parent().takeUnless(FqName::isRoot) }.any { ownClass(it) }) return true
        val last = import.importedReference?.let { (it as? KtQualifiedExpression)?.selectorExpression ?: it } as? KtNameReferenceExpression
        return last?.references?.filterIsInstance<KtReference>()?.any { it.resolveToSymbols().isNotEmpty() } != false
    }

    private fun KaSession.ownClass(name: FqName): Boolean =
        !name.isRoot && findClass(ClassId.topLevel(name))?.origin.let { it == KaSymbolOrigin.SOURCE || it == KaSymbolOrigin.JAVA_SOURCE }

    /** What [answer] gives for each place in [file], asked of once, and [unknown] where Kotlin's analysis fails. */
    private fun <T> answers(
        at: File,
        file: KtFile,
        unknown: T,
        answer: KaSession.(KtFile, Int) -> T,
    ): (Int) -> T {
        val kept = HashMap<Int, T>()
        return { start ->
            // Not getOrPut, which takes a null kept for one to find.
            if (start !in kept) {
                kept[start] =
                    try {
                        analyze(file) { contextOf<KaSession>().answer(file, start) }
                    } catch (e: Exception) {
                        unknown.also { failed(at, "Kotlin's analysis failed", e) }
                    } catch (e: StackOverflowError) {
                        unknown.also { failed(at, "the code is too deep for Kotlin's analysis") }
                    }
            }
            kept.getValue(start)
        }
    }

    private fun failed(
        at: File,
        why: String,
        e: Exception? = null,
    ) {
        if (!failed.add(at)) return
        System.err.println("streamlord-check: the types in $at are not known, so the check of it is weaker than it should be: $why")
        // One trace is enough to report the fault by.
        if (failed.size == 1) e?.printStackTrace()
    }
}
