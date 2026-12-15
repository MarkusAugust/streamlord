package io.github.markusaugust.streamlord.analysis

import org.jetbrains.kotlin.K1Deprecation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Holds what the text reading of `@Suppress` silences to Kotlin's own parser: for each one, the element the parser hangs it on,
 * from its `@` to that element's end, or the whole file for `@file:Suppress`. Every Kotlin file git keeps is read both ways. A
 * `@Suppress` the text does not read is a difference that silences too little; one it reads otherwise, or where the parser
 * hangs none, silences what Kotlin does not.
 */
class SuppressionFasitTest {
    // The parser alone, which the K1 environment still brings: nothing here is compiled or resolved.
    @OptIn(K1Deprecation::class)
    private val factory by lazy {
        val configuration = CompilerConfiguration()
        configuration.put(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.NONE)
        val environment =
            KotlinCoreEnvironment.createForProduction(Disposer.newDisposable(), configuration, EnvironmentConfigFiles.JVM_CONFIG_FILES)
        KtPsiFactory(environment.project)
    }

    @Test
    fun `the text reads what each Suppress silences as the Kotlin parser does`() {
        val root =
            generateSequence(File("").absoluteFile) { it.parentFile }.first {
                File(it, "settings.gradle.kts").isFile && File(it, "catalog").isDirectory
            }
        val found =
            tracked(root).flatMap { file ->
                differences(file.readText().replace("\r\n", "\n")).map { "${file.relativeTo(root).invariantSeparatorsPath} | $it" }
            }
        val known = File(root, KNOWN)
        if (System.getProperty("streamlord.fasit.record") != null) {
            known.writeText(found.sorted().joinToString("\n", postfix = "\n"))
            return
        }
        val held = known.readLines().filter { it.isNotBlank() }
        val new = found - held.toSet()
        val gone = held - found.toSet()
        // A wrong reading silences what Kotlin does not, so none is let in, known or not.
        val wrong = found.filter { "reads none" !in it.substringAfterLast(" | ") || it.contains("parser reads none") }
        val message =
            buildString {
                if (wrong.isNotEmpty()) appendLine("The text silences what Kotlin does not:\n" + wrong.joinToString("\n"))
                if (new.isNotEmpty()) appendLine("New differences from Kotlin's parser:\n" + new.joinToString("\n"))
                if (gone.isNotEmpty()) {
                    appendLine("Known differences that are gone; take them out with -PrecordFasit=true:\n" + gone.joinToString("\n"))
                }
            }
        assertTrue(message.isEmpty(), message)
    }

    /** The Kotlin files git keeps under [root]. */
    private fun tracked(root: File): List<File> {
        val git = ProcessBuilder("git", "ls-files", "-z", "--", "*.kt").directory(root).start()
        val out = git.inputStream.readBytes().decodeToString()
        check(git.waitFor(1, TimeUnit.MINUTES) && git.exitValue() == 0)
        return out
            .split('\u0000')
            .filter { it.isNotEmpty() }
            .sorted()
            .map { File(root, it) }
            .filter { it.isFile }
    }

    /** Each `@Suppress` of [src] that the text reads otherwise than the parser, as `line | written | what each reads`. */
    private fun differences(src: String): List<String> {
        val file = factory.createFile("Fasit.kt", src)
        // A file the parser finds errors in is no measure; the placements written for this test must parse.
        if (PsiTreeUtil.hasErrorElements(file)) {
            return if ("SuppressionFasitTest: placements" in
                src
            ) {
                listOf("the parser finds errors")
            } else {
                emptyList()
            }
        }
        val comment = BooleanArray(src.length)
        PsiTreeUtil.collectElementsOfType(file, PsiComment::class.java).forEach { c ->
            for (k in c.textRange.startOffset until c.textRange.endOffset) comment[k] = true
        }
        val lex = lexKotlin(src)
        for (k in src.indices) if (!lex.mask[k] && lex.comments[k]) comment[k] = true
        val read = suppressions(src)
        val parsed = ArrayList<Pair<Int, Int>>()
        file.accept(
            object : KtTreeVisitorVoid() {
                override fun visitAnnotationEntry(entry: KtAnnotationEntry) {
                    super.visitAnnotationEntry(entry)
                    if (entry.shortName?.asString() != "Suppress") return
                    val owner = generateSequence(entry.parent) { it.parent }.first { it is KtAnnotated && entry in it.annotationEntries }
                    parsed += if (owner is KtFile) 0 to src.length else entry.textRange.startOffset to owner.textRange.endOffset
                }
            },
        )

        fun end(at: Int): Int {
            var k = at.coerceAtMost(src.length)
            while (k > 0 && (src[k - 1].isWhitespace() || comment[k - 1] || src[k - 1] == ',')) k--
            return k
        }

        fun text(at: Int) =
            src
                .substring(
                    src.lastIndexOf('\n', at - 1) + 1,
                    src.indexOf('\n', at).let {
                        if (it <
                            0
                        ) {
                            src.length
                        } else {
                            it
                        }
                    },
                ).trim()

        fun shown(
            start: Int,
            end: Int,
        ) = src.substring(start, end).replace("\n", "⏎").let { if (it.length > 120) it.take(117) + "..." else it }
        val out = ArrayList<String>()
        for ((start, stop) in parsed) {
            val r = read.firstOrNull { it.start == start }
            when {
                r == null -> {
                    out += "${text(start)} | analysis reads none, parser «${shown(start, end(stop))}»"
                }

                end(r.end) != end(stop) -> {
                    out +=
                        "${text(start)} | analysis «${shown(start, end(r.end))}» parser «${shown(start, end(stop))}»"
                }
            }
        }
        for (r in read) {
            if (parsed.none { it.first == r.start }) out += "${text(r.start)} | parser reads none, analysis «${shown(r.start, end(r.end))}»"
        }
        return out.distinct()
    }
}

/** Where the `@Suppress` readings are recorded that silence less than the parser's, one a line. */
private const val KNOWN = "streamlord-analysis/src/test/resources/suppression-known.txt"
