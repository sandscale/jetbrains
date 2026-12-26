// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide

/**
 * Runs the fake Sandscale server of the tests on a fixed loopback port, for trying the plugin in a
 * sandbox IDE without an account: `./gradlew :core:fakeServer -Pport=18475`. Point Settings, Tools,
 * Sandscale at http://127.0.0.1:18475 (API and sign-in) and sign in with a code; the fake approves
 * it. It holds sample data only.
 */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 18475
    val fake = FakeSandscale(port)
    fake.validAccess.add("access-device")
    fake.validAccess.add("access-browser")
    println("Fake Sandscale on ${fake.url}")
    Thread.currentThread().join()
}
