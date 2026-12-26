// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.net.URI

/**
 * Where the plugin talks to: the API origin (`api_url`, callers append `/api/v1/...`) and the
 * sign-in issuer. Defaults are Sandscale's production hosts; a test or self-hosted deployment overrides both in the
 * settings. Only https is accepted, except a loopback address (tests and a local server).
 */
data class Endpoints(
    val apiUrl: String = DEFAULT_API_URL,
    val issuer: String = DEFAULT_ISSUER,
    val mcpUrl: String = DEFAULT_MCP_URL,
    val consoleUrl: String = DEFAULT_CONSOLE_URL,
) {
    init {
        requireOrigin(apiUrl, "API URL")
        requireOrigin(issuer, "sign-in issuer")
        requireOrigin(mcpUrl.removeSuffix("/mcp"), "MCP URL")
        requireOrigin(consoleUrl, "console URL")
    }

    val api: String get() = apiUrl.trimEnd('/')
    val iss: String get() = issuer.trimEnd('/')

    companion object {
        const val DEFAULT_API_URL = "https://api.sandscale.dev"
        const val DEFAULT_ISSUER = "https://auth.sandscale.dev"
        const val DEFAULT_MCP_URL = "https://mcp.sandscale.dev/mcp"
        const val DEFAULT_CONSOLE_URL = "https://cloud.sandscale.dev"

        /** The OAuth client the Sandscale CLI uses: public, PKCE, loopback and device grants. */
        const val CLIENT_ID = "sandscale-cli"
        const val SCOPE = "openid profile email offline_access"

        fun isLoopback(host: String?): Boolean = host == "127.0.0.1" || host == "localhost" || host == "[::1]" || host == "::1"

        fun requireOrigin(url: String, what: String) {
            val u = try {
                URI(url.trimEnd('/'))
            } catch (e: Exception) {
                throw IllegalArgumentException("$what is not a URL")
            }
            val okScheme = u.scheme == "https" || (u.scheme == "http" && isLoopback(u.host))
            require(okScheme && !u.host.isNullOrEmpty()) { "$what must be an https URL" }
            require(u.rawUserInfo == null && u.rawQuery == null && u.rawFragment == null) { "$what must be a plain origin" }
        }

        /**
         * A verification page is trusted only on the issuer's host or under its parent domain
         * (the sign-in docs, "The verification page"): a server answer that points the person
         * anywhere else is refused, so a tampered answer cannot send them to a look-alike page.
         */
        fun verificationPageAllowed(issuer: String, page: String): Boolean {
            val iss = try { URI(issuer) } catch (_: Exception) { return false }
            val p = try { URI(page) } catch (_: Exception) { return false }
            val issHost = iss.host?.lowercase() ?: return false
            val host = p.host?.lowercase() ?: return false
            if (p.rawUserInfo != null) return false
            if (p.scheme != "https" && !(p.scheme == "http" && isLoopback(host) && isLoopback(issHost))) return false
            if (host == issHost) return true
            val labels = issHost.split('.')
            if (labels.size < 3) return false
            val parent = labels.drop(1).joinToString(".")
            return host == parent || host.endsWith(".$parent")
        }
    }
}
