package no.sobernetics.streamlord.analysis

/*
 * An event nothing sends: a slip of the hand in its name, and one the element it is listened for on never gets.
 */

/** The elements that get a `load` of their own when what they point to is there. */
private val GETS_LOAD =
    setOf("img", "iframe", "link", "script", "style", "object", "embed", "input", "track", "frame", "frameset", "html")

/** The controls of a form, which holds them: its `submit` goes to the form and up from there. */
private val INSIDE_A_FORM = setOf("button", "input", "select", "textarea")

/** What an event of the page's own is named after one of the DOM's: `changed`, `clicks`. */
private val PAST_OR_PLURAL = setOf("d", "s", "ed")

/** The events a slip is told of. A short name such as `cut`, or a word such as `close`, is one letter from too many others. */
private val TOLD_OF =
    (
        "click dblclick change input submit reset focus focusin focusout keydown keyup keypress scroll resize contextmenu mousedown " +
            "mouseup mousemove mouseenter mouseleave mouseover mouseout pointerdown pointerup pointermove pointerenter pointerleave " +
            "touchstart touchend touchmove dragstart dragend dragenter dragleave dragover animationstart animationend transitionend"
    ).split(' ').toSet()

/** English words one letter from those, which an event of the page's own may well be named. */
private val WORDS =
    (
        "chance charge chancel chick clack clerk clicky clink clock cluck crick flick lick slick summit locus hocus reside resizer " +
            "stroll scrolly beset preset resent reseat resew rest revet"
    ).split(' ').toSet()

/** The DOM event [key], written in lower case, is one slip from, or null where it is an event itself or reads as one of the page's own. */
internal fun Catalog.nearDomEvent(key: String): String? {
    if (key.any { it !in 'a'..'z' } || key in WORDS || domEvents.any { it.name.equals(key, ignoreCase = true) }) return null
    return TOLD_OF.filter { likelySlip(key, it, replaced = 5) }.singleOrNull()?.takeIf { key.removePrefix(it) !in PAST_OR_PLURAL }
}

internal fun unknownEventMessage(
    key: String,
    near: String,
): String = "No browser sends an event named $key, only a script that dispatches one. Did you mean $near?"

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
            "The browser sends no load event to a <$tag>, so this runs only if a script dispatches one." to true
        }

        event == "submit" && tag in INSIDE_A_FORM -> {
            "The browser sends submit to the form, not to the <$tag> in it, so this runs only if a script dispatches one." to
                false
        }

        else -> {
            null
        }
    }
