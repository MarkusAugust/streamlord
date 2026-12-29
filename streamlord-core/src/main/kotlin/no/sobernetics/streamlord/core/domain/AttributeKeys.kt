package no.sobernetics.streamlord.core.domain

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.ClientCasing
import no.sobernetics.streamlord.core.client.regex

/**
 * What a key of a Datastar attribute may be, for the DSL that writes one and the analysis that
 * reads a call before it runs: which keys the client would cut in the wrong place, and how HTML,
 * SVG and CSS spell a name written with capitals. The DSL throws with these reasons and the
 * analysis reports them, so the two say the same thing.
 */
@InternalStreamlordApi
public object AttributeKeys {
    private val UPPER = regex("[A-Z]")
    private val JS_NAME = regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private val VENDOR = regex("(?:webkit|moz|ms|o)-")

    /**
     * The attributes whose name lower case alone does not give, by that name in lower case without
     * hyphens: SVG's names with a capital, from the table the HTML parser adjusts them by
     * (https://html.spec.whatwg.org/#adjust-svg-attributes), SVG's presentation attributes, which
     * have a hyphen, and the DOM properties that go by another name than their attribute.
     */
    private val NAMES: Map<String, String> =
        """
        attributeName attributeType baseFrequency baseProfile calcMode clipPathUnits diffuseConstant edgeMode
        filterUnits glyphRef gradientTransform gradientUnits kernelMatrix kernelUnitLength keyPoints keySplines
        keyTimes lengthAdjust limitingConeAngle markerHeight markerUnits markerWidth maskContentUnits maskUnits
        numOctaves pathLength patternContentUnits patternTransform patternUnits pointsAtX pointsAtY pointsAtZ
        preserveAlpha preserveAspectRatio primitiveUnits refX refY repeatCount repeatDur requiredExtensions
        requiredFeatures specularConstant specularExponent spreadMethod startOffset stdDeviation stitchTiles
        surfaceScale systemLanguage tableValues targetX targetY textLength viewBox viewTarget xChannelSelector
        yChannelSelector zoomAndPan
        alignment-baseline baseline-shift clip-path clip-rule color-interpolation color-interpolation-filters
        dominant-baseline fill-opacity fill-rule flood-color flood-opacity font-family font-size font-size-adjust
        font-stretch font-style mask-type white-space color-rendering color-profile enable-background accent-height
        arabic-form cap-height glyph-name horiz-adv-x horiz-origin-x horiz-origin-y overline-position
        overline-thickness panose-1 rendering-intent strikethrough-position strikethrough-thickness
        underline-position underline-thickness unicode-range units-per-em v-alphabetic v-hanging v-ideographic
        v-mathematical vert-adv-y vert-origin-x vert-origin-y x-height inline-size shape-inside shape-margin
        shape-subtract text-overflow font-variant font-weight glyph-orientation-horizontal glyph-orientation-vertical
        image-rendering letter-spacing lighting-color marker-end marker-mid marker-start paint-order pointer-events
        shape-rendering stop-color stop-opacity stroke-dasharray stroke-dashoffset stroke-linecap stroke-linejoin
        stroke-miterlimit stroke-opacity stroke-width text-anchor text-decoration text-rendering transform-origin
        unicode-bidi vector-effect word-spacing writing-mode
        """.split(' ', '\n')
            .filter { it.isNotEmpty() }
            .associateBy { it.lowercase().replace("-", "") } +
            mapOf("classname" to "class", "htmlfor" to "for", "httpequiv" to "http-equiv", "acceptcharset" to "accept-charset") +
            // setAttribute gives a name no namespace, and SVG 2 reads the plain one.
            mapOf("xlinkhref" to "href", "xlink:href" to "href", "xmllang" to "lang", "xml:lang" to "lang")

    // Java's \s, the spaces JavaScript's \s adds (class.ts splits a class list on it), NUL, which
    // the HTML parser turns into U+FFFD, and the characters that end an attribute or its name.
    private val FORBIDDEN = regex("[\\s\\x00\\xa0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff\"'<>=/]")

    /**
     * Why [name] cannot be a key or a signal name, or null: it is blank, or holds whitespace (as
     * Java or JavaScript counts it, so a no-break space too), NUL, a quote or a character that ends
     * an attribute or its name, or a `__` ([modifierStartIn]).
     */
    public fun nameProblem(name: String): String? =
        when {
            name.isBlank() -> "is blank"
            FORBIDDEN.containsMatchIn(name) -> "contains whitespace, NUL, quotes or a character that ends an attribute or its name"
            else -> modifierStartIn(name)
        }

    /** Why [name] cannot be a key, or null: the client splits an attribute name at the first `__`. */
    public fun modifierStartIn(name: String): String? = if ("__" in name) "contains __, where Datastar starts reading modifiers" else null

    /**
     * Why [key] cannot stand before [modifiers], or null: a key that ends in `_` runs into the `__`
     * of the modifiers after it, so `b_` with `__case.pascal` is `b___case.pascal`, read as the key
     * `b` and a modifier `_case`. The reason names no modifier, so that it reads the same wherever
     * the modifiers are known.
     */
    public fun runsIntoModifiers(
        key: String,
        modifiers: String,
    ): String? =
        if (modifiers.isNotEmpty() && key.endsWith('_')) {
            "ends in _, which runs into the __ of the modifiers after it, so Datastar's client would read the key as ${key.dropLast(1)}"
        } else {
            null
        }

    /**
     * The attribute [name], written with a capital, as HTML or SVG has it: from [NAMES], with a hyphen
     * after `aria` (`ariaLabelledBy` is `aria-labelledby`), in kebab-case for a `data-` attribute, as
     * `dataset` reads it, and in lower case for any other (`tabIndex` is `tabindex`). Only one of
     * SVG's comes back with a capital.
     */
    public fun attributeName(name: String): String {
        val lower = name.lowercase()
        return NAMES[lower.replace("-", "")] ?: when {
            '-' in name -> lower
            name.startsWith("aria") && name.getOrNull(4) in 'A'..'Z' -> "aria-" + lower.drop(4)
            name.startsWith("data") && name.getOrNull(4) in 'A'..'Z' -> ClientCasing.kebab(name)
            else -> lower
        }
    }

    /**
     * The CSS property [name] as CSS has it: `backgroundColor` is `background-color`. One with a hyphen already is only lowercased, and a
     * vendor's prefix gets the hyphen CSS starts it with: `WebkitTransform` is `-webkit-transform`.
     */
    public fun cssProperty(name: String): String {
        val custom = if (name.startsWith("--")) "--" else ""
        val own = name.removePrefix(custom)
        if (!UPPER.containsMatchIn(own)) return name
        if ('-' in own) return name.lowercase()
        val key = custom + ClientCasing.kebab(own)
        return if (VENDOR.matchesAt(key, 0)) "-$key" else key
    }

    /** The object form with [name] as its key, `{viewBox: ...}`, quoted when it is no JavaScript name. */
    public fun objectForm(name: String): String = if (JS_NAME.matchEntire(name) != null) "{$name: ...}" else "{'$name': ...}"

    /**
     * Why the attribute [name] cannot be a key, or null: the browser lowercases a capital. The reason
     * ends in the one thing to write in a call of [helper].
     */
    public fun capitalIn(
        name: String,
        helper: String,
    ): String? {
        if (!UPPER.containsMatchIn(name)) return null
        val right = attributeName(name)
        val write =
            if (UPPER.containsMatchIn(right)) {
                "SVG reads $right, so write the object form $helper(\"${objectForm(right)}\")"
            } else {
                "write $right"
            }
        return "has a capital, which the browser lowercases in an attribute name; $write"
    }
}
