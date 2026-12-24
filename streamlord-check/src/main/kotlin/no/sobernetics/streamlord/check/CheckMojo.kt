package no.sobernetics.streamlord.check

import org.apache.maven.artifact.Artifact
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.project.MavenProject
import org.codehaus.plexus.util.xml.Xpp3Dom
import java.io.File

private const val FOUND = 1

/** The first Java that warns of what Kotlin's analysis does with memory, unless it is allowed. */
private const val WARNS_OF_UNSAFE = 23

/**
 * The goal `check` of this jar as a Maven plugin: starts the program in a process of its own, on all that is below `src/main` and
 * the folders the build names. `META-INF/maven/plugin.xml` declares it, and sets the fields.
 */
public class CheckMojo : AbstractMojo() {
    private lateinit var project: MavenProject

    /** This jar and all it needs. */
    private lateinit var artifacts: List<Artifact>

    private lateinit var root: File
    private lateinit var prefix: String
    private lateinit var maxHeapSize: String
    private var skip = false

    /** Whether to make the fixes that are the one right answer: `-Dstreamlord.fix`. */
    private var fix = false

    override fun execute() {
        if (skip) return
        val code = (project.compileSourceRoots + kotlinFolders()).map { project.basedir.resolve(it).canonicalFile }
        val resources = resourceFolders()
        val (generated, written) = folders(code + resources).partition { it.startsWith(File(project.build.directory).canonicalFile) }
        if (written.isEmpty()) {
            // A parent has no code. Where the folder is there, what the build calls its own folder holds the code too.
            if (main.isDirectory) throw MojoExecutionException("Streamlord found nothing to check in $main, which is there.")
            return log.info("There is nothing to check: $main is not there.")
        }
        val kotlin = written.flatMap { folder -> folder.walkTopDown().filter { it.isFile && it.extension == "kt" } }
        // The build compiles what is in its code folders: Kotlin anywhere else is a sample or a template, and no code to check.
        val excluded = kotlin.filter { file -> code.none(file::startsWith) }
        // Kotlin outside the resources is meant to be compiled, also where Kotlin's plugin was not told of its folder.
        compiled(kotlin.any { file -> code.any(file::startsWith) || resources.none(file::startsWith) })
        val target = File(project.build.directory, "streamlord").apply { mkdirs() }
        val report = target.resolve("main.txt").apply { delete() }
        val json = target.resolve("main.jsonl").apply { delete() }
        val arguments = target.resolve("arguments.txt")
        arguments.writeText(
            buildList {
                for (folder in written) addAll(listOf(told(folder, code, resources), folder.path))
                for (folder in generated) addAll(listOf("--resolve", folder.path))
                for (file in excluded) addAll(listOf("--exclude", file.path))
                // The module's own classes are among them, so what the build generates is known, whatever made it.
                for (entry in project.compileClasspathElements) addAll(listOf("--classpath", entry))
                addAll(listOf("--prefix", prefix, "--report", report.path, "--json", json.path))
                if (fix) add("--fix")
            }.joinToString("\n"),
        )
        val exit = run(arguments)
        // Java itself ends with 1 where it does not start, and then there is no report.
        if (exit == FOUND && report.isFile) {
            throw MojoFailureException(
                "Streamlord found mistakes in the markup. They are listed above, and all findings are in $report, and as JSON in $json.",
            )
        }
        if (exit != 0) {
            throw MojoExecutionException(
                "Streamlord could not check all of the code. What is wrong is said above. If it ran out of memory, set maxHeapSize in " +
                    "the plugin's configuration, which is $maxHeapSize.",
            )
        }
    }

    /** Fails where the module has Kotlin code and no classes: what is generated would not be known, and the check be a weaker one. */
    private fun compiled(kotlin: Boolean) {
        val classes = File(project.build.outputDirectory)
        if (kotlin && classes.walkTopDown().none { it.isFile && it.extension == "class" }) {
            throw MojoExecutionException(
                "Streamlord checks compiled code, and the Kotlin code of ${project.artifactId} has not been compiled: " +
                    "there are no classes in $classes. Run mvn verify, or mvn compile streamlord:check. If that is what " +
                    "you ran, Kotlin's plugin does not find the code: set sourceDirectory to src/main/kotlin.",
            )
        }
    }

    private fun run(arguments: File): Int {
        val command =
            buildList {
                add(File(System.getProperty("java.home"), "bin/java").path)
                add("-Xmx$maxHeapSize")
                if (Runtime.version().feature() >= WARNS_OF_UNSAFE) add("--sun-misc-unsafe-memory-access=allow")
                addAll(listOf("-cp", artifacts.joinToString(File.pathSeparator) { it.file.path }))
                addAll(listOf("no.sobernetics.streamlord.check.Check", "@$arguments"))
            }
        val process =
            ProcessBuilder(command)
                .directory(root)
                .redirectErrorStream(true)
                .start()
        val said = process.inputReader().readLines()
        val exit = process.waitFor()
        said.forEach(if (exit == 0) log::info else log::error)
        return exit
    }

    private val main: File get() = project.basedir.resolve("src/main")

    /** The folders with code, resources or pages in them, none inside another: those the build [names] and all below the main folder. */
    private fun folders(names: List<File>): List<File> {
        val all = (names + main.listFiles().orEmpty().map { it.canonicalFile }).filter { it.isDirectory }.distinct()
        return all.filter { folder -> all.none { it != folder && folder.startsWith(it) } }
    }

    /**
     * The option that says what the build says [folder] is. One it names as neither, and one that holds a folder of the other kind,
     * is read by the names in it.
     */
    private fun told(
        folder: File,
        code: List<File>,
        resources: List<File>,
    ): String {
        val (codeIn, resourcesIn) = listOf(code, resources).map { folders -> folders.filter { it.startsWith(folder) } }
        return when {
            folder in codeIn && resourcesIn.isEmpty() -> "--code"
            folder in resourcesIn && codeIn.isEmpty() -> "--resources"
            else -> "--source"
        }
    }

    /** The folders of the resources. A resource may be one file of a folder that holds the whole module, a licence: that is none. */
    private fun resourceFolders(): List<File> =
        project.resources.map { project.basedir.resolve(it.directory).canonicalFile }.filter { !main.canonicalFile.startsWith(it) }

    /** The folders Kotlin's plugin is told to compile, which Maven's own list of source folders may not have. */
    private fun kotlinFolders(): List<String> {
        val kotlin = project.getPlugin("org.jetbrains.kotlin:kotlin-maven-plugin") ?: return emptyList()
        return (kotlin.executions.filter { "compile" in it.goals }.map { it.configuration } + kotlin.configuration)
            .filterIsInstance<Xpp3Dom>()
            .flatMap {
                it
                    .getChild("sourceDirs")
                    ?.children
                    .orEmpty()
                    .mapNotNull(Xpp3Dom::getValue)
            }
    }
}
