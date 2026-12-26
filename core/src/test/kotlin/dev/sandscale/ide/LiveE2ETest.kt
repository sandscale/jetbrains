// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Against a real Sandscale account (a test account): set SANDSCALE_E2E_TOKEN to an access token of a test
 * person (never committed, never printed), SANDSCALE_E2E_API and SANDSCALE_E2E_ISSUER to the API and sign-in
 * hosts of that account (default production) and optionally SANDSCALE_E2E_ORG. Skipped without a token. It reads the
 * lists, starts one builtin:base sandbox, runs a command with streamed output and stops it.
 */
class LiveE2ETest {
    @Test
    fun listsRunsAndStops() {
        val token = System.getenv("SANDSCALE_E2E_TOKEN").orEmpty()
        assumeTrue(token.isNotEmpty(), "SANDSCALE_E2E_TOKEN is not set")
        val endpoints = Endpoints(
            System.getenv("SANDSCALE_E2E_API") ?: Endpoints.DEFAULT_API_URL,
            System.getenv("SANDSCALE_E2E_ISSUER") ?: Endpoints.DEFAULT_ISSUER,
        )
        // The access token alone, bound to these hosts; the refresh token is not needed for one run.
        val store = MemoryTokenStore(StoredSession("unused", token, Instant.now().plusSeconds(3600), endpoints.iss, endpoints.api))
        val s = SandscaleSession(MemorySettings(endpoints, System.getenv("SANDSCALE_E2E_ORG")), store)
        if (s.settings.orgId == null) s.settings.orgId = s.api.organizations().let { o -> (o.firstOrNull { it.current } ?: o.first()).id }
        s.api.usage()
        s.api.sandboxes()
        s.api.workspaces()
        s.api.workstations()
        s.api.leases()
        val out = StringBuilder()
        val console = object : RunConsole {
            override fun info(text: String) {}
            override fun stdout(text: String) { out.append(text) }
            override fun stderr(text: String) { out.append(text) }
        }
        val code = SandscaleRunner(s.api).run(RunSpec("echo sandscale-jetbrains-e2e; exit 3", source = SourceMode.NONE, timeoutSeconds = 60), null, console) { false }
        assertEquals(3, code)
        assertTrue(out.contains("sandscale-jetbrains-e2e"))
    }
}
