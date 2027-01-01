package com.lagradost.cloudstream3.utils

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.PageLifecycle
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.createComposeView

abstract class BaseComposeFragment : Fragment(), Screen {
    /**
     * Top-level phone Compose tabs (e.g. SettingsFragment2) can opt in to keeping their
     * ComposeView alive across tab switches using PageLifecycle + DisposeOnLifecycleDestroyed
     * so tapping Settings is instantaneous (<2ms) without breaking Back navigation from sub-screens.
     */
    protected open val keepsView: Boolean = false

    private var pageLifecycle: PageLifecycle? = null
    private var retainedTabView: View? = null
    private var keptShape: List<Any>? = null
    private var isShownAgain: Boolean = false

    private fun shape(): List<Any> = resources.configuration.run {
        listOf(orientation, screenWidthDp, fontScale, uiMode)
    }

    private fun takeKeptView(): View? {
        val v = retainedTabView ?: return null
        retainedTabView = null
        (v.parent as? ViewGroup)?.let { parent ->
            v.clearAnimation()
            parent.endViewTransition(v)
            parent.removeView(v)
        }
        val composeAlive = (v as? ComposeView)?.hasComposition != false
        if (v.parent != null || keptShape != shape() || !composeAlive) {
            closeKeptPage()
            return null
        }
        v.alpha = 1f
        v.visibility = View.VISIBLE
        return v
    }

    private fun closeKeptPage() {
        pageLifecycle?.close()
        pageLifecycle = null
    }

    fun dropPage() {
        if (retainedTabView == null) return
        retainedTabView = null
        closeKeptPage()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        if (keepsView && isLayout(PHONE)) {
            val old = takeKeptView()
            if (old != null) {
                isShownAgain = true
                return old
            }
        }
        isShownAgain = false
        val created = createComposeView(inflater, container, savedInstanceState)
        if (keepsView && isLayout(PHONE)) {
            val pages = (activity as? MainActivity)?.pages
            if (pages != null) {
                val lifecycle = PageLifecycle()
                pageLifecycle = lifecycle
                pages.addDropCallback(this) { dropPage() }
                (created as? ComposeView)?.setViewCompositionStrategy(
                    ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycle)
                )
            }
        }
        return created
    }

    protected open val applyInsetsImmediately: Boolean = false

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        this.view?.let { view ->
            fixSystemBarsPadding(
                view,
                padLeft = isLayout(TV or EMULATOR),
                padBottom = isLandscape(),
                applyImmediately = applyInsetsImmediately
            )
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (keepsView && isLayout(PHONE)) {
            pageLifecycle?.follow(view, viewLifecycleOwner)
        }
        view.clearAnimation()
        view.alpha = 1f
        view.visibility = View.VISIBLE
        if (!isShownAgain) {
            fixSystemBarsPadding(
                view,
                padLeft = isLayout(TV or EMULATOR),
                padBottom = isLandscape(),
                applyImmediately = applyInsetsImmediately
            )
        }
    }

    override fun onDestroyView() {
        val currentView = view
        super.onDestroyView()
        if (keepsView && isLayout(PHONE) && currentView != null && pageLifecycle != null &&
            (activity as? MainActivity)?.pages?.canKeep == true
        ) {
            retainedTabView = currentView
            keptShape = shape()
        } else {
            retainedTabView = null
            closeKeptPage()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if ((activity as? MainActivity)?.pages?.isTab(this) != true) dropPage()
    }
}

abstract class BaseDialogComposeFragment : DialogFragment(), Screen {
    var systemBarsAddPadding = isLayout(TV or EMULATOR)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = createComposeView(inflater, container, savedInstanceState)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dialog?.window?.decorView?.let { view ->
            fixSystemBarsPadding(
                view,
                padLeft = systemBarsAddPadding,
                padBottom = systemBarsAddPadding || isLandscape()
            )
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setWindowAnimations(R.style.DialogFullscreenPlayer)
    }

    override fun getTheme(): Int {
        return R.style.DialogFullscreenPlayer
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        dialog?.window?.decorView?.let { view ->
            fixSystemBarsPadding(
                view,
                padLeft = systemBarsAddPadding,
                padBottom = systemBarsAddPadding || isLandscape()
            )
        }
    }
}
