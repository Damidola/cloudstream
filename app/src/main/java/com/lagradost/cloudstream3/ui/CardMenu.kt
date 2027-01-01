package com.lagradost.cloudstream3.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.TextViewCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.shorts.LikedVideos
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe

/** The small menu of a video, right above the button that opens it */
object CardMenu {
    class Entry(
        @DrawableRes val icon: Int, val text: String, val isSelected: Boolean = false,
        val onClick: () -> Unit
    )

    private const val TEXT_SP = 14f
    private const val ICON_DP = 18
    private const val SPACE_DP = 12
    private const val ROW_DP = 38

    fun show(activity: Activity, anchor: Rect?, entries: List<Entry>, onDismiss: (() -> Unit)? = null) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(3), 0, dp(3))
        }
        val root = ScrollView(activity).apply { addView(list) }
        val paint = TextView(activity).apply { textSize = TEXT_SP }.paint
        // Only as wide as the longest text
        val width = (entries.maxOfOrNull { paint.measureText(it.text) } ?: 0f) / density +
                ICON_DP + 3 * SPACE_DP + 4
        val dialog = anchoredDialog(
            activity, root, anchor,
            widthDp = width.toInt().coerceIn(140, 280),
            dimAmount = 0f,
            border = true
        )
        val normal = activity.colorFromAttribute(R.attr.textColor)
        val selected = activity.colorFromAttribute(R.attr.colorPrimary)
        for (entry in entries) list.addView(TextView(activity).apply {
            val color = if (entry.isSelected) selected else normal
            text = entry.text
            textSize = TEXT_SP
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(SPACE_DP), 0, dp(SPACE_DP), 0)
            compoundDrawablePadding = dp(SPACE_DP)
            setCompoundDrawablesRelative(
                AppCompatResources.getDrawable(activity, entry.icon)
                    ?.apply { setBounds(0, 0, dp(ICON_DP), dp(ICON_DP)) }, null, null, null
            )
            TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(color))
            setBackgroundResource(rippleOf(activity))
            setOnClickListener {
                dialog.dismissSafe()
                entry.onClick()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_DP)))
        if (onDismiss != null) dialog.setOnDismissListener { onDismiss() }
        dialog.show()
    }

    private fun rippleOf(context: Context) = TypedValue().also {
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
    }.resourceId

    /** The lists of the library. A touch on the one that it is in takes it out again. */
    private fun statusEntries(
        context: Context, current: WatchType, hasPlan: Boolean = true, onSelect: (WatchType) -> Unit
    ) = WatchType.optionsFor(current).filter {
        it != WatchType.NONE && (hasPlan || it != WatchType.PLANTOWATCH || it == current)
    }.map { type ->
        Entry(
            when (type) {
                WatchType.WATCHING -> if (type == current) R.drawable.ic_baseline_favorite_24
                else R.drawable.ic_baseline_favorite_border_24

                WatchType.HIDDEN -> R.drawable.visibility_off_24px
                else -> if (type == current) R.drawable.ic_baseline_bookmark_24
                else R.drawable.ic_baseline_bookmark_border_24
            },
            context.getString(type.stringRes), type == current
        ) { onSelect(if (type == current) WatchType.NONE else type) }
    }

    /** @param onLike Before it gets there */
    private fun likeEntry(
        context: Context, card: SearchResponse, onLike: () -> Unit = {}
    ): Entry {
        val isLiked = LikedVideos.isLiked(card)
        return Entry(
            R.drawable.shorts_24, context.getString(R.string.type_tiktok), isLiked
        ) {
            if (!isLiked) onLike()
            LikedVideos.set(card, !isLiked)
        }
    }

    /** After the favourites */
    private fun List<Entry>.withLike(
        context: Context, card: SearchResponse?, onLike: () -> Unit = {}
    ) = if (card == null) this else take(1) + likeEntry(context, card, onLike) + drop(1)

    /** For a card that is not open */
    fun showFor(activity: Activity, anchor: Rect?, card: SearchResponse, viewModel: ResultViewModel2) {
        // Videos are moved from one list to another in the library
        val isLibrary = card is SyncAPI.LibraryItem
        val entries = statusEntries(
            activity, viewModel.statusOf(card), isLibrary || PlusSettings.planInMenu
        ) {
            viewModel.setStatus(card, it, activity)
        }.withLike(activity, card.takeIf { isLibrary && LikedVideos.isLiked(it) })
        show(
            activity, anchor, entries + listOf(
                Entry(R.drawable.ic_outline_info_24, activity.getString(R.string.home_more_info)) {
                    activity.loadSearchResult(card)
                }
            )
        )
    }

    /** For the page of a video */
    fun showLists(
        activity: Activity, anchor: Rect?, current: WatchType, card: SearchResponse?,
        onDismiss: (() -> Unit)? = null,
        onSelect: (WatchType) -> Unit
    ) = show(
        activity, anchor,
        statusEntries(activity, current, onSelect = onSelect).withLike(activity, card) {
            if (current != WatchType.NONE) onSelect(WatchType.NONE)
        },
        onDismiss = onDismiss
    )
}
