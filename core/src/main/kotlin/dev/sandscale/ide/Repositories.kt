// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/** A git remote reduced to its host and repository path: `github.com` and `owner/name`. */
data class RemoteRepo(val host: String, val path: String)

object Repositories {
    /**
     * Parses an `origin` remote: https, ssh URLs and scp-like `git@host:owner/name.git`. Answers null
     * for anything else (a local path, a URL with an unusual shape). Credentials in the URL are
     * dropped and never kept.
     */
    fun parseRemote(remote: String): RemoteRepo? {
        val r = remote.trim()
        if (r.isEmpty()) return null
        val (host, path) = when {
            r.contains("://") -> {
                val u = try { URI(r) } catch (_: Exception) { return null }
                if (u.scheme !in setOf("https", "http", "ssh", "git")) return null
                (u.host ?: return null) to (u.path ?: return null)
            }
            Regex("^[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:[^/].*").matches(r) -> r.substringAfter('@').substringBefore(':') to r.substringAfter(':')
            else -> return null
        }
        val clean = path.trim('/').removeSuffix(".git").trim('/')
        val segments = clean.split('/')
        if (segments.size < 2 || segments.size > 20 || segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return RemoteRepo(host.lowercase(), segments.joinToString("/"))
    }

    /** Reads `remote "origin"` from a project's `.git/config` (a worktree's `.git` file is followed once). */
    fun originOf(projectDir: Path): String? {
        var git = projectDir.resolve(".git")
        if (Files.isRegularFile(git)) {
            val target = Files.readString(git).trim().removePrefix("gitdir:").trim()
            val dir = projectDir.resolve(target).normalize()
            val common = dir.resolve("commondir")
            git = if (Files.isRegularFile(common)) dir.resolve(Files.readString(common).trim()).normalize() else dir
        }
        val config = git.resolve("config")
        if (!Files.isRegularFile(config)) return null
        var inOrigin = false
        for (line in Files.readAllLines(config)) {
            val t = line.trim()
            if (t.startsWith("[")) inOrigin = t.replace(" ", "") == "[remote\"origin\"]"
            else if (inOrigin && t.startsWith("url")) return t.substringAfter('=').trim()
        }
        return null
    }

    /**
     * The connected repository a remote names: a source whose host is the remote's (GitHub's sources
     * name no host) and whose repository list holds the path, compared without case.
     */
    fun match(remote: RemoteRepo, sources: List<Source>, repositoriesOf: (Source) -> List<String>): Pair<Source, String>? {
        for (s in sources) {
            if (!s.enabled || s.sandboxGit == "off") continue
            val host = s.host.ifEmpty { if (s.provider.startsWith("github")) "github.com" else if (s.provider.startsWith("gitlab")) "gitlab.com" else "" }
            if (remote.host.isNotEmpty() && host.isNotEmpty() && !host.equals(remote.host, ignoreCase = true)) continue
            val hit = repositoriesOf(s).firstOrNull { it.equals(remote.path, ignoreCase = true) } ?: continue
            return s to hit
        }
        return null
    }
}
