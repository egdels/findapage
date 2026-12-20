// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage.desktop

import javafx.application.Platform
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/** Runs coroutines on the thread of the window. */
object Fx : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: java.lang.Runnable) = Platform.runLater(block)
}
