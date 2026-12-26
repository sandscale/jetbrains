// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

/**
 * A local stand-in for Sandscale's sign-in host and API, with the answer shapes the server sends.
 * It records every request so tests can check what the plugin sent (and that it sent no token where
 * it must not).
 */
class FakeSandscale(port: Int = 0) : AutoCloseable {
    data class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: ByteArray) {
        fun text() = body.toString(Charsets.UTF_8)
        fun json() = J.parse(text())
    }

    val requests = CopyOnWriteArrayList<Req>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
    val url: String get() = "http://127.0.0.1:${server.address.port}"
    val endpoints: Endpoints get() = Endpoints(url, url, "$url/mcp", "https://cloud.sandscale.dev")

    // Sign-in state.
    var validAccess = mutableSetOf("access-1")
    var refreshTokens = mutableMapOf("refresh-1" to "access-2")
    var devicePolls = mutableListOf("authorization_pending", "slow_down", "ok")
    var verificationUri: String? = null
    var issuerInCallback: String? = null
    var codeChallenge: String? = null
    /** Runs when a token request arrives, before it is answered. */
    @Volatile var beforeToken: (() -> Unit)? = null
    /** Closes token connections without an answer (the network is down). */
    @Volatile var dropConnections = false

    // API state.
    var sandboxes = mutableListOf(
        sandbox("sb-1", "api-tests", "running", "builtin:go", canPause = true),
        sandbox("sb-2", "lint", "paused", "builtin:node", canResume = true),
    )
    var refusal: Pair<Int, String>? = null
    var execExit = 0
    var uploaded: ByteArray? = null
    var sseDropAfter: Int? = null
    var gitRepos = listOf("acme/shop")

    init {
        server.createContext("/") { ex ->
            try {
                handle(ex)
            } catch (e: Exception) {
                send(ex, 500, """{"error":{"code":"test_failure","message":"${e.message}"}}""")
            }
        }
        server.start()
    }

    override fun close() = server.stop(0)

    fun count(method: String, path: String) = requests.count { it.method == method && it.path == path }

    private fun handle(ex: HttpExchange) {
        val q = OAuthClient.parseQuery(ex.requestURI.rawQuery)
        val body = ex.requestBody.readAllBytes()
        val req = Req(ex.requestMethod, ex.requestURI.path, q, ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }, body)
        requests += req
        val path = req.path
        val m = req.method
        // Sign-in host.
        when {
            m == "POST" && path == "/oauth2/device" -> return send(
                ex, 200,
                Json.write(
                    mapOf(
                        "device_code" to "dev-code", "user_code" to "WDJB-MJHT",
                        "verification_uri" to (verificationUri ?: "$url/device"), "interval" to 1, "expires_in" to 600,
                    ),
                ),
            )
            m == "POST" && path == "/oauth2/token" -> {
                beforeToken?.invoke()
                if (dropConnections) return ex.close()
                return token(ex, OAuthClient.parseQuery(req.text()))
            }
            m == "POST" && path == "/oauth2/revoke" -> return send(ex, 200, "{}")
        }
        // API: the bearer token must be one the fake issued.
        val auth = req.headers["authorization"].orEmpty()
        if (!auth.startsWith("Bearer ") || auth.removePrefix("Bearer ") !in validAccess) {
            return send(ex, 401, """{"error":{"code":"unauthorized","message":"invalid token","request_id":"req-401"}}""")
        }
        refusal?.let { (status, code) -> return send(ex, status, """{"error":{"code":"$code","message":"Refused by the test server","request_id":"req-9"}}""") }
        when {
            m == "GET" && path == "/api/v1/account/organizations" -> send(ex, 200, """{"organizations":[{"id":"org-other","name":"Other","slug":"other","current":false},{"id":"org-1","name":"Acme","slug":"acme","home_region":"us1","current":true}]}""")
            m == "GET" && path == "/api/v1/sandscale/usage" -> send(ex, 200, """{"month":"2026-12","vcpu_seconds_used":66600,"vcpu_seconds_left":293400,"running_boxes":2,"limits":{"plan":"pro"}}""")
            m == "GET" && path == "/api/v1/sandbox/instances" -> send(ex, 200, Json.write(mapOf("data" to sandboxes, "next_cursor" to null, "has_more" to false)))
            m == "POST" && path == "/api/v1/sandbox/instances" -> {
                val s = sandbox("sb-new", req.json().str("name"), "running", req.json().str("template_id"))
                sandboxes.add(0, s)
                send(ex, 201, Json.write(s))
            }
            m == "DELETE" && path.matches(Regex("/api/v1/sandbox/instances/[^/]+")) -> send(ex, 204, "")
            m == "POST" && path.endsWith("/pause") -> send(ex, 200, """{"id":"sb-1","status":"paused"}""")
            m == "POST" && path.endsWith("/resume") -> send(ex, 200, """{"id":"sb-2","status":"running"}""")
            m == "POST" && path.endsWith("/fork") -> send(ex, 200, """{"id":"fk-1","parent_id":"sb-1","status":"done","requested":${req.json().int("count")},"started":${req.json().int("count")},"children":[{"id":"sb-3","status":"running"}],"notices":[{"code":"fork_env_copied","message":"Each copy holds the parent's environment variables."}]}""")
            m == "POST" && path.endsWith("/snapshot") -> send(ex, 201, """{"id":"snap-1","instance_id":"sb-1","status":"creating","label":"${req.json().str("label")}","size_bytes":0}""")
            m == "GET" && path.endsWith("/runs") -> send(ex, 200, """{"data":[{"id":"run-2","status":"finished","command":["go","test","./..."],"exit_code":1,"started_at":"2026-12-20T09:55:00Z"},{"id":"run-1","status":"finished","command":["go","build","./..."],"exit_code":0,"started_at":"2026-12-20T09:50:00Z"}]}""")
            m == "GET" && path.matches(Regex("/api/v1/sandbox/runs/[^/]+/output")) -> send(ex, 200, """{"run_id":"run-2","status":"finished","exit_code":1,"finished":true,"output_available":true,"stdout":"ok  \tshop/cart\t0.412s\n--- FAIL: TestCheckout (0.03s)\n    checkout_test.go:41: total = 1999, want 2099\nFAIL\tshop/checkout\t0.318s\n","stderr":""}""")
            m == "GET" && path.matches(Regex("/api/v1/sandbox/runs/[^/]+")) -> send(ex, 200, """{"id":"run-x","status":"finished","exit_code":$execExit}""")
            m == "DELETE" && path.matches(Regex("/api/v1/sandbox/runs/[^/]+")) -> send(ex, 204, "")
            m == "GET" && path.endsWith("/files") -> send(ex, 200, """{"type":"dir","path":"${q["path"]}","entries":[{"name":"cmd","type":"dir"},{"name":"internal","type":"dir"},{"name":"go.mod","type":"file","size_bytes":312},{"name":"go.sum","type":"file","size_bytes":10240},{"name":"README.md","type":"file","size_bytes":2048}]}""")
            m == "GET" && path.endsWith("/ports") -> send(ex, 200, """{"ports":[{"port":8080,"status":"open","expires_at":"2026-12-20T11:00:00Z"}]}""")
            m == "POST" && path.endsWith("/ports") -> send(ex, 201, """{"port":${req.json().int("port")},"status":"open"}""")
            m == "GET" && path.endsWith("/preview-links") -> send(ex, 200, """{"preview_links":[{"id":"pl-1","port":8080,"url":"https://p-8080-sb1.preview.sandscale.dev","visibility":"team","status":"active","expires_at":"2026-12-20T18:00:00Z"}],"visibilities":["team"]}""")
            m == "POST" && path.endsWith("/preview-links") -> send(ex, 201, """{"id":"pl-2","port":8080,"url":"https://p-8080-sb1.preview.sandscale.dev","visibility":"team","status":"active"}""")
            m == "POST" && path.endsWith("/project") -> {
                uploaded = GZIPInputStream(body.inputStream()).readAllBytes()
                send(ex, 200, """{"files":3,"bytes":${uploaded!!.size}}""")
            }
            m == "POST" && path.endsWith("/exec") -> exec(ex, req)
            m == "GET" && path.endsWith("/logs") -> logs(ex, q)
            m == "GET" && path == "/api/v1/sandbox/sources" -> send(ex, 200, """{"sources":[{"id":"src-1","provider":"github_platform_app","name":"acme","host":"","enabled":true,"sandbox_git":"read","repositories":1}]}""")
            m == "GET" && path == "/api/v1/sandbox/sources/src-1/repositories" -> send(ex, 200, Json.write(mapOf("repositories" to gitRepos.map { mapOf("repository" to it) })))
            m == "POST" && path.endsWith("/git/repositories") -> send(ex, 201, """{"grant_id":"gr-1","repository":"${req.json().str("repository")}","mode":"read","clone_url":"http://127.0.0.1:4875/scm/git/gr-1/acme/shop.git","git_config":["url.http://127.0.0.1:4875/scm/git/gr-1/.insteadOf=https://github.com/"]}""")
            m == "GET" && path == "/api/v1/orgs/org-1/workspaces" -> send(ex, 200, """{"workspaces":[{"id":"ws-1","name":"shop-dev","status":"running","health":"healthy","last_used_at":"2026-12-20T09:40:00Z"},{"id":"ws-2","name":"ml-notebooks","status":"stopped","last_used_at":"2026-12-18T16:00:00Z"}]}""")
            m == "POST" && path.matches(Regex("/api/v1/orgs/org-1/workspaces/[^/]+/(start|stop)")) -> send(ex, 202, """{"id":"b-1","state":"pending"}""")
            m == "GET" && path == "/api/v1/orgs/org-1/workspaces/ws-1/connect" -> send(ex, 200, """{"ssh_host":"shop-dev.acme.sandscale","ssh_ready":true,"folder":"/home/dev/shop","config_ssh_command":"sandscale workspace ssh-config shop-dev","links":[{"ide":"vscode","kind":"deeplink","url":"vscode://vscode-remote/ssh-remote+shop-dev.acme.sandscale/home/dev/shop","requires":["config-ssh"]},{"ide":"jetbrains","kind":"deeplink","url":"jetbrains-gateway://connect#type=ssh&host=shop-dev.acme.sandscale&user=dev&port=22&projectPath=%2Fhome%2Fdev%2Fshop","requires":["config-ssh"]}]}""")
            m == "GET" && path == "/api/v1/workstations" -> send(ex, 200, """{"workstations":[{"id":"wst-1","name":"design-review","state":"running","cpu_count":4,"mem_mb":8192,"sleeps_at":"2026-12-20T12:00:00Z"},{"id":"wst-2","name":"qa-desktop","state":"sleeping","cpu_count":2,"mem_mb":4096}],"limits":{}}""")
            m == "POST" && path.matches(Regex("/api/v1/workstations/[^/]+/(wake|sleep|stop)")) -> send(ex, 202, """{"id":"wst-1"}""")
            m == "GET" && path == "/api/v1/orgs/org-1/build/leases" -> send(ex, 200, """{"leases":[{"id":"ls-7f2c9a10","pool_id":"pool-1","state":"active","size":{"name":"large","cpu_cores":8,"memory_gb":32},"purpose":"release build","expires_at":"2026-12-20T11:30:00Z"},{"id":"ls-1b44e0c2","pool_id":"pool-1","state":"pending_approval","size":{"name":"small","cpu_cores":2,"memory_gb":4},"purpose":"nightly"}]}""")
            m == "POST" && path.matches(Regex("/api/v1/orgs/org-1/build/leases/[^/]+/(release|renew)")) -> send(ex, 200, """{"id":"ls-7f2c9a10","state":"ended"}""")
            else -> send(ex, 404, """{"error":{"code":"not_found","message":"no route $m $path"}}""")
        }
    }

    private fun token(ex: HttpExchange, f: Map<String, String>) {
        when (f["grant_type"]) {
            "urn:ietf:params:oauth:grant-type:device_code" -> {
                val next = devicePolls.removeAt(0)
                if (next != "ok") return send(ex, 400, """{"error":"$next"}""")
                validAccess += "access-device"
                send(ex, 200, """{"access_token":"access-device","refresh_token":"refresh-device","expires_in":900,"token_type":"Bearer"}""")
            }
            "authorization_code" -> {
                val verifier = f["code_verifier"].orEmpty()
                val s256 = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
                if (f["code"] != "the-code" || s256 != codeChallenge || f["client_id"] != Endpoints.CLIENT_ID) {
                    return send(ex, 400, """{"error":"invalid_grant","error_description":"code or PKCE verifier refused"}""")
                }
                validAccess += "access-browser"
                send(ex, 200, """{"access_token":"access-browser","refresh_token":"refresh-browser","expires_in":900}""")
            }
            "refresh_token" -> {
                val access = refreshTokens.remove(f["refresh_token"])
                    ?: return send(ex, 400, """{"error":"invalid_grant","error_description":"refresh token refused"}""")
                validAccess += access
                send(ex, 200, """{"access_token":"$access","refresh_token":"refresh-next","expires_in":900}""")
            }
            else -> send(ex, 400, """{"error":"unsupported_grant_type"}""")
        }
    }

    /** What the browser does at the authorize page: approve and redirect to the loopback callback. */
    /** What the browser last got from the loopback callback (a redirect is not followed). */
    @Volatile var browserAnswer: java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>? = null

    /** The callback URL of the last [approveInBrowser], with its code and state. */
    @Volatile var callbackUrl: String = ""

    /** What the browser does at the authorize page: approve and redirect to the loopback callback. */
    fun approveInBrowser(authorizeUrl: String, state: String? = null, code: String = "the-code", extra: Map<String, String> = emptyMap(), drop: Set<String> = emptySet()) {
        val q = OAuthClient.parseQuery(java.net.URI(authorizeUrl).rawQuery)
        codeChallenge = q["code_challenge"]
        val params = (mapOf("code" to code, "state" to (state ?: q["state"]), "iss" to (issuerInCallback ?: url)) + extra).filterKeys { it !in drop }
        val cb = q["redirect_uri"]!! + "?" + formEncode(params)
        callbackUrl = cb
        browserAnswer = java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).build().sendAsync(
            java.net.http.HttpRequest.newBuilder(java.net.URI(cb)).GET().build(),
            java.net.http.HttpResponse.BodyHandlers.ofString(),
        )
    }

    private fun exec(ex: HttpExchange, req: Req) {
        val j = req.json()
        if (j.raw["wait"] == false) return send(ex, 202, """{"run_id":"run-live","status":"queued"}""")
        send(ex, 200, """{"run_id":"run-w","exit_code":0,"stdout":"","stderr":"","duration_ms":12}""")
    }

    private fun logs(ex: HttpExchange, q: Map<String, String>) {
        val from = q["from_chunk"]?.toInt() ?: 0
        val chunks = listOf("stdout" to "building...\n", "stderr" to "warning: unused variable\n", "stdout" to "PASS\n")
        ex.responseHeaders.add("Content-Type", "text/event-stream")
        ex.sendResponseHeaders(200, 0)
        ex.responseBody.use { out ->
            for ((i, c) in chunks.withIndex()) {
                if (i < from) continue
                if (sseDropAfter != null && i == sseDropAfter) {
                    sseDropAfter = null
                    return
                }
                out.write("event: chunk\ndata: ${Json.write(mapOf("chunk_index" to i, "stream" to c.first, "data" to c.second))}\n\n".toByteArray())
                out.flush()
            }
            out.write("event: done\ndata: {\"run_id\":\"run-live\",\"status\":\"finished\",\"exit_code\":$execExit}\n\n".toByteArray())
        }
    }

    private fun send(ex: HttpExchange, status: Int, body: String) {
        val b = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, if (status == 204 || b.isEmpty()) -1 else b.size.toLong())
        if (b.isNotEmpty() && status != 204) ex.responseBody.use { it.write(b) } else ex.close()
    }

    companion object {
        fun sandbox(id: String, name: String, status: String, template: String, canPause: Boolean = false, canResume: Boolean = false) = mapOf(
            "id" to id, "name" to name, "status" to status, "template" to template, "cpu_count" to 2, "mem_mb" to 4096,
            "created_at" to "2026-12-20T09:30:00Z",
            "suspend" to mapOf("can_pause" to canPause, "can_resume" to canResume),
        )
    }
}

fun FakeSandscale.stored(access: String, expires: java.time.Instant) = StoredSession("refresh-1", access, expires, url, url)

/** A session against the fake, signed in with `access-1` (expiring in an hour) and `refresh-1`. */
fun FakeSandscale.session(
    store: TokenStore = MemoryTokenStore(stored("access-1", java.time.Instant.now().plusSeconds(3600))),
    org: String? = "org-1",
): SandscaleSession = SandscaleSession(MemorySettings(endpoints, org, "Acme"), store, sleeper = {})
