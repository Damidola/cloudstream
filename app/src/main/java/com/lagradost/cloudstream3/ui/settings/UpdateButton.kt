package com.lagradost.cloudstream3.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.appcompat.widget.AppCompatImageView
import androidx.lifecycle.ViewModelProvider
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream4.viewmodels.GithubAction
import com.lagradost.cloudstream4.viewmodels.GithubState
import com.lagradost.cloudstream4.viewmodels.GithubUpdateDialogState
import com.lagradost.cloudstream4.viewmodels.GithubViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Updates the app with one press. Everything is shown in the button itself: a ring that fills
 * while it looks for an update, the percents of the download, and at the end a tick or "!". */
class UpdateButton @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {
    companion object {
        /** The button shows the result, so no dialog is needed */
        @Volatile
        var isQuiet = false
            private set

        private const val END_MS = 2600L
        private const val MIN_CHECK_MS = 900L
        private var pressedAt = 0L

        /** The result is wanted in a dialog */
        fun useDialog() {
            isQuiet = false
        }
    }

    private enum class Face { IDLE, CHECKING, DOWNLOADING, INSTALLING, DONE, ERROR }

    private var face = Face.IDLE
        set(value) {
            if (field == value) return
            field = value
            since = 0L
            invalidate()
        }
    private var percent = 0
    private var line = 0f
    private var moved = 0L
    private var since = 0L
    private var scope: CoroutineScope? = null

    private val color = context.colorFromAttribute(R.attr.textColor)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = this@UpdateButton.color
    }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@UpdateButton.color
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    init {
        scaleType = ScaleType.CENTER
        setImageResource(R.drawable.ic_update_app)
        setColorFilter(color)
        contentDescription = context.getString(R.string.update_app_now)
        setOnClickListener { press() }
    }

    private fun viewModel(): GithubViewModel? = safe {
        (context.getActivity() as? ComponentActivity)
            ?.let { ViewModelProvider(it)[GithubViewModel::class.java] }
    }

    private fun press() {
        // The result of the last time does not keep anybody from looking again
        if (face != Face.IDLE && face != Face.ERROR && face != Face.DONE) return
        val viewModel = viewModel() ?: return
        isQuiet = true
        pressedAt = SystemClock.uptimeMillis()
        percent = 0
        line = 0f
        face = Face.CHECKING
        viewModel.onAction(GithubAction.SearchForUpdate)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope?.cancel()
        scope = MainScope().also { scope ->
            scope.launch {
                var viewModel = viewModel()
                // Created with the first frame of the app
                while (viewModel == null) {
                    delay(500)
                    viewModel = viewModel()
                }
                forgetOld(viewModel)
                viewModel.state.collectLatest { show(it, viewModel) }
            }
        }
    }

    override fun onDetachedFromWindow() {
        scope?.cancel()
        scope = null
        super.onDetachedFromWindow()
    }

    /** The page was left before the button was done with its last result. Shown now it would look as
     * if there was a new one. */
    private fun forgetOld(viewModel: GithubViewModel) {
        // Pressed before the first frame, so it is about to look
        if (face != Face.IDLE) return
        val last = viewModel.state.value.dialog?.state
        if (last != GithubUpdateDialogState.NoUpdateFound && last !is GithubUpdateDialogState.Error)
            return
        isQuiet = false
        viewModel.onAction(GithubAction.Dismiss)
    }

    private suspend fun show(state: GithubState, viewModel: GithubViewModel) {
        val dialog = state.dialog
        val current = dialog?.state
        val new = when (current) {
            GithubUpdateDialogState.Loading ->
                if (dialog?.isFromUser == true) Face.CHECKING else Face.IDLE

            is GithubUpdateDialogState.DownloadProgress -> {
                val total = current.total?.takeIf { it > 0 }
                percent = if (total == null) 0
                else (current.progress * 100 / total).toInt().coerceIn(0, 100)
                when {
                    total == null -> Face.CHECKING
                    percent < 100 -> Face.DOWNLOADING
                    else -> Face.INSTALLING
                }
            }

            GithubUpdateDialogState.NoUpdateFound -> if (isQuiet) Face.DONE else Face.IDLE
            is GithubUpdateDialogState.Error -> if (isQuiet) Face.ERROR else Face.IDLE
            else -> Face.IDLE
        }
        // Too short to see otherwise
        val wait = pressedAt + MIN_CHECK_MS - SystemClock.uptimeMillis()
        if (new != Face.CHECKING && wait > 0) delay(wait)
        if (new == Face.ERROR && face != Face.ERROR) {
            val message = (current as? GithubUpdateDialogState.Error)?.error?.message
            showToast(message ?: context.getString(R.string.download_failed), Toast.LENGTH_LONG)
        }
        face = new
        if (new == Face.DONE || new == Face.ERROR) {
            val shown = pressedAt
            delay(END_MS)
            // Pressed again in the meantime
            if (pressedAt != shown) return
            isQuiet = false
            face = Face.IDLE
            viewModel.onAction(GithubAction.Dismiss)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (face == Face.IDLE) {
            super.onDraw(canvas)
            return
        }
        val x = width / 2f
        val y = height / 2f
        val dp = resources.displayMetrics.density
        val radius = 16 * dp
        ring.strokeWidth = 2.5f * dp

        if (face == Face.DONE || face == Face.ERROR) {
            ring.alpha = 255
            canvas.drawCircle(x, y, radius, ring)
            if (face == Face.DONE) {
                canvas.drawLine(x - 7 * dp, y + 0.5f * dp, x - 2 * dp, y + 5.5f * dp, ring)
                canvas.drawLine(x - 2 * dp, y + 5.5f * dp, x + 7 * dp, y - 5 * dp, ring)
            } else {
                canvas.drawLine(x, y - 7 * dp, x, y + 2 * dp, ring)
                canvas.drawPoint(x, y + 7 * dp, ring)
            }
            return
        }

        val now = SystemClock.uptimeMillis()
        ring.alpha = 80
        canvas.drawCircle(x, y, radius, ring)
        ring.alpha = 255
        if (face == Face.DOWNLOADING) {
            words.textSize = 11 * dp
            canvas.drawText(percent.toString(), x, y + 4 * dp, words)
            val target = percent * 3.6f
            line = if (target < line) target
            else line + (target - line) * minOf(1f, (now - moved) / 250f)
            moved = now
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, -90f, line, false, ring)
        } else {
            if (since == 0L) since = now
            val part = minOf(1f, (now - since) / 1200f)
            line = 0f
            moved = now
            canvas.drawArc(
                x - radius, y - radius, x + radius, y + radius,
                -90f, 360 * part * (2 - part), false, ring
            )
            canvas.save()
            canvas.scale(0.68f, 0.68f, x, y)
            super.onDraw(canvas)
            canvas.restore()
        }
        postInvalidateOnAnimation()
    }
}
