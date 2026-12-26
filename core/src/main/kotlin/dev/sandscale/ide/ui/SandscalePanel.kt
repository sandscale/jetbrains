// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide.ui

import dev.sandscale.ide.DeviceAuthorization
import dev.sandscale.ide.Gateway
import dev.sandscale.ide.GatewayDecision
import dev.sandscale.ide.Lease
import dev.sandscale.ide.McpConfig
import dev.sandscale.ide.Sandbox
import dev.sandscale.ide.SandscaleSession
import dev.sandscale.ide.SignInCancelled
import dev.sandscale.ide.Workspace
import dev.sandscale.ide.Workstation
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.time.Instant
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.SwingConstants

/**
 * The Sandscale tool window: sign-in when signed out, else the account line and four lists
 * (sandboxes, workspaces, workstations, build hosts) with their actions. Every action is a call the
 * server decides; a refusal is shown in its words and nothing is assumed allowed.
 */
class SandscalePanel(
    private val session: SandscaleSession,
    private val host: UiHost,
    private val now: () -> Instant = Instant::now,
    private val openUrl: (String) -> Unit = host::openUrl,
    /** Runs on the UI thread; sign-in changes arrive from background threads. */
    private val onUi: (() -> Unit) -> Unit = { javax.swing.SwingUtilities.invokeLater(it) },
    /** The IDE's own "Connect AI assistant" dialog, when it has one. */
    private val connectAi: (() -> Unit)? = null,
) : JPanel(CardLayout()) {
    private val authListener: (Boolean) -> Unit = { onUi { refreshState() } }
    private val cards = layout as CardLayout
    private val account = JLabel().also { it.font = it.font.deriveFont(Font.BOLD) }
    private val usage = JLabel()
    private val signInStatus = JLabel(" ", SwingConstants.CENTER)
    private val codeLabel = JLabel(" ", SwingConstants.CENTER).also { it.font = it.font.deriveFont(Font.BOLD, 22f) }
    private val browserButton = JButton("Sign in with the browser")
    private val codeButton = JButton("Use a sign-in code instead")
    private val cancelButton = JButton("Cancel").also { it.isVisible = false }
    @Volatile private var cancelSignIn = false
    // Scrolling tabs: at a narrow width the IDE's own tab arrows appear instead of cut-off titles.
    val tabs = JTabbedPane().also { it.tabLayoutPolicy = JTabbedPane.SCROLL_TAB_LAYOUT }

    val sandboxes: ResourceTab<Sandbox>
    val workspaces: ResourceTab<Workspace>
    val workstations: ResourceTab<Workstation>
    val leases: ResourceTab<Lease>
    var sandboxDetails: SandboxDetails? = null
        private set

    init {
        add(signedOutView(), SIGNED_OUT)
        sandboxes = ResourceTab(
            host, "sandboxes",
            listOf(
                Column("Name", 140) { it.name.ifBlank { it.id.take(8) } },
                Column("Status", 80) { it.status },
                Column("Template", 110) { it.template },
                Column("Size", 90) { size(it.cpuCount, it.memoryMb) },
                Column("Started", 70) { relative(it.createdAt, now()) },
            ),
            { it.id },
            { session.api.sandboxes() },
            listOf(
                RowAction("Pause", "Pause the sandbox; its memory and disk are kept", { it.canPause }) { s -> act("Pausing", s.id) { session.api.pauseSandbox(s.id) } },
                RowAction("Resume", "Resume the paused sandbox", { it.canResume }) { s -> act("Resuming", s.id) { session.api.resumeSandbox(s.id) } },
                RowAction("Fork...", "Fork the running sandbox into copies", { it.status == "running" }) { s -> fork(s) },
                RowAction("Snapshot", "Snapshot /workspace", { it.status == "running" }) { s -> snapshot(s) },
                RowAction("Stop", "Stop the sandbox", { it.status in LIVE }) { s -> stop(s) },
            ),
            globalActions = listOf("New..." to ::newSandbox),
            details = { s -> SandboxDetails(host, session.api, s, now).also { sandboxDetails = it; it.loadAll() } },
            emptyText = "No sandboxes. Start one with New, or run a configuration in Sandscale.",
        )
        workspaces = ResourceTab(
            host, "workspaces",
            listOf(
                Column("Name", 160) { it.name },
                Column("Status", 90) { it.status },
                Column("Health", 80) { it.health ?: "" },
                Column("Last used", 80) { relative(it.lastUsedAt, now()) },
            ),
            { it.id },
            { session.api.workspaces() },
            listOf(
                RowAction("Start", "Start the workspace", { it.status in setOf("stopped", "failed") }) { w -> act("Starting", w.name) { session.api.startWorkspace(w.id) } },
                RowAction("Stop", "Stop the workspace; its disk is kept", { it.status in setOf("running", "starting") }) { w -> act("Stopping", w.name) { session.api.stopWorkspace(w.id) } },
                RowAction("Open in Gateway", "Open the workspace in JetBrains Gateway over SSH", { it.status == "running" }) { w -> openInGateway(w) },
            ),
            emptyText = "No workspaces. Create one in the Sandscale console.",
        )
        workstations = ResourceTab(
            host, "workstations",
            listOf(
                Column("Name", 160) { it.name },
                Column("State", 90) { it.state },
                Column("Size", 90) { size(it.cpuCount, it.memoryMb) },
                Column("Sleeps", 80) { relative(it.sleepsAt, now()) },
            ),
            { it.id },
            { session.api.workstations() },
            listOf(
                RowAction("Wake", "Wake the workstation", { it.state in setOf("sleeping", "stopped") }) { w -> act("Waking", w.name) { session.api.wakeWorkstation(w.id) } },
                RowAction("Sleep", "Put it to sleep; memory and disk are kept", { it.state == "running" }) { w -> act("Putting to sleep", w.name) { session.api.sleepWorkstation(w.id) } },
                RowAction("Stop", "Stop the workstation; its disk is kept", { it.state == "running" || it.state == "sleeping" }) { w -> act("Stopping", w.name) { session.api.stopWorkstation(w.id) } },
                RowAction("Open desktop", "Open its desktop in the console") { w -> openUrl("${session.settings.endpoints.consoleUrl.trimEnd('/')}/workstations/${w.id}") },
            ),
            emptyText = "No workstations. Create one in the Sandscale console.",
        )
        leases = ResourceTab(
            host, "build host leases",
            listOf(
                Column("Lease", 90) { it.id.take(8) },
                Column("State", 100) { it.state },
                Column("Size", 80) { it.size ?: "" },
                Column("Purpose", 140) { it.purpose ?: "" },
                Column("Ends", 70) { relative(it.expiresAt, now()) },
            ),
            { it.id },
            { session.api.leases() },
            listOf(
                RowAction("Renew 1 h", "Extend the lease by an hour", { it.state == "active" }) { l -> act("Renewing", l.id.take(8)) { session.api.renewLease(l.id, 3600) } },
                RowAction("Release", "End the lease; its host is wiped", { it.state in setOf("active", "pending", "pending_approval") }) { l -> release(l) },
            ),
            emptyText = "No build host leases. Take one with the CLI or the console.",
        )
        tabs.addTab("Sandboxes", sandboxes)
        tabs.addTab("Workspaces", workspaces)
        tabs.addTab("Workstations", workstations)
        tabs.addTab("Build hosts", leases)

        val header = JPanel(BorderLayout())
        header.border = BorderFactory.createEmptyBorder(4, 8, 4, 4)
        // The usage line gets the width that is left and is cut with an ellipsis; the tooltip has all of it.
        val left = JPanel(BorderLayout(8, 0))
        left.add(account, BorderLayout.WEST)
        left.add(usage, BorderLayout.CENTER)
        header.add(left, BorderLayout.CENTER)
        // The buttons sit on their own row, so the account and usage line keeps the whole width.
        val right = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
        right.add(JButton("Connect AI assistant").also { it.addActionListener { connectAi?.invoke() ?: showMcp() } })
        right.add(JButton("Sign out").also { it.addActionListener { signOut() } })
        header.add(right, BorderLayout.SOUTH)
        val main = JPanel(BorderLayout())
        main.add(header, BorderLayout.NORTH)
        main.add(tabs, BorderLayout.CENTER)
        add(main, SIGNED_IN)

        session.auth.addListener(authListener)
        refreshState()
    }

    /** Stops following sign-in changes (the tool window was closed). */
    fun dispose() = session.auth.removeListener(authListener)

    fun refreshState() {
        if (!session.auth.signedIn) {
            cards.show(this, SIGNED_OUT)
            return
        }
        cards.show(this, SIGNED_IN)
        account.text = session.settings.orgName ?: "Sandscale"
        account.toolTipText = account.text
        usage.text = ""
        usage.toolTipText = null
        host.background("Reading usage", { session.api.usage() }) { r -> r.onSuccess { usage.text = it.summary(); usage.toolTipText = it.summary() } }
        reloadAll()
    }

    fun reloadAll() {
        sandboxes.reload()
        workspaces.reload()
        workstations.reload()
        leases.reload()
    }

    private fun signedOutView(): JPanel {
        val p = JPanel(GridBagLayout())
        val c = GridBagConstraints().apply { gridx = 0; insets = Insets(6, 12, 6, 12); fill = GridBagConstraints.HORIZONTAL }
        p.add(JLabel("<html><div style='text-align:center'><b>Sandscale</b><br>Isolated sandboxes, workspaces and build hosts for you and your AI agents.</div></html>", SwingConstants.CENTER), c)
        p.add(browserButton, c)
        p.add(codeButton, c)
        p.add(codeLabel, c)
        p.add(signInStatus, c)
        p.add(cancelButton, c)
        browserButton.addActionListener { signInWithBrowser() }
        codeButton.addActionListener { signInWithCode() }
        cancelButton.addActionListener { cancelSignIn = true }
        return p
    }

    private fun signingIn(active: Boolean) {
        browserButton.isEnabled = !active
        codeButton.isEnabled = !active
        cancelButton.isVisible = active
        if (!active) codeLabel.text = " "
    }

    fun signInWithBrowser() {
        cancelSignIn = false
        signingIn(true)
        signInStatus.text = "Finish signing in in your browser."
        host.background("Signing in to Sandscale", {
            session.completeSignIn(session.oauth.signInWithBrowser(openUrl, cancelled = { cancelSignIn }))
        }) { r -> signInDone(r) }
    }

    fun signInWithCode() {
        cancelSignIn = false
        signingIn(true)
        signInStatus.text = "Asking Sandscale for a code..."
        host.background("Starting sign-in", { session.oauth.startDevice() }) { r ->
            r.onSuccess { showDeviceCode(it) }.onFailure { signInDone(Result.failure(it)) }
        }
    }

    /** Shows the code and the page, opens the page, and waits for the approval. */
    fun showDeviceCode(d: DeviceAuthorization) {
        codeLabel.text = d.userCode
        signInStatus.text = "<html><div style='text-align:center'>Enter this code at ${esc(d.verificationUri)}<br>and approve the sign-in.</div></html>"
        openUrl(d.verificationUriComplete ?: d.verificationUri)
        host.background("Waiting for approval", { session.completeSignIn(session.oauth.pollDevice(d) { cancelSignIn }) }) { r -> signInDone(r) }
    }

    private fun signInDone(r: Result<Unit>) {
        signingIn(false)
        r.onSuccess { signInStatus.text = " " }.onFailure { e ->
            signInStatus.text = if (e is SignInCancelled) " " else "<html><div style='text-align:center'>${esc(e.userMessage())}</div></html>"
        }
        refreshState()
    }

    private fun signOut() {
        if (!host.confirm("Sign out of Sandscale", "Sign out of Sandscale in this IDE? Your sandboxes keep running.", "Sign out")) return
        host.background("Signing out", { session.signOut() }) { refreshState() }
    }

    private fun act(verb: String, what: String, call: () -> Unit) {
        host.background("$verb $what", call) { r ->
            r.onFailure { host.notify(it.userMessage(), error = true) }
            reloadAll()
        }
    }

    private fun newSandbox() {
        val template = host.ask("New sandbox", "Template (builtin:base, builtin:python, builtin:node, builtin:go, or your template's ID):", "builtin:base") ?: return
        host.background("Starting a sandbox", { session.api.createSandbox(template.trim(), null, null) }) { r ->
            r.onSuccess { host.notify("Sandbox ${it.id.take(8)} is ${it.status}") }.onFailure { host.notify(it.userMessage(), error = true) }
            sandboxes.reload()
        }
    }

    private fun stop(s: Sandbox) {
        if (!host.confirm("Stop sandbox", "Stop ${s.name.ifBlank { s.id }}? Files not in a snapshot or volume are gone.", "Stop")) return
        act("Stopping", s.id.take(8)) { session.api.stopSandbox(s.id) }
    }

    private fun fork(s: Sandbox) {
        val n = host.ask("Fork sandbox", "How many copies? Each is a sandbox of its own with a copy of this one's memory and disk.", "1")?.trim()?.toIntOrNull() ?: return
        host.background("Forking", { session.api.fork(s.id, n) }) { r ->
            r.onSuccess { f -> host.notify("Forked into ${f.started} of ${f.requested}" + if (f.notices.isEmpty()) "" else ". " + f.notices.joinToString(" ")) }
                .onFailure { host.notify(it.userMessage(), error = true) }
            sandboxes.reload()
        }
    }

    private fun snapshot(s: Sandbox) {
        val label = host.ask("Snapshot", "Label (optional):", "") ?: return
        host.background("Snapshotting", { session.api.snapshot(s.id, label) }) { r ->
            r.onSuccess { host.notify("Snapshot ${it.id.take(8)} is ${it.status}") }.onFailure { host.notify(it.userMessage(), error = true) }
        }
    }

    private fun release(l: Lease) {
        if (!host.confirm("Release lease", "Release lease ${l.id.take(8)}? Its host is wiped.", "Release")) return
        act("Releasing", l.id.take(8)) { session.api.releaseLease(l.id) }
    }

    fun openInGateway(w: Workspace) {
        host.background("Reading how to connect", { session.api.connect(w.id) }) { r ->
            r.onSuccess { info ->
                when (val d = Gateway.decide(info)) {
                    is GatewayDecision.Open -> {
                        if (d.setupCommand != null) host.showText("Open ${w.name} in JetBrains Gateway", "${d.setupNote}\n\n    ${d.setupCommand}\n\nThen Gateway opens ${info.folder ?: "the workspace"} on ${info.sshHost}.")
                        openUrl(d.url)
                    }
                    is GatewayDecision.Explain -> host.showText("Open ${w.name} in JetBrains Gateway", d.message + (d.command?.let { "\n\n    $it" } ?: ""))
                }
            }.onFailure { host.notify(it.userMessage(), error = true) }
        }
    }

    fun showMcp() {
        val e = session.settings.endpoints
        host.showText(
            "Connect your AI assistant to Sandscale",
            McpConfig.STEPS + "\n\nRemote server (sign in in the browser):\n\n" + McpConfig.remote(e) +
                "\n\nIf your assistant only runs local servers, use the Sandscale CLI instead:\n\n" + McpConfig.local(),
        )
    }

    companion object {
        const val SIGNED_OUT = "signedOut"
        const val SIGNED_IN = "signedIn"
        val LIVE = setOf("pending", "starting", "running", "paused")

        fun size(cpu: Int?, memMb: Int?): String = listOfNotNull(cpu?.let { "$it vCPU" }, memMb?.let { "${it / 1024.0} GB".replace(".0 GB", " GB") }).joinToString(", ")
    }
}
