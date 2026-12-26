// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide.ui

import dev.sandscale.ide.SandscaleApiException
import java.time.Duration
import java.time.Instant

/**
 * What the views need from the IDE: background work, confirmations, the browser and the clipboard.
 * The plugin implements it with the IntelliJ Platform (progress, Messages, BrowserUtil,
 * notifications); tests run everything at once on the calling thread.
 */
interface UiHost {
    /** Runs [work] off the UI thread, then [done] on it with the result or the failure. */
    fun <T> background(title: String, work: () -> T, done: (Result<T>) -> Unit)
    fun confirm(title: String, message: String, yes: String): Boolean
    fun ask(title: String, message: String, initial: String): String?
    fun openUrl(url: String)
    fun copy(text: String)
    /** A quiet status message: a balloon in the IDE, never a modal dialog. */
    fun notify(message: String, error: Boolean = false)
    /** Shows text the person asked for (help, configuration to copy). */
    fun showText(title: String, text: String)
}

fun Throwable.userMessage(): String = (this as? SandscaleApiException)?.display() ?: message ?: javaClass.simpleName

/** "3 min ago", "in 2 h": times in the lists, relative to [now]. */
fun relative(t: Instant?, now: Instant): String {
    if (t == null) return ""
    val d = Duration.between(t, now)
    val future = d.isNegative
    val s = d.abs().seconds
    val text = when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60} min"
        s < 86400 -> "${s / 3600} h"
        else -> "${s / 86400} d"
    }
    return if (future) "in $text" else "$text ago"
}
