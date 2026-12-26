// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.net.http.HttpClient
import java.time.Instant

/** Settings that are not secret (the IDE stores them in its options files). */
interface SettingsStore {
    var endpoints: Endpoints
    var orgId: String?
    var orgName: String?
    var region: String?
}

class MemorySettings(
    override var endpoints: Endpoints = Endpoints(),
    override var orgId: String? = null,
    override var orgName: String? = null,
    override var region: String? = null,
) : SettingsStore

/**
 * One Sandscale connection of the IDE: settings, the signed-in session and the API client. The
 * plugin keeps one per application; tests build their own against a local server.
 */
class SandscaleSession(
    val settings: SettingsStore,
    tokens: TokenStore,
    http: HttpClient = Transport.defaultHttpClient(),
    clock: () -> Instant = Instant::now,
    sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    val oauth = OAuthClient({ settings.endpoints }, http, clock, sleeper)
    val auth = AuthManager(tokens, oauth, { settings.endpoints }, clock)
    val transport = Transport({ settings.endpoints }, auth, { settings.orgId }, { settings.region }, http)
    val api = SandscaleApi(transport) { settings.orgId }

    /** After sign-in: keep the tokens, then choose the organization the server marks current. */
    fun completeSignIn(t: Tokens) {
        auth.accept(t, notify = false)
        val orgs = try {
            api.organizations()
        } catch (e: Exception) {
            emptyList()
        }
        val org = orgs.firstOrNull { it.current } ?: orgs.firstOrNull()
        settings.orgId = org?.id
        settings.orgName = org?.name
        auth.notifySignedIn()
    }

    fun signOut() {
        auth.signOut()
        settings.orgId = null
        settings.orgName = null
    }
}
