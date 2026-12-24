package no.sobernetics.streamlord.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.CompileClasspath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/** The program's exit where it found something. */
private const val FOUND = 1

/** The first Java that warns of what Kotlin's analysis does with memory, unless it is allowed. */
private const val WARNS_OF_UNSAFE = 23

/** Starts the program that checks the code, in a process of its own, and fails with what it finds. */
@CacheableTask
public abstract class StreamlordCheck
    @Inject
    constructor(
        private val processes: ExecOperations,
    ) : DefaultTask() {
        /** The program's jars. */
        @get:Classpath
        public abstract val program: ConfigurableFileCollection

        /** The folders of the code. */
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        @get:IgnoreEmptyDirectories
        public abstract val codeFolders: ConfigurableFileCollection

        /** The folders of the resources. */
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        @get:IgnoreEmptyDirectories
        public abstract val resourceFolders: ConfigurableFileCollection

        /** The folder each source folder of the main source set is in by default, whose other folders hold templates and pages. */
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        @get:IgnoreEmptyDirectories
        public abstract val mainFolder: ConfigurableFileCollection

        /** The Kotlin and Java files the build compiles, generated ones among them. */
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        public abstract val compiled: ConfigurableFileCollection

        /** The resources the build takes. */
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        public abstract val resources: ConfigurableFileCollection

        /** What is in this folder is generated: the checked code may use it, and it is not checked itself. */
        @get:Internal
        public abstract val buildDirectory: DirectoryProperty

        /** Where the folders are, from [workingDirectory]: the report names its files so. */
        @get:Input
        public abstract val locations: ListProperty<String>

        /** What the code is compiled against. */
        @get:CompileClasspath
        public abstract val classPath: ConfigurableFileCollection

        /** The prefix of Datastar's attributes. */
        @get:Input
        public abstract val prefix: Property<String>

        /** The most heap the program may take. */
        @get:Internal
        public abstract val maxHeapSize: Property<String>

        /** The Java the program runs on, whose own types the code is read against. */
        @get:Nested
        public abstract val launcher: Property<JavaLauncher>

        /** The folder the findings' paths are written from. */
        @get:Internal
        public abstract val workingDirectory: DirectoryProperty

        /** Every finding, those that fail nothing among them. */
        @get:OutputFile
        public abstract val report: RegularFileProperty

        /** Every finding as JSON, one object to a line, with its fixes as edits. */
        @get:OutputFile
        public abstract val jsonReport: RegularFileProperty

        /** Whether to make each fix that is the one right answer, `--fix` after the task's name. The others are printed and never made. */
        @get:Input
        @get:Option(option = "fix", description = "Makes each fix that is the one right answer, and prints the others.")
        public abstract val fix: Property<Boolean>

        @TaskAction
        internal fun check() {
            val found = report.get().asFile
            found.delete()
            val json = jsonReport.get().asFile
            json.delete()
            val code = code()
            val (generated, written) = roots(code).partition { it.startsWith(buildDirectory.get().asFile) }
            if (written.isEmpty()) {
                found.writeText("")
                json.writeText("")
                return
            }
            val arguments = File(temporaryDir, "arguments.txt")
            arguments.writeText(
                buildList {
                    for (folder in written) addAll(listOf(told(folder.canonicalFile, code), folder.path))
                    for (folder in generated) addAll(listOf("--resolve", folder.path))
                    for (file in leftOut(written + generated)) addAll(listOf("--exclude", file.path))
                    for (entry in classPath.files) addAll(listOf("--classpath", entry.path))
                    addAll(listOf("--prefix", prefix.get(), "--report", found.path, "--json", json.path))
                    if (fix.get()) add("--fix")
                }.joinToString("\n"),
            )
            val java = launcher.get()
            val exit =
                processes
                    .javaexec {
                        it.executable(java.executablePath.asFile)
                        it.classpath(program)
                        it.mainClass.set("no.sobernetics.streamlord.check.Check")
                        it.args("@$arguments")
                        it.maxHeapSize = maxHeapSize.get()
                        if (java.metadata.languageVersion.asInt() >= WARNS_OF_UNSAFE) it.jvmArgs("--sun-misc-unsafe-memory-access=allow")
                        it.workingDir(workingDirectory)
                        it.isIgnoreExitValue = true
                    }.exitValue
            // Java itself ends with 1 where it does not start, and then there is no report.
            if (exit == FOUND && found.isFile) {
                throw GradleException(
                    "Streamlord found mistakes in the markup. They are listed above, and all findings are in $found, and as JSON in $json.",
                )
            }
            if (exit != 0) {
                throw GradleException(
                    "Streamlord could not check all of the code. What is wrong is said above. If it ran out of memory, " +
                        "set maxHeapSize in streamlord { }, which is ${maxHeapSize.get()}.",
                )
            }
        }

        /** The folders with code, resources or pages in them, each once, by the name the build has for it, and none inside another. */
        private fun roots(code: Set<File>): List<File> {
            val there = (declared() + code).filter { it.isDirectory }.distinctBy { it.canonicalFile }
            return there.filter { folder -> there.none { it != folder && folder.canonicalFile.startsWith(it.canonicalFile) } }
        }

        /**
         * The option that says what the build says [folder] is. One it names as neither, and one that holds a folder of the other
         * kind, is read by the names in it.
         */
        private fun told(
            folder: File,
            code: Set<File>,
        ): String {
            val (codeIn, resourcesIn) =
                listOf(code, resourceFolders.files).map { folders -> folders.map { it.canonicalFile }.filter { it.startsWith(folder) } }
            return when {
                folder in codeIn && resourcesIn.isEmpty() -> "--code"
                folder in resourcesIn && codeIn.isEmpty() -> "--resources"
                else -> "--source"
            }
        }

        /** The folders the build compiles. */
        private fun code(): Set<File> {
            val all = LinkedHashSet(codeFolders.files)
            // Where each file the build compiles is counted from, which for what kapt makes is told nowhere else.
            compiled.asFileTree.visit { file ->
                if (!file.isDirectory) all += generateSequence(file.file) { it.parentFile }.elementAt(file.relativePath.segments.size)
            }
            return all
        }

        private fun declared(): List<File> =
            (codeFolders.files + resourceFolders.files).toList() + mainFolder.files.flatMap { it.listFiles().orEmpty().toList() }

        /**
         * The files in [roots] the build leaves out, by the paths the program reads them at: Kotlin it does not compile, and what it
         * does not take of the resources. In a folder only the compilation is told of, all it does not compile.
         */
        private fun leftOut(roots: List<File>): List<File> {
            val declared = declared()
            val (code, taken, ofResources) = listOf(compiled.files, resources.files, resourceFolders.files)
            return roots.flatMap { root ->
                val known = declared.any { root.startsWith(it) || it.startsWith(root) }

                fun left(file: File) =
                    when {
                        file in code -> false
                        file.extension == "kt" || !known -> true
                        else -> file !in taken && ofResources.any(file::startsWith)
                    }
                root
                    .walkTopDown()
                    .filter { it.isFile && left(it) }
                    .map { root.canonicalFile.resolve(it.relativeTo(root)) }
            }
        }
    }
