package no.sobernetics.streamlord.ktor

import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.RouteScopedPlugin
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.response.header
import io.ktor.util.AttributeKey
import no.sobernetics.streamlord.core.domain.CspNonce
import no.sobernetics.streamlord.core.domain.CspNonceConfig

internal val CspNonceKey: AttributeKey<String> = AttributeKey("StreamlordCspNonce", portableTypeInfo<String>())

/**
 * Generates one CSP nonce per call, writes the policy header from it, and hands the same value
 * to your markup through [cspNonce]. Both ends come from one variable, so they cannot drift.
 *
 * ```kotlin
 * install(CspNoncePlugin)
 *
 * routing {
 *     get("/") {
 *         val nonce = call.cspNonce
 *         call.respondText(contentType = ContentType.Text.Html) {
 *             createHTML().html {
 *                 dataNonce(nonce)
 *                 body { ... }
 *             }
 *         }
 *     }
 * }
 * ```
 *
 * It is route-scoped, so an application that serves documents from some routes and streams from
 * others can install it where the documents are:
 *
 * ```kotlin
 * routing {
 *     route("/app") {
 *         install(CspNoncePlugin)
 *         get("/dashboard") { ... }
 *     }
 * }
 * ```
 *
 * The nonce belongs to the response that carried the document. Scripts that arrive later in an
 * element patch do not need this call's nonce and must not be given it: Datastar re-creates every
 * patched `<script>` with the nonce the page was loaded with.
 *
 * The test worth writing: the page's `data-nonce` is the `'nonce-...'` in the header, and a second
 * call gets another.
 */
public val CspNoncePlugin: RouteScopedPlugin<CspNonceConfig> =
    createRouteScopedPlugin("StreamlordCspNonce", ::CspNonceConfig) {
        val generate = pluginConfig.nonce
        val policy = pluginConfig.policy
        val header = if (pluginConfig.reportOnly) CspNonce.REPORT_ONLY_HEADER else CspNonce.HEADER

        onCall { call ->
            val nonce = CspNonce.checked(generate())
            call.attributes.put(CspNonceKey, nonce)
            policy?.let { call.response.header(header, it(nonce)) }
        }
    }

/**
 * This call's CSP nonce, to be passed to `dataNonce` on the `<html>` element.
 *
 * @throws IllegalStateException if [CspNoncePlugin] is not installed. The alternative is
 *   returning an empty string, which renders a `data-nonce` Datastar refuses to start on.
 */
public val ApplicationCall.cspNonce: String
    get() =
        attributes.getOrNull(CspNonceKey)
            ?: error("No CSP nonce on this call. Add install(CspNoncePlugin) to the application.")
