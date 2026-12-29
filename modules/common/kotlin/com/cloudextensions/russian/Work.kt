package com.cloudextensions.russian

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Reading a page takes the processor for longer than loading it. CloudStream+ has a few threads
 * for all extensions together that never take it away from the screen. Elsewhere it is the usual
 * one.
 */
object Work {
    val dispatcher: CoroutineDispatcher by lazy {
        val shared =
            runCatching {
                Class.forName("com.lagradost.cloudstream3.utils.PluginDispatcherKt")
                    .getMethod("getPluginDispatcher")
                    .invoke(null)
            }
        shared.getOrNull() as? CoroutineDispatcher ?: Dispatchers.IO
    }
}
