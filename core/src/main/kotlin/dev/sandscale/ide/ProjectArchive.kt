// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.util.zip.GZIPOutputStream

/**
 * Packs a project folder as the gzip tar the upload route unpacks (`POST .../project`). Left out:
 * version control and IDE folders, dependency and build output folders, and files that usually hold
 * secrets (`.env` files, private keys), so they never leave the machine by accident. Links are not
 * followed and not packed.
 */
class ProjectArchive(
    private val root: Path,
    extraExcludes: List<String> = emptyList(),
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    data class Result(val bytes: ByteArray, val files: Int, val rawBytes: Long, val skippedSecrets: List<String>)

    private val dirExcludes = DEFAULT_DIRS
    private val matchers: List<PathMatcher> = (DEFAULT_SECRET_GLOBS + extraExcludes).map {
        FileSystems.getDefault().getPathMatcher("glob:$it")
    }

    fun build(): Result {
        val out = ByteArrayOutputStream()
        var files = 0
        var raw = 0L
        val skipped = mutableListOf<String>()
        GZIPOutputStream(out).use { gz ->
            val tar = TarWriter(gz)
            walk(root) { file, rel ->
                if (excluded(rel)) {
                    if (secretLike(rel)) skipped += rel
                    return@walk
                }
                val size = Files.size(file)
                raw += size
                if (raw > maxBytes) throw IllegalStateException("The project is larger than ${maxBytes / (1024 * 1024)} MiB; add excludes or clone it from a connected repository")
                tar.file(rel, Files.readAllBytes(file), Files.isExecutable(file))
                files++
            }
            tar.finish()
        }
        return Result(out.toByteArray(), files, raw, skipped)
    }

    private fun walk(dir: Path, onFile: (Path, String) -> Unit) {
        val entries = Files.newDirectoryStream(dir).use { s -> s.sortedBy { it.fileName.toString() } }
        for (p in entries) {
            if (Files.isSymbolicLink(p)) continue
            val rel = root.relativize(p).toString().replace('\\', '/')
            if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                if (p.fileName.toString() in dirExcludes || excluded("$rel/")) continue
                walk(p, onFile)
            } else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                onFile(p, rel)
            }
        }
    }

    private fun excluded(rel: String): Boolean {
        val path = Path.of(rel.trimEnd('/'))
        val name = path.fileName ?: return false
        return matchers.any { it.matches(path) || it.matches(name) }
    }

    private fun secretLike(rel: String): Boolean {
        val name = Path.of(rel).fileName ?: return false
        return SECRET_MATCHERS.any { it.matches(name) }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 256L * 1024 * 1024
        val DEFAULT_DIRS = setOf(
            ".git", ".hg", ".svn", ".idea", ".gradle", ".vscode", "node_modules", "build", "out", "target",
            "dist", "__pycache__", ".venv", "venv", ".tox", ".mypy_cache", ".pytest_cache", ".next", ".terraform",
        )
        val DEFAULT_SECRET_GLOBS = listOf(".env", ".env.*", "*.pem", "*.key", "*.p12", "*.pfx", "id_rsa*", "id_ed25519*", ".npmrc", ".netrc", ".pypirc")
        private val SECRET_MATCHERS = DEFAULT_SECRET_GLOBS.map { FileSystems.getDefault().getPathMatcher("glob:$it") }
    }
}

/** A POSIX tar writer: ustar headers, with a PAX header for a path ustar cannot hold. */
class TarWriter(private val out: OutputStream) {
    fun file(path: String, data: ByteArray, executable: Boolean) {
        require(!path.startsWith("/") && path.split('/').none { it == ".." }) { "unsafe path $path" }
        val nameBytes = path.toByteArray(StandardCharsets.UTF_8)
        var name = path
        if (nameBytes.size > 100) {
            pax(path)
            name = path.takeLast(90).replace(Regex("[^A-Za-z0-9._/-]"), "_")
        }
        header(name, data.size.toLong(), if (executable) "0755" else "0644", '0')
        out.write(data)
        pad(data.size.toLong())
    }

    private fun pax(path: String) {
        val v = "path=$path\n".toByteArray(StandardCharsets.UTF_8).size
        var total = v + 2
        while (true) {
            val t = v + 1 + total.toString().length
            if (t == total) break
            total = t
        }
        val record = "$total path=$path\n"
        val bytes = record.toByteArray(StandardCharsets.UTF_8)
        header("PaxHeader", bytes.size.toLong(), "0644", 'x')
        out.write(bytes)
        pad(bytes.size.toLong())
    }

    private fun header(name: String, size: Long, mode: String, type: Char) {
        val h = ByteArray(512)
        put(h, 0, name.toByteArray(StandardCharsets.UTF_8), 100)
        put(h, 100, octal(mode.toLong(8), 8), 8)
        put(h, 108, octal(0, 8), 8)
        put(h, 116, octal(0, 8), 8)
        put(h, 124, octal(size, 12), 12)
        put(h, 136, octal(0, 12), 12)
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        h[156] = type.code.toByte()
        put(h, 257, "ustar\u0000".toByteArray(), 6)
        put(h, 263, "00".toByteArray(), 2)
        val sum = h.sumOf { it.toInt() and 0xff }
        put(h, 148, String.format("%06o\u0000 ", sum).toByteArray(), 8)
        out.write(h)
    }

    private fun octal(v: Long, width: Int): ByteArray = String.format("%0${width - 1}o\u0000", v).toByteArray()

    private fun put(h: ByteArray, at: Int, b: ByteArray, max: Int) = System.arraycopy(b, 0, h, at, minOf(b.size, max))

    private fun pad(size: Long) {
        val rem = (512 - size % 512) % 512
        if (rem > 0) out.write(ByteArray(rem.toInt()))
    }

    fun finish() {
        out.write(ByteArray(1024))
        out.flush()
    }
}
