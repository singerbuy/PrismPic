package com.jmcomic.android.ui.common

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import com.jmcomic.android.R

/** FrameLayout whose height follows `app:aspectRatio` (width / height). */
class AspectFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var aspectRatio: Float = DEFAULT_RATIO
        set(value) {
            val next = if (value > 0f) value else DEFAULT_RATIO
            if (field != next) {
                field = next
                requestLayout()
            }
        }

    init {
        if (attrs != null) {
            val array = context.obtainStyledAttributes(attrs, R.styleable.AspectFrameLayout)
            aspectRatio = array.getFloat(R.styleable.AspectFrameLayout_aspectRatio, DEFAULT_RATIO)
            array.recycle()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val target = if (width > 0) (width / aspectRatio).toInt() else 0
        val height = when (mode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            else -> target
        }
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(height.coerceAtLeast(0), MeasureSpec.EXACTLY),
        )
    }

    companion object {
        private const val DEFAULT_RATIO = 0.75f
    }
}
