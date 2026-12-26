// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide.ui

import dev.sandscale.ide.FileEntry
import dev.sandscale.ide.PortExposure
import dev.sandscale.ide.PreviewLink
import dev.sandscale.ide.RunInfo
import dev.sandscale.ide.Sandbox
import dev.sandscale.ide.SandscaleApi
import java.awt.BorderLayout
import java.awt.Font
import java.time.Instant
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField

/** The selected sandbox: its runs and their output, its files, its ports and preview links. */
class SandboxDetails(
    private val host: UiHost,
    private val api: SandscaleApi,
    private val sandbox: Sandbox,
    private val now: () -> Instant,
) : JTabbedPane() {
    val runs: ResourceTab<RunInfo>
    val files: ResourceTab<FileEntry>
    val ports: ResourceTab<PortExposure>
    val previews: ResourceTab<PreviewLink>
    private val output = JTextArea().also {
        it.isEditable = false
        it.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        it.text = "Select a run to read its output."
    }
    private val path = JTextField("/workspace")

    init {
        runs = ResourceTab(
            host, "runs",
            listOf(
                Column("Command", 260) { it.command.joinToString(" ") },
                Column("Status", 80) { it.status },
                Column("Exit", 40) { it.exitCode?.toString() ?: "" },
                Column("Started", 80) { relative(it.startedAt, now()) },
            ),
            { it.id },
            { api.runs(sandbox.id) },
            listOf(RowAction("Output", "Read this run's output") { r -> showOutput(r) }),
            details = null,
            emptyText = "No commands have run in this sandbox yet.",
        )
        runs.table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) runs.selected()?.let(::showOutput) }
        val logs = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, runs, JScrollPane(output)).also { it.resizeWeight = 0.5; it.border = null }
        addTab("Logs", logs)

        files = ResourceTab(
            host, "files",
            listOf(
                Column("Name", 260) { if (it.isDir) it.name + "/" else it.name },
                Column("Size", 80) { if (it.isDir) "" else size(it.size) },
            ),
            { it.path },
            { api.listFiles(sandbox.id, path.text.ifBlank { "/workspace" }) },
            listOf(
                RowAction("Open folder", "List this folder", { it.isDir }) { f -> path.text = f.path; filesReload() },
            ),
            globalActions = listOf("Up" to { path.text = parent(path.text); filesReload() }),
            emptyText = "This folder is empty.",
        )
        val filesPanel = JPanel(BorderLayout()).also {
            it.add(path, BorderLayout.NORTH)
            it.add(files, BorderLayout.CENTER)
        }
        path.addActionListener { filesReload() }
        addTab("Files", filesPanel)

        ports = ResourceTab(
            host, "ports",
            listOf(
                Column("Port", 60) { it.port.toString() },
                Column("Status", 80) { it.status },
                Column("Closes", 80) { relative(it.expiresAt, now()) },
            ),
            { it.port.toString() },
            { api.ports(sandbox.id) },
            listOf(
                RowAction("Preview link", "Create a team preview link for this port") { p -> createPreview(p.port) },
            ),
            globalActions = listOf("Expose port..." to ::exposePort),
            emptyText = "No port is exposed. Expose one to reach a server in the sandbox.",
        )
        previews = ResourceTab(
            host, "preview links",
            listOf(
                Column("Port", 50) { it.port.toString() },
                Column("Link", 260) { it.url },
                Column("Who", 60) { it.visibility },
                Column("Expires", 70) { relative(it.expiresAt, now()) },
            ),
            { it.id },
            { api.previewLinks(sandbox.id) },
            listOf(
                RowAction("Open", "Open the preview in the browser", { it.url.startsWith("https://") }) { l -> host.openUrl(l.url) },
                RowAction("Copy", "Copy the link") { l -> host.copy(l.url) },
            ),
            emptyText = "No preview links.",
        )
        addTab("Ports", JSplitPane(JSplitPane.VERTICAL_SPLIT, ports, previews).also { it.resizeWeight = 0.5; it.border = null })
    }

    fun loadAll() {
        runs.reload()
        files.reload()
        ports.reload()
        previews.reload()
    }

    private fun filesReload() = files.reload()

    private fun showOutput(r: RunInfo) {
        host.background("Reading output", { api.runOutput(r.id) }) { res ->
            res.onSuccess { o ->
                output.text = when {
                    !o.outputAvailable && o.finished -> "No output is kept for this run (${o.reason ?: "not kept"})."
                    !o.finished -> "The run is still going. Its output appears when it ends."
                    else -> o.stdout + (if (o.stderr.isNotEmpty()) "\n[stderr]\n" + o.stderr else "") + "\n[exit code ${o.exitCode}]"
                }
                output.caretPosition = 0
            }.onFailure { output.text = it.userMessage() }
        }
    }

    private fun exposePort() {
        val text = host.ask("Expose a port", "Port of a server in the sandbox (1 to 65535):", "3000") ?: return
        val port = text.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: run { host.notify("Not a port: $text", error = true); return }
        host.background("Exposing port $port", { api.exposePort(sandbox.id, port) }) { res ->
            res.onSuccess { ports.reload() }.onFailure { host.notify(it.userMessage(), error = true) }
        }
    }

    private fun createPreview(port: Int) {
        host.background("Creating a preview link", { api.createPreviewLink(sandbox.id, port) }) { res ->
            res.onSuccess { l ->
                previews.reload()
                host.copy(l.url)
                host.notify("Preview link for port $port copied")
            }.onFailure { host.notify(it.userMessage(), error = true) }
        }
    }

    companion object {
        fun parent(p: String): String = p.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

        fun size(b: Long?): String = when {
            b == null -> ""
            b < 1024 -> "$b B"
            b < 1024 * 1024 -> "${b / 1024} KiB"
            else -> "%.1f MiB".format(b / 1048576.0)
        }
    }
}

