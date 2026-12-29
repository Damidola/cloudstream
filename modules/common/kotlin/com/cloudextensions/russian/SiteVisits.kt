package com.cloudextensions.russian

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.network.WebViewResolver
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val VISIT_MS = 14_000L
private const val WAIT_MS = 9_000L
private const val AGAIN_SECONDS = 20L

/**
 * Some sites want their page to be open in a browser with scripts and cookies before they answer.
 * The browser of the phone opens it then, once, and what it was given there is used for the rest.
 */
internal object SiteVisits {
    class Visit(val cookies: String, val agent: String)

    private class Entering(val job: Deferred<Boolean>, val since: Long = System.nanoTime()) {
        fun isRecent() = System.nanoTime() - since < TimeUnit.SECONDS.toNanos(AGAIN_SECONDS)
    }

    private val sites = listOf("ru.actor", "fuckingbear.com", "perdol.net")
    /** What the pages leave behind when they have let the browser in */
    private val passes = listOf("vh_h=", "cf_clearance=")

    private val visits = ConcurrentHashMap<String, Visit>()
    private val entering = ConcurrentHashMap<String, Entering>()
    private val open = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun site(host: String): String? = sites.firstOrNull { host == it || host.endsWith(".$it") }

    fun of(url: HttpUrl?): Visit? = url?.let { site(it.host) }?.let { visits[it] }

    fun of(url: String): Visit? = of(url.toHttpUrlOrNull())

    /** @param answers if the site gives its page now */
    suspend fun enter(address: String, answers: suspend () -> Boolean) {
        val site = address.toHttpUrlOrNull()?.let { site(it.host) } ?: return
        if (site in open) return
        val current =
            entering.compute(site) { _, old ->
                old?.takeIf { it.job.isActive || it.isRecent() }
                    ?: Entering(scope.async { tryEnter(site, address, answers) })
            }!!
        // The browser goes on when this takes too long, so the next request finds it ready
        withTimeoutOrNull(WAIT_MS) { current.job.await() }
    }

    /** It was let in before, but not anymore: another network or too long ago */
    suspend fun enterAgain(address: String, old: Visit, answers: suspend () -> Boolean): Boolean {
        val url = address.toHttpUrlOrNull()
        val site = url?.let { site(it.host) } ?: return false
        if (visits[site] === old) {
            open -= site
            enter(address, answers)
        }
        return visits[site].let { it != null && it !== old }
    }

    private suspend fun tryEnter(
        site: String,
        address: String,
        answers: suspend () -> Boolean,
    ): Boolean {
        val isIn =
            try {
                if (visits[site] == null) saved(address)?.let { visits[site] = it }
                answers() ||
                    browse(address, visits[site])?.let {
                        visits[site] = it
                        answers()
                    } == true
            } catch (_: Exception) {
                false
            } catch (_: LinkageError) {
                false
            } catch (_: NotImplementedError) {
                false
            }
        if (isIn) open += site
        return isIn
    }

    private fun cookies(address: String): String? =
        CookieManager.getInstance()?.getCookie(address)?.takeIf { text ->
            passes.any { it in text }
        }

    /** Android keeps the cookies when the app is closed */
    private fun saved(address: String): Visit? {
        val agent = agent() ?: return null
        return Visit(cookies(address) ?: return null, agent)
    }

    private fun agent(): String? =
        WebViewResolver.webViewUserAgent
            ?: runCatching {
                    WebSettings::class
                        .java
                        .getMethod("getDefaultUserAgent", Context::class.java)
                        .invoke(null, CloudStreamApp.context) as? String
                }
                .getOrNull()

    private suspend fun browse(address: String, old: Visit?): Visit? {
        fun isNew() = cookies(address).let { it != null && it != old?.cookies }
        WebViewResolver(
                interceptUrl = Regex(".^"),
                additionalUrls = listOf(Regex(".")),
                userAgent = null,
                useOkhttp = false,
                timeout = VISIT_MS,
            )
            .resolveUsingWebView(address) { isNew() }
        return if (isNew()) saved(address) else null
    }
}
