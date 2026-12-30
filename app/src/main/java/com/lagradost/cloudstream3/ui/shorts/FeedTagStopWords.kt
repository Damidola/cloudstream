package com.lagradost.cloudstream3.ui.shorts

import android.annotation.SuppressLint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.plugins.PluginExtras
import com.lagradost.cloudstream3.ui.StopWords
import com.lagradost.cloudstream3.ui.search.PluginSearchSettings
import com.lagradost.cloudstream3.ui.search.SearchFilters
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.PlusSettings
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private class TagTouchState {
    var site = ""
    var key = ""
    var original: List<String> = emptyList()
    var displayed: List<String> = emptyList()
    var selected: Int = -1
    var downX = 0f
    var downY = 0f
}

private val tagTouches = WeakHashMap<TextView, TagTouchState>()

/** The tag directly under the finger, not a neighboring one */
private fun tagAt(view: TextView, state: TagTouchState, touchX: Float, touchY: Float): Int {
    val layout = view.layout ?: return -1
    val x = touchX - view.totalPaddingLeft + view.scrollX
    val y = touchY - view.totalPaddingTop + view.scrollY
    if (layout.lineCount == 0) return -1
    val line = layout.getLineForVertical(y.toInt().coerceAtLeast(0))
    val lineStart = layout.getLineStart(line)
    var lineEnd = layout.getLineVisibleEnd(line)
    if (layout.getEllipsisCount(line) > 0) {
        lineEnd = min(lineEnd, lineStart + layout.getEllipsisStart(line))
    }
    val length = view.text.length
    val tolerance = 3f * view.resources.displayMetrics.density
    var best = -1
    var bestDistance = Float.MAX_VALUE
    var start = 0
    val path = Path()
    val bounds = RectF()
    for ((index, tag) in state.displayed.withIndex()) {
        val end = start + tag.length
        val from = max(start, lineStart)
        val to = min(min(end, lineEnd), length)
        if (from < to) {
            path.reset()
            layout.getSelectionPath(from, to, path)
            path.computeBounds(bounds, true)
            if (!bounds.isEmpty) {
                val distance = when {
                    x < bounds.left -> bounds.left - x
                    x > bounds.right -> x - bounds.right
                    else -> 0f
                }
                if (distance <= tolerance && distance < bestDistance) {
                    best = index
                    bestDistance = distance
                }
            }
        }
        start = end + 1
    }
    return best
}

/** A long press adds only the touched tag to the stop words of the plugin of this video.
 * Swipes and normal taps keep working as before. */
@SuppressLint("ClickableViewAccessibility")
internal fun bindTagStopWords(
    view: TextView, site: String, video: String, original: List<String>, displayed: List<String>
) {
    val existing = tagTouches[view]
    val state = existing ?: TagTouchState().also { tagTouches[view] = it }
    val key = site + "\n" + video
    if (state.key != key) state.selected = -1
    state.site = site
    state.key = key

    // Metadata can arrive while the finger is held down: keep the tag that was touched
    val held = state.original.getOrNull(state.selected)
    state.original = original
    state.displayed = displayed
    if (held != null) state.selected = original.indexOf(held)
    if (existing != null) return

    val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    view.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                state.downX = event.x
                state.downY = event.y
                state.selected = tagAt(v as TextView, state, event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - state.downX) > slop || abs(event.y - state.downY) > slop)
                    state.selected = -1
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> state.selected = -1
        }
        false
    }
    view.setOnLongClickListener { v ->
        val index = state.selected
        state.selected = -1
        val tag = state.original.getOrNull(index) ?: return@setOnLongClickListener true
        val word = tag.filterNot { it == '\n' || it == '\r' }
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").lowercase()
        if (word.isEmpty()) return@setOnLongClickListener true
        val source = state.site
        val settings = PluginSearchSettings[source]
        val words = if (settings.stopWords.any { it.equals(word, ignoreCase = true) }) settings.stopWords
        else settings.stopWords + word
        PluginSearchSettings[source] = settings.copy(
            stopWords = words,
            allowedWords = settings.allowedWords.filterNot { it.equals(word, ignoreCase = true) }
        )
        if (PluginExtras.isShortsSource(source) && !ShortsStopWords.active(source)) {
            PlusSettings.setShortsFilterFor(source, true)
        }
        SearchFilters.isUnfiltered = false
        StopWords.changed()
        Toast.makeText(
            v.context,
            v.context.getString(R.string.stop_words_tag_added, state.displayed.getOrNull(index) ?: word, siteTitle(source)),
            Toast.LENGTH_SHORT
        ).show()
        true
    }
}
