// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

rootProject.name = "sandscale-jetbrains"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// core: the API client, sign-in, run logic and the tool window's Swing views. It needs only Maven
// Central, so it builds and tests anywhere.
// plugin: the IntelliJ Platform glue. It downloads the IDE it compiles against from JetBrains'
// repositories; pass -PcoreOnly=true where those cannot be reached.
include("core")
if (providers.gradleProperty("coreOnly").orNull != "true") {
    include("plugin")
}
