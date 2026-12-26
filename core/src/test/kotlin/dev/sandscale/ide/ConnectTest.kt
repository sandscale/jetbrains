// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ConnectTest {
    private fun info(links: List<ConnectLink>, ready: Boolean = true) =
        ConnectInfo("ws.acme.sandscale", ready, if (ready) null else "host_key_missing", null, "Requires the Sandscale CLI 1.3.0 or later.", "sandscale workspace ssh-config ws", null, "/home/dev", links)

    @Test
    fun opensTheServersGatewayLink() = FakeSandscale().use { fake ->
        val d = Gateway.decide(fake.session().api.connect("ws-1"))
        d as GatewayDecision.Open
        assertTrue(d.url.startsWith("jetbrains-gateway://connect#type=ssh"))
        assertEquals("sandscale workspace ssh-config shop-dev", d.setupCommand)
    }

    @Test
    fun neverOpensALinkOfAnotherScheme() {
        for (url in listOf("https://evil.example/x", "file:///etc/passwd", "javascript:alert(1)", "vscode://x")) {
            val d = Gateway.decide(info(listOf(ConnectLink("jetbrains", "deeplink", url, emptyList()))))
            assertTrue(d is GatewayDecision.Explain, url)
        }
    }

    @Test
    fun explainsWhenGatewayIsNotOffered() {
        val d = Gateway.decide(info(listOf(ConnectLink("vscode", "deeplink", "vscode://x", emptyList()))))
        d as GatewayDecision.Explain
        assertEquals("Requires the Sandscale CLI 1.3.0 or later.", d.message)
        assertEquals("sandscale workspace ssh-config ws", d.command)
        val notReady = Gateway.decide(info(emptyList(), ready = false)) as GatewayDecision.Explain
        assertTrue(notReady.message.contains("host key"))
    }

    @Test
    fun mcpConfigsAreJson() {
        val remote = J.parse(McpConfig.remote(Endpoints())).obj("mcpServers")!!.obj("sandscale")!!
        assertEquals("https://mcp.sandscale.dev/mcp", remote.str("url"))
        val local = J.parse(McpConfig.local()).obj("mcpServers")!!.obj("sandscale")!!
        assertEquals(listOf("mcp"), local.strings("args"))
    }

    @Test
    fun parsesRemotes() {
        assertEquals(RemoteRepo("github.com", "acme/shop"), Repositories.parseRemote("git@github.com:Acme/shop.git")?.let { it.copy(path = it.path.lowercase()) })
        assertEquals(RemoteRepo("github.com", "acme/shop"), Repositories.parseRemote("https://token@github.com/acme/shop.git"))
        assertEquals(RemoteRepo("gitlab.example.com", "g/sub/proj"), Repositories.parseRemote("ssh://git@gitlab.example.com:2222/g/sub/proj.git"))
        assertNull(Repositories.parseRemote("/home/me/repo"))
        assertNull(Repositories.parseRemote("https://github.com/acme"))
        assertNull(Repositories.parseRemote("https://github.com/acme/../x"))
    }

    @Test
    fun readsOriginFromGitConfig(@TempDir dir: Path) {
        Files.createDirectories(dir.resolve(".git"))
        Files.writeString(dir.resolve(".git/config"), "[core]\n\tbare = false\n[remote \"upstream\"]\n\turl = https://github.com/other/x.git\n[remote \"origin\"]\n\turl = git@github.com:acme/shop.git\n")
        assertEquals("git@github.com:acme/shop.git", Repositories.originOf(dir))
    }

    @Test
    fun matchesAConnectedRepository() {
        val src = Source("s", "github_platform_app", "acme", "", true, "read")
        assertEquals(src to "acme/shop", Repositories.match(RemoteRepo("github.com", "Acme/Shop"), listOf(src)) { listOf("acme/shop") })
        assertNull(Repositories.match(RemoteRepo("gitlab.com", "acme/shop"), listOf(src)) { listOf("acme/shop") })
        assertNull(Repositories.match(RemoteRepo("github.com", "acme/shop"), listOf(src.copy(sandboxGit = "off"))) { listOf("acme/shop") })
    }
}
