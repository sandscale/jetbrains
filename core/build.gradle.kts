// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

plugins {
    kotlin("jvm")
}

repositories {
    mavenCentral()
}

dependencies {
    // The IDE provides the Kotlin standard library at run time; core compiles against it only.
    compileOnly(kotlin("stdlib"))
    testImplementation(kotlin("stdlib"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
    // Screenshots only: FlatLaf draws the views as IntelliJ's Light and Darcula themes do.
    testImplementation("com.formdev:flatlaf:3.6.1")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
    systemProperty("sandscale.screenshots", providers.gradleProperty("screenshotsDir").orNull ?: "")
}

// A fake Sandscale server on loopback for trying the plugin without an account (see FakeServerMain.kt).
tasks.register<JavaExec>("fakeServer") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "dev.sandscale.ide.FakeServerMainKt"
    args = listOf(providers.gradleProperty("port").orElse("18475").get())
}
