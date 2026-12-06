package io.github.markusaugust.streamlord.check

import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Whether `@Suppress` names [inspection] on what holds the offset [at] in [file]: an element Kotlin's parser hangs it on, a
 * declaration, a parameter or an expression, or the file. The answer of [io.github.markusaugust.streamlord.analysis.Source.suppressed].
 */
internal fun suppressed(
    file: KtFile,
    at: Int,
    inspection: String,
): Boolean =
    generateSequence(file.findElementAt(at)) { it.parent.takeIf { _ -> it !is KtFile } }
        .filterIsInstance<KtAnnotated>()
        .any { annotated ->
            annotated.annotationEntries.any { entry -> entry.suppresses().any { it.equals(inspection, ignoreCase = true) } }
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
