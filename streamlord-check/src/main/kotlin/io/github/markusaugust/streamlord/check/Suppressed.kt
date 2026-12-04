package io.github.markusaugust.streamlord.check

import io.github.markusaugust.streamlord.analysis.Issue
import io.github.markusaugust.streamlord.semantics.topicOf
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Whether [issue] stands in what `@Suppress("KotlinInterpolationInspection")` is written on, a declaration, a statement or the file:
 * by the name of the inspection IntelliJ shows it with, so that one annotation silences both.
 */
internal fun suppressed(
    file: KtFile,
    issue: Issue,
): Boolean {
    val inspection = topicOf(issue.code).inspection
    return generateSequence(file.findElementAt(issue.start)) { it.parent.takeIf { _ -> it !is KtFile } }
        .filterIsInstance<KtAnnotated>()
        .any { annotated ->
            annotated.annotationEntries.any { entry -> entry.suppresses().any { it.equals(inspection, ignoreCase = true) } }
        }
}

/** The names `@Suppress` gives; of any other annotation none. */
private fun KtAnnotationEntry.suppresses(): List<String> =
    if (shortName?.asString() != "Suppress") {
        emptyList()
    } else {
        valueArguments.mapNotNull { argument ->
            (argument.getArgumentExpression() as? KtStringTemplateExpression)?.entries?.joinToString("") { it.text }
        }
    }
