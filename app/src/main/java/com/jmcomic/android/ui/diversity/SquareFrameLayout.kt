package com.jmcomic.android.ui.diversity

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Square thumbnail host, like DiversityTile's fixed square size in the source app. */
class SquareFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}
