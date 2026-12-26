// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.nio.file.Path

/** How the project's files reach the box. */
enum class SourceMode(val label: String) {
    AUTO("Clone if the repository is connected, else upload"),
    UPLOAD("Upload the project folder"),
    CLONE("Clone from a connected repository"),
    NONE("Nothing (run in an empty box)"),
}

/** The settings of one "Run in Sandscale" configuration. */
data class RunSpec(
    val command: String,
    val template: String = "builtin:base",
    val source: SourceMode = SourceMode.AUTO,
    /** `owner/name` to clone; empty: the project's `origin` remote. */
    val repository: String = "",
    val timeoutSeconds: Long = 600,
    /** Run in this existing sandbox instead of starting one. */
    val sandboxId: String = "",
    /** Keep a started sandbox after the run (else it is stopped). */
    val keepSandbox: Boolean = false,
    val env: Map<String, String> = emptyMap(),
    val excludes: List<String> = emptyList(),
) {
    /** The configuration as attributes of the run configuration's XML (no secret belongs here). */
    fun toMap(): Map<String, String> = linkedMapOf(
        "command" to command, "template" to template, "source" to source.name, "repository" to repository,
        "timeout" to timeoutSeconds.toString(), "sandbox" to sandboxId, "keep" to keepSandbox.toString(),
        "env" to env.entries.joinToString("\n") { "${it.key}=${it.value}" }, "excludes" to excludes.joinToString(","),
    )

    fun validate(): String? = when {
        command.isBlank() -> "Enter a command to run"
        timeoutSeconds !in 1..86_400 -> "The timeout must be between 1 second and 24 hours"
        env.keys.any { !Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(it) } -> "Environment variable names must be letters, digits and underscores"
        else -> null
    }
}

fun runSpecFrom(m: Map<String, String?>): RunSpec = RunSpec(
    command = m["command"].orEmpty(),
    template = m["template"].orEmpty().ifEmpty { "builtin:base" },
    source = SourceMode.entries.firstOrNull { it.name == m["source"] } ?: SourceMode.AUTO,
    repository = m["repository"].orEmpty(),
    timeoutSeconds = m["timeout"]?.toLongOrNull() ?: 600,
    sandboxId = m["sandbox"].orEmpty(),
    keepSandbox = m["keep"] == "true",
    env = m["env"].orEmpty().lines().filter { it.contains('=') }.associate { it.substringBefore('=') to it.substringAfter('=') },
    excludes = m["excludes"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
)

/** Where a run's text goes: the IDE's run console. */
interface RunConsole {
    fun info(text: String)
    fun stdout(text: String)
    fun stderr(text: String)
}

/**
 * Runs a command in a Sandscale box: start (or reuse) a sandbox, bring the project in, run the
 * command streaming its output, answer its exit code, stop the box. Every limit and permission is
 * the server's; a refusal is printed in the server's words and ends the run with exit code 1.
 */
class SandscaleRunner(private val api: SandscaleApi) {
    @Volatile var sandboxId: String? = null
        private set
    @Volatile private var runId: String? = null

    /** Stops the running command on the server; its output stream then ends. */
    fun cancel() {
        val id = runId ?: return
        try {
            api.cancelRun(id)
        } catch (_: Exception) {
        }
    }

    fun run(spec: RunSpec, projectDir: Path?, console: RunConsole, cancelled: () -> Boolean): Int {
        spec.validate()?.let { console.stderr("$it\n"); return 1 }
        var started = false
        try {
            val box = if (spec.sandboxId.isNotBlank()) {
                console.info("Using sandbox ${spec.sandboxId}\n")
                spec.sandboxId
            } else {
                console.info("Starting a ${spec.template.ifBlank { "builtin:base" }} sandbox...\n")
                val s = api.createSandbox(spec.template, maxOf(spec.timeoutSeconds + 600, 1800), "jetbrains run")
                started = true
                console.info("Sandbox ${s.id} is ${s.status}\n")
                s.id
            }
            sandboxId = box
            if (cancelled()) return 130
            val workdir = bringSource(box, spec, projectDir, console) ?: return 1
            if (cancelled()) return 130
            console.info("$ ${spec.command}\n")
            val start = api.exec(box, listOf("sh", "-lc", spec.command), workdir, spec.timeoutSeconds, spec.env, wait = false)
            runId = start.runId
            if (start.finished) {
                if (start.stdout.isNotEmpty()) console.stdout(start.stdout)
                if (start.stderr.isNotEmpty()) console.stderr(start.stderr)
                start.error?.let { console.stderr("$it\n") }
                return report(start.exitCode, null, console)
            }
            val end = api.streamRun(box, start.runId, cancelled) { err, text -> if (err) console.stderr(text) else console.stdout(text) }
            if (end == null) {
                cancelRun(console)
                return 130
            }
            return report(end.exitCode ?: (api.run(start.runId).int("exit_code")), end, console)
        } catch (e: SandscaleApiException) {
            console.stderr("Sandscale: ${e.display()}\n")
            return 1
        } catch (e: SandscaleConnectionException) {
            console.stderr("Sandscale: ${e.message}\n")
            return 1
        } catch (e: IllegalStateException) {
            console.stderr("Sandscale: ${e.message}\n")
            return 1
        } finally {
            val id = sandboxId
            if (started && id != null) {
                if (spec.keepSandbox) {
                    console.info("Sandbox $id keeps running (stop it from the Sandscale tool window).\n")
                } else {
                    try {
                        api.stopSandbox(id)
                        console.info("Sandbox $id stopped.\n")
                    } catch (e: Exception) {
                        console.stderr("Could not stop sandbox $id: ${(e as? SandscaleApiException)?.display() ?: e.message}\n")
                    }
                }
            }
        }
    }

    private fun report(exit: Int?, end: ExecEnd?, console: RunConsole): Int {
        if (end?.timedOut == true) console.stderr("The command reached its time limit.\n")
        if (end?.oomKilled == true) console.stderr("The command ran out of memory.\n")
        val code = exit ?: -1
        console.info("\nProcess finished with exit code $code\n")
        return if (code < 0) 1 else code
    }

    private fun cancelRun(console: RunConsole) {
        val id = runId ?: return
        try {
            api.cancelRun(id)
            console.info("\nRun $id stopped.\n")
        } catch (_: Exception) {
        }
    }

    /** Answers the directory the command runs in, or null when the files could not be brought in. */
    private fun bringSource(box: String, spec: RunSpec, projectDir: Path?, console: RunConsole): String? {
        val mode = spec.source
        if (mode == SourceMode.NONE || projectDir == null && spec.repository.isBlank()) return "/workspace"
        if (mode == SourceMode.CLONE || mode == SourceMode.AUTO) {
            val clone = cloneTarget(spec, projectDir)
            if (clone != null) return clone(box, clone.first, clone.second, console)
            if (mode == SourceMode.CLONE) {
                console.stderr("This project's repository is not on a connected source with sandbox git on. Connect it under Sandboxes > Sources in the console, or choose Upload.\n")
                return null
            }
        }
        val dir = projectDir ?: return "/workspace"
        console.info("Uploading ${dir.fileName}...\n")
        val archive = ProjectArchive(dir, spec.excludes).build()
        if (archive.skippedSecrets.isNotEmpty()) console.info("Not uploaded (may hold secrets): ${archive.skippedSecrets.joinToString(", ")}\n")
        api.uploadProject(box, archive.bytes)
        console.info("Uploaded ${archive.files} ${if (archive.files == 1) "file" else "files"} (${dev.sandscale.ide.ui.SandboxDetails.size(archive.rawBytes)})\n")
        return "/workspace"
    }

    private fun cloneTarget(spec: RunSpec, projectDir: Path?): Pair<Source, String>? {
        val sources = try {
            api.sources()
        } catch (e: SandscaleApiException) {
            if (spec.source == SourceMode.CLONE) throw e
            return null
        }
        if (sources.isEmpty()) return null
        val remote = if (spec.repository.isNotBlank()) {
            RemoteRepo("", spec.repository.trim().trim('/'))
        } else {
            projectDir?.let(Repositories::originOf)?.let(Repositories::parseRemote) ?: return null
        }
        val cache = HashMap<String, List<String>>()
        return Repositories.match(remote, sources) { s ->
            cache.getOrPut(s.id) { api.sourceRepositories(s.id) }
        }
    }

    private fun clone(box: String, source: Source, repository: String, console: RunConsole): String? {
        console.info("Cloning $repository through ${source.name.ifBlank { source.provider }}...\n")
        val grant = api.grantRepository(box, repository, source.id)
        for (line in grant.gitConfig) {
            val at = line.lastIndexOf(".insteadOf=")
            if (at < 0) continue
            val r = api.exec(box, listOf("git", "config", "--global", "--add", line.substring(0, at + ".insteadOf".length), line.substring(at + ".insteadOf=".length)), null, 60, wait = true)
            if (r.exitCode != 0) { console.stderr(r.stderr); return null }
        }
        val name = repository.substringAfterLast('/')
        val r = api.exec(box, listOf("git", "clone", grant.cloneUrl, "/workspace/$name"), null, 600, wait = true)
        if (r.exitCode != 0) {
            console.stderr(r.stderr.ifBlank { "git clone failed (exit code ${r.exitCode})\n" })
            return null
        }
        return "/workspace/$name"
    }
}
