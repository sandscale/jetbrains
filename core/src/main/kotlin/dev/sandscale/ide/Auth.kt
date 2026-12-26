// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The session the plugin keeps; only ever in the IDE's secret storage (PasswordSafe). */
data class StoredSession(
    val refreshToken: String,
    val accessToken: String? = null,
    val accessExpiresAt: Instant? = null,
    /** The issuer and API origin the session was issued for: its tokens go nowhere else. */
    val issuer: String? = null,
    val api: String? = null,
) {
    fun toJson(): String = Json.write(
        mapOf(
            "refresh_token" to refreshToken,
            "access_token" to accessToken,
            "access_expires_at" to accessExpiresAt?.epochSecond,
            "issuer" to issuer,
            "api" to api,
        ),
    )

    /** Never prints a token. */
    override fun toString(): String = "StoredSession(expiresAt=$accessExpiresAt)"

    companion object {
        fun fromJson(text: String): StoredSession? {
            val j = J.parse(text)
            val refresh = j.strOrNull("refresh_token") ?: return null
            return StoredSession(
                refresh, j.strOrNull("access_token"), j.long("access_expires_at")?.let(Instant::ofEpochSecond),
                j.strOrNull("issuer"), j.strOrNull("api"),
            )
        }
    }
}

/** Where the session lives: PasswordSafe in the IDE, memory in tests. */
interface TokenStore {
    fun load(): StoredSession?
    fun save(session: StoredSession)
    fun clear()
}

class MemoryTokenStore(var session: StoredSession? = null) : TokenStore {
    override fun load() = session
    override fun save(session: StoredSession) { this.session = session }
    override fun clear() { session = null }
}

data class Tokens(val accessToken: String, val refreshToken: String?, val expiresAt: Instant) {
    override fun toString(): String = "Tokens(expiresAt=$expiresAt)"
}

data class DeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String?,
    val intervalSeconds: Long,
    val expiresAt: Instant,
) {
    override fun toString(): String = "DeviceAuthorization(userCode=$userCode, page=$verificationUri)"
}

class SignInCancelled : Exception("Sign-in was cancelled")

/**
 * OAuth 2.0 with the Sandscale CLI's public client (`sandscale-cli`): the loopback authorization
 * code flow with PKCE S256 (RFC 8252) and the device authorization grant (RFC 8628), as the
 * `sandscale login` command does. The server decides who may sign in and to which account.
 */
class OAuthClient(
    private val endpoints: () -> Endpoints,
    private val http: HttpClient = Transport.defaultHttpClient(),
    private val clock: () -> Instant = Instant::now,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val random = SecureRandom()

    fun startDevice(): DeviceAuthorization {
        val e = endpoints()
        val j = form("${e.iss}/oauth2/device", mapOf("client_id" to Endpoints.CLIENT_ID, "scope" to Endpoints.SCOPE))
        val page = j.str("verification_uri")
        val complete = j.strOrNull("verification_uri_complete")
        if (!Endpoints.verificationPageAllowed(e.iss, page) || (complete != null && !Endpoints.verificationPageAllowed(e.iss, complete))) {
            throw SandscaleApiException(0, "verification_page_refused", "The sign-in page the server named is not on ${URI(e.iss).host} or its domain; sign-in stopped")
        }
        val device = j.strOrNull("device_code") ?: throw SandscaleApiException(0, "invalid_response", "The server answered no device code")
        return DeviceAuthorization(
            device, j.str("user_code"), page, complete,
            (j.long("interval") ?: 5).coerceIn(1, 60),
            clock().plusSeconds(j.long("expires_in") ?: 600),
        )
    }

    /** Polls the token endpoint at the server's interval (slow_down adds 5 s) until approved, denied or expired. */
    fun pollDevice(auth: DeviceAuthorization, cancelled: () -> Boolean = { false }): Tokens {
        var interval = auth.intervalSeconds
        while (true) {
            if (cancelled()) throw SignInCancelled()
            if (clock().isAfter(auth.expiresAt)) throw SandscaleApiException(400, "expired_token", "The sign-in code expired. Start again.")
            sleepChecked(interval * 1000, cancelled)
            try {
                return tokens(
                    form(
                        "${endpoints().iss}/oauth2/token",
                        mapOf(
                            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                            "device_code" to auth.deviceCode,
                            "client_id" to Endpoints.CLIENT_ID,
                        ),
                    ),
                )
            } catch (e: SandscaleApiException) {
                when (e.code) {
                    "authorization_pending" -> {}
                    "slow_down" -> interval = (interval + 5).coerceAtMost(60)
                    else -> throw e
                }
            }
        }
    }

    private fun sleepChecked(ms: Long, cancelled: () -> Boolean) {
        var left = ms
        while (left > 0) {
            if (cancelled()) throw SignInCancelled()
            val step = minOf(left, 250)
            sleeper(step)
            left -= step
        }
    }

    /**
     * The loopback flow: a one-request listener on 127.0.0.1 and a random port, the browser opened
     * at the authorize page with a PKCE S256 challenge and a random state; the callback must carry
     * that state and the issuer (RFC 9207) before the code is exchanged.
     */
    fun signInWithBrowser(openBrowser: (String) -> Unit, timeout: Duration = Duration.ofMinutes(5), cancelled: () -> Boolean = { false }): Tokens {
        val e = endpoints()
        val verifier = randomToken(32)
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII)))
        val state = randomToken(24)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        // The callback holds the browser's request until the token exchange is over, then answers.
        val result = CompletableFuture<Pair<Map<String, String>, com.sun.net.httpserver.HttpExchange>>()
        fun answer(ex: com.sun.net.httpserver.HttpExchange, success: Boolean, redirect: Boolean) {
            try {
                ex.responseHeaders.add("Cache-Control", "no-store")
                ex.responseHeaders.add("Referrer-Policy", "no-referrer")
                ex.responseHeaders.add("Connection", "close")
                val to = if (redirect) SignInPage.connectedLocation(e.iss, failed = !success) else null
                if (to != null) {
                    ex.responseHeaders.add("Location", to)
                    ex.sendResponseHeaders(303, -1)
                } else {
                    val bytes = SignInPage.fallback(success).toByteArray(StandardCharsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                    ex.responseHeaders.add("Content-Security-Policy", SignInPage.CSP)
                    ex.sendResponseHeaders(if (success) 200 else 400, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            } catch (_: java.io.IOException) {
                // The browser went away; nothing to tell it.
            } finally {
                ex.close()
            }
        }
        server.createContext("/callback") { ex ->
            val params = parseQuery(ex.requestURI.rawQuery)
            val first = ex.requestMethod == "GET" && ex.requestURI.path == "/callback" && params["state"] == state && result.complete(params to ex)
            if (!first) {
                if (ex.requestMethod != "GET" || ex.requestURI.path != "/callback") {
                    ex.sendResponseHeaders(404, -1)
                    ex.close()
                } else {
                    answer(ex, success = false, redirect = false)
                }
            }
        }
        server.start()
        try {
            val redirect = "http://127.0.0.1:${server.address.port}/callback"
            val url = "${e.iss}/oauth2/authorize?" + formEncode(
                mapOf(
                    "response_type" to "code",
                    "client_id" to Endpoints.CLIENT_ID,
                    "redirect_uri" to redirect,
                    "scope" to Endpoints.SCOPE,
                    "state" to state,
                    "code_challenge" to challenge,
                    "code_challenge_method" to "S256",
                ),
            )
            openBrowser(url)
            val deadline = clock().plus(timeout)
            var got: Pair<Map<String, String>, com.sun.net.httpserver.HttpExchange>? = null
            while (got == null) {
                if (cancelled()) throw SignInCancelled()
                if (clock().isAfter(deadline)) throw SandscaleApiException(0, "timeout", "No answer from the browser. Start sign-in again.")
                got = try {
                    result.get(250, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    null
                }
            }
            val (params, held) = got
            var answered = false
            fun reply(success: Boolean, redirect: Boolean) {
                if (!answered) {
                    answered = true
                    answer(held, success, redirect)
                }
            }
            try {
                params["error"]?.let {
                    reply(success = false, redirect = true)
                    throw SandscaleApiException(400, it, params["error_description"] ?: "Sign-in was not completed ($it)")
                }
                val iss = params["iss"]
                if (iss == null || iss.trimEnd('/') != e.iss) {
                    reply(success = false, redirect = false)
                    throw SandscaleApiException(400, "issuer_mismatch", "The sign-in answer did not come from ${e.iss}; sign-in stopped")
                }
                val code = params["code"] ?: run {
                    reply(success = false, redirect = true)
                    throw SandscaleApiException(400, "invalid_response", "The sign-in answer carried no code")
                }
                val issued = try {
                    tokens(
                        form(
                            "${e.iss}/oauth2/token",
                            mapOf(
                                "grant_type" to "authorization_code",
                                "code" to code,
                                "redirect_uri" to redirect,
                                "client_id" to Endpoints.CLIENT_ID,
                                "code_verifier" to verifier,
                            ),
                        ),
                    )
                } catch (ex: SandscaleApiException) {
                    // The issuer answered with an error: its hosted page can say so.
                    reply(success = false, redirect = true)
                    throw ex
                }
                reply(success = true, redirect = true)
                return issued
            } finally {
                // Whatever happened (no network, a bug), the browser gets an answer before the listener goes.
                reply(success = false, redirect = false)
            }
        } finally {
            server.stop(0)
        }
    }

    fun refresh(refreshToken: String, issuer: String = endpoints().iss): Tokens = tokens(
        form(
            "$issuer/oauth2/token",
            mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to Endpoints.CLIENT_ID),
        ),
        keepRefresh = refreshToken,
    )

    /** Ends the session on the server; a failure is ignored (the local session is cleared anyway). */
    fun revoke(refreshToken: String, issuer: String = endpoints().iss) {
        try {
            form(
                "$issuer/oauth2/revoke",
                mapOf("token" to refreshToken, "token_type_hint" to "refresh_token", "client_id" to Endpoints.CLIENT_ID),
            )
        } catch (_: Exception) {
        }
    }

    private fun tokens(j: J, keepRefresh: String? = null): Tokens {
        val access = j.strOrNull("access_token") ?: throw SandscaleApiException(0, "invalid_response", "The server answered no access token")
        return Tokens(access, j.strOrNull("refresh_token") ?: keepRefresh, clock().plusSeconds(j.long("expires_in") ?: 300))
    }

    private fun form(url: String, values: Map<String, String?>): J {
        val req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .header("User-Agent", "$CLIENT_NAME/$PLUGIN_VERSION")
            .header("X-Keystone-Client", "$CLIENT_NAME/$PLUGIN_VERSION")
            .POST(HttpRequest.BodyPublishers.ofString(formEncode(values)))
            .build()
        val resp = try {
            http.send(req, HttpResponse.BodyHandlers.ofString())
        } catch (ex: java.io.IOException) {
            throw SandscaleConnectionException("Could not reach ${URI(url).host}: ${ex.message ?: ex.javaClass.simpleName}", ex)
        }
        if (resp.statusCode() >= 400) throw SandscaleApiException.from(resp.statusCode(), resp.body(), resp.headers().map())
        return J.parse(resp.body())
    }

    private fun randomToken(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).let(::b64)

    companion object {
        fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

        fun parseQuery(raw: String?): Map<String, String> =
            raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
                val k = it.substringBefore('=')
                val v = it.substringAfter('=', "")
                URLDecoder.decode(k, StandardCharsets.UTF_8) to URLDecoder.decode(v, StandardCharsets.UTF_8)
            }
    }
}

/**
 * The signed-in session: the access token in memory, the refresh token in the [TokenStore]. A token
 * the server refuses or that expires within a minute is refreshed once; a refused refresh signs out.
 */
class AuthManager(
    private val store: TokenStore,
    private val oauth: OAuthClient,
    private val endpoints: () -> Endpoints,
    private val clock: () -> Instant = Instant::now,
) : Credentials {
    private val lock = Any()
    @Volatile private var current: StoredSession? = null
    @Volatile private var loaded = false
    private val listeners = mutableListOf<(Boolean) -> Unit>()

    fun addListener(l: (signedIn: Boolean) -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun removeListener(l: (signedIn: Boolean) -> Unit) { synchronized(listeners) { listeners.remove(l) } }
    private fun fire(signedIn: Boolean) { synchronized(listeners) { listeners.toList() }.forEach { it(signedIn) } }

    private fun session(): StoredSession? = synchronized(lock) {
        if (!loaded) { current = store.load(); loaded = true }
        current
    }

    /**
     * A session is used only with the issuer and API it was issued for: after the settings name
     * another host, it reads as signed out and no token of it is sent there.
     */
    private fun bound(s: StoredSession): Boolean {
        val e = endpoints()
        return s.issuer == e.iss && s.api == e.api
    }

    val signedIn: Boolean get() = session()?.let(::bound) == true

    fun accept(tokens: Tokens, notify: Boolean = true) {
        val refresh = tokens.refreshToken ?: throw SandscaleApiException(0, "invalid_response", "The server answered no refresh token")
        synchronized(lock) {
            val e = endpoints()
            current = StoredSession(refresh, tokens.accessToken, tokens.expiresAt, e.iss, e.api)
            loaded = true
            store.save(current!!)
        }
        if (notify) fire(true)
    }

    fun notifySignedIn() = fire(true)

    override fun accessToken(): String? {
        val s = session()?.takeIf(::bound) ?: return null
        val fresh = s.accessToken != null && s.accessExpiresAt != null && s.accessExpiresAt.isAfter(clock().plusSeconds(60))
        if (fresh) return s.accessToken
        return if (refresh(s)) session()?.accessToken else null
    }

    override fun refreshAfterUnauthorized(rejected: String): Boolean {
        val s = session()?.takeIf(::bound) ?: return false
        if (s.accessToken != rejected) return true // another call already refreshed
        return refresh(s)
    }

    private fun refresh(seen: StoredSession): Boolean = synchronized(lock) {
        val s = current ?: return false
        if (s !== seen && s.accessToken != null && s.accessExpiresAt?.isAfter(clock().plusSeconds(60)) == true) return true
        try {
            val t = oauth.refresh(s.refreshToken, s.issuer ?: return false)
            current = StoredSession(t.refreshToken ?: s.refreshToken, t.accessToken, t.expiresAt, s.issuer, s.api)
            store.save(current!!)
            true
        } catch (e: SandscaleApiException) {
            if (e.status in 400..499) {
                current = null
                store.clear()
                fire(false)
            }
            false
        } catch (_: SandscaleConnectionException) {
            false
        }
    }

    fun signOut() {
        val s = synchronized(lock) {
            val s = session()
            current = null
            store.clear()
            s
        }
        // Revoked at the issuer that issued it, whatever the settings name now.
        s?.let { st -> st.issuer?.let { oauth.revoke(st.refreshToken, it) } }
        fire(false)
    }
}
