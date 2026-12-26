// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm")
    id("org.jetbrains.intellij.platform") version "2.10.2"
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// -PlocalPlatformPath=/path/to/an/installed/IDE builds against that IDE instead of downloading one.
val localPlatformPath = providers.gradleProperty("localPlatformPath")

dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.opentest4j:opentest4j:1.3.0")
    intellijPlatform {
        if (localPlatformPath.isPresent) {
            local(localPlatformPath.get())
        } else {
            intellijIdeaCommunity("2025.2.6.1")
        }
        pluginVerifier()
        // The IDE's own lib/testFramework.jar: no extra download.
        testFramework(TestFrameworkType.Bundled)
    }
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    buildSearchableOptions = false
    // No GUI Designer forms and no Java @NotNull to instrument (Kotlin checks its own nullability).
    instrumentCode = false
    pluginConfiguration {
        id = "dev.sandscale.jetbrains"
        name = "Sandscale"
        version = project.version.toString()
        ideaVersion {
            sinceBuild = "252"
        }
        changeNotes = """
            <p>First release: browser sign-in, the Sandscale tool window (sandboxes, workspaces,
            workstations, build host leases), the Run in Sandscale run configuration, opening a
            workspace in JetBrains Gateway and connecting your AI assistant to the Sandscale MCP server.</p>
        """.trimIndent()
    }
    // Signing and publishing read their secrets from the environment of the release job only;
    // without them buildPlugin still produces an unsigned zip.
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing {
        token = providers.environmentVariable("JETBRAINS_TOKEN")
    }
    pluginVerification {
        // -PverifyOffline=true: no Marketplace downloads (for networks that reach only the IDE hosts).
        if (providers.gradleProperty("verifyOffline").orNull == "true") {
            freeArgs = listOf("-offline")
        }
        ides {
            // The build target by default; -PverifyRecommended=true checks JetBrains' recommended
            // list of IDEs too (it is read from jb.gg).
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2025.2.6.1")
            if (providers.gradleProperty("verifyRecommended").orNull == "true") {
                recommended()
            }
        }
    }
}

tasks {
    buildPlugin {
        archiveBaseName = "sandscale-jetbrains"
    }
    jar {
        from(rootProject.file("LICENSE")) {
            into("META-INF")
        }
    }
}
