// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.jetbrains

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import dev.sandscale.ide.McpConfig
import dev.sandscale.ide.ui.SandscalePanel
import dev.sandscale.ide.ui.SettingsForm
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants

/** The Sandscale tool window. The session is read from the password storage off the UI thread first. */
class SandscaleToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val host = IdeUiHost(project)
        val holder = JPanel(BorderLayout())
        holder.add(JLabel("Loading...", SwingConstants.CENTER), BorderLayout.CENTER)
        val content = ContentFactory.getInstance().createContent(holder, "", false)
        toolWindow.contentManager.addContent(content)
        val session = SandscaleService.get().session
        host.background("Loading Sandscale", { session.auth.signedIn }) {
            if (project.isDisposed) return@background
            val panel = SandscalePanel(session, host, connectAi = { connectAiAssistant(project) })
            holder.removeAll()
            holder.add(panel, BorderLayout.CENTER)
            holder.revalidate()
            Disposer.register(content) { panel.dispose() }
        }
    }
}

/** Shows the MCP configuration with buttons to copy it and open the AI Assistant's MCP settings. */
fun connectAiAssistant(project: Project?) {
    val e = SandscaleService.get().session.settings.endpoints
    val host = IdeUiHost(project)
    val text = McpConfig.STEPS + "\n\nRemote server (sign in in the browser):\n\n" + McpConfig.remote(e) +
        "\n\nIf your assistant only runs local servers, use the Sandscale CLI instead:\n\n" + McpConfig.local()
    TextDialog(
        project, "Connect your AI assistant to Sandscale", text,
        listOf(
            "Copy remote configuration" to { host.copy(McpConfig.remote(e)) },
            "Copy CLI configuration" to { host.copy(McpConfig.local()) },
            // The AI Assistant's page; an IDE without it opens Settings at the top.
            "Open MCP settings" to { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Model Context Protocol (MCP)") },
        ),
    ).show()
}

class ConnectAiAssistantAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) = connectAiAssistant(e.project)
}

class ShowSandscaleAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ToolWindowManager.getInstance(project).getToolWindow("Sandscale")?.activate(null)
    }
}

class SignOutAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val host = IdeUiHost(e.project)
        if (!host.confirm("Sign out of Sandscale", "Sign out of Sandscale in this IDE? Your sandboxes keep running.", "Sign out")) return
        host.background("Signing out", { SandscaleService.get().session.signOut() }) {}
    }
}

/** Settings | Tools | Sandscale. A change of host signs out, so no token reaches a host it was not issued by. */
class SandscaleConfigurable : Configurable {
    private var form: SettingsForm? = null

    override fun getDisplayName() = "Sandscale"

    override fun createComponent(): JComponent = SettingsForm().also { form = it }

    private fun settings() = SandscaleService.get().session.settings

    override fun isModified(): Boolean {
        val f = form ?: return false
        val s = settings()
        val e = s.endpoints
        return f.apiUrl.text.trim() != e.apiUrl || f.issuer.text.trim() != e.issuer || f.mcpUrl.text.trim() != e.mcpUrl ||
            f.consoleUrl.text.trim() != e.consoleUrl || f.region() != s.region
    }

    override fun apply() {
        val f = form ?: return
        val next = try {
            f.endpoints()
        } catch (e: IllegalArgumentException) {
            throw ConfigurationException(e.message ?: "Not a valid URL")
        }
        val s = settings()
        val hostChanged = next.apiUrl != s.endpoints.apiUrl || next.issuer != s.endpoints.issuer
        if (hostChanged && SandscaleService.get().session.auth.signedIn) {
            val session = SandscaleService.get().session
            IdeUiHost(null).background("Signing out", { session.signOut() }) {}
        }
        s.endpoints = next
        s.region = f.region()
    }

    override fun reset() {
        form?.reset(settings().endpoints, settings().region)
    }

    override fun disposeUIResources() {
        form = null
    }
}
