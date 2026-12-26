// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import com.formdev.flatlaf.FlatDarculaLaf
import com.formdev.flatlaf.FlatIntelliJLaf
import dev.sandscale.ide.ui.RunConfigForm
import dev.sandscale.ide.ui.SandscalePanel
import dev.sandscale.ide.ui.SettingsForm
import dev.sandscale.ide.ui.TextDialogContent
import dev.sandscale.ide.ui.UiHost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import javax.imageio.ImageIO
import javax.swing.AbstractButton
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.UIManager

/**
 * Drives the tool window's Swing views against the fake server, checks what they show and which
 * actions they enable, and, with -PscreenshotsDir=..., draws every view in IntelliJ's Light and
 * Darcula looks (FlatLaf) into PNG files. The views are the plugin's own components; the IDE frame
 * around them is not drawn.
 */
class ViewsTest {
    class SyncHost : UiHost {
        val notices = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val shown = mutableListOf<Pair<String, String>>()
        var answer: String? = null
        override fun <T> background(title: String, work: () -> T, done: (Result<T>) -> Unit) = done(runCatching(work))
        override fun confirm(title: String, message: String, yes: String) = true
        override fun ask(title: String, message: String, initial: String) = answer ?: initial
        override fun openUrl(url: String) { opened += url }
        override fun copy(text: String) {}
        override fun notify(message: String, error: Boolean) { notices += message }
        override fun showText(title: String, text: String) { shown += title to text }
    }

    private val now = Instant.parse("2026-12-20T10:00:00Z")
    private val outDir: String? = System.getProperty("sandscale.screenshots")?.ifBlank { null }

    private fun buttons(c: Component): List<AbstractButton> =
        (if (c is AbstractButton) listOf(c) else emptyList()) + ((c as? Container)?.components?.flatMap(::buttons) ?: emptyList())

    private fun button(c: Component, label: String) = buttons(c).first { it.text == label }

    @Test
    fun signedOutShowsSignInAndTheCodeFlow() = FakeSandscale().use { fake ->
        val host = SyncHost()
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        fake.devicePolls = mutableListOf("ok")
        val panel = SandscalePanel(s, host, { now }, onUi = { it() })
        shoot("01-signed-out", panel)
        panel.signInWithCode()
        assertEquals(listOf("${fake.url}/device"), host.opened)
        assertTrue(s.auth.signedIn)
        assertEquals("Acme", s.settings.orgName)
    }

    @Test
    fun deviceCodeView() = FakeSandscale().use { fake ->
        val s = SandscaleSession(MemorySettings(fake.endpoints), MemoryTokenStore(), sleeper = {})
        // A host that never finishes the background wait, to draw the code while it is shown.
        val host = object : UiHost by SyncHost() {
            override fun <T> background(title: String, work: () -> T, done: (Result<T>) -> Unit) {
                if (title != "Waiting for approval") done(runCatching(work))
            }
        }
        val panel = SandscalePanel(s, host, { now }, openUrl = {}, onUi = { it() })
        panel.signInWithCode()
        shoot("02-sign-in-code", panel)
    }

    @Test
    fun listsAndActions() = FakeSandscale().use { fake ->
        val host = SyncHost()
        val panel = SandscalePanel(fake.session(), host, { now }, onUi = { it() })
        assertEquals(2, panel.sandboxes.items.size)
        panel.sandboxes.select(0)
        assertTrue(button(panel.sandboxes, "Pause").isEnabled)
        assertFalse(button(panel.sandboxes, "Resume").isEnabled)
        assertTrue(button(panel.sandboxes, "Fork...").isEnabled)
        shoot("03-sandboxes-logs", panel) { panel.sandboxDetails!!.runs.select(0) }
        shootComponent("03-sandboxes-narrow", panel, 360, 600)
        panel.sandboxDetails!!.selectedIndex = 1
        shoot("04-sandbox-files", panel)
        panel.sandboxDetails!!.selectedIndex = 2
        panel.sandboxDetails!!.ports.select(0)
        panel.sandboxDetails!!.previews.select(0)
        shoot("05-sandbox-ports-previews", panel)

        panel.sandboxes.select(1)
        assertFalse(button(panel.sandboxes, "Pause").isEnabled)
        assertTrue(button(panel.sandboxes, "Resume").isEnabled)
        button(panel.sandboxes, "Resume").doClick()
        assertTrue(fake.requests.any { it.path == "/api/v1/sandbox/instances/sb-2/resume" })

        panel.tabs.selectedIndex = 1
        panel.workspaces.select(0)
        shoot("06-workspaces", panel)
        button(panel.workspaces, "Open in Gateway").doClick()
        assertTrue(host.opened.last().startsWith("jetbrains-gateway://connect#"))
        assertTrue(host.shown.last().second.contains("sandscale workspace ssh-config shop-dev"))
        shootComponent("07-gateway-setup", TextDialogContent(host.shown.last().second))

        panel.tabs.selectedIndex = 2
        panel.workstations.select(1)
        assertTrue(button(panel.workstations, "Wake").isEnabled)
        assertFalse(button(panel.workstations, "Sleep").isEnabled)
        shoot("08-workstations", panel)

        panel.tabs.selectedIndex = 3
        panel.leases.select(0)
        shoot("09-build-hosts", panel)
        button(panel.leases, "Release").doClick()
        assertTrue(fake.requests.any { it.path.endsWith("/ls-7f2c9a10/release") })

        panel.showMcp()
        assertTrue(host.shown.last().second.contains("https://mcp.sandscale.dev/mcp") || host.shown.last().second.contains("${fake.url}/mcp"))
        shootComponent("10-connect-ai-assistant", TextDialogContent(host.shown.last().second))
    }

    @Test
    fun aRefusedListShowsTheServersMessage() = FakeSandscale().use { fake ->
        fake.refusal = 403 to "service_not_in_product_line"
        val panel = SandscalePanel(fake.session(), SyncHost(), { now }, onUi = { it() })
        val texts = labels(panel.sandboxes)
        assertTrue(texts.any { it.contains("Refused by the test server") && it.contains("req-9") }, texts.toString())
    }

    @Test
    fun runConfigurationAndSettingsForms(@TempDir dir: Path) = FakeSandscale().use { fake ->
        val form = RunConfigForm()
        val spec = RunSpec("go test ./...", "builtin:go", SourceMode.AUTO, "", 900, "", false, mapOf("GOFLAGS" to "-count=1"), listOf("testdata/big/**"))
        form.reset(spec)
        assertEquals(spec, form.spec())
        shootComponent("11-run-configuration", form, 640, 420)

        val shop = Files.createDirectories(dir.resolve("shop"))
        Files.writeString(shop.resolve("main_test.go"), "package main\n")
        val console = JTextArea().also { it.font = Font(Font.MONOSPACED, Font.PLAIN, 12) }
        val sink = object : RunConsole {
            override fun info(text: String) = console.append(text)
            override fun stdout(text: String) = console.append(text)
            override fun stderr(text: String) = console.append(text)
        }
        SandscaleRunner(fake.session().api).run(spec.copy(source = SourceMode.UPLOAD), shop, sink) { false }
        shootComponent("12-run-console", JPanel(BorderLayout()).also { it.add(console) }, 640, 300)

        val settings = SettingsForm()
        settings.reset(Endpoints(), null)
        assertEquals(Endpoints(), settings.endpoints())
        settings.apiUrl.text = "http://api.example.com"
        assertTrue(runCatching { settings.endpoints() }.isFailure, "plain http is refused")
        settings.reset(Endpoints(), null)
        shootComponent("13-settings", settings, 640, 300)
    }

    private fun labels(c: Component): List<String> =
        (if (c is JLabel) listOf(c.text.orEmpty()) else emptyList()) + ((c as? Container)?.components?.flatMap(::labels) ?: emptyList())

    private fun shoot(name: String, panel: JComponent, before: () -> Unit = {}) {
        before()
        shootComponent(name, panel, 900, 600)
    }

    private fun shootComponent(name: String, c: JComponent, w: Int = 640, h: Int = 380) {
        val dir = outDir ?: return
        for ((suffix, laf) in listOf("light" to FlatIntelliJLaf(), "dark" to FlatDarculaLaf())) {
            UIManager.setLookAndFeel(laf)
            javax.swing.SwingUtilities.updateComponentTreeUI(c)
            val frame = JPanel(BorderLayout())
            frame.border = BorderFactory.createLineBorder(if (suffix == "light") Color(0xD0D0D0) else Color(0x2B2D30))
            frame.add(c, BorderLayout.CENTER)
            frame.setSize(w, h)
            layout(frame)
            layout(frame)
            val img = BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.scale(2.0, 2.0)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            frame.paint(g)
            g.dispose()
            frame.remove(c)
            val file = Path.of(dir, "$name-$suffix.png")
            Files.createDirectories(file.parent)
            ImageIO.write(img, "png", file.toFile())
        }
    }

    private fun layout(c: Component) {
        c.doLayout()
        if (c is Container) c.components.forEach(::layout)
    }
}
