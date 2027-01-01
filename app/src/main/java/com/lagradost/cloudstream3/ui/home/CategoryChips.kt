
package com.lagradost.cloudstream3.ui.home

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

internal fun Context.chipDp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

private fun Context.chipColor(attr: Int): Int {
    val tv = TypedValue()
    return if (theme.resolveAttribute(attr, tv, true)) tv.data else Color.WHITE
}

internal const val CHIP_GAP_DP = 2

/** Sequential rows, so the chosen order of the categories stays as it is */
internal fun packChipRows(widths: List<Int>, available: Int, gap: Int): List<List<Int>> {
    val rows = ArrayList<List<Int>>()
    var row = ArrayList<Int>()
    var width = 0
    widths.forEachIndexed { index, value ->
        val chip = minOf(value, available)
        if (row.isNotEmpty() && width + gap + chip > available) {
            rows += row
            row = ArrayList()
            width = 0
        }
        width += (if (row.isEmpty()) 0 else gap) + chip
        row += index
    }
    if (row.isNotEmpty()) rows += row
    return rows
}

/** Packs at most [maxRows] rows lazily, stopping width measurement as soon as the limit is filled */
internal fun packChipRowsBounded(
    totalCount: Int,
    available: Int,
    gap: Int,
    maxRows: Int,
    widthAt: (Int) -> Int
): List<List<Int>> {
    if (totalCount <= 0 || maxRows <= 0) return emptyList()
    val rows = ArrayList<List<Int>>(minOf(maxRows, totalCount))
    var row = ArrayList<Int>()
    var width = 0
    for (index in 0 until totalCount) {
        val chip = minOf(widthAt(index), available)
        if (row.isNotEmpty() && width + gap + chip > available) {
            rows += row
            if (rows.size >= maxRows) return rows
            row = ArrayList()
            width = 0
        }
        width += (if (row.isEmpty()) 0 else gap) + chip
        row += index
    }
    if (row.isNotEmpty() && rows.size < maxRows) rows += row
    return rows
}

/** Process-wide cache of measured chip widths keyed by display density & fontScale */
internal object ChipWidthCache {
    private var lastKey: Long = Long.MIN_VALUE
    private val widths = HashMap<String, Int>(512)
    private val probePaint = TextPaint()

    private fun configKey(context: Context): Long {
        val dm = context.resources.displayMetrics
        val d = java.lang.Float.floatToRawIntBits(dm.density).toLong()
        val f = java.lang.Float.floatToRawIntBits(context.resources.configuration.fontScale).toLong()
        return (d shl 32) or (f and 0xffffffffL)
    }

    fun getOrMeasure(chip: CategoryChip, name: String, count: String): Int {
        if (count.isNotEmpty()) return chip.preferredWidth(name, count)
        val key = configKey(chip.context)
        if (key != lastKey) {
            widths.clear()
            lastKey = key
        }
        widths[name]?.let { return it }
        probePaint.set(chip.paint)
        probePaint.textSize = chip.baseSizePx
        val w = ceil(Layout.getDesiredWidth(name, probePaint)).toInt() + chip.paddingLeft + chip.paddingRight + 1
        widths[name] = w
        return w
    }
}

/** Rows of compact chips that together take the whole width */
internal class CategoryFlow @JvmOverloads constructor(
    context: Context, attrs: android.util.AttributeSet? = null
) : ViewGroup(context, attrs) {
    private val gap = context.chipDp(CHIP_GAP_DP)
    private var rows: List<List<View>> = emptyList()

    init {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = max(0, MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        val children = ArrayList<View>(childCount)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!child.isVisible) continue
            (child as? CategoryChip)?.fitWords(available)
            child.measure(
                MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            children += child
        }
        val packed = packChipRows(children.map { it.measuredWidth }, available, gap)
        var height = 0
        rows = packed.map { indices -> indices.map { children[it] } }
        rows.forEachIndexed { index, row ->
            val widths = row.map { it.measuredWidth }
            val natural = widths.sum()
            val extra = max(0, available - natural - gap * (row.size - 1))
            val lineHeight = row.maxOf { it.measuredHeight }
            var before = 0
            var cumulative = 0
            row.forEachIndexed { position, child ->
                cumulative += widths[position]
                val after = if (natural > 0) (extra.toLong() * cumulative / natural).toInt()
                    else extra * (position + 1) / row.size
                val width = widths[position] + after - before
                before = after
                child.measure(
                    MeasureSpec.makeMeasureSpec(minOf(width, available), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(lineHeight, MeasureSpec.EXACTLY)
                )
            }
            height += lineHeight + if (index > 0) gap else 0
        }
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(height + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var y = paddingTop
        for (row in rows) {
            var x = 0
            var lineHeight = 0
            for (child in row) {
                val left = if (rtl) r - l - paddingRight - x - child.measuredWidth else paddingLeft + x
                child.layout(left, y, left + child.measuredWidth, y + child.measuredHeight)
                x += child.measuredWidth + gap
                lineHeight = max(lineHeight, child.measuredHeight)
            }
            y += lineHeight + gap
        }
    }

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** Theme values shared by every chip in one dialog. */
internal class CategoryChipStyle(context: Context) {
    private fun color(context: Context, attr: Int): Int {
        var result = 0
        context.withStyledAttributes(attrs = intArrayOf(attr)) { result = getColor(0, 0) }
        return result
    }

    val primary = color(context, androidx.appcompat.R.attr.colorPrimary)
    val normalText = color(context, R.attr.textColor)
    val normalCount = color(context, R.attr.grayTextColor)
    val normalBackground = run {
        val bg = color(context, R.attr.boxItemBackground)
        if (ColorUtils.calculateLuminance(bg) < 0.01)
            ColorUtils.setAlphaComponent(normalText, 28)
        else bg
    }
    val selectedText =
        if (ColorUtils.calculateLuminance(primary) > 0.45) Color.BLACK else Color.WHITE
    val selectedCount = ColorUtils.setAlphaComponent(selectedText, 185)
    val normalStroke = ColorUtils.setAlphaComponent(normalText, 35)
    val baseSize = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics
    )
    val countSize = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 10.5f, context.resources.displayMetrics
    ).toInt()
    val minHeight = context.chipDp(22)
    val paddingHorizontal = context.chipDp(6)
    val paddingVertical = context.chipDp(2)
    val cornerRadius = context.chipDp(11).toFloat()
    val strokeWidth = max(1, context.chipDp(1))
    val pinnedStrokeWidth = max(2, context.chipDp(2))
    val regularTypeface: Typeface = Typeface.DEFAULT
    val boldTypeface: Typeface = Typeface.DEFAULT_BOLD
    val ripples = HashMap<Int, ColorStateList>()

    fun ripple(fg: Int): ColorStateList =
        ripples.getOrPut(fg) { ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 40)) }
}

internal const val CHIP_RENDER_BATCH = 48

/** Renders the first screen immediately and adds the rest once per frame. */
internal class ChipBatchRenderer(private val flow: ViewGroup) {
    private var generation = 0
    private var closed = false
    private var pending: Runnable? = null

    init {
        flow.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                pending?.let {
                    flow.removeCallbacks(it)
                    flow.postOnAnimation(it)
                }
            }

            override fun onViewDetachedFromWindow(v: View) = close()
        })
    }

    fun cancel() {
        generation++
        pending?.let { flow.removeCallbacks(it) }
        pending = null
    }

    fun close() {
        closed = true
        cancel()
    }

    fun render(indices: List<Int>, add: (Int) -> Unit, finish: () -> Unit = {}) {
        cancel()
        if (closed) return
        val token = generation
        val items = indices.toList()
        var next = 0

        fun append(): Boolean {
            val end = minOf(next + CHIP_RENDER_BATCH, items.size)
            while (next < end) add(items[next++])
            if (next < items.size) return true
            pending = null
            finish()
            return false
        }

        if (!append()) return
        val task = object : Runnable {
            override fun run() {
                if (closed || token != generation || !flow.isAttachedToWindow) return
                if (append()) flow.postOnAnimation(this)
            }
        }
        pending = task
        if (flow.isAttachedToWindow) flow.postOnAnimation(task)
    }
}

internal class CategoryChip(
    context: Context,
    sharedStyle: CategoryChipStyle? = null,
) : AppCompatTextView(context) {
    private val style = sharedStyle ?: CategoryChipStyle(context)
    private val primary = style.primary
    private val normalText = style.normalText
    private val normalCount = style.normalCount
    private val normalBackground = style.normalBackground
    private val selectedText = style.selectedText
    private val baseSize = style.baseSize
    internal val baseSizePx: Float get() = baseSize
    private var label = ""
    private var count = ""
    private var bound = false

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        typeface = style.regularTypeface
        includeFontPadding = false
        gravity = Gravity.CENTER
        minHeight = style.minHeight
        setPadding(style.paddingHorizontal, style.paddingVertical, style.paddingHorizontal, style.paddingVertical)
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        isClickable = true
        isFocusable = true
        stateListAnimator = null
    }

    fun content(name: String, count: String): SpannableStringBuilder {
        val text = SpannableStringBuilder(name)
        if (count.isNotEmpty()) {
            text.append("\u00A0 ")
            val start = text.length
            text.append(count.replace(' ', '\u00A0'))
            text.setSpan(
                AbsoluteSizeSpan(style.countSize), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            val countColor = if (isSelected) style.selectedCount else normalCount
            text.setSpan(ForegroundColorSpan(countColor), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text
    }

    private var triState = 0
    private var boundPinRank = 0

    fun bind(name: String, count: String, selected: Boolean) {
        bindState(name, count, if (selected) 1 else 0, 0)
    }

    /** 0 = neutral, 1 = included (accent), 2 = blocked/excluded (red); pinRank > 0 shows #1, #2... super-priority */
    fun bindState(name: String, count: String, state: Int, pinRank: Int = 0) {
        val selected = state == 1
        val blocked = state == 2
        val effectivePin = if (selected && pinRank > 0) pinRank else 0
        if (bound && label == name && this.count == count && triState == state && boundPinRank == effectivePin) return
        bound = true
        label = name
        this.count = count
        triState = state
        boundPinRank = effectivePin
        isSelected = selected
        setTextSize(TypedValue.COMPLEX_UNIT_PX, baseSize)
        typeface = if (effectivePin > 0) style.boldTypeface else style.regularTypeface
        val displayName = if (effectivePin > 0) "#$effectivePin $name" else name
        val fg = when {
            blocked -> android.graphics.Color.WHITE
            selected -> selectedText
            else -> normalText
        }
        val bg = when {
            blocked -> 0xFFC62828.toInt()
            selected -> primary
            else -> normalBackground
        }
        val stroke = when {
            blocked -> 0xFFEF5350.toInt()
            effectivePin > 0 -> 0xFFFFCA28.toInt()
            selected -> primary
            else -> style.normalStroke
        }
        val strokeWidth = if (effectivePin > 0) style.pinnedStrokeWidth else style.strokeWidth
        setTextColor(fg)
        text = content(displayName, count)
        val shape = GradientDrawable().apply {
            cornerRadius = style.cornerRadius
            setColor(bg)
            setStroke(strokeWidth, stroke)
        }
        background = RippleDrawable(
            style.ripple(fg), shape, null
        )
        contentDescription = if (count.isEmpty()) displayName else displayName + ", " + count
    }

    fun preferredWidth(name: String, count: String): Int {
        val probe = TextPaint(paint)
        probe.textSize = baseSize
        val wasSelected = isSelected
        isSelected = false
        val value = content(name, count)
        isSelected = wasSelected
        return ceil(Layout.getDesiredWidth(value, probe)).toInt() + paddingLeft + paddingRight + 1
    }

    /** Only a single word wider than the whole screen has to become smaller */
    fun fitWords(available: Int) {
        val room = available - paddingLeft - paddingRight
        if (room <= 0) return
        val probe = TextPaint(paint)
        probe.textSize = baseSize
        var size = baseSize
        val words = (label + " " + count).split(CHIP_WS_REGEX)
        var widest = 0f
        for (word in words) widest = max(widest, probe.measureText(word))
        if (widest > room) size = baseSize * room / widest * 0.98f
        if (abs(textSize - size) > 0.1f) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    }

    @Suppress("DEPRECATION")
    private fun setCheckedInfo(info: AccessibilityNodeInfo, checked: Boolean) {
        info.isChecked = checked
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.CheckBox::class.java.name
        info.isCheckable = true
        @Suppress("DEPRECATION")
        val checked = isSelected
        setCheckedInfo(info, checked)
    }
}

private val CHIP_WS_REGEX = Regex("\\s+")

internal fun showGenreChips(
    activity: Activity,
    title: CharSequence,
    genres: List<String>,
    checked: BooleanArray,
    onSave: () -> Unit,
) {
    val flow = CategoryFlow(activity)
    val pad = activity.chipDp(8)
    flow.setPadding(pad, activity.chipDp(6), pad, activity.chipDp(4))
    val style = CategoryChipStyle(activity)
    val renderer = ChipBatchRenderer(flow)
    renderer.render(genres.indices.toList(), add = { index ->
        val name = genres[index]
        val chip = CategoryChip(activity, style)
        chip.bind(name, "", checked[index])
        chip.setOnClickListener {
            checked[index] = !checked[index]
            chip.bind(name, "", checked[index])
        }
        flow.addView(chip)
    })
    val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = true
        addView(flow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }
    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
        .setTitle(title)
        .setView(scroll)
        .setPositiveButton(android.R.string.ok) { _, _ -> onSave() }
        .show()
        .setOnDismissListener { renderer.close() }
}

/** 3-state chip dialog with live search, manual "+ Add" custom tag support, and long-press pinning (#1, #2, #3...):
 * 0 = neutral -> 1st tap = included (accent/priority) -> 2nd tap = blocked (red) -> 3rd tap = neutral
 * Long-press = pin/unpin to top (#1, #2, #3...) with super-priority */
internal fun showGenreChipsTriState(
    activity: Activity,
    title: CharSequence,
    genres: MutableList<String>,
    states: MutableList<Int>,
    onAddCustom: ((String) -> String?)? = null,
    neutralScore: (String) -> Int = { 0 },
    pinnedOrder: MutableList<Int>? = null,
    /** Optional badge per chip index, e.g. how many plugins share a global tag */
    badge: (Int) -> String = { "" },
    onSave: () -> Unit,
) {
    val pad = activity.chipDp(8)
    val root = android.widget.LinearLayout(activity).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        setPadding(pad, activity.chipDp(4), pad, 0)
    }

    val searchRow = android.widget.LinearLayout(activity).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(pad, activity.chipDp(4), pad, activity.chipDp(4))
    }

    val searchInput = android.widget.EditText(activity).apply {
        hint = activity.getString(R.string.search_hint)
        isSingleLine = true
        textSize = 14f
        setTextColor(activity.chipColor(R.attr.textColor))
        setHintTextColor(ColorUtils.setAlphaComponent(activity.chipColor(R.attr.textColor), 120))
        layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    searchRow.addView(searchInput)

    val addBtn = android.widget.TextView(activity).apply {
        text = activity.getString(R.string.shorts_add_tag)
        textSize = 13f
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(android.graphics.Color.WHITE)
        val btnPadH = activity.chipDp(12)
        val btnPadV = activity.chipDp(7)
        setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
        background = GradientDrawable().apply {
            cornerRadius = activity.chipDp(10).toFloat()
            setColor(activity.chipColor(R.attr.colorPrimary))
        }
        val lp = android.widget.LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.marginStart = activity.chipDp(8)
        layoutParams = lp
        visibility = if (onAddCustom != null) android.view.View.VISIBLE else android.view.View.GONE
    }
    searchRow.addView(addBtn)
    root.addView(searchRow)

    if (pinnedOrder != null) {
        val hintView = android.widget.TextView(activity).apply {
            text = activity.getString(R.string.shorts_tag_pin_hint)
            textSize = 11.5f
            setTextColor(ColorUtils.setAlphaComponent(activity.chipColor(R.attr.textColor), 150))
            setPadding(pad, 0, pad, activity.chipDp(4))
        }
        root.addView(hintView)
    }

    val flow = CategoryFlow(activity)
    flow.setPadding(pad, activity.chipDp(4), pad, activity.chipDp(6))
    val style = CategoryChipStyle(activity)
    val renderer = ChipBatchRenderer(flow)
    var showAll = false

    fun computeDisplayOrder(): MutableList<Int> =
        com.lagradost.cloudstream3.ui.shorts.ShortsTagEngine.orderChipIndices(
            size = genres.size,
            labels = genres,
            states = states,
            pinnedOrder = pinnedOrder.orEmpty(),
            neutralScore = neutralScore,
        ).toMutableList()

    // Compute initial display order: Pinned (#1, #2, #3...) -> Green (1) -> Red (2) -> Gray (0).
    // Never re-sort on single tap so a chip stays under the user's finger when tapping twice,
    // but DO re-sort immediately on long-press pin/unpin so pinned tags snap cleanly to #1, #2, #3...
    var displayOrder = computeDisplayOrder()

    fun pinRankFor(idx: Int): Int {
        val pins = pinnedOrder ?: return 0
        val pos = pins.indexOf(idx)
        return if (pos >= 0 && states.getOrNull(idx) == 1) pos + 1 else 0
    }

    fun renderChips(query: String) {
        renderer.cancel()
        flow.removeAllViews()
        val q = query.trim().lowercase()
        val matchingIndices = if (q.isEmpty()) {
            displayOrder
        } else {
            displayOrder.filter { genres[it].lowercase().contains(q) }
        }
        val limit = if (q.isNotEmpty() || showAll) matchingIndices.size else minOf(matchingIndices.size, 400)
        renderer.render(
            indices = matchingIndices.take(limit),
            add = { idx ->
                val name = genres[idx]
                val chip = CategoryChip(activity, style)
                chip.bindState(name, badge(idx), states[idx], pinRankFor(idx))
                chip.setOnClickListener {
                    states[idx] = (states[idx] + 1) % 3
                    val unpinnedByTap = states[idx] != 1 && pinnedOrder?.remove(idx) == true
                    if (unpinnedByTap) {
                        displayOrder = computeDisplayOrder()
                        renderChips(searchInput.text?.toString().orEmpty())
                    } else {
                        chip.bindState(name, badge(idx), states[idx], pinRankFor(idx))
                    }
                }
                if (pinnedOrder != null) {
                    chip.setOnLongClickListener { view ->
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        if (idx in pinnedOrder) {
                            pinnedOrder.remove(idx)
                        } else {
                            pinnedOrder.add(idx)
                            states[idx] = 1
                        }
                        displayOrder = computeDisplayOrder()
                        renderChips(searchInput.text?.toString().orEmpty())
                        true
                    }
                }
                flow.addView(chip)
            },
            finish = {
            if (limit < matchingIndices.size) {
                val moreChip = CategoryChip(activity, style)
                moreChip.bindState("+${matchingIndices.size - limit} more...", "", 0)
                moreChip.setOnClickListener {
                    showAll = true
                    renderChips(searchInput.text?.toString().orEmpty())
                }
                flow.addView(moreChip)
            }
            },
        )
    }

    var suppressSearchRender = false
    searchInput.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: android.text.Editable?) {
            if (suppressSearchRender) return
            renderChips(s?.toString().orEmpty())
        }
    })

    addBtn.setOnClickListener {
        val raw = searchInput.text?.toString()?.trim().orEmpty()
        if (raw.length < 2) return@setOnClickListener
        val addedLabel = onAddCustom?.invoke(raw) ?: return@setOnClickListener
        val existingIdx = genres.indexOfFirst { it.equals(addedLabel, ignoreCase = true) }
        if (existingIdx >= 0) {
            states[existingIdx] = 1
        } else {
            genres.add(addedLabel)
            states.add(1)
        }
        displayOrder = computeDisplayOrder()
        suppressSearchRender = true
        try {
            searchInput.setText("")
        } finally {
            suppressSearchRender = false
        }
        renderChips("")
    }

    renderChips("")

    val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = true
        addView(flow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        layoutParams = android.widget.LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, activity.chipDp(360)
        )
    }
    root.addView(scroll)

    androidx.appcompat.app.AlertDialog.Builder(activity, R.style.AlertDialogCustom)
        .setTitle(title)
        .setView(root)
        .setPositiveButton(android.R.string.ok) { _, _ -> onSave() }
        .show().setOnDismissListener { renderer.close() }
}
