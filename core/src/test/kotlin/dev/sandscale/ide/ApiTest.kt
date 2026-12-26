// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ApiTest {
    @Test
    fun listsParseTheServersShapes() = FakeSandscale().use { fake ->
        val api = fake.session().api
        val sb = api.sandboxes()
        assertEquals(listOf("sb-1", "sb-2"), sb.map { it.id })
        assertTrue(sb[0].canPause)
        assertTrue(sb[1].canResume)
        assertEquals("builtin:go", sb[0].template)
        assertEquals(listOf("shop-dev", "ml-notebooks"), api.workspaces().map { it.name })
        assertEquals(listOf("running", "sleeping"), api.workstations().map { it.state })
        val leases = api.leases()
        assertEquals("large", leases[0].size)
        assertEquals("pending_approval", leases[1].state)
        assertEquals("pro", api.usage().plan)
        assertEquals("Pro, 81.5 vCPU-hours left, 2 running", api.usage().summary())
        assertEquals(5, api.listFiles("sb-1", "/workspace").size)
        assertEquals("/workspace/go.mod", api.listFiles("sb-1", "/workspace")[2].path)
        assertEquals(8080, api.ports("sb-1").single().port)
        assertEquals("https://p-8080-sb1.preview.sandscale.dev", api.previewLinks("sb-1").single().url)
        assertEquals(2, api.runs("sb-1").size)
        assertEquals(1, api.runOutput("run-2").exitCode)
    }

    @Test
    fun everyCallCarriesTheBearerOrgAndClientHeaders() = FakeSandscale().use { fake ->
        fake.session().api.workspaces()
        val r = fake.requests.last()
        assertEquals("Bearer access-1", r.headers["authorization"])
        assertEquals("org-1", r.headers["x-org-id"])
        assertEquals("$CLIENT_NAME/$PLUGIN_VERSION", r.headers["x-keystone-client"])
    }

    @Test
    fun aRegionNamesItselfOnRegionalRoutesOnly() = FakeSandscale().use { fake ->
        val s = fake.session()
        s.settings.region = "eu"
        s.api.sandboxes()
        s.api.usage()
        assertEquals("eu1", fake.requests.first { it.path == "/api/v1/sandbox/instances" }.query["region"])
        assertNull(fake.requests.first { it.path == "/api/v1/sandscale/usage" }.query["region"])
    }

    @Test
    fun refusalsKeepTheServersCodeMessageAndRequestId() = FakeSandscale().use { fake ->
        fake.refusal = 402 to "spend_cap_reached"
        val e = assertThrows<SandscaleApiException> { fake.session().api.createSandbox("builtin:base", null, null) }
        assertEquals(402, e.status)
        assertEquals("spend_cap_reached", e.code)
        assertEquals("req-9", e.requestId)
        assertEquals("Refused by the test server (spend_cap_reached). Request ID req-9", e.display())
    }

    @Test
    fun approvalPendingIsAnErrorNotASuccess() {
        val e = SandscaleApiException.from(202, """{"code":"approval_pending","decided_by":"agent_permissions","error":{"approval_id":"ap-1","message":"Waiting for your approval"}}""")
        assertEquals("approval_pending", e.code)
        assertEquals("ap-1", e.approvalId)
    }

    @Test
    fun oauthErrorsReadAsCodes() {
        assertEquals("authorization_pending", SandscaleApiException.from(400, """{"error":"authorization_pending"}""").code)
        assertEquals("http_500", SandscaleApiException.from(500, "<html>").code)
    }

    @Test
    fun actionsCallTheirRoutes() = FakeSandscale().use { fake ->
        val api = fake.session().api
        api.pauseSandbox("sb-1")
        api.resumeSandbox("sb-2")
        val f = api.fork("sb-1", 2)
        assertEquals(2, f.started)
        assertEquals(listOf("Each copy holds the parent's environment variables."), f.notices)
        assertEquals("before-deploy", api.snapshot("sb-1", "before-deploy").label)
        api.stopSandbox("sb-1")
        api.exposePort("sb-1", 3000)
        api.createPreviewLink("sb-1", 8080)
        api.startWorkspace("ws-2")
        api.stopWorkspace("ws-1")
        api.wakeWorkstation("wst-2")
        api.sleepWorkstation("wst-1")
        api.renewLease("ls-7f2c9a10", 3600)
        api.releaseLease("ls-7f2c9a10")
        val calls = fake.requests.map { "${it.method} ${it.path}" }
        for (c in listOf(
            "POST /api/v1/sandbox/instances/sb-1/pause", "POST /api/v1/sandbox/instances/sb-2/resume",
            "POST /api/v1/sandbox/instances/sb-1/fork", "POST /api/v1/sandbox/instances/sb-1/snapshot",
            "DELETE /api/v1/sandbox/instances/sb-1", "POST /api/v1/sandbox/instances/sb-1/ports",
            "POST /api/v1/sandbox/instances/sb-1/ports/8080/preview-links", "POST /api/v1/orgs/org-1/workspaces/ws-2/start",
            "POST /api/v1/orgs/org-1/workspaces/ws-1/stop", "POST /api/v1/workstations/wst-2/wake",
            "POST /api/v1/workstations/wst-1/sleep", "POST /api/v1/orgs/org-1/build/leases/ls-7f2c9a10/renew",
            "POST /api/v1/orgs/org-1/build/leases/ls-7f2c9a10/release",
        )) assertTrue(c in calls, c)
        assertEquals(3600L, fake.requests.first { it.path.endsWith("/renew") }.json().long("ttl_seconds"))
    }

    @Test
    fun streamedOutputResumesAfterADroppedConnection() = FakeSandscale().use { fake ->
        fake.sseDropAfter = 1
        fake.execExit = 3
        val out = StringBuilder()
        val end = fake.session().api.streamRun("sb-1", "run-live", { false }) { err, t -> out.append(if (err) "E:" else "O:").append(t) }
        assertEquals("O:building...\nE:warning: unused variable\nO:PASS\n", out.toString())
        assertEquals(3, end?.exitCode)
        val logs = fake.requests.filter { it.path.endsWith("/logs") }
        assertEquals(2, logs.size)
        assertEquals("1", logs[1].query["from_chunk"])
    }

    @Test
    fun workspaceRoutesNeedAnOrganization() = FakeSandscale().use { fake ->
        val e = assertThrows<SandscaleApiException> { fake.session(org = null).api.workspaces() }
        assertEquals("no_organization", e.code)
        assertFalse(fake.requests.any { it.path.contains("/workspaces") })
    }

    @Test
    fun jsonRoundTrip() {
        val v = mapOf("a" to listOf(1, 2.5, true, null), "s" to "quote \" slash \\ line\n tab\t \u0001 \u2028")
        assertEquals(v.toString().length > 0, true)
        val back = Json.parse(Json.write(v)) as Map<*, *>
        assertEquals(v["s"], back["s"])
        assertEquals(listOf(1L, 2.5, true, null), back["a"])
        assertThrows<IllegalArgumentException> { Json.parse("[".repeat(300) + "]".repeat(300)) }
        assertThrows<IllegalArgumentException> { Json.parse("{\"a\":1} x") }
        assertEquals(emptyMap<String, Any?>(), Json.obj("not json"))
    }
}
