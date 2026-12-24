package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.core.catalog.CatalogNames
import java.io.File

internal const val USAGE: String = """
--source <folder>     a folder of Kotlin, HTML and templates to check; may be given more than once
--code <folder>       such a folder that a build compiles: each folder in it is a package, whatever its name
--resources <folder>  such a folder of a build's resources or pages: build, dist, out and target in it are passed over
--classpath <path>    what the code is compiled against, each jar and folder by its name
--resolve <folder>    a folder of Java or generated code the checked code uses, not checked itself; may be given more than once
--exclude <file>      a file in these folders that the build leaves out; may be given more than once
--prefix <prefix>     the prefix of Datastar's attributes, where it is not data-
--report <file>       where to write every finding, those that fail nothing among them
--json <file>         where to write every finding as JSON, one object to a line
--fix                 make each fix that is the one right answer, and print the others
@<file>               the arguments, one to a line

explain <code>        print what a code means, with a wrong and a right form"""

/** What the program was asked in a way it cannot follow. */
internal class UsageException(
    message: String,
    /** Whether the options are what helps. */
    val options: Boolean = false,
) : RuntimeException(message)

/** What to check, and how. */
internal class Arguments(
    val sources: List<File>,
    /** What a build said some of the [sources] are. */
    val told: Map<File, Told>,
    val resolved: List<File>,
    /** By the path each is read at, and not by what a link leads to: that may be a file to check. */
    val excluded: Set<File>,
    val classPath: List<File>,
    val prefix: String,
    val report: File?,
    /** Where every finding goes as JSON, one object to a line. */
    val json: File?,
    /** Whether to make the fixes that are the one right answer. */
    val fix: Boolean,
) {
    companion object {
        private val VALUED = setOf("--classpath", "--resolve", "--exclude", "--prefix", "--report", "--json")

        /** The options that take no value. */
        private val FLAGS = setOf("--fix")

        /** The options that name a folder to check, each with what it says the folder is. */
        private val CHECKED = mapOf("--source" to null, "--code" to Told.CODE, "--resources" to Told.RESOURCES)

        fun read(given: List<String>): Arguments {
            val arguments = given.flatMap { if (it.startsWith("@")) File(it.drop(1)).readLines() else listOf(it) }
            val values = HashMap<String, MutableList<String>>()
            val checked = ArrayList<Pair<String, Told?>>()
            val flags = HashSet<String>()
            val rest = arguments.iterator()
            while (rest.hasNext()) {
                val option = rest.next()
                if (option in FLAGS) {
                    flags += option
                    continue
                }
                if (option !in VALUED && option !in CHECKED) throw UsageException("$option is no option", options = true)
                val value = if (rest.hasNext()) rest.next() else ""
                if (value.isEmpty() || value.startsWith("--")) throw UsageException("$option is given nothing", options = true)
                if (option in CHECKED) checked += value to CHECKED[option] else values.getOrPut(option, ::ArrayList) += value
            }
            val sources = folders(checked.map { it.first })
            if (sources.isEmpty()) throw UsageException("there is no folder to check among ${checked.map { it.first }}")
            val resolved = folders(values["--resolve"].orEmpty()) - sources.toSet()
            apart(sources + resolved)
            val prefix = values["--prefix"]?.last() ?: CatalogNames.PREFIX
            if (!prefix.endsWith("-")) throw UsageException("the prefix $prefix does not end in a hyphen, as data- does")
            return Arguments(
                sources,
                checked.mapNotNull { (folder, told) -> told?.let { File(folder).canonicalFile to it } }.toMap(),
                resolved,
                values["--exclude"].orEmpty().mapTo(HashSet()) { File(it).absoluteFile.normalize() },
                classPath(values["--classpath"].orEmpty()),
                prefix,
                values["--report"]?.last()?.let(::File),
                values["--json"]?.last()?.let(::File),
                "--fix" in flags,
            )
        }

        /** The folders that are there. A build names each one a module may have, and a module need not have them all. */
        private fun folders(named: List<String>): List<File> =
            named
                .map { File(it) }
                .filter { folder ->
                    folder.isDirectory.also { if (!it) System.err.println("streamlord-check: $folder is not there, and is passed over") }
                }.map { it.canonicalFile }
                .distinct()

        /** One folder in another would be judged twice. */
        private fun apart(folders: List<File>) {
            for (inner in folders) {
                val outer = folders.firstOrNull { it != inner && inner.startsWith(it) } ?: continue
                throw UsageException("$inner lies in $outer, so what it holds would be read twice")
            }
        }

        private fun classPath(named: List<String>): List<File> {
            if (named.isEmpty()) throw UsageException("--classpath is needed: without it no type is known", options = true)
            val entries = named.flatMap { it.split(File.pathSeparator) }.filter(String::isNotEmpty).map(::File)
            // A jar that is missing would turn each type from it into an unknown one, and the check into a weaker one. A build
            // does name folders of classes that were never made.
            entries.firstOrNull { it.extension == "jar" && !it.isFile }?.let { throw UsageException("$it on the class path is not there") }
            return entries.filter(File::exists)
        }
    }
}
