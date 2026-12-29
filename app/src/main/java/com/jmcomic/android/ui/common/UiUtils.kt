package com.jmcomic.android.ui.common

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar
import kotlin.math.roundToInt
import com.jmcomic.android.R

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

fun Context.dpf(value: Float): Float = value * resources.displayMetrics.density

/** Keep the original padding and add the system-bar inset on top of it. */
fun View.applyTopInset(extra: Int = 0) {
    val base = paddingTop
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
        view.setPadding(view.paddingLeft, base + top + extra, view.paddingRight, view.paddingBottom)
        insets
    }
    ViewCompat.requestApplyInsets(this)
}

fun View.applyBottomInset(extra: Int = 0) {
    val base = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
        view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, base + bottom + extra)
        insets
    }
    ViewCompat.requestApplyInsets(this)
}

fun View.applyHorizontalInsets(extra: Int = 0) {
    val baseStart = paddingStart
    val baseEnd = paddingEnd
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        view.setPadding(baseStart + bars.left + extra, view.paddingTop, baseEnd + bars.right + extra, view.paddingBottom)
        insets
    }
    ViewCompat.requestApplyInsets(this)
}

/** Margin-based variant used by viewer chrome so content stays full-bleed. */
fun View.applyTopMarginInset(baseMargin: Int, useCutout: Boolean = false) {
    val params = (layoutParams as? ViewGroup.MarginLayoutParams) ?: return
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val type = if (useCutout) WindowInsetsCompat.Type.displayCutout()
        else WindowInsetsCompat.Type.systemBars()
        val top = insets.getInsets(type).top
        (view.layoutParams as ViewGroup.MarginLayoutParams).topMargin = baseMargin + top
        view.requestLayout()
        insets
    }
    ViewCompat.requestApplyInsets(this)
}

fun View.applyBottomMarginInset(baseMargin: Int, useCutout: Boolean = false) {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val type = if (useCutout) WindowInsetsCompat.Type.displayCutout()
        else WindowInsetsCompat.Type.systemBars()
        val bottom = insets.getInsets(type).bottom
        (view.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = baseMargin + bottom
        view.requestLayout()
        insets
    }
    ViewCompat.requestApplyInsets(this)
}

/** Columns derived from the available width, clamped for phone/tablet layouts. */
fun spanCountFor(widthPx: Int, targetCellDp: Int, min: Int, max: Int, density: Float): Int {
    if (widthPx <= 0) return min
    val targetPx = (targetCellDp * density).coerceAtLeast(1f)
    val count = (widthPx / targetPx).toInt()
    return count.coerceIn(min, max)
}

fun RecyclerView.applyDynamicGrid(
    context: Context,
    targetCellDp: Int,
    min: Int,
    max: Int,
    fixedColumns: Int = 0,
    onSpanChanged: (Int) -> Unit = {},
) {
    if (layoutManager == null) {
        layoutManager = GridLayoutManager(context, min.coerceAtLeast(1))
    }
    addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
        override fun onLayoutChange(
            view: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int,
        ) {
            if (right - left <= 0) return
            val spans = if (fixedColumns > 0) {
                fixedColumns
            } else {
                spanCountFor(right - left, targetCellDp, min, max, context.resources.displayMetrics.density)
            }
            val manager = layoutManager as? GridLayoutManager
            if (manager == null) {
                layoutManager = GridLayoutManager(context, spans)
                onSpanChanged(spans)
            } else if (manager.spanCount != spans) {
                val first = manager.findFirstVisibleItemPosition()
                manager.spanCount = spans
                if (first >= 0) manager.scrollToPosition(first)
                onSpanChanged(spans)
            }
        }
    })
}

fun View.showSnack(message: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val root = this
    val snackbar = Snackbar.make(root, message, Snackbar.LENGTH_SHORT)
    if (action != null && onAction != null) snackbar.setAction(action) { onAction() }
    snackbar.show()
}

/** Toolbar menu vectors are authored white; tint them for the current theme. */
fun MaterialToolbar.tintMenuIcons(@ColorRes colorRes: Int) {
    val color = ContextCompat.getColor(context, colorRes)
    for (index in 0 until menu.size()) {
        val item = menu.getItem(index)
        val icon = item.icon ?: continue
        val wrapped = DrawableCompat.wrap(icon.mutate())
        DrawableCompat.setTint(wrapped, color)
        item.icon = wrapped
    }
}
