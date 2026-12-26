// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide.ui

import dev.sandscale.ide.Endpoints
import dev.sandscale.ide.RunSpec
import dev.sandscale.ide.SourceMode
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField

/** Text the person asked for (how to open Gateway, the MCP configuration), selectable for copying. */
class TextDialogContent(text: String) : JPanel(BorderLayout()) {
    val area = JTextArea(text).also {
        it.isEditable = false
        it.lineWrap = true
        it.wrapStyleWord = true
        it.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        it.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
    }

    init {
        add(JScrollPane(area), BorderLayout.CENTER)
        preferredSize = Dimension(620, 380)
    }
}

private fun grid(rows: List<Pair<String, JComponent>>, note: String? = null): JPanel {
    val p = JPanel(GridBagLayout())
    val c = GridBagConstraints().apply { insets = Insets(4, 6, 4, 6); anchor = GridBagConstraints.WEST }
    rows.forEachIndexed { i, (label, field) ->
        c.gridy = i
        c.gridx = 0; c.weightx = 0.0; c.fill = GridBagConstraints.NONE
        p.add(JLabel(label), c)
        c.gridx = 1; c.weightx = 1.0; c.fill = GridBagConstraints.HORIZONTAL
        p.add(field, c)
    }
    if (note != null) {
        c.gridy = rows.size; c.gridx = 0; c.gridwidth = 2
        p.add(JLabel("<html><div style='width:420px;color:gray'>${esc(note)}</div></html>"), c)
        c.gridwidth = 1
    }
    c.gridy = rows.size + 1; c.weighty = 1.0
    p.add(JPanel(), c)
    return p
}

/** The editor of a "Run in Sandscale" configuration. */
class RunConfigForm : JPanel(BorderLayout()) {
    val command = JTextField()
    val template = JComboBox(arrayOf("builtin:base", "builtin:go", "builtin:node", "builtin:python", "builtin:java", "builtin:rust", "builtin:docker")).also { it.isEditable = true }
    val source = JComboBox(SourceMode.entries.toTypedArray()).also {
        it.renderer = javax.swing.DefaultListCellRenderer().let { r ->
            javax.swing.ListCellRenderer<SourceMode> { list, value, index, sel, focus -> r.getListCellRendererComponent(list, value?.label, index, sel, focus) }
        }
    }
    val repository = JTextField()
    val timeout = JTextField("600")
    val sandboxId = JTextField()
    val keep = JCheckBox("Keep the sandbox running after the run")
    val env = JTextArea(3, 30)
    val excludes = JTextField()

    init {
        add(
            grid(
                listOf(
                    "Command:" to command,
                    "Template:" to template,
                    "Files:" to source,
                    "Repository:" to repository,
                    "Timeout (seconds):" to timeout,
                    "Existing sandbox ID:" to sandboxId,
                    "" to keep,
                    "Environment (NAME=value per line):" to JScrollPane(env).also { it.preferredSize = Dimension(300, 64); it.minimumSize = Dimension(120, 64) },
                    "Also leave out (globs, comma separated):" to excludes,
                ),
                "The command runs with sh -lc in /workspace (or the cloned repository). Repository is owner/name; empty uses the project's origin remote. " +
                    ".env files, private keys and dependency or build folders are never uploaded. Do not put secrets in Environment: use Sandscale Vault.",
            ),
            BorderLayout.CENTER,
        )
    }

    fun reset(s: RunSpec) {
        command.text = s.command
        template.selectedItem = s.template
        source.selectedItem = s.source
        repository.text = s.repository
        timeout.text = s.timeoutSeconds.toString()
        sandboxId.text = s.sandboxId
        keep.isSelected = s.keepSandbox
        env.text = s.env.entries.joinToString("\n") { "${it.key}=${it.value}" }
        excludes.text = s.excludes.joinToString(", ")
    }

    fun spec(): RunSpec = RunSpec(
        command = command.text.trim(),
        template = (template.selectedItem as? String)?.trim().orEmpty().ifEmpty { "builtin:base" },
        source = source.selectedItem as? SourceMode ?: SourceMode.AUTO,
        repository = repository.text.trim(),
        timeoutSeconds = timeout.text.trim().toLongOrNull() ?: 600,
        sandboxId = sandboxId.text.trim(),
        keepSandbox = keep.isSelected,
        env = env.text.lines().map { it.trim() }.filter { it.isNotEmpty() && it.contains('=') }.associate { it.substringBefore('=') to it.substringAfter('=') },
        excludes = excludes.text.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    )
}

/** Settings > Tools > Sandscale: where the plugin connects (production by default, or a test account). */
class SettingsForm : JPanel(BorderLayout()) {
    val apiUrl = JTextField()
    val issuer = JTextField()
    val mcpUrl = JTextField()
    val consoleUrl = JTextField()
    val region = JComboBox(arrayOf("", "us", "eu")).also { it.isEditable = true }

    init {
        add(
            grid(
                listOf(
                    "API URL:" to apiUrl,
                    "Sign-in issuer:" to issuer,
                    "MCP server URL:" to mcpUrl,
                    "Console URL:" to consoleUrl,
                    "Region (empty: the default, us):" to region,
                ),
                "Change these only for a test or self-hosted Sandscale. Signing in again is needed after a change. " +
                    "The plugin keeps your session in the IDE's password storage only.",
            ),
            BorderLayout.CENTER,
        )
    }

    fun reset(e: Endpoints, r: String?) {
        apiUrl.text = e.apiUrl
        issuer.text = e.issuer
        mcpUrl.text = e.mcpUrl
        consoleUrl.text = e.consoleUrl
        region.selectedItem = r.orEmpty()
    }

    /** Throws IllegalArgumentException with the reason when a URL is not acceptable. */
    fun endpoints(): Endpoints = Endpoints(apiUrl.text.trim(), issuer.text.trim(), mcpUrl.text.trim(), consoleUrl.text.trim())

    fun region(): String? = (region.selectedItem as? String)?.trim()?.ifEmpty { null }
}
