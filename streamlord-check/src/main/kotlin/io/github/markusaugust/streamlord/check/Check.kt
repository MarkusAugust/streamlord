@file:JvmName("Check")

package io.github.markusaugust.streamlord.check

import io.github.markusaugust.streamlord.analysis.Analyzer
import io.github.markusaugust.streamlord.analysis.ProjectIssue
import io.github.markusaugust.streamlord.analysis.analyzeProject
import io.github.markusaugust.streamlord.analysis.failures
import java.io.File
import kotlin.system.exitProcess

private const val CLEAN = 0
private const val FOUND = 1
private const val NOT_RUN = 2

private const val STACK = 256L * 1024 * 1024

/**
 * The check a build runs, in a process of its own: prints what should fail the build as a compiler does and ends with 1, or with
 * 0 where nothing should. Where the check could not run, or knew no types in one of the files, it ends with 2, so that no build
 * takes that for a clean one.
 */
fun main(args: Array<String>) {
    var exit = NOT_RUN
    val run =
        Runnable {
            try {
                exit = check(Arguments.read(args.toList()))
            } catch (e: UsageException) {
                System.err.println("streamlord-check: ${e.message}" + if (e.options) "\n$USAGE" else "")
            } catch (e: Throwable) {
                System.err.println("streamlord-check could not check all of the code.")
                e.printStackTrace()
            }
        }
    // Kotlin's analysis goes as deep as the code does, and a long sum is deep.
    Thread(null, run, "streamlord-check", STACK).apply { start() }.join()
    System.out.flush()
    // The session is not disposed: the platform's threads may still use it, and the process ends here.
    exitProcess(exit)
}

private fun check(arguments: Arguments): Int {
    // What the code uses is read too, for the signals it defines, and not judged.
    val folders = SourceFolders(arguments.sources + arguments.resolved, arguments.excluded)
    val kotlin = KotlinAnswers(arguments.sources + arguments.resolved, arguments.excluded, arguments.classPath)

    fun judged(path: String) = folders.folderOf(path) < arguments.sources.size
    val found =
        Analyzer()
            .analyzeProject(folders, arguments.prefix) { path, source ->
                if (judged(path)) kotlin.told(folders.file(path), source) else source
            }.filter { judged(it.path) && !kotlin.suppresses(folders.file(it.path), it.issue) }
    kotlin.notePassedOver(arguments.sources)
    val here = File("").absoluteFile

    fun shown(issue: ProjectIssue): String {
        val file = folders.file(issue.path)
        return issue.copy(path = (file.relativeToOrNull(here) ?: file).invariantSeparatorsPath).format()
    }
    val failing = found.failures(arguments.strict)
    if (failing.isNotEmpty()) {
        println(if (failing.size == 1) "1 finding" else "${failing.size} findings")
        failing.forEach { println(shown(it)) }
    }
    // Last, so that a report that cannot be written hides no finding.
    arguments.report?.let { report ->
        report.absoluteFile.parentFile.mkdirs()
        report.writeText(found.joinToString("") { shown(it) + "\n" })
    }
    return when {
        kotlin.unanswered.isNotEmpty() -> NOT_RUN
        failing.isNotEmpty() -> FOUND
        else -> CLEAN
    }
}
