// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path

class RunnerTest {
    class Console : RunConsole {
        val text = StringBuilder()
        override fun info(text: String) { this.text.append(text) }
        override fun stdout(text: String) { this.text.append(text) }
        override fun stderr(text: String) { this.text.append("ERR:").append(text) }
    }

    private fun project(dir: Path): Path {
        Files.writeString(dir.resolve("main.go"), "package main\n")
        Files.createDirectories(dir.resolve("pkg"))
        Files.writeString(dir.resolve("pkg/a.go"), "package pkg\n")
        Files.writeString(dir.resolve(".env"), "API_KEY=do-not-upload\n")
        Files.writeString(dir.resolve("deploy.pem"), "-----BEGIN PRIVATE KEY-----\n")
        Files.createDirectories(dir.resolve("node_modules/x"))
        Files.writeString(dir.resolve("node_modules/x/i.js"), "x")
        Files.createDirectories(dir.resolve(".git"))
        Files.writeString(dir.resolve(".git/config"), "[remote \"origin\"]\n\turl = https://github.com/someone/private-fork.git\n")
        return dir
    }

    @Test
    fun uploadsRunsStreamsAndStops(@TempDir dir: Path) = FakeSandscale().use { fake ->
        fake.execExit = 2
        val c = Console()
        val code = SandscaleRunner(fake.session().api).run(RunSpec("go test ./...", template = "builtin:go"), project(dir), c) { false }
        assertEquals(2, code)
        assertTrue(c.text.contains("building...\nERR:warning: unused variable\nPASS\n"), c.text.toString())
        assertTrue(c.text.contains("Process finished with exit code 2"))
        val names = tarNames(fake.uploaded!!)
        assertEquals(setOf("main.go", "pkg/a.go"), names.toSet())
        assertTrue(c.text.contains("Not uploaded (may hold secrets): .env, deploy.pem"))
        val exec = fake.requests.single { it.path.endsWith("/exec") }.json()
        assertEquals(listOf("sh", "-lc", "go test ./..."), exec.strings("command"))
        assertEquals("/workspace", exec.str("workdir"))
        assertEquals(false, exec.raw["wait"])
        assertEquals("builtin:go", fake.requests.single { it.method == "POST" && it.path == "/api/v1/sandbox/instances" }.json().str("template_id"))
        assertEquals(1, fake.count("DELETE", "/api/v1/sandbox/instances/sb-new"), "the started box is stopped")
    }

    @Test
    fun clonesAConnectedRepositoryInsteadOfUploading(@TempDir dir: Path) = FakeSandscale().use { fake ->
        project(dir)
        Files.writeString(dir.resolve(".git/config"), "[remote \"origin\"]\n\turl = git@github.com:acme/shop.git\n")
        val c = Console()
        val code = SandscaleRunner(fake.session().api).run(RunSpec("make test", keepSandbox = true), dir, c) { false }
        assertEquals(0, code, c.text.toString())
        assertEquals(null, fake.uploaded, "nothing is uploaded when the repository is cloned")
        val execs = fake.requests.filter { it.path.endsWith("/exec") }.map { it.json() }
        assertEquals(listOf("git", "config", "--global", "--add", "url.http://127.0.0.1:4875/scm/git/gr-1/.insteadOf", "https://github.com/"), execs[0].strings("command"))
        assertEquals(listOf("git", "clone", "http://127.0.0.1:4875/scm/git/gr-1/acme/shop.git", "/workspace/shop"), execs[1].strings("command"))
        assertEquals("/workspace/shop", execs[2].str("workdir"))
        assertEquals("src-1", fake.requests.single { it.path.endsWith("/git/repositories") }.json().str("connection_id"))
        assertEquals(0, fake.count("DELETE", "/api/v1/sandbox/instances/sb-new"), "kept when asked")
    }

    @Test
    fun cloneModeRefusesAnUnconnectedRepository(@TempDir dir: Path) = FakeSandscale().use { fake ->
        val c = Console()
        val code = SandscaleRunner(fake.session().api).run(RunSpec("make", source = SourceMode.CLONE), project(dir), c) { false }
        assertEquals(1, code)
        assertTrue(c.text.contains("not on a connected source"))
        assertEquals(1, fake.count("DELETE", "/api/v1/sandbox/instances/sb-new"))
    }

    @Test
    fun aServerRefusalEndsTheRunWithItsMessage(@TempDir dir: Path) = FakeSandscale().use { fake ->
        fake.refusal = 402 to "payment_method_required"
        val c = Console()
        val code = SandscaleRunner(fake.session().api).run(RunSpec("true"), project(dir), c) { false }
        assertEquals(1, code)
        assertTrue(c.text.contains("Sandscale: Refused by the test server (payment_method_required). Request ID req-9"))
    }

    @Test
    fun reusesAGivenSandboxAndNeverStopsIt(@TempDir dir: Path) = FakeSandscale().use { fake ->
        val code = SandscaleRunner(fake.session().api).run(RunSpec("true", sandboxId = "sb-1", source = SourceMode.NONE), dir, Console()) { false }
        assertEquals(0, code)
        assertEquals(0, fake.count("POST", "/api/v1/sandbox/instances"))
        assertEquals(0, fake.requests.count { it.method == "DELETE" })
    }

    @Test
    fun specSurvivesTheConfigurationFile() {
        val spec = RunSpec("go test ./...", "builtin:go", SourceMode.CLONE, "acme/shop", 900, "sb-1", true, mapOf("A" to "1", "B" to "x=y"), listOf("a/**", "b"))
        assertEquals(spec, runSpecFrom(spec.toMap()))
        assertEquals(RunSpec(""), runSpecFrom(emptyMap()))
    }

    @Test
    fun validatesTheSpecBeforeCallingTheServer() {
        assertEquals("Enter a command to run", RunSpec(" ").validate())
        assertEquals(null, RunSpec("x", env = mapOf("GOFLAGS" to "-count=1")).validate())
        assertTrue(RunSpec("x", env = mapOf("A B" to "1")).validate() != null)
    }

    @Test
    fun longPathsSurviveThePaxHeader(@TempDir dir: Path) {
        val deep = dir.resolve("a".repeat(60)).resolve("b".repeat(60))
        Files.createDirectories(deep)
        Files.writeString(deep.resolve("file.txt"), "hi")
        val names = tarNames(java.util.zip.GZIPInputStream(ProjectArchive(dir).build().bytes.inputStream()).readAllBytes())
        assertEquals(listOf("a".repeat(60) + "/" + "b".repeat(60) + "/file.txt"), names)
        assertFalse(names.any { it.contains("PaxHeader") })
    }

    /** Lists a tar with the system's tar, so the archive is checked by a reader other than ours. */
    private fun tarNames(tar: ByteArray): List<String> {
        val p = ProcessBuilder("tar", "-tf", "-").redirectErrorStream(true).start()
        p.outputStream.use { ByteArrayInputStream(tar).transferTo(it) }
        val out = p.inputStream.readAllBytes().toString(Charsets.UTF_8)
        assertEquals(0, p.waitFor(), out)
        return out.lines().filter { it.isNotBlank() && !it.endsWith("/") }
    }
}
