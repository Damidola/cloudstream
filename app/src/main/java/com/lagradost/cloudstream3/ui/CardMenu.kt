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
import androidx.core.widget.TextViewCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.search.cardTitle
import com.lagradost.cloudstream3.ui.shorts.LikedVideos
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.txt

/** The small menu of a video, right above the button that opens it */
object CardMenu {
    class Entry(
        @DrawableRes val icon: Int, val text: String, val isSelected: Boolean = false,
        val onClick: () -> Unit
    )

    fun show(activity: Activity, anchor: Rect?, title: String?, entries: List<Entry>) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val root = ScrollView(activity).apply { addView(list) }
        val dialog = anchoredDialog(activity, root, anchor, widthDp = 230)
        val normal = activity.colorFromAttribute(R.attr.textColor)
        val selected = activity.colorFromAttribute(R.attr.colorPrimary)
        if (title != null) list.addView(TextView(activity).apply {
            text = title
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textSize = 12f
            setTextColor(activity.colorFromAttribute(R.attr.grayTextColor))
            setPadding(dp(16), dp(6), dp(16), dp(4))
        })
        for (entry in entries) list.addView(TextView(activity).apply {
            val color = if (entry.isSelected) selected else normal
            text = entry.text
            textSize = 15f
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            compoundDrawablePadding = dp(14)
            setCompoundDrawablesRelativeWithIntrinsicBounds(entry.icon, 0, 0, 0)
            TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(color))
            setBackgroundResource(rippleOf(activity))
            setOnClickListener {
                dialog.dismissSafe()
                entry.onClick()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
        dialog.show()
    }

    private fun rippleOf(context: Context) = TypedValue().also {
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
    }.resourceId

    /** The lists of the library. A touch on the one that it is in takes it out again. */
    private fun statusEntries(
        context: Context, current: WatchType, onSelect: (WatchType) -> Unit
    ) = WatchType.optionsFor(current).filter { it != WatchType.NONE }.map { type ->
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

    private fun likeEntry(context: Context, card: SearchResponse): Entry {
        val isLiked = LikedVideos.isLiked(card)
        return Entry(
            R.drawable.shorts_24, context.getString(R.string.type_tiktok), isLiked
        ) { LikedVideos.set(card, !isLiked) }
    }

    /** After the favourites */
    private fun List<Entry>.withLike(context: Context, card: SearchResponse?) =
        if (card == null) this else take(1) + likeEntry(context, card) + drop(1)

    /** For a card that is not open */
    fun showFor(activity: Activity, anchor: Rect?, card: SearchResponse, viewModel: ResultViewModel2) {
        val entries = statusEntries(activity, viewModel.statusOf(card)) {
            viewModel.setStatus(card, it, activity)
        }.withLike(activity, card)
        show(
            activity, anchor, cardTitle(card.name), entries + listOf(
                Entry(R.drawable.ic_outline_info_24, activity.getString(R.string.home_more_info)) {
                    activity.loadSearchResult(card)
                },
                Entry(R.drawable.ic_link_24, activity.getString(R.string.card_copy_link)) {
                    clipboardHelper(txt(R.string.result_copy_link), card.url)
                }
            )
        )
    }

    /** For the page of a video */
    fun showLists(
        activity: Activity, anchor: Rect?, current: WatchType, card: SearchResponse?,
        onSelect: (WatchType) -> Unit
    ) = show(
        activity, anchor, null,
        statusEntries(activity, current, onSelect).withLike(activity, card)
    )
}
