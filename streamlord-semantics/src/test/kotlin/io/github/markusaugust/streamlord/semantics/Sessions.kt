package io.github.markusaugust.streamlord.semantics

import com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.api.standalone.buildStandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.api.standalone.disposeGlobalStandaloneApplicationServices
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtLibraryModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSdkModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSourceModule
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/** The test JVM's class path entries whose path holds one of [parts]: the libraries a case's code is compiled against. */
fun classPath(vararg parts: String): List<File> =
    System
        .getProperty("java.class.path")
        .split(File.pathSeparator)
        .filter { entry -> parts.any { it in entry } }
        .map(::File)

/**
 * [read] in a standalone session over the Kotlin files under [sources] with [libraries], on the JDK the tests run on.
 * The session and the application around it are let go after, so the JVM can end.
 */
fun <T> inSession(
    sources: File,
    libraries: List<File>,
    read: (StandaloneAnalysisAPISession, List<KtFile>) -> T,
): T {
    System.setProperty("java.awt.headless", "true")
    val disposable = Disposer.newDisposable()
    try {
        val session =
            buildStandaloneAnalysisAPISession(disposable) {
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
                    val libs =
                        addModule(
                            buildKtLibraryModule {
                                addBinaryRoots(libraries.map { it.toPath() })
                                platform = JvmPlatforms.defaultJvmPlatform
                                libraryName = "libraries"
                            },
                        )
                    addModule(
                        buildKtSourceModule {
                            addSourceRoot(sources.toPath())
                            addRegularDependency(jdk)
                            addRegularDependency(libs)
                            platform = JvmPlatforms.defaultJvmPlatform
                            moduleName = "cases"
                        },
                    )
                }
            }
        val files =
            session.modulesWithFiles.values
                .flatten()
                .filterIsInstance<KtFile>()
        return read(session, files)
    } finally {
        Disposer.dispose(disposable)
        disposeGlobalStandaloneApplicationServices()
    }
}
