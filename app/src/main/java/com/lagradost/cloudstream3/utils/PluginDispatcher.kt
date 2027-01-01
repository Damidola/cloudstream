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

/** Searches for more recommendations of an open page do not wait behind the other pages */
val recommendationDispatcher: CoroutineDispatcher by lazy {
    val number = AtomicInteger(0)
    java.util.concurrent.ThreadPoolExecutor(
        12, 12, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    ) { work ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND - 1)
            work.run()
        }, "Recommendations-" + number.incrementAndGet()).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
}

/** Dedicated IO-bound pool for Shorts feed resolution so parallel source checks never queue behind
 * the 6-thread global [pluginDispatcher]. Core threads time out when idle. */
val shortsPluginDispatcher: CoroutineDispatcher by lazy {
    val number = AtomicInteger(0)
    java.util.concurrent.ThreadPoolExecutor(
        SHORTS_PLUGIN_THREADS, SHORTS_PLUGIN_THREADS, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    ) { work ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND - 1)
            work.run()
        }, "ShortsPlugin-" + number.incrementAndGet()).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
}

/** They do not wait for the sites, so with 35 of them more threads were not any faster. The rest
 * of the processor is for the screen. */
private const val PLUGIN_THREADS = 6
private const val SHORTS_PLUGIN_THREADS = 16
