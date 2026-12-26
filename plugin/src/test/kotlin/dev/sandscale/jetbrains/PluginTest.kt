// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.jetbrains

import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.sandscale.ide.Endpoints
import dev.sandscale.ide.RunSpec
import dev.sandscale.ide.SourceMode
import org.jdom.Element

/** The plugin layer inside a real (headless) IntelliJ Platform: registration, settings, run configuration. */
class PluginTest : BasePlatformTestCase() {
    fun testExtensionsAreRegistered() {
        val type = ConfigurationTypeUtil.findConfigurationType(SandscaleRunConfigurationType::class.java)
        assertEquals("Run in Sandscale", type.displayName)
        assertEquals(1, type.configurationFactories.size)
        assertNotNull(com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup("Sandscale"))
        assertNotNull(com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("Sandscale.ConnectAi"))
        assertNotNull(ToolWindowManager.getInstance(project))
    }

    fun testRunConfigurationSurvivesTheProjectFile() {
        val type = ConfigurationTypeUtil.findConfigurationType(SandscaleRunConfigurationType::class.java)
        val config = type.configurationFactories[0].createTemplateConfiguration(project) as SandscaleRunConfiguration
        config.spec = RunSpec("go test ./...", "builtin:go", SourceMode.CLONE, "acme/shop", 900, "", true, mapOf("GOFLAGS" to "-count=1"), listOf("big/**"))
        val element = Element("configuration")
        config.writeExternal(element)
        val again = type.configurationFactories[0].createTemplateConfiguration(project) as SandscaleRunConfiguration
        again.readExternal(element)
        assertEquals(config.spec, again.spec)
        assertNull("no token or secret attribute is written", element.getChild("sandscale").getAttribute("token"))
    }

    fun testSettingsDefaultToProductionAndRefuseAnInvalidHost() {
        val settings = SandscaleSettings()
        assertEquals(Endpoints(), settings.endpoints)
        settings.loadState(SandscaleSettings.Data().apply { apiUrl = "http://api.example.com" })
        assertEquals("an invalid stored host falls back to production", Endpoints(), settings.endpoints)
    }

    fun testSignedOutByDefault() {
        // A fresh test application has no stored session.
        assertFalse(SandscaleService.get().session.auth.signedIn)
    }
}
