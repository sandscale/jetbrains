// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.jetbrains

import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import dev.sandscale.ide.ui.TextDialogContent
import dev.sandscale.ide.ui.UiHost
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent

/** The views' [UiHost] in the IDE: pooled threads, Messages, the browser, the clipboard, balloons. */
class IdeUiHost(private val project: Project?) : UiHost {
    override fun <T> background(title: String, work: () -> T, done: (Result<T>) -> Unit) {
        val app = ApplicationManager.getApplication()
        app.executeOnPooledThread(
            Runnable {
                val result = runCatching(work)
                app.invokeLater({ done(result) }, ModalityState.any())
            },
        )
    }

    override fun confirm(title: String, message: String, yes: String): Boolean =
        Messages.showOkCancelDialog(project, message, title, yes, "Cancel", Messages.getQuestionIcon()) == Messages.OK

    override fun ask(title: String, message: String, initial: String): String? =
        Messages.showInputDialog(project, message, title, null, initial, null)

    override fun openUrl(url: String) = BrowserUtil.browse(url)

    override fun copy(text: String) = CopyPasteManager.getInstance().setContents(StringSelection(text))

    override fun notify(message: String, error: Boolean) {
        NotificationGroupManager.getInstance().getNotificationGroup("Sandscale")
            .createNotification(message, if (error) NotificationType.ERROR else NotificationType.INFORMATION)
            .notify(project)
    }

    override fun showText(title: String, text: String) {
        TextDialog(project, title, text, emptyList()).show()
    }
}

/** A dialog of selectable text with extra buttons (copy a configuration, open settings). */
class TextDialog(
    project: Project?,
    dialogTitle: String,
    private val text: String,
    private val extra: List<Pair<String, () -> Unit>>,
) : DialogWrapper(project) {
    init {
        title = dialogTitle
        setOKButtonText("Close")
        init()
    }

    override fun createCenterPanel(): JComponent = TextDialogContent(text)

    override fun createActions(): Array<Action> = extra.map { (label, run) ->
        object : AbstractAction(label) {
            override fun actionPerformed(e: ActionEvent?) = run()
        }
    }.toTypedArray<Action>() + okAction
}
