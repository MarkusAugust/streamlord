package no.sobernetics.streamlord.core.domain

import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.client.regex
import no.sobernetics.streamlord.core.randomBase64

/**
 * The nonce that turns Datastar's CSP mode on, and the header it has to agree with.
 *
 * Datastar compiles attribute expressions with `new Function`, which a strict `script-src`
 * blocks. A `data-nonce` on the `<html>` element switches the client to compiling through
 * nonce-bearing script elements instead, and the value in that attribute has to be the value in
 * the response's `Content-Security-Policy` header. When the two drift apart nothing announces
 * it: the client stays on `new Function` and the policy blocks every expression on the page.
 *
 * This object is the half of the job that is the same in every framework. The adapters own the
 * other half: `CspNoncePlugin` in streamlord-ktor and `CspNonceFilter` in streamlord-spring
 * generate one nonce per response and write both ends from it, so they cannot disagree.
 *
 * Streamlord owns the nonce. It does not own your policy: image sources, fonts and analytics are
 * yours, and [starterPolicy] is offered as somewhere to start rather than as the answer.
 */
public object CspNonce {
    /** The header a policy is enforced from. */
    public const val HEADER: String = "Content-Security-Policy"

    /** The header a policy is only reported from, which blocks nothing. */
    public const val REPORT_ONLY_HEADER: String = "Content-Security-Policy-Report-Only"

    /**
     * The name of the attribute the nonce goes in, on the `<html>` element, for the standard
     * bundle. The aliased bundle reads `data-star-nonce` (csp.ts:7).
     */
    public const val ATTRIBUTE: String = "data-nonce"

    /**
     * The name of the one Trusted Types policy Datastar's client creates in CSP mode (csp.ts:19).
     * Every string it turns into markup or a script, a patch, a patched-in script, a compiled
     * expression, passes through it, so a policy that requires Trusted Types allows it by name.
     */
    public const val TRUSTED_TYPES_POLICY: String = "datastar"

    private const val BYTES = 16

    // Section 2.3.1 of CSP Level 3: a nonce-value is a base64-value, padding included.
    private val BASE64 = regex("[A-Za-z0-9+/\\-_]+={0,2}")

    /**
     * A fresh nonce: 16 random bytes from [SecureRandom], base64 encoded.
     *
     * A nonce is per response, not per session and not per application. Reusing one across
     * responses turns it into a constant, and a constant an attacker can read out of one page
     * and paste into the next is not a nonce.
     */
    public fun generate(): String = randomBase64(BYTES)

    /**
     * A policy to start from: same-origin everything, scripts from this origin or carrying
     * [nonce], no plugins, a `<base>` that cannot be moved off the origin, and Trusted Types
     * required, with Datastar's own policy, [TRUSTED_TYPES_POLICY], the one allowed. A string
     * written into the DOM as markup or a script by any other code on the page is then refused
     * by the browser, as are an inline `on*` attribute and a `<script src>` that a patch morphs
     * in, which Datastar sets with `setAttribute`. A browser without Trusted Types ignores both
     * directives.
     *
     * It is deliberately strict and deliberately small, so the first thing it does in a real
     * application is break something you then have to name. Replace it with your own as soon as
     * you know what the page actually loads.
     */
    public fun starterPolicy(nonce: String): String =
        // No 'allow-duplicates': Datastar creates its policy once, and with it any later script could
        // create a `datastar` policy of its own that passes every string through.
        "default-src 'self'; script-src 'self' 'nonce-$nonce'; object-src 'none'; base-uri 'self'; " +
            "require-trusted-types-for 'script'; trusted-types $TRUSTED_TYPES_POLICY"

    /**
     * Return [nonce] if it can survive the trip into both a header and an HTML attribute.
     *
     * Only reached when you supply your own generator; [generate] always passes. An empty nonce
     * is rejected here rather than in the browser, where Datastar raises `NonceRequired` and the
     * page stops.
     *
     * @throws IllegalArgumentException if the nonce is empty or is not a CSP base64-value.
     */
    @InternalStreamlordApi
    public fun checked(nonce: String): String {
        problem(nonce)?.let { throw IllegalArgumentException(it) }
        return nonce
    }

    /**
     * Why [nonce] cannot be one, or null when it can: empty, or no CSP base64-value. [checked]
     * refuses it with this message, and the editors say it of a `data-nonce` in markup.
     */
    @InternalStreamlordApi
    public fun problem(nonce: String): String? =
        when {
            nonce.isEmpty() -> "The CSP nonce is empty. Datastar raises NonceRequired for an empty data-nonce and does not start."

            BASE64.matchEntire(
                nonce,
            ) == null -> "'$nonce' is not a valid CSP nonce; it must be a base64 value, as CSP Level 3 section 2.3.1 defines one"

            else -> null
        }
}

/**
 * How a CSP nonce is made and what policy it goes into, for the Ktor plugin and the Spring filter
 * alike. A later option is a new field here, so it breaks no code that sets the others.
 */
public class CspNonceConfig {
    /** Where a nonce comes from. Defaults to 16 random bytes from `SecureRandom`, base64 encoded. */
    public var nonce: () -> String = CspNonce::generate

    /**
     * The policy this nonce goes into, built from it.
     *
     * Defaults to [CspNonce.starterPolicy], which is strict and small enough to break something
     * on its first run. Replace it with your own, or set it to `null` to have the plugin or the filter
     * generate the nonce and write no header at all, which is what you want when something else
     * in the chain already writes the policy.
     */
    public var policy: ((String) -> String)? = CspNonce::starterPolicy

    /**
     * Report violations instead of enforcing the policy, by writing
     * `Content-Security-Policy-Report-Only`.
     *
     * Worth a deploy or two on an existing application: the browser logs what the policy would
     * have blocked and blocks nothing, so you find the inline script you forgot before your
     * readers do.
     */
    public var reportOnly: Boolean = false
}
