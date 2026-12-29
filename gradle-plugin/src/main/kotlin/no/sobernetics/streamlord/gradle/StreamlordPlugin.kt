package no.sobernetics.streamlord.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import java.util.Properties
import java.util.concurrent.Callable

private const val KOTLIN = "org.jetbrains.kotlin.jvm"

/** The oldest Java the check runs on. */
private const val OLDEST_JAVA = 17

/**
 * Adds the task `streamlordCheck` to a Kotlin/JVM project and to its `check`: the HTML and the Datastar attributes of the main
 * source set are checked, with the type of every value. The program that does it is resolved apart from every configuration of
 * the project and runs in a process of its own, so nothing of it reaches the project's class paths.
 */
public class StreamlordPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("streamlord", StreamlordExtension::class.java)
        extension.prefix.convention("data-")
        extension.maxHeapSize.convention("512m")
        project.pluginManager.withPlugin(KOTLIN) { project.registerCheck(extension) }
        // A check that silently is none would be taken for a clean one.
        project.afterEvaluate {
            if (!it.pluginManager.hasPlugin(KOTLIN)) {
                throw GradleException(
                    "Streamlord checks Kotlin/JVM projects, and ${it.displayName} has no $KOTLIN. Apply that, or take Streamlord's plugin out.",
                )
            }
        }
    }

    private fun Project.registerCheck(extension: StreamlordExtension) {
        // Detached, so that a version the project forces on all of its configurations is not forced on the program.
        extension.program.convention(
            configurations.detachedConfiguration(dependencies.create("no.sobernetics.streamlord:streamlord-check:$VERSION")),
        )
        val java = extensions.getByType(JavaPluginExtension::class.java)
        val main = java.sourceSets.getByName("main")
        val kotlin = main.extensions.getByName("kotlin") as SourceDirectorySet
        // Asked for what it compiles by name, since Kotlin's plugin may be loaded where this one cannot see its classes. Kapt
        // hands its code to this task alone.
        val compile = tasks.named("compileKotlin")

        fun compiled(getter: String) = files(Callable { compile.get().let { it.javaClass.getMethod(getter).invoke(it) } })
        val check =
            tasks.register("streamlordCheck", StreamlordCheck::class.java) { task ->
                task.group = "verification"
                task.description = "Checks the HTML and the Datastar attributes in the main source set."
                // Code that does not compile has no types to judge by, and only the compilation and the resources' own task know of
                // every step that makes some.
                task.dependsOn(compile, tasks.named(main.processResourcesTaskName))
                task.program.from(extension.program)
                task.codeFolders.from(kotlin.sourceDirectories)
                task.resourceFolders.from(main.resources.sourceDirectories)
                task.mainFolder.from(layout.projectDirectory.dir("src/main"))
                task.compiled.from(compiled("getSources"), compiled("getJavaSources"))
                task.resources.from(main.resources)
                task.buildDirectory.set(layout.buildDirectory)
                task.locations.set(
                    provider {
                        (
                            listOf(
                                projectDir,
                            ) + kotlin.srcDirs + main.resources.srcDirs
                        ).map {
                            (it.relativeToOrNull(rootDir) ?: it).invariantSeparatorsPath
                        }
                    },
                )
                task.classPath.from(compiled("getLibraries"))
                task.prefix.set(extension.prefix)
                task.maxHeapSize.set(extension.maxHeapSize)
                // The JDK the code is compiled against, whose types the check reads, where it is one the check runs on.
                val toolchains = extensions.getByType(JavaToolchainService::class.java)
                task.launcher.convention(
                    java.toolchain.languageVersion
                        .map { it.canCompileOrRun(OLDEST_JAVA) }
                        .orElse(true)
                        .flatMap { runs ->
                            if (runs) {
                                toolchains.launcherFor(java.toolchain)
                            } else {
                                toolchains.launcherFor { it.languageVersion.set(JavaLanguageVersion.current()) }
                            }
                        },
                )
                task.workingDirectory.set(rootDir)
                task.report.convention(layout.buildDirectory.file("reports/streamlord/main.txt"))
                task.jsonReport.convention(layout.buildDirectory.file("reports/streamlord/main.jsonl"))
                task.fix.convention(false)
                // A run that fixes changes the sources it read, so what it left is never the answer to the same inputs again.
                val fixes = task.fix
                task.outputs.upToDateWhen { !fixes.get() }
                task.outputs.cacheIf { !fixes.get() }
            }
        tasks.named("check") { it.dependsOn(check) }
        tasks.register("streamlordExplain", StreamlordExplain::class.java) { task ->
            task.group = "help"
            task.description = "Prints what a code of the Streamlord check means, with a wrong and a right form: --code <code>."
            task.program.from(extension.program)
        }
    }

    private companion object {
        val VERSION: String =
            Properties()
                .apply { StreamlordPlugin::class.java.getResourceAsStream("version.properties")!!.use(::load) }
                .getProperty("version")
    }
}
