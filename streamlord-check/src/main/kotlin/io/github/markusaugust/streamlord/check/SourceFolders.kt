package io.github.markusaugust.streamlord.check

import io.github.markusaugust.streamlord.analysis.ProjectTree
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** What a build says a folder is. */
internal enum class Told(
    /** The folder it stands in, below its number. */
    val within: String,
) {
    /** A source folder: each folder in it is a package, whatever its name. */
    CODE("kotlin/"),

    /** A folder of resources or pages: a folder in it may be build output. */
    RESOURCES("resources/"),
}

/** A folder with one of these in it is a module, or a source set of one, and no source folder. */
private val LAID_OUT = listOf("src", "kotlin", "java", "resources")

/**
 * Several folders as one project, each as a source set of its own: the first as `src/0/kotlin` where it holds Kotlin, and as
 * `src/0/resources` where it holds markup alone. So a folder named `out` is the package it is in the one, and build output in the
 * other. A folder that has source folders itself, `src/main`, stands as `src/0` with those in it, and `src` as `src/0/src`.
 * Which of them a folder is, a build knows and tells in [told]. Of a folder nobody told of, its name and what it holds are read.
 */
internal class SourceFolders(
    private val roots: List<File>,
    private val excluded: Set<File> = emptySet(),
    private val told: Map<File, Told> = emptyMap(),
) : ProjectTree {
    /** The folders a root stands in, below its number, with a `/` after them. */
    private val within =
        roots.map { root ->
            when {
                root in told -> told.getValue(root).within

                // Its own name says it: a package may be named as a folder of a project is.
                root.name == "kotlin" || root.name == "java" -> "kotlin/"

                laidOut(root) -> ""

                root.listFiles().orEmpty().any(::laidOut) -> "src/"

                // A file the build leaves out is a sample among the resources, and makes no code of them.
                root.walkTopDown().any { it.extension == "kt" && it.absoluteFile.normalize() !in excluded } -> "kotlin/"

                else -> "resources/"
            }
        }

    private fun laidOut(folder: File) = LAID_OUT.any { folder.resolve(it).isDirectory }

    /** The number of the folder that holds [path]. */
    fun folderOf(path: String): Int = path.split('/', limit = 3)[1].toInt()

    /** The file at [path] of the project. */
    fun file(path: String): File {
        val number = folderOf(path)
        return roots[number].absoluteFile.resolve("$path/".removePrefix("src/$number/").removePrefix(within[number]).removeSuffix("/"))
    }

    override fun list(folder: String): List<String> {
        if (folder.isEmpty()) return listOf("src/")
        if (folder == "src") return roots.indices.map { "$it/" }
        val number = folderOf(folder)
        if (folder == "src/$number" && within[number].isNotEmpty()) return listOf(within[number])
        val listed = file(folder)
        return (listed.listFiles() ?: throw IOException("$listed cannot be read")).mapNotNull(::named)
    }

    private fun named(file: File): String? =
        when {
            file.isDirectory -> file.name + "/"

            file.isFile -> file.name.takeIf { file.absoluteFile.normalize() !in excluded }

            Files.isSymbolicLink(file.toPath()) -> null

            // Java cannot name a file with letters the locale has none for, as in a container without one.
            else -> throw IOException("${file.parentFile} holds a file Java cannot open by its name, $file: set the locale to UTF-8")
        }

    /** The text as Kotlin's own parser has it, without a byte order mark and with `\n` alone: an answer is asked for by where a value stands in it. */
    override fun read(file: String): String =
        file(file)
            .readText()
            .removePrefix("")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
}
