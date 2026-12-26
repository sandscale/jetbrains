// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.jetbrains

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.Key
import dev.sandscale.ide.RunConsole
import dev.sandscale.ide.RunSpec
import dev.sandscale.ide.SandscaleRunner
import dev.sandscale.ide.runSpecFrom
import dev.sandscale.ide.ui.RunConfigForm
import org.jdom.Element
import java.io.OutputStream
import java.nio.file.Path
import javax.swing.JComponent

object SandscaleIcons {
    @JvmField val Sandscale = IconLoader.getIcon("/icons/sandscale.svg", SandscaleIcons::class.java)
}

/** Run | Edit Configurations | + | Run in Sandscale. */
class SandscaleRunConfigurationType : ConfigurationTypeBase(
    ID, "Run in Sandscale", "Run a command in a Sandscale sandbox with this project's files", SandscaleIcons.Sandscale,
) {
    init {
        addFactory(SandscaleConfigurationFactory(this))
    }

    companion object {
        const val ID = "SandscaleRun"
    }
}

class SandscaleConfigurationFactory(type: SandscaleRunConfigurationType) : ConfigurationFactory(type) {
    override fun getId(): String = SandscaleRunConfigurationType.ID

    override fun createTemplateConfiguration(project: Project): RunConfiguration =
        SandscaleRunConfiguration(project, this, "Run in Sandscale")
}

class SandscaleRunConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    RunConfigurationBase<RunConfigurationOptions>(project, factory, name) {
    var spec: RunSpec = RunSpec("")

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = SandscaleSettingsEditor()

    override fun checkConfiguration() {
        spec.validate()?.let { throw RuntimeConfigurationError(it) }
        if (!SandscaleService.get().session.auth.signedIn) throw RuntimeConfigurationError("Sign in to Sandscale in the Sandscale tool window first")
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        SandscaleRunState(environment, spec)

    override fun readExternal(element: Element) {
        super.readExternal(element)
        val e = element.getChild(XML) ?: return
        spec = runSpecFrom(e.attributes.associate { it.name to it.value })
    }

    override fun writeExternal(element: Element) {
        super.writeExternal(element)
        val e = Element(XML)
        spec.toMap().forEach { (k, v) -> e.setAttribute(k, v) }
        element.addContent(e)
    }

    companion object {
        private const val XML = "sandscale"
    }
}

class SandscaleSettingsEditor : SettingsEditor<SandscaleRunConfiguration>() {
    private val form = RunConfigForm()

    override fun resetEditorFrom(s: SandscaleRunConfiguration) = form.reset(s.spec)

    override fun applyEditorTo(s: SandscaleRunConfiguration) {
        s.spec = form.spec()
    }

    override fun createEditor(): JComponent = form
}

/** Runs the configuration: the IDE's console shows the box's output, the exit code is the command's. */
class SandscaleRunState(private val env: ExecutionEnvironment, private val spec: RunSpec) : RunProfileState {
    override fun execute(executor: Executor?, runner: ProgramRunner<*>): ExecutionResult {
        val console = TextConsoleBuilderFactory.getInstance().createBuilder(env.project).console
        val handler = SandscaleProcessHandler(spec, env.project.basePath?.let { Path.of(it) })
        console.attachToProcess(handler)
        return DefaultExecutionResult(console, handler)
    }
}

/** A process handler for a command that runs in Sandscale: Stop stops the command on the server. */
class SandscaleProcessHandler(private val spec: RunSpec, private val projectDir: Path?) : ProcessHandler() {
    @Volatile private var stopped = false
    private val runner = SandscaleRunner(SandscaleService.get().session.api)

    override fun startNotify() {
        super.startNotify()
        ApplicationManager.getApplication().executeOnPooledThread(Runnable {
            val console = object : RunConsole {
                override fun info(text: String) = out(text, ProcessOutputTypes.SYSTEM)
                override fun stdout(text: String) = out(text, ProcessOutputTypes.STDOUT)
                override fun stderr(text: String) = out(text, ProcessOutputTypes.STDERR)
            }
            val code = try {
                runner.run(spec, projectDir, console) { stopped }
            } catch (e: Exception) {
                out("Sandscale: ${e.message}\n", ProcessOutputTypes.STDERR)
                1
            }
            notifyProcessTerminated(code)
        })
    }

    private fun out(text: String, type: Key<*>) = notifyTextAvailable(text, type)

    override fun destroyProcessImpl() {
        stopped = true
        ApplicationManager.getApplication().executeOnPooledThread(Runnable { runner.cancel() })
    }

    override fun detachProcessImpl() {
        stopped = true
        notifyProcessDetached()
    }

    override fun detachIsDefault(): Boolean = false

    override fun getProcessInput(): OutputStream? = null
}
