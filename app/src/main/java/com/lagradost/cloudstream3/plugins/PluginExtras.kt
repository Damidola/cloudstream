package com.lagradost.cloudstream3.plugins

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.mvvm.logError
import kotlinx.coroutines.CancellationException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** What our plugins know in addition to the normal interface. All others do not have these methods,
 * so they are found by their name. */
object PluginExtras {
    private val methods = ConcurrentHashMap<Pair<Class<*>, String>, List<Method>>()

    private fun method(api: MainAPI, name: String, vararg types: Class<*>): Method? =
        methods.getOrPut(api.javaClass to name) {
            listOfNotNull(runCatching { api.javaClass.getMethod(name, *types) }.getOrNull())
        }.firstOrNull()

    /** Seconds, if the site has shown the length next to the video */
    fun lengthOf(apiName: String, url: String): Int? {
        val api = getApiFromNameNull(apiName) ?: return null
        val method = method(api, "videoLength", String::class.java) ?: return null
        return runCatching { method.invoke(api, url) as? Int }.getOrNull()?.takeIf { it > 0 }
    }

    /** How many videos a row of the homepage or a search has */
    suspend fun totalOf(api: MainAPI, query: String): Int? {
        val method = method(api, "videoTotal", String::class.java, Continuation::class.java)
            ?: return null
        return try {
            suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
                try {
                    method.invoke(api, query, continuation)
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            } as? Int
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            null
        }?.takeIf { it > 0 }
    }
}
