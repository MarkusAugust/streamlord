@file:JvmName("Check")

package no.sobernetics.streamlord.check

import no.sobernetics.streamlord.analysis.Analyzer
import no.sobernetics.streamlord.analysis.ProjectIssue
import no.sobernetics.streamlord.analysis.analyzeProject
import no.sobernetics.streamlord.analysis.failures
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
    if (args.firstOrNull() == "explain") {
        val (said, known) = explain(args.getOrNull(1))
        if (known) print(said) else System.err.println(said)
        System.out.flush()
        exitProcess(if (known) CLEAN else NOT_RUN)
    }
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
    val folders = SourceFolders(arguments.sources + arguments.resolved, arguments.excluded, arguments.told)
    val kotlin = KotlinAnswers(arguments.sources + arguments.resolved, arguments.excluded, arguments.classPath)

    fun judged(path: String) = folders.folderOf(path) < arguments.sources.size
    val found =
        Analyzer()
            .analyzeProject(folders, arguments.prefix) { path, source ->
                if (judged(path)) kotlin.told(folders.file(path), source) else source
            }.filter { judged(it.path) }
    kotlin.notePassedOver(arguments.sources)
    val here = File("").absoluteFile
    val texts = HashMap<String, String>()
    val findings =
        found.map { issue ->
            val file = folders.file(issue.path)
            Finding(
                issue,
                (file.relativeToOrNull(here) ?: file).invariantSeparatorsPath,
                texts.getOrPut(issue.path) { folders.read(issue.path) },
            )
        }
    // What the analysis knew no types in is not judged whole, so nothing of it is changed.
    val fixed = if (arguments.fix && kotlin.unanswered.isEmpty()) fix(findings) { folders.file(it.found.path) } else emptySet()
    findings.filter { it in fixed }.forEach { println(it.fixedLine()) }
    val failing = findings.filter { it.found.fails && it !in fixed }
    if (failing.isNotEmpty()) {
        println(if (failing.size == 1) "1 finding" else "${failing.size} findings")
        for (finding in failing) {
            println(finding.line())
            // A fix that is a choice is said, and never made.
            if (arguments.fix) {
                val why = if (finding.certain != null) "not made in this run" else "yours to choose"
                finding.found.issue.fixes
                    .forEach { println("  fix, $why: ${it.title}") }
            }
        }
    }
    // Last, so that a report that cannot be written hides no finding.
    arguments.report?.let { report ->
        report.absoluteFile.parentFile.mkdirs()
        report.writeText(findings.joinToString("") { it.line() + "\n" })
    }
    arguments.json?.let { json ->
        json.absoluteFile.parentFile.mkdirs()
        json.writeText(findings.joinToString("") { it.json(fixed = it in fixed) + "\n" })
    }
    return when {
        kotlin.unanswered.isNotEmpty() -> NOT_RUN
        failing.isNotEmpty() -> FOUND
        else -> CLEAN
    }
}
