package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.utils.alive
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.library.LibraryFragment
import com.lagradost.cloudstream3.ui.search.SearchFragment
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.shorts.ShortsFragment
import com.lagradost.cloudstream3.utils.DataStore.getDefaultSharedPrefs
import com.lagradost.cloudstream3.utils.DataStore.getSharedPrefs
import java.util.WeakHashMap

/** The tabs of a phone are made once and stay, with every cover and at the same place. Whoever
 * comes back to one sees exactly what was there, nothing is made or loaded again for it.
 * One for every activity, only used on the main thread. */
class KeptPages : FragmentFactory() {
    private companion object {
        /** The homepage is not here, it is always below the others */
        val TABS = setOf(
            SearchFragment::class.java.name, LibraryFragment::class.java.name,
            ShortsFragment::class.java.name,
            com.lagradost.cloudstream3.ui.download.DownloadFragment::class.java.name,
            com.lagradost.cloudstream3.ui.settings.SettingsFragment::class.java.name,
            com.lagradost.cloudstream3.ui.settings.SettingsFragment2::class.java.name
        )

        /** What is changed there may change how the tabs look, so these are made again if
         * something was */
        val SETTINGS = setOf(
            R.id.navigation_settings_player, R.id.navigation_settings_updates,
            R.id.navigation_settings_ui, R.id.navigation_settings_plus,
            R.id.navigation_settings_account, R.id.navigation_settings_general
        )

        /** Saved by the app itself, nothing looks different after it */
        val OWN = setOf("plus_last_tab", "plus_seen_videos", "plus_custom_home_totals_4", "plus_first_related_auto")

        /** The same, but nobody can tell if something was changed */
        val CHANGING = setOf(
            R.id.navigation_settings_providers, R.id.navigation_settings_extensions,
            R.id.navigation_settings_plugins, R.id.navigation_setup_language,
            R.id.navigation_setup_extensions, R.id.navigation_setup_provider_languages,
            R.id.navigation_setup_media, R.id.navigation_setup_layout
        )
    }

    private val tabs = HashMap<String, Fragment>()
    private val pages = WeakHashMap<BaseFragment<*>, Boolean>()
    private val extraDropCallbacks = WeakHashMap<Any, () -> Unit>()

    @Volatile
    var canKeep = true
        private set

    /** Android wants a new one whenever a tab is opened, but gets the one from before */
    override fun instantiate(classLoader: ClassLoader, className: String): Fragment {
        if (className !in TABS || !isLayout(PHONE)) return super.instantiate(classLoader, className)
        tabs[className]?.takeIf { it.host == null }?.let { return it }
        return super.instantiate(classLoader, className).also { tabs[className] = it }
    }

    fun isTab(page: Fragment) = tabs[page.javaClass.name] === page

    /** It was already opened or made before, so it does not have to be made again */
    fun isMade(className: String) = className in tabs

    fun keptCount(): Int = tabs.size

    /** The one that was made before, if nobody shows it right now */
    fun made(className: String) = tabs[className]?.takeIf { it.host == null }

    fun add(page: BaseFragment<*>) {
        pages[page] = true
    }

    fun addDropCallback(owner: Any, onDrop: () -> Unit) {
        extraDropCallbacks[owner] = onDrop
    }

    fun onOpened(destination: Int) {
        canKeep = destination !in CHANGING
        if (!canKeep) drop()
        watch(destination in SETTINGS)
    }

    private var watched = emptyList<SharedPreferences>()

    /** Android only keeps a weak reference to it */
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // Something may be saved from another thread at any time
        if (canKeep && key !in OWN) {
            canKeep = false
            Handler(Looper.getMainLooper()).post { drop() }
        }
    }

    private fun watch(isWatching: Boolean) {
        watched.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        watched = if (isWatching)
            context?.run { listOf(getSharedPrefs(), getDefaultSharedPrefs()) }.orEmpty()
        else emptyList()
        watched.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    /** Those that are not on screen are made again the next time */
    fun drop() {
        pages.alive().forEach { (page, _) -> page.dropPage() }
        extraDropCallbacks.alive().forEach { (_, cb) -> cb() }
    }

    /** The activity is closed */
    fun close() {
        canKeep = false
        watch(false)
        drop()
        tabs.clear()
    }
}

/** Lives as long as the views of a page. While another page is above it, it is only stopped, so
 * what has not changed is not shown again afterwards. */
class PageLifecycle : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    /** @param owner Only of this one time on screen */
    fun follow(view: View, owner: LifecycleOwner) {
        view.setViewTreeLifecycleOwner(this)
        owner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_DESTROY) registry.handleLifecycleEvent(event)
        })
    }

    fun close() {
        if (registry.currentState.isAtLeast(Lifecycle.State.CREATED))
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}
