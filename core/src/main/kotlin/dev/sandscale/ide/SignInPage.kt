// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

/**
 * What the browser sees when the loopback sign-in is over: a redirect to the issuer's hosted
 * "connected" page, or, where no redirect is possible, a small self-contained page. Nothing from the
 * request (it carries the authorization code) is ever copied into either.
 */
object SignInPage {
    /** The fixed enum the hosted page knows this client by. */
    const val CLIENT = "jetbrains"
    const val EDITOR_NAME = "your JetBrains IDE"

    /** The Content-Security-Policy of the inline page. */
    const val CSP = "default-src 'none'; style-src 'unsafe-inline'; img-src data:"

    /** `<issuer>/oauth2/connected?client=jetbrains`, built from the validated issuer and fixed strings only; null if the issuer is not an https (or loopback http) origin. */
    fun connectedLocation(issuer: String, failed: Boolean = false): String? {
        val u = try { java.net.URI(issuer.trimEnd('/')) } catch (_: Exception) { return null }
        val okScheme = u.scheme == "https" || (u.scheme == "http" && Endpoints.isLoopback(u.host))
        if (!okScheme || u.host.isNullOrEmpty() || u.rawUserInfo != null) return null
        return "${issuer.trimEnd('/')}/oauth2/connected?client=$CLIENT" + if (failed) "&result=error" else ""
    }

    private const val MARK =
        """<svg xmlns="http://www.w3.org/2000/svg" width="44" height="44" viewBox="0 0 64 64" aria-hidden="true"><style>.i{fill:#0b0f19}.s{stroke:#0b0f19}@media (prefers-color-scheme:dark){.i{fill:#f2f2f2}.s{stroke:#f2f2f2}}</style><path class="i" d="M6 44C6 35 13 31 22 32H30V52H14C9.5 52 6 48.5 6 44Z"/>""" +
            """<path class="s" d="M14 33V25M24 32V24" stroke-width="4" stroke-linecap="round"/>""" +
            """<circle class="s" cx="14" cy="19" r="7" fill="#ffffff" stroke-width="3.6"/><circle class="s" cx="24.5" cy="18" r="7" fill="#ffffff" stroke-width="3.6"/>""" +
            """<circle cx="12.6" cy="18.4" r="3" fill="#0b0f19"/><circle cx="23.1" cy="17.4" r="3" fill="#0b0f19"/>""" +
            """<path d="M28 22L34 16H60L54 22Z" fill="#dcb066"/><path d="M54 22L60 16V46L54 52Z" fill="#a07428"/><rect x="28" y="22" width="26" height="30" fill="#c9963f"/></svg>"""

    private const val CSS =
        ":root{color-scheme:light dark;--bg:#fff;--fg:#121212;--muted:#6b6b6b;--line:#e6e6e6;--ok:#2f7d47;--bad:#c2342d}" +
            "@media (prefers-color-scheme:dark){:root{--bg:#121212;--fg:#ececec;--muted:#8f8f8f;--line:#262626;--ok:#4caf6a;--bad:#f06a61}}" +
            "*{box-sizing:border-box}html,body{height:100%}" +
            "body{margin:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:40px;padding:24px;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,-apple-system,\"Segoe UI\",sans-serif;-webkit-font-smoothing:antialiased}" +
            ".brand{display:flex;align-items:center;gap:12px;font-size:21px;font-weight:600;letter-spacing:-.01em}" +
            "main{width:100%;max-width:400px;text-align:center;padding:32px 24px;border:1px solid var(--line);border-radius:14px}" +
            ".dot{width:36px;height:36px;margin:0 auto 18px;border-radius:50%;display:grid;place-items:center;border:1.5px solid currentColor}" +
            ".ok{color:var(--ok)}.bad{color:var(--bad)}" +
            "h1{margin:0 0 8px;font-size:22px;line-height:1.25;font-weight:600;letter-spacing:-.015em}" +
            "p{margin:0;color:var(--muted);font-size:15px;text-wrap:balance}"

    private const val TICK = """<svg width="18" height="18" viewBox="0 0 18 18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4.5 9.5l3 3 6-7"/></svg>"""
    private const val CROSS = """<svg width="18" height="18" viewBox="0 0 18 18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M5.5 5.5l7 7M12.5 5.5l-7 7"/></svg>"""

    /** The inline page. Only fixed strings go in. */
    fun fallback(success: Boolean): String {
        val title = if (success) "You're all set" else "Sign-in did not finish"
        val line = if (success) "Sandscale is connected to $EDITOR_NAME. You can close this tab." else "Run the Sandscale sign-in again from your editor."
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>${if (success) "Connected to Sandscale" else "Sandscale sign-in"}</title>" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"referrer\" content=\"no-referrer\"><style>$CSS</style></head>" +
            "<body><div class=\"brand\">$MARK<span>Sandscale</span></div>" +
            "<main><div class=\"dot ${if (success) "ok" else "bad"}\">${if (success) TICK else CROSS}</div><h1>$title</h1><p>$line</p></main></body></html>"
    }
}
