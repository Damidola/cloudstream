package com.lagradost.cloudstream3.ui.settings

import android.animation.ValueAnimator
import android.os.Build
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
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
import kotlin.math.abs

/** Updates the app with one press. Everything is shown in the button itself: a ring around the
 * icon while it looks for an update, a ring that fills while it downloads, a ring that goes round
 * while it installs, and at the end a tick or "!". The icon keeps its size and place, and one
 * thing slowly takes the place of the other. */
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

        /** How long one thing takes to take the place of another */
        private const val FADE_MS = 220L

        /** One turn of the ring while it looks or installs */
        private const val TURN_MS = 1100L
        private const val TURN_SWEEP = 80f

        /** How fast the ring goes after the download */
        private const val FOLLOW_MS = 300f

        private const val RING_DP = 18f
        private const val STROKE_DP = 2.5f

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
            if (value == Face.DOWNLOADING) {
                share = 0f
                drawn = 0f
            }
            invalidate()
        }

    /** How much of the download is there, 0 to 1 */
    private var share = 0f

    /** What the ring shows, it goes after [share] */
    private var drawn = 0f
    private var moved = 0L
    private var scope: CoroutineScope? = null

    /** How much of each thing is shown, they add up to 1 */
    private val shown = FloatArray(Face.entries.size).also { it[Face.IDLE.ordinal] = 1f }
    private var fadedAt = 0L

    /** Where the turning ring is */
    private var turnFrom = 0L
    private var turnAngle = 0f

    private val color = context.colorFromAttribute(R.attr.textColor)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = this@UpdateButton.color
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
        share = 0f
        drawn = 0f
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
                share = if (total == null) 0f
                else (current.progress.toFloat() / total).coerceIn(0f, 1f)
                when {
                    total == null -> Face.CHECKING
                    share < 1f -> Face.DOWNLOADING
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

    /** Moves what is shown towards [face] */
    private fun fade(now: Long): Boolean {
        val target = face.ordinal
        if (shown[target] >= 1f && shown.indices.all { it == target || shown[it] <= 0f }) {
            fadedAt = 0L
            return false
        }
        val step = if (fadedAt == 0L) 0f else ((now - fadedAt) / FADE_MS.toFloat()).coerceIn(0f, 1f)
        fadedAt = now
        var moving = false
        for (index in shown.indices) {
            val wanted = if (index == target) 1f else 0f
            val difference = wanted - shown[index]
            if (abs(difference) <= step) shown[index] = wanted else {
                shown[index] += if (difference > 0) step else -step
                moving = true
            }
        }
        if (!moving) fadedAt = 0L
        return moving
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val moving = fade(now)
        val dp = resources.displayMetrics.density
        val x = width / 2f
        val y = height / 2f
        val radius = RING_DP * dp
        ring.strokeWidth = STROKE_DP * dp

        // The icon stays as it is, it only goes away for the tick or the "!"
        val icon = 1f - shown[Face.DONE.ordinal] - shown[Face.ERROR.ordinal]
        if (icon > 0.01f) {
            imageAlpha = (255 * icon).toInt().coerceIn(0, 255)
            super.onDraw(canvas)
        }

        var again = moving
        val turning = shown[Face.CHECKING.ordinal] + shown[Face.INSTALLING.ordinal]
        if (turning > 0.01f) {
            if (turnFrom == 0L) turnFrom = now
            turnAngle = ((now - turnFrom) % TURN_MS) * 360f / TURN_MS
            ring.alpha = (70 * turning).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, radius, ring)
            ring.alpha = (255 * turning).toInt().coerceIn(0, 255)
            canvas.drawArc(
                x - radius, y - radius, x + radius, y + radius,
                turnAngle - 90f, TURN_SWEEP, false, ring
            )
            // Only while somebody can see it move
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()) again = true
        } else turnFrom = 0L

        val download = shown[Face.DOWNLOADING.ordinal]
        if (download > 0.01f) {
            val target = if (face == Face.DOWNLOADING) share else 1f
            val before = drawn
            drawn += (target - drawn) * minOf(1f, (now - moved) / FOLLOW_MS)
            if (abs(target - drawn) < 0.002f) drawn = target
            if (drawn != before && drawn != target) again = true
            ring.alpha = (70 * download).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, radius, ring)
            ring.alpha = (255 * download).toInt().coerceIn(0, 255)
            canvas.drawArc(
                x - radius, y - radius, x + radius, y + radius, -90f, 360f * drawn, false, ring
            )
        }
        moved = now

        val done = shown[Face.DONE.ordinal]
        if (done > 0.01f) {
            ring.alpha = (255 * done).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, radius, ring)
            canvas.drawLine(x - 7 * dp, y + 0.5f * dp, x - 2 * dp, y + 5.5f * dp, ring)
            canvas.drawLine(x - 2 * dp, y + 5.5f * dp, x + 7 * dp, y - 5 * dp, ring)
        }
        val error = shown[Face.ERROR.ordinal]
        if (error > 0.01f) {
            ring.alpha = (255 * error).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, radius, ring)
            canvas.drawLine(x, y - 7 * dp, x, y + 2 * dp, ring)
            canvas.drawPoint(x, y + 7 * dp, ring)
        }

        if (again) postInvalidateOnAnimation()
    }
}
