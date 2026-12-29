package no.sobernetics.streamlord.analysis

/*
 * An event nothing sends: a slip of the hand in its name, and one the element it is listened for on never gets.
 */

/** The elements that get a `load` of their own when what they point to is there. */
private val GETS_LOAD =
    setOf("img", "iframe", "link", "script", "style", "object", "embed", "input", "track", "frame", "frameset", "html")

/** The controls of a form, which holds them: its `submit` goes to the form and up from there. */
private val INSIDE_A_FORM = setOf("button", "input", "select", "textarea")

/** What an event of the page's own is named after one of the DOM's: `changed`, `closed`. */
private val PAST_OR_PLURAL = setOf("d", "s", "ed")

/** The DOM event [key], written in lower case, is one slip from, or null where it is an event itself or reads as one of the page's own. */
internal fun Catalog.nearDomEvent(key: String): String? {
    if (key.any { it !in 'a'..'z' } || domEvents.any { it.name.equals(key, ignoreCase = true) } || key in WINDOW_EVENTS) return null
    val near = domEvents.map { it.name }.filter { likelySlip(key, it, replaced = 5) }
    return near.singleOrNull()?.takeIf { key.removePrefix(it) !in PAST_OR_PLURAL }
}

/** Events of the window and the document alone, which `data-on` hears with `__window` or `__document`. */
private val WINDOW_EVENTS =
    setOf("online", "offline", "message", "storage", "popstate", "hashchange", "unload", "beforeunload", "pagehide", "pageshow")

/** Why [event] never reaches the element [tag], and whether what runs as the element appears is what was meant; null where it may. */
internal fun neverReaches(
    event: String,
    tag: String,
): Pair<String, Boolean>? =
    when {
        tag !in HTML_ELEMENTS -> {
            null
        }

        event == "load" && tag !in GETS_LOAD -> {
            "The browser sends no load event to a <$tag>, so this never runs." to true
        }

        event == "submit" && tag in INSIDE_A_FORM -> {
            "The browser sends submit to the form, not to the <$tag> in it, so this never runs." to
                false
        }

        else -> {
            null
        }
    }
