// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.net.URI

/** What "Open in JetBrains Gateway" does for one workspace, decided from the server's connect answer. */
sealed class GatewayDecision {
    /** Open this link (Gateway or the IDE's remote development handles it). */
    data class Open(val url: String, val setupNote: String?, val setupCommand: String?) : GatewayDecision()

    /** Nothing to open; tell the person why, in the server's words where it gave them. */
    data class Explain(val message: String, val command: String?) : GatewayDecision()
}

object Gateway {
    private val SCHEMES = setOf("jetbrains-gateway", "jetbrains")

    /**
     * The server builds the link (`GET .../workspaces/{id}/connect`, `links[]` with `ide: jetbrains`)
     * and decides whether the organization allows it; the plugin only opens a link of a JetBrains
     * scheme, never another one a tampered answer could name. A link that `requires` `config-ssh`
     * connects to a host alias the Sandscale CLI writes once (`sandscale workspace ssh-config`), with a
     * short-lived SSH certificate it fetches for each connection.
     */
    fun decide(info: ConnectInfo): GatewayDecision {
        if (!info.sshReady) {
            val why = when (info.unavailableReason) {
                "host_key_missing" -> "The workspace's agent has not published its SSH host key yet. Start the workspace and try again in a minute."
                null -> "The workspace cannot be reached over SSH right now."
                else -> "The workspace cannot be reached over SSH right now (${info.unavailableReason})."
            }
            return GatewayDecision.Explain(why, null)
        }
        val link = info.links.firstOrNull { it.ide == "jetbrains" }
        if (link == null) {
            val note = info.configSshNote ?: info.sshNote
            return GatewayDecision.Explain(
                note ?: "Your organization's workspace policy does not offer JetBrains Gateway for this workspace.",
                info.configSshCommand,
            )
        }
        val scheme = try { URI(link.url).scheme?.lowercase() } catch (_: Exception) { null }
        if (scheme !in SCHEMES) return GatewayDecision.Explain("The server answered a link this plugin does not open.", null)
        val needsConfig = "config-ssh" in link.requires
        return GatewayDecision.Open(
            link.url,
            if (needsConfig) "Gateway connects to ${info.sshHost}. If you have not set it up on this computer, run this once (Sandscale CLI):" else null,
            if (needsConfig) info.configSshCommand ?: "sandscale workspace ssh-config" else null,
        )
    }
}

/** The Sandscale MCP server entries for the IDE's AI assistants. */
object McpConfig {
    /** Remote server (Streamable HTTP, OAuth in the browser): JetBrains AI Assistant and Junie's mcp.json. */
    fun remote(endpoints: Endpoints): String = """
        |{
        |  "mcpServers": {
        |    "sandscale": {
        |      "url": "${endpoints.mcpUrl}"
        |    }
        |  }
        |}
    """.trimMargin()

    /** Local server through the Sandscale CLI (`sandscale mcp`, the CLI's own sign-in): for a client without remote servers. */
    fun local(): String = """
        |{
        |  "mcpServers": {
        |    "sandscale": {
        |      "command": "sandscale",
        |      "args": ["mcp"]
        |    }
        |  }
        |}
    """.trimMargin()

    const val STEPS = "JetBrains AI Assistant: Settings | Tools | AI Assistant | Model Context Protocol (MCP), " +
        "choose Add, then As JSON, paste the configuration and apply; sign in in the browser when the server asks. " +
        "Junie: put the same configuration in ~/.junie/mcp/mcp.json (or .junie/mcp/mcp.json of the project)."
}
