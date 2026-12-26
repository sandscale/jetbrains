// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

// The resources the tool window shows. Each keeps the server's whole answer in `raw`; the plugin
// reads only what it displays and never decides from it what the person may do.

data class Organization(val id: String, val name: String, val slug: String, val homeRegion: String?, val current: Boolean)

data class Usage(val plan: String?, val vcpuSecondsUsed: Long?, val vcpuSecondsLeft: Long?, val runningBoxes: Long?) {
    /** "Pro, 81.5 vCPU-hours left, 2 running" */
    fun summary(): String = listOfNotNull(
        plan?.replaceFirstChar { it.uppercase() },
        vcpuSecondsLeft?.let { "%.1f vCPU-hours left".format(it / 3600.0) },
        runningBoxes?.let { "$it running" },
    ).joinToString(", ")
}

data class Sandbox(
    val id: String, val name: String, val status: String, val template: String,
    val cpuCount: Int?, val memoryMb: Int?, val createdAt: Instant?, val canPause: Boolean, val canResume: Boolean,
    val suspendReason: String?, val endSummary: String?, val raw: J,
)

data class Workspace(val id: String, val name: String, val status: String, val health: String?, val templateId: String?, val lastUsedAt: Instant?, val raw: J)

data class Workstation(val id: String, val name: String, val state: String, val cpuCount: Int?, val memoryMb: Int?, val sleepsAt: Instant?, val raw: J)

data class Lease(val id: String, val poolId: String, val state: String, val size: String?, val purpose: String?, val expiresAt: Instant?, val workspaceId: String?, val raw: J)

data class RunInfo(val id: String, val status: String, val command: List<String>, val exitCode: Int?, val startedAt: Instant?)

data class RunOutput(val status: String, val exitCode: Int?, val finished: Boolean, val outputAvailable: Boolean, val stdout: String, val stderr: String, val reason: String?)

data class FileEntry(val name: String, val path: String, val isDir: Boolean, val size: Long?)

data class PortExposure(val port: Int, val status: String, val expiresAt: Instant?)

data class PreviewLink(val id: String, val port: Int, val url: String, val visibility: String, val status: String, val expiresAt: Instant?)

data class Snapshot(val id: String, val status: String, val label: String, val sizeBytes: Long)

data class Fork(val id: String, val status: String, val requested: Int, val started: Int, val children: List<String>, val notices: List<String>)

data class ConnectLink(val ide: String, val kind: String, val url: String, val requires: List<String>)

data class ConnectInfo(
    val sshHost: String, val sshReady: Boolean, val unavailableReason: String?, val sshNote: String?,
    val configSshNote: String?, val configSshCommand: String?, val sshCommand: String?, val folder: String?,
    val links: List<ConnectLink>,
)

data class Source(val id: String, val provider: String, val name: String, val host: String, val enabled: Boolean, val sandboxGit: String)

data class GitGrant(val grantId: String, val repository: String, val cloneUrl: String, val gitConfig: List<String>)

/** An exec answer: a run started without waiting (`runId`, 202), or a finished one. */
data class ExecStart(val runId: String, val finished: Boolean, val exitCode: Int?, val stdout: String, val stderr: String, val error: String?)

data class ExecEnd(val exitCode: Int?, val status: String?, val timedOut: Boolean, val oomKilled: Boolean)

fun instant(s: String?): Instant? = s?.takeIf { it.isNotEmpty() }?.let {
    try {
        OffsetDateTime.parse(it).toInstant()
    } catch (_: Exception) {
        null
    }
}

private fun enc(s: String): String = URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20")

/**
 * The Sandscale REST API, the routes the Sandscale tool catalogue lists (the tool name of each
 * is beside it). Hand-written: only what the tool window, the run configuration and Gateway need.
 */
class SandscaleApi(private val t: Transport, private val orgId: () -> String?) {
    private fun org(): String = orgId()?.takeIf { it.isNotBlank() }
        ?: throw SandscaleApiException(0, "no_organization", "No Sandscale organization is selected. Sign in again.")

    // organizations_list
    fun organizations(): List<Organization> = t.get("/api/v1/account/organizations").list("organizations").map {
        Organization(it.str("id"), it.str("name"), it.str("slug"), it.strOrNull("home_region"), it.bool("current"))
    }

    // whoami
    fun whoami(): J = t.get("/api/v1/users/me")

    // sandscale_usage_get
    fun usage(): Usage {
        val j = t.get("/api/v1/sandscale/usage")
        return Usage(j.obj("limits")?.strOrNull("plan"), j.long("vcpu_seconds_used"), j.long("vcpu_seconds_left"), j.long("running_boxes"))
    }

    // sandbox_list
    fun sandboxes(limit: Int = 100): List<Sandbox> = t.get("/api/v1/sandbox/instances", mapOf("limit" to limit)).list("data").map(::toSandbox)

    // sandbox_get
    fun sandbox(id: String): Sandbox = toSandbox(t.get("/api/v1/sandbox/instances/${enc(id)}"))

    // sandbox_create
    fun createSandbox(template: String?, timeoutSeconds: Long?, name: String?, idempotencyKey: String? = null): Sandbox {
        val body = linkedMapOf<String, Any?>()
        template?.takeIf { it.isNotBlank() }?.let { body["template_id"] = it }
        timeoutSeconds?.let { body["ttl_seconds"] = it }
        name?.takeIf { it.isNotBlank() }?.let { body["name"] = it }
        body["labels"] = mapOf("client" to CLIENT_NAME)
        return toSandbox(t.post("/api/v1/sandbox/instances", body))
    }

    // sandbox_terminate
    fun stopSandbox(id: String) = t.delete("/api/v1/sandbox/instances/${enc(id)}")

    // sandbox_pause, sandbox_resume
    fun pauseSandbox(id: String) { t.post("/api/v1/sandbox/instances/${enc(id)}/pause") }
    fun resumeSandbox(id: String) { t.post("/api/v1/sandbox/instances/${enc(id)}/resume") }

    // sandbox_instances_fork
    fun fork(id: String, count: Int): Fork {
        val j = t.post("/api/v1/sandbox/instances/${enc(id)}/fork", mapOf("count" to count))
        return Fork(
            j.str("id"), j.str("status"), j.int("requested") ?: count, j.int("started") ?: 0,
            j.list("children").map { it.str("id") }, j.list("notices").map { it.str("message") },
        )
    }

    // sandbox_snapshot_create
    fun snapshot(id: String, label: String?): Snapshot {
        val j = t.post("/api/v1/sandbox/instances/${enc(id)}/snapshot", label?.takeIf { it.isNotBlank() }?.let { mapOf("label" to it) })
        return Snapshot(j.str("id"), j.str("status"), j.str("label"), j.long("size_bytes") ?: 0)
    }

    // sandbox_instances_snapshots_list
    fun snapshots(id: String): List<Snapshot> = t.get("/api/v1/sandbox/instances/${enc(id)}/snapshots").list("snapshots").map {
        Snapshot(it.str("id"), it.str("status"), it.str("label"), it.long("size_bytes") ?: 0)
    }

    // sandbox_runs_list
    fun runs(id: String): List<RunInfo> = t.get("/api/v1/sandbox/instances/${enc(id)}/runs").list("data").map {
        RunInfo(it.str("id"), it.str("status"), it.strings("command"), it.int("exit_code"), instant(it.strOrNull("started_at")))
    }

    // sandbox_run_output
    fun runOutput(runId: String): RunOutput {
        val j = t.get("/api/v1/sandbox/runs/${enc(runId)}/output")
        return RunOutput(j.str("status"), j.int("exit_code"), j.bool("finished"), j.bool("output_available"), j.str("stdout"), j.str("stderr"), j.strOrNull("reason"))
    }

    // sandbox_runs_delete
    fun cancelRun(runId: String) = t.delete("/api/v1/sandbox/runs/${enc(runId)}")

    // sandbox_run_get
    fun run(runId: String): J = t.get("/api/v1/sandbox/runs/${enc(runId)}")

    // sandbox_file_read (a directory answers its entries)
    fun listFiles(id: String, path: String): List<FileEntry> {
        val j = t.get("/api/v1/sandbox/instances/${enc(id)}/files", mapOf("path" to path))
        if (j.str("type") != "dir") throw SandscaleApiException(400, "not_a_directory", "$path is not a directory")
        val dir = if (path.endsWith("/")) path else "$path/"
        return j.list("entries").map { FileEntry(it.str("name"), dir + it.str("name"), it.str("type") == "dir", it.long("size_bytes")) }
    }

    // sandbox_instances_ports_list
    fun ports(id: String): List<PortExposure> = t.get("/api/v1/sandbox/instances/${enc(id)}/ports").list("ports").map {
        PortExposure(it.int("port") ?: 0, it.str("status"), instant(it.strOrNull("expires_at")))
    }

    // sandbox_port_expose
    fun exposePort(id: String, port: Int) { t.post("/api/v1/sandbox/instances/${enc(id)}/ports", mapOf("port" to port)) }

    // sandbox_instances_preview_links_list
    fun previewLinks(id: String): List<PreviewLink> = t.get("/api/v1/sandbox/instances/${enc(id)}/preview-links").list("preview_links").map(::toPreview)

    // sandbox_instances_ports_preview_links
    fun createPreviewLink(id: String, port: Int, visibility: String = "team"): PreviewLink =
        toPreview(t.post("/api/v1/sandbox/instances/${enc(id)}/ports/$port/preview-links", mapOf("visibility" to visibility)))

    // workspace_list
    fun workspaces(): List<Workspace> = t.get("/api/v1/orgs/${enc(org())}/workspaces", mapOf("limit" to 100)).list("workspaces").map {
        Workspace(it.str("id"), it.str("name"), it.str("status"), it.strOrNull("health"), it.strOrNull("template_id"), instant(it.strOrNull("last_used_at")), it)
    }

    // workspace_start, workspace_stop
    fun startWorkspace(id: String) { t.post("/api/v1/orgs/${enc(org())}/workspaces/${enc(id)}/start") }
    fun stopWorkspace(id: String) { t.post("/api/v1/orgs/${enc(org())}/workspaces/${enc(id)}/stop") }

    // workspaces_connect_get
    fun connect(workspaceId: String): ConnectInfo {
        val j = t.get("/api/v1/orgs/${enc(org())}/workspaces/${enc(workspaceId)}/connect")
        return ConnectInfo(
            j.str("ssh_host"), j.bool("ssh_ready"), j.strOrNull("ssh_unavailable_reason"), j.strOrNull("ssh_note"),
            j.strOrNull("config_ssh_note"), j.strOrNull("config_ssh_command"), j.strOrNull("ssh_command"), j.strOrNull("folder"),
            j.list("links").map { ConnectLink(it.str("ide"), it.str("kind"), it.str("url"), it.strings("requires")) },
        )
    }

    // workstation_list
    fun workstations(): List<Workstation> = t.get("/api/v1/workstations").list("workstations").map {
        Workstation(it.str("id"), it.str("name"), it.str("state"), it.int("cpu_count"), it.int("mem_mb"), instant(it.strOrNull("sleeps_at")), it)
    }

    // workstation_wake, workstation_sleep, workstation_stop
    fun wakeWorkstation(id: String) { t.post("/api/v1/workstations/${enc(id)}/wake") }
    fun sleepWorkstation(id: String) { t.post("/api/v1/workstations/${enc(id)}/sleep") }
    fun stopWorkstation(id: String) { t.post("/api/v1/workstations/${enc(id)}/stop") }

    // build_leases_list
    fun leases(): List<Lease> = t.get("/api/v1/orgs/${enc(org())}/build/leases").list("leases").map {
        val size = it.obj("size")?.let { s -> s.strOrNull("name") ?: "${s.str("cpu_cores")} vCPU" }
        Lease(it.str("id"), it.str("pool_id"), it.str("state"), size, it.strOrNull("purpose"), instant(it.strOrNull("expires_at")), it.strOrNull("workspace_id"), it)
    }

    // build_lease_release, build_lease_renew
    fun releaseLease(id: String) { t.post("/api/v1/orgs/${enc(org())}/build/leases/${enc(id)}/release") }
    fun renewLease(id: String, seconds: Long) { t.post("/api/v1/orgs/${enc(org())}/build/leases/${enc(id)}/renew", mapOf("ttl_seconds" to seconds)) }

    // sandbox_sources_list, sandbox_sources_repositories_list
    fun sources(): List<Source> = t.get("/api/v1/sandbox/sources").list("sources").map {
        Source(it.str("id"), it.str("provider"), it.str("name"), it.str("host"), it.bool("enabled"), it.strOrNull("sandbox_git") ?: "off")
    }
    fun sourceRepositories(sourceId: String): List<String> =
        t.get("/api/v1/sandbox/sources/${enc(sourceId)}/repositories").list("repositories").map { it.str("repository") }.filter { it.isNotEmpty() }

    // sandbox_instances_git_repositories_create
    fun grantRepository(id: String, repository: String, connectionId: String?): GitGrant {
        val body = linkedMapOf<String, Any?>("repository" to repository)
        connectionId?.let { body["connection_id"] = it }
        val j = t.post("/api/v1/sandbox/instances/${enc(id)}/git/repositories", body)
        return GitGrant(j.str("grant_id"), j.str("repository"), j.str("clone_url"), j.strings("git_config"))
    }

    // sandbox_instances_project: a gzip tar unpacked below `dir`
    fun uploadProject(id: String, archive: ByteArray, dir: String = "/workspace"): J =
        J.parse(t.send("POST", "/api/v1/sandbox/instances/${enc(id)}/project", mapOf("dir" to dir), archive, "application/gzip", Duration.ofMinutes(10)).body)

    // sandbox_exec
    fun exec(id: String, command: List<String>, workdir: String?, timeoutSeconds: Long, env: Map<String, String> = emptyMap(), wait: Boolean = false): ExecStart {
        val body = linkedMapOf<String, Any?>("command" to command, "timeout_sec" to timeoutSeconds)
        if (env.isNotEmpty()) body["env"] = env
        workdir?.let { body["workdir"] = it }
        if (!wait) body["wait"] = false
        val j = t.post("/api/v1/sandbox/instances/${enc(id)}/exec", body, timeout = Duration.ofSeconds(timeoutSeconds + 30))
        val finished = j.raw.containsKey("exit_code")
        return ExecStart(j.strOrNull("run_id") ?: j.str("id"), finished, j.int("exit_code"), j.str("stdout"), j.str("stderr"), j.strOrNull("error"))
    }

    /**
     * Streams a run's output (sandbox_logs, Server-Sent Events `chunk`, `done`, `error`), resuming from
     * the last chunk after a dropped connection (three times at most), and answers the run's end.
     */
    fun streamRun(id: String, runId: String, cancelled: () -> Boolean, onOutput: (stderr: Boolean, text: String) -> Unit): ExecEnd? {
        var next: Long? = null
        var reconnects = 0
        while (!cancelled()) {
            var end: ExecEnd? = null
            var failure: Exception? = null
            try {
                t.events("/api/v1/sandbox/instances/${enc(id)}/logs", mapOf("run_id" to runId, "from_chunk" to next), cancelled) { event, data ->
                    val j = J.parse(data)
                    when (event) {
                        "chunk" -> {
                            j.long("chunk_index")?.let { next = it + 1 }
                            onOutput(j.str("stream") == "stderr", j.str("data"))
                            true
                        }
                        "done" -> {
                            end = ExecEnd(j.int("exit_code"), j.strOrNull("status"), j.bool("timed_out"), j.bool("oom_killed"))
                            false
                        }
                        "error" -> throw SandscaleApiException(503, j.strOrNull("code") ?: "stream_error", j.strOrNull("message") ?: "The output stream ended with an error")
                        else -> true
                    }
                }
            } catch (e: SandscaleApiException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
            if (end != null) return end
            if (cancelled()) return null
            if (++reconnects > 3) throw failure ?: SandscaleConnectionException("The output stream ended before the run did")
        }
        return null
    }

    private fun toSandbox(j: J): Sandbox {
        val s = j.obj("suspend")
        return Sandbox(
            j.str("id"), j.str("name"), j.str("status"), j.strOrNull("template") ?: j.str("template_id"),
            j.int("cpu_count"), j.int("mem_mb"), instant(j.strOrNull("created_at")),
            s?.bool("can_pause") == true, s?.bool("can_resume") == true, s?.strOrNull("reason"), j.strOrNull("end_summary"), j,
        )
    }

    private fun toPreview(it: J) = PreviewLink(it.str("id"), it.int("port") ?: 0, it.str("url"), it.str("visibility"), it.str("status"), instant(it.strOrNull("expires_at")))
}
