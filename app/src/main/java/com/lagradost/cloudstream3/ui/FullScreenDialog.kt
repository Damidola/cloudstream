package com.lagradost.cloudstream3.ui

import android.app.Activity
import android.app.Dialog
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.lagradost.cloudstream3.R

/** A page of its own that can be opened from everywhere, also above other dialogs */
fun fullScreenDialog(activity: Activity, root: View): Dialog {
    val dialog = object : Dialog(activity, R.style.DialogFullscreenPlayer) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            TouchPoint.remember(event)
            return super.dispatchTouchEvent(event)
        }
    }
    dialog.setContentView(root)
    dialog.window?.apply {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
        )
        view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
        WindowInsetsCompat.CONSUMED
    }
    return dialog
}
