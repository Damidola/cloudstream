package com.cloudextensions.russian

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.network.WebViewResolver
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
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

    /** The pass is only good for the address of the phone that the browser had: a phone has two */
    enum class Route(val dns: Dns?) {
        ANY(null),
        IPV6(only { it !is Inet4Address }),
        IPV4(only { it is Inet4Address }),
    }

    private val routes = ConcurrentHashMap<String, Route>()
    /** Why a site does not open, for the person who looks at the test of the plugins */
    private val reasons = ConcurrentHashMap<String, String>()

    fun dns(url: HttpUrl): Dns? = site(url.host)?.let { routes[it] }?.dns

    private fun only(wanted: (InetAddress) -> Boolean): Dns =
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).let { all -> all.filter(wanted).ifEmpty { all } }
        }

    private val visits = ConcurrentHashMap<String, Visit>()
    private val entering = ConcurrentHashMap<String, Entering>()
    private val open = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun site(host: String): String? = sites.firstOrNull { host == it || host.endsWith(".$it") }

    fun of(url: HttpUrl?): Visit? = url?.let { site(it.host) }?.let { visits[it] }

    fun of(url: String): Visit? = of(url.toHttpUrlOrNull())

    /**
     * @param answers 0 if the site gives its page now, otherwise the code of its refusal
     * @throws ErrorLoadingException if it lets nobody in, any other request would only take time
     */
    suspend fun enter(address: String, answers: suspend () -> Int) {
        val site = address.toHttpUrlOrNull()?.let { site(it.host) } ?: return
        if (site in open) return
        val current =
            entering.compute(site) { _, old ->
                old?.takeIf { it.job.isActive || it.isRecent() }
                    ?: Entering(scope.async { tryEnter(site, address, answers) })
            }!!
        // The browser goes on when this takes too long, so the next request finds it ready
        val isIn = withTimeoutOrNull(WAIT_MS) { current.job.await() }
        if (isIn == true) return
        throw ErrorLoadingException(
            if (isIn == null) "$site: сайт ещё открывается в браузере телефона, повтори запрос"
            else "$site: " + (reasons[site] ?: "сайт не отвечает")
        )
    }

    /** It was let in before, but not anymore: another network or too long ago */
    suspend fun enterAgain(address: String, old: Visit, answers: suspend () -> Int): Boolean {
        val url = address.toHttpUrlOrNull()
        val site = url?.let { site(it.host) } ?: return false
        if (visits[site] === old) {
            open -= site
            enter(address, answers)
        }
        return visits[site].let { it != null && it !== old }
    }

    private suspend fun tryEnter(site: String, address: String, answers: suspend () -> Int): Boolean {
        val isIn =
            try {
                if (visits[site] == null) saved(address)?.let { visits[site] = it }
                val code = answers()
                when {
                    code == 0 -> true
                    visits[site] != null && isLetIn(site, answers) -> true
                    else -> {
                        val visit = browse(site, address)
                        if (visit == null) {
                            reasons[site] = "браузер телефона не получил пропуск сайта (код $code)"
                            false
                        } else {
                            visits[site] = visit
                            isLetIn(site, answers)
                        }
                    }
                }
            } catch (e: Exception) {
                reasons[site] = "сайт не отвечает (${e.javaClass.simpleName})"
                false
            } catch (_: LinkageError) {
                false
            } catch (_: NotImplementedError) {
                false
            }
        if (isIn) open += site
        return isIn
    }

    private suspend fun isLetIn(site: String, answers: suspend () -> Int): Boolean {
        var code = 0
        for (route in Route.entries) {
            routes[site] = route
            code = answers()
            if (code == 0) return true
        }
        routes -= site
        reasons[site] = "сайт не принял пропуск браузера (код $code)"
        return false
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

    private suspend fun browse(site: String, address: String): Visit? {
        // The page only hands out a new pass to those who have none
        for (pass in passes) for (domain in listOf("; Domain=$site", "")) {
            CookieManager.getInstance()?.setCookie(address, "$pass; Path=/; Max-Age=0; Secure$domain")
        }
        WebViewResolver(
                interceptUrl = Regex(".^"),
                additionalUrls = listOf(Regex(".")),
                userAgent = null,
                useOkhttp = false,
                timeout = VISIT_MS,
            )
            .resolveUsingWebView(address) { cookies(address) != null }
        return saved(address)
    }
}
