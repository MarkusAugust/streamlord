package no.sobernetics.streamlord.html

import kotlinx.html.TagConsumer
import kotlinx.html.stream.appendHTML
import no.sobernetics.streamlord.core.domain.ElementNamespace
import no.sobernetics.streamlord.core.domain.ElementPatchMode
import no.sobernetics.streamlord.core.domain.ElementsResponse
import no.sobernetics.streamlord.core.domain.PatchElements
import no.sobernetics.streamlord.core.port.driving.DatastarStream
import kotlin.time.Duration

/**
 * Render a kotlinx.html block to a compact string. Tags are closed, attributes are escaped,
 * and there is no pretty-printing: whitespace between elements is a bug in SSE, not a feature.
 *
 * ```kotlin
 * val html = elements { div { id = "feed"; +"Ashes" } }
 * ```
 */
public inline fun elements(block: TagConsumer<*>.() -> Unit): String =
    StringBuilder().also { it.appendHTML(prettyPrint = false).block() }.toString()

/** A [PatchElements] event whose HTML comes from the kotlinx.html DSL. Ideal inside a `Flow`. */
public inline fun patchElements(
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    namespace: ElementNamespace = ElementNamespace.DEFAULT,
    useViewTransition: Boolean = false,
    viewTransitionSelector: String? = null,
    eventId: String? = null,
    retry: Duration? = null,
    block: TagConsumer<*>.() -> Unit,
): PatchElements = patchElementsOf(elements(block), selector, mode, namespace, useViewTransition, viewTransitionSelector, eventId, retry)

/**
 * Patch elements written in the kotlinx.html DSL straight into the stream.
 *
 * ```kotlin
 * stream.patchElements(selector = "#feed", mode = ElementPatchMode.APPEND) {
 *     li { +"A new head on the wall" }
 * }
 * ```
 */
public suspend inline fun DatastarStream.patchElements(
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    namespace: ElementNamespace = ElementNamespace.DEFAULT,
    useViewTransition: Boolean = false,
    viewTransitionSelector: String? = null,
    eventId: String? = null,
    retry: Duration? = null,
    block: TagConsumer<*>.() -> Unit,
) {
    send(patchElementsOf(elements(block), selector, mode, namespace, useViewTransition, viewTransitionSelector, eventId, retry))
}

/** A non-SSE [ElementsResponse] whose HTML comes from the kotlinx.html DSL. */
public inline fun elementsResponse(
    selector: String? = null,
    mode: ElementPatchMode = ElementPatchMode.DEFAULT,
    namespace: ElementNamespace = ElementNamespace.DEFAULT,
    useViewTransition: Boolean = false,
    viewTransitionSelector: String? = null,
    block: TagConsumer<*>.() -> Unit,
): ElementsResponse = elementsResponseOf(elements(block), selector, mode, namespace, useViewTransition, viewTransitionSelector)

/*
 * The inline functions above make their event here and not in their own bodies, which are copied
 * into the caller's code: a field that core adds to an event changes these alone, and code compiled
 * against this release still links. A new parameter of the DSL for such a field keeps the old
 * signature here beside the new one. The block stays inline, so it may suspend.
 */

@PublishedApi
internal fun patchElementsOf(
    elements: String,
    selector: String?,
    mode: ElementPatchMode,
    namespace: ElementNamespace,
    useViewTransition: Boolean,
    viewTransitionSelector: String?,
    eventId: String?,
    retry: Duration?,
): PatchElements = PatchElements(elements, selector, mode, namespace, useViewTransition, viewTransitionSelector, eventId, retry)

@PublishedApi
internal fun elementsResponseOf(
    elements: String,
    selector: String?,
    mode: ElementPatchMode,
    namespace: ElementNamespace,
    useViewTransition: Boolean,
    viewTransitionSelector: String?,
): ElementsResponse = ElementsResponse(elements, selector, mode, namespace, useViewTransition, viewTransitionSelector)
