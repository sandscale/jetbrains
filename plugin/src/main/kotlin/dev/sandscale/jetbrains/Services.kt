// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.jetbrains

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import dev.sandscale.ide.Endpoints
import dev.sandscale.ide.SandscaleSession
import dev.sandscale.ide.SettingsStore
import dev.sandscale.ide.StoredSession
import dev.sandscale.ide.TokenStore

/** Where the plugin connects and which organization it shows; nothing secret (sandscale.xml). */
@Service(Service.Level.APP)
@State(name = "SandscaleSettings", storages = [Storage("sandscale.xml")])
class SandscaleSettings : PersistentStateComponent<SandscaleSettings.Data>, SettingsStore {
    class Data {
        var apiUrl: String = Endpoints.DEFAULT_API_URL
        var issuer: String = Endpoints.DEFAULT_ISSUER
        var mcpUrl: String = Endpoints.DEFAULT_MCP_URL
        var consoleUrl: String = Endpoints.DEFAULT_CONSOLE_URL
        var orgId: String? = null
        var orgName: String? = null
        var region: String? = null
    }

    private var data = Data()

    override fun getState(): Data = data

    override fun loadState(state: Data) {
        data = state
    }

    override var endpoints: Endpoints
        get() = try {
            Endpoints(data.apiUrl, data.issuer, data.mcpUrl, data.consoleUrl)
        } catch (_: IllegalArgumentException) {
            Endpoints()
        }
        set(value) {
            data.apiUrl = value.apiUrl
            data.issuer = value.issuer
            data.mcpUrl = value.mcpUrl
            data.consoleUrl = value.consoleUrl
        }

    override var orgId: String?
        get() = data.orgId
        set(value) { data.orgId = value }

    override var orgName: String?
        get() = data.orgName
        set(value) { data.orgName = value }

    override var region: String?
        get() = data.region
        set(value) { data.region = value }
}

/** The session's tokens in the IDE's password storage (OS keychain or KeePass), never in a file of the plugin. */
class PasswordSafeTokenStore : TokenStore {
    private val attributes = CredentialAttributes(generateServiceName("Sandscale", "session"))

    override fun load(): StoredSession? = PasswordSafe.instance.getPassword(attributes)?.let(StoredSession::fromJson)

    override fun save(session: StoredSession) {
        PasswordSafe.instance.set(attributes, com.intellij.credentialStore.Credentials("session", session.toJson()))
    }

    override fun clear() {
        PasswordSafe.instance.set(attributes, null)
    }
}

/** The IDE's one Sandscale connection. */
@Service(Service.Level.APP)
class SandscaleService {
    val session = SandscaleSession(service<SandscaleSettings>(), PasswordSafeTokenStore())

    companion object {
        fun get(): SandscaleService = service()
    }
}
