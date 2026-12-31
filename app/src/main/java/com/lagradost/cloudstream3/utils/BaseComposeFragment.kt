package com.lagradost.cloudstream3.utils

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.createComposeView

abstract class BaseComposeFragment : Fragment(), Screen {
    private var keptComposeView: View? = null
    private var keptShape: List<Any>? = null
    private var pageLifecycle: com.lagradost.cloudstream3.ui.PageLifecycle? = null

    private fun isKeptTab(): Boolean =
        (activity as? com.lagradost.cloudstream3.MainActivity)?.pages?.isTab(this) == true

    private fun currentShape(): List<Any> = resources.configuration.run {
        listOf(orientation, screenWidthDp, fontScale, uiMode)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val existing = keptComposeView
        if (existing != null) {
            val composeAlive = (existing as? androidx.compose.ui.platform.ComposeView)?.hasComposition != false
            if (composeAlive && keptShape == currentShape()) {
                (existing.parent as? ViewGroup)?.let { parent ->
                    existing.clearAnimation()
                    parent.endViewTransition(existing)
                    parent.removeView(existing)
                }
                if (existing.parent == null) {
                    existing.alpha = 1f
                    existing.visibility = View.VISIBLE
                    return existing
                }
            }
            // Composition was disposed or configuration changed — recreate cleanly instead of showing a black screen.
            pageLifecycle?.close()
            pageLifecycle = null
            keptComposeView = null
            keptShape = null
        }
        val created = createComposeView(inflater, container, savedInstanceState)
        if (isKeptTab()) {
            val pl = com.lagradost.cloudstream3.ui.PageLifecycle()
            pageLifecycle = pl
            (created as? androidx.compose.ui.platform.ComposeView)?.setViewCompositionStrategy(
                androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnLifecycleDestroyed(pl)
            )
            keptComposeView = created
            keptShape = currentShape()
        }
        return created
    }

    override fun onDestroy() {
        pageLifecycle?.close()
        pageLifecycle = null
        keptComposeView = null
        keptShape = null
        super.onDestroy()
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
        pageLifecycle?.follow(view, viewLifecycleOwner)
        fixSystemBarsPadding(
            view,
            padLeft = isLayout(TV or EMULATOR),
            padBottom = isLandscape(),
            applyImmediately = applyInsetsImmediately
        )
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