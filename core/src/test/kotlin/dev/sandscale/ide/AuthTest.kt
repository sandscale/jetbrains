// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.concurrent.TimeUnit

class AuthTest {
    @Test
    fun deviceFlowPollsThroughPendingAndSlowDown() = FakeSandscale().use { fake ->
        val store = MemoryTokenStore()
        val s = SandscaleSession(MemorySettings(fake.endpoints), store, sleeper = {})
        val d = s.oauth.startDevice()
        assertEquals("WDJB-MJHT", d.userCode)
        s.completeSignIn(s.oauth.pollDevice(d))
        assertEquals("refresh-device", store.session?.refreshToken)
        assertEquals("org-1", s.settings.orgId, "the organization the server marks current")
        assertEquals("Acme", s.settings.orgName)
        val form = OAuthClient.parseQuery(fake.requests.first { it.path == "/oauth2/device" }.text())
        assertEquals(Endpoints.CLIENT_ID, form["client_id"])
        assertEquals(3, fake.count("POST", "/oauth2/token"))
    }

    @Test
    fun deviceFlowRefusesAVerificationPageOffTheIssuersDomain() = FakeSandscale().use { fake ->
        fake.verificationUri = "https://sandscale-login.example.com/device"
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        val e = assertThrows<SandscaleApiException> { s.oauth.startDevice() }
        assertEquals("verification_page_refused", e.code)
    }

    @Test
    fun verificationPageRule() {
        val iss = "https://auth.sandscale.dev"
        assertTrue(Endpoints.verificationPageAllowed(iss, "https://auth.sandscale.dev/device"))
        assertTrue(Endpoints.verificationPageAllowed(iss, "https://cloud.sandscale.dev/device?user_code=X"))
        assertTrue(Endpoints.verificationPageAllowed(iss, "https://sandscale.dev/device"))
        assertFalse(Endpoints.verificationPageAllowed(iss, "https://sandscale.dev.evil.example/device"))
        assertFalse(Endpoints.verificationPageAllowed(iss, "https://evilsandscale.dev/device"))
        assertFalse(Endpoints.verificationPageAllowed(iss, "http://cloud.sandscale.dev/device"))
        assertFalse(Endpoints.verificationPageAllowed(iss, "https://user@cloud.sandscale.dev/device"))
        assertFalse(Endpoints.verificationPageAllowed("https://sandscale.dev", "https://dev/device"))
    }

    @Test
    fun browserFlowSendsPkceAndChecksStateAndIssuer() = FakeSandscale().use { fake ->
        val store = MemoryTokenStore()
        val s = SandscaleSession(MemorySettings(fake.endpoints), store, sleeper = {})
        var opened = ""
        s.completeSignIn(s.oauth.signInWithBrowser({ opened = it; fake.approveInBrowser(it) }))
        assertEquals("refresh-browser", store.session?.refreshToken)
        val q = OAuthClient.parseQuery(java.net.URI(opened).rawQuery)
        assertEquals("S256", q["code_challenge_method"])
        assertEquals(Endpoints.CLIENT_ID, q["client_id"])
        assertTrue(q["redirect_uri"]!!.startsWith("http://127.0.0.1:"))
        assertTrue(q["state"]!!.length >= 32)
    }

    @Test
    fun browserFlowIgnoresACallbackWithAnotherState() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        val e = assertThrows<SandscaleApiException> {
            s.oauth.signInWithBrowser({ fake.approveInBrowser(it, state = "forged") }, timeout = java.time.Duration.ofSeconds(2))
        }
        assertEquals("timeout", e.code)
        assertEquals(0, fake.count("POST", "/oauth2/token"), "a forged callback's code is never exchanged")
    }

    @Test
    fun browserFlowRefusesAnotherIssuer() = FakeSandscale().use { fake ->
        fake.issuerInCallback = "https://auth.attacker.example"
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        val e = assertThrows<SandscaleApiException> { s.oauth.signInWithBrowser({ fake.approveInBrowser(it) }) }
        assertEquals("issuer_mismatch", e.code)
        assertEquals(0, fake.count("POST", "/oauth2/token"))
    }

    private fun browserAnswer(fake: FakeSandscale) = fake.browserAnswer!!.get(5, TimeUnit.SECONDS)

    private fun assertNoSecrets(fake: FakeSandscale, text: String) {
        val q = OAuthClient.parseQuery(java.net.URI(fake.callbackUrl).rawQuery)
        assertTrue(q["state"]!!.length >= 32)
        for (k in listOf("code", "state")) assertFalse(text.contains(q[k]!!), "$k must not appear in what the browser gets back")
    }

    @Test
    fun successRedirectsToTheIssuersConnectedPageAfterTheExchange() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        s.oauth.signInWithBrowser({ fake.approveInBrowser(it) })
        val r = browserAnswer(fake)
        assertEquals(303, r.statusCode())
        assertEquals("${fake.url}/oauth2/connected?client=jetbrains", r.headers().firstValue("Location").get())
        assertEquals("", r.body())
        assertNoSecrets(fake, r.headers().firstValue("Location").get())
        assertEquals(1, fake.count("POST", "/oauth2/token"))
    }

    @Test
    fun theBrowserIsHeldUntilTheExchangeIsDone() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        val seenBeforeExchange = java.util.concurrent.atomic.AtomicReference<Boolean>()
        fake.beforeToken = { seenBeforeExchange.set(fake.browserAnswer!!.isDone) }
        s.oauth.signInWithBrowser({ fake.approveInBrowser(it) })
        assertEquals(false, seenBeforeExchange.get(), "no answer reached the browser while the code was being exchanged")
        assertEquals(303, browserAnswer(fake).statusCode())
    }

    @Test
    fun aRefusedCodeRedirectsToTheErrorPage() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        assertThrows<SandscaleApiException> { s.oauth.signInWithBrowser({ fake.approveInBrowser(it, code = "wrong") }) }
        val r = browserAnswer(fake)
        assertEquals(303, r.statusCode())
        assertEquals("${fake.url}/oauth2/connected?client=jetbrains&result=error", r.headers().firstValue("Location").get())
    }

    @Test
    fun aDeniedSignInRedirectsToTheErrorPage() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        val e = assertThrows<SandscaleApiException> {
            s.oauth.signInWithBrowser({ fake.approveInBrowser(it, extra = mapOf("error" to "access_denied"), drop = setOf("code")) })
        }
        assertEquals("access_denied", e.code)
        assertEquals("${fake.url}/oauth2/connected?client=jetbrains&result=error", browserAnswer(fake).headers().firstValue("Location").get())
        assertEquals(0, fake.count("POST", "/oauth2/token"))
    }

    @Test
    fun anotherIssuerGetsTheInlineErrorPageAndNoRedirect() = FakeSandscale().use { fake ->
        fake.issuerInCallback = "https://auth.attacker.example"
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        assertThrows<SandscaleApiException> { s.oauth.signInWithBrowser({ fake.approveInBrowser(it) }) }
        val r = browserAnswer(fake)
        assertEquals(400, r.statusCode())
        assertTrue(r.headers().firstValue("Location").isEmpty)
        assertTrue(r.body().contains("Sign-in did not finish"))
        assertNoSecrets(fake, r.body())
    }

    @Test
    fun withTheNetworkDownTheInlinePageAnswersAndEchoesNothing() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        fake.beforeToken = { fake.dropConnections = true }
        assertThrows<Exception> { s.oauth.signInWithBrowser({ fake.approveInBrowser(it) }) }
        val r = browserAnswer(fake)
        assertEquals(400, r.statusCode())
        assertTrue(r.headers().firstValue("Location").isEmpty)
        assertTrue(r.body().contains("Run the Sandscale sign-in again from your editor."))
        assertEquals(SignInPage.CSP, r.headers().firstValue("Content-Security-Policy").get())
        assertNoSecrets(fake, r.body())
    }

    @Test
    fun theInlinePageIsSelfContainedAndFixed() {
        val ok = SignInPage.fallback(true)
        assertTrue(ok.contains("You're all set"))
        assertTrue(ok.contains("Sandscale is connected to your JetBrains IDE. You can close this tab."))
        assertTrue(ok.contains("prefers-color-scheme:dark") && ok.contains("<svg") && ok.contains(">Sandscale<"))
        assertFalse(Regex("https?://(?!www\\.w3\\.org)|<script|<link|<img").containsMatchIn(ok))
        assertTrue(SignInPage.fallback(false).contains("Sign-in did not finish"))
        assertNull(SignInPage.connectedLocation("ftp://x"))
        assertNull(SignInPage.connectedLocation("http://auth.example.com"))
        assertEquals("https://auth.eu1.sandscale.dev/oauth2/connected?client=jetbrains", SignInPage.connectedLocation("https://auth.eu1.sandscale.dev/"))
    }

    @Test
    fun expiredAccessTokenIsRefreshedAndTheRotatedRefreshTokenKept() = FakeSandscale().use { fake ->
        val store = MemoryTokenStore(fake.stored("access-old", Instant.now().minusSeconds(5)))
        val s = fake.session(store)
        assertEquals(2, s.api.sandboxes().size)
        assertEquals("refresh-next", store.session?.refreshToken)
        assertEquals("access-2", store.session?.accessToken)
    }

    @Test
    fun a401IsRefreshedOnceThenRetried() = FakeSandscale().use { fake ->
        val store = MemoryTokenStore(fake.stored("access-revoked", Instant.now().plusSeconds(3600)))
        val s = fake.session(store)
        assertEquals(2, s.api.sandboxes().size)
        assertEquals(2, fake.count("GET", "/api/v1/sandbox/instances"))
    }

    @Test
    fun aRefusedRefreshSignsOutAndClearsTheStore() = FakeSandscale().use { fake ->
        fake.refreshTokens.clear()
        val store = MemoryTokenStore(fake.stored("access-revoked", Instant.now().plusSeconds(3600)))
        val s = fake.session(store)
        var signedOut = false
        s.auth.addListener { if (!it) signedOut = true }
        val e = assertThrows<SandscaleApiException> { s.api.sandboxes() }
        assertEquals(401, e.status)
        assertNull(store.session)
        assertTrue(signedOut)
        assertFalse(s.auth.signedIn)
    }

    @Test
    fun signOutRevokesTheRefreshToken() = FakeSandscale().use { fake ->
        val store = MemoryTokenStore(fake.stored("access-1", Instant.now().plusSeconds(3600)))
        val s = fake.session(store)
        s.signOut()
        assertNull(store.session)
        assertNull(s.settings.orgId)
        val revoke = fake.requests.single { it.path == "/oauth2/revoke" }
        assertEquals("refresh-1", OAuthClient.parseQuery(revoke.text())["token"])
    }

    @Test
    fun aSessionIsNeverSentToAnotherHost() = FakeSandscale().use { fake ->
        FakeSandscale().use { other ->
            val store = MemoryTokenStore(fake.stored("access-1", Instant.now().plusSeconds(3600)))
            val s = fake.session(store)
            assertTrue(s.auth.signedIn)
            s.settings.endpoints = other.endpoints
            assertFalse(s.auth.signedIn, "the session belongs to the host that issued it")
            val e = assertThrows<SandscaleApiException> { s.api.sandboxes() }
            assertEquals("signed_out", e.code)
            s.signOut()
            assertTrue(other.requests.isEmpty(), "no token reached the other host: ${other.requests.map { it.path }}")
            assertEquals(1, fake.count("POST", "/oauth2/revoke"), "revoked where it was issued")
        }
    }

    @Test
    fun tokensNeverPrint() {
        val t = Tokens("secret-access", "secret-refresh", Instant.EPOCH)
        val s = StoredSession("secret-refresh", "secret-access", Instant.EPOCH)
        for (text in listOf(t.toString(), s.toString())) {
            assertFalse(text.contains("secret"), text)
        }
        assertEquals(s, StoredSession.fromJson(s.toJson()))
    }
}
