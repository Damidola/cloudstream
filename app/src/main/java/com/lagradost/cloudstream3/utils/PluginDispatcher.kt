package com.lagradost.cloudstream3.utils

import android.os.Process
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Reading the pages of many sites takes all of the processor. With a lower priority the plugins
 * only get what is left after drawing the screen, and there are never too many at once. */
val pluginDispatcher: CoroutineDispatcher by lazy {
    val number = AtomicInteger(0)
    Executors.newFixedThreadPool(PLUGIN_THREADS) { work ->
        Thread({
            // One more would put it in the group for the background, which is a lot slower
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND - 1)
            work.run()
        }, "Plugin-${number.incrementAndGet()}").apply { isDaemon = true }
    }.asCoroutineDispatcher()
}

/** More than the processor has, as most of the time they wait for the site */
private const val PLUGIN_THREADS = 12
