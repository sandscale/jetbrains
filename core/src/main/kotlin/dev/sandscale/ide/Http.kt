// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/** The plugin's name and version in `User-Agent` and `X-Keystone-Client` (advisory, never trusted by the server). */
const val CLIENT_NAME = "sandscale-jetbrains"
const val PLUGIN_VERSION = "0.1.0"

/**
 * A refusal or failure the server answered, in its own words: `{error:{code,message,request_id}}`.
 * The message is the server's; the plugin shows it as is and decides nothing from it except
 * `approval_pending` (the person approves in the console, then the plugin repeats the call).
 */
class SandscaleApiException(
    val status: Int,
    val code: String,
    message: String,
    val requestId: String? = null,
    val approvalId: String? = null,
    val retryAfterSeconds: Long? = null,
) : Exception(message) {
    /** One line for the UI: the server's message, its code and the request ID support asks for. */
    fun display(): String = buildString {
        append(message ?: code)
        if (code.isNotEmpty() && message?.contains(code) != true) append(" (").append(code).append(")")
        if (!requestId.isNullOrEmpty()) append(". Request ID ").append(requestId)
    }

    companion object {
        fun from(status: Int, body: String, headers: Map<String, List<String>> = emptyMap()): SandscaleApiException {
            val root = J.parse(body)
            val err = root.obj("error") ?: root
            val code = err.strOrNull("code") ?: root.strOrNull("code")
                ?: (if (root.obj("error") == null) root.strOrNull("error") else null) ?: "http_$status"
            val message = err.strOrNull("message") ?: root.strOrNull("error_description") ?: "The server answered HTTP $status"
            val details = err.obj("detail") ?: err.obj("details")
            val approval = err.strOrNull("approval_id") ?: details?.strOrNull("approval_id") ?: root.strOrNull("approval_id")
            val retry = headers.entries.firstOrNull { it.key.equals("retry-after", true) }?.value?.firstOrNull()?.trim()?.toLongOrNull()
            return SandscaleApiException(status, code, message, err.strOrNull("request_id"), approval, retry)
        }
    }
}

/** A connection that never reached the server, or a server that did not answer. */
class SandscaleConnectionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The credential every API call carries; refreshed when it expires or the server answers 401. */
interface Credentials {
    /** The current access token, or null when signed out. */
    fun accessToken(): String?

    /** Called after a 401: refresh if possible; true when a new token is ready for a retry. */
    fun refreshAfterUnauthorized(rejected: String): Boolean
}

fun formEncode(values: Map<String, String?>): String =
    values.entries.filter { it.value != null }.joinToString("&") {
        URLEncoder.encode(it.key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(it.value, StandardCharsets.UTF_8)
    }

/** Sends requests to the API origin with the person's token; the server decides every call. */
class Transport(
    private val endpoints: () -> Endpoints,
    private val credentials: Credentials,
    private val orgId: () -> String?,
    private val region: () -> String? = { null },
    private val http: HttpClient = defaultHttpClient(),
) {
    data class Response(val status: Int, val body: String, val headers: Map<String, List<String>>)

    fun get(path: String, query: Map<String, Any?> = emptyMap()): J = J.parse(send("GET", path, query).body)

    fun post(path: String, json: Any? = null, query: Map<String, Any?> = emptyMap(), timeout: Duration = DEFAULT_TIMEOUT): J =
        J.parse(send("POST", path, query, json?.let { Json.write(it).toByteArray() }, "application/json", timeout).body)

    fun delete(path: String, query: Map<String, Any?> = emptyMap()) {
        send("DELETE", path, query)
    }

    fun uri(path: String, query: Map<String, Any?>): URI {
        val q = LinkedHashMap(query)
        regionFor(path)?.let { if (q["region"] == null) q["region"] = it }
        val qs = q.entries.filter { it.value != null }.joinToString("&") {
            URLEncoder.encode(it.key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(it.value.toString(), StandardCharsets.UTF_8)
        }
        return URI.create(endpoints().api + path + if (qs.isEmpty()) "" else "?$qs")
    }

    /**
     * The front door forwards a regional call that names its region (`region=eu1`); the global plane
     * serves us1 itself, so `us` adds nothing (sdk/ts/sandscale/src/http.ts, REGIONAL_COMPUTE_PATHS).
     */
    private fun regionFor(path: String): String? {
        val r = region()?.lowercase()?.trim().orEmpty()
        if (r.isEmpty() || r == "us" || r == "us1") return null
        if (REGIONAL.none { it.containsMatchIn(path) }) return null
        return if (r == "eu") "eu1" else r
    }

    fun send(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        timeout: Duration = DEFAULT_TIMEOUT,
        accept: String = "application/json",
    ): Response {
        var token = credentials.accessToken() ?: throw SandscaleApiException(401, "signed_out", "Sign in to Sandscale first")
        for (attempt in 0..1) {
            val req = build(method, path, query, body, contentType, timeout, accept, token)
            val resp = try {
                http.send(req, HttpResponse.BodyHandlers.ofString())
            } catch (e: java.io.IOException) {
                throw SandscaleConnectionException("Could not reach ${endpoints().api}: ${e.message ?: e.javaClass.simpleName}", e)
            }
            if (resp.statusCode() == 401 && attempt == 0 && credentials.refreshAfterUnauthorized(token)) {
                token = credentials.accessToken() ?: break
                continue
            }
            if (resp.statusCode() >= 400 || resp.statusCode() == 202 && J.parse(resp.body()).str("code") == "approval_pending") {
                throw SandscaleApiException.from(resp.statusCode(), resp.body(), resp.headers().map())
            }
            return Response(resp.statusCode(), resp.body(), resp.headers().map())
        }
        throw SandscaleApiException(401, "signed_out", "Your Sandscale sign-in ended. Sign in again.")
    }

    /**
     * Reads a Server-Sent Events stream, calling [onEvent] with each event's name and data until the
     * stream ends, [onEvent] answers false or [cancelled] says so.
     */
    fun events(path: String, query: Map<String, Any?>, cancelled: () -> Boolean, onEvent: (String, String) -> Boolean) {
        val token = credentials.accessToken() ?: throw SandscaleApiException(401, "signed_out", "Sign in to Sandscale first")
        val req = build("GET", path, query, null, null, Duration.ofHours(24), "text/event-stream", token)
        val resp = try {
            http.send(req, HttpResponse.BodyHandlers.ofInputStream())
        } catch (e: java.io.IOException) {
            throw SandscaleConnectionException("Could not reach ${endpoints().api}: ${e.message ?: e.javaClass.simpleName}", e)
        }
        resp.body().use { stream ->
            if (resp.statusCode() >= 400) {
                throw SandscaleApiException.from(resp.statusCode(), stream.readNBytes(64 * 1024).toString(Charsets.UTF_8), resp.headers().map())
            }
            val reader = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8))
            var event = "message"
            val data = StringBuilder()
            while (!cancelled()) {
                val line = reader.readLine() ?: break
                when {
                    line.isEmpty() -> {
                        if (data.isNotEmpty() || event != "message") {
                            if (!onEvent(event, data.toString())) return
                        }
                        event = "message"
                        data.setLength(0)
                    }
                    line.startsWith(":") -> {}
                    line.startsWith("event:") -> event = line.substring(6).trim()
                    line.startsWith("data:") -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.substring(5).removePrefix(" "))
                    }
                }
            }
        }
    }

    private fun build(
        method: String, path: String, query: Map<String, Any?>, body: ByteArray?, contentType: String?,
        timeout: Duration, accept: String, token: String,
    ): HttpRequest {
        val b = HttpRequest.newBuilder(uri(path, query))
            .timeout(timeout)
            .header("Authorization", "Bearer $token")
            .header("Accept", accept)
            .header("User-Agent", "$CLIENT_NAME/$PLUGIN_VERSION")
            .header("X-Keystone-Client", "$CLIENT_NAME/$PLUGIN_VERSION")
        orgId()?.takeIf { it.isNotBlank() }?.let { b.header("X-Org-ID", it) }
        if (body != null) {
            b.header("Content-Type", contentType ?: "application/octet-stream")
            b.method(method, HttpRequest.BodyPublishers.ofByteArray(body))
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody())
        }
        return b.build()
    }

    companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(60)
        private val REGIONAL = listOf(
            Regex("^/api/v1/sandbox/instances(/|$)"),
            Regex("^/api/v1/sandbox/runs(/|$)"),
            Regex("^/api/v1/orgs/[^/]+/workspaces(/|$)"),
            Regex("^/api/v1/orgs/[^/]+/build/leases(/|$)"),
            Regex("^/api/v1/orgs/[^/]+/build/pools/[^/]+/leases(/|$)"),
        )

        fun defaultHttpClient(): HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }
}
