package com.jmcomic.android.ui.viewer

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Transparent parent for the single-post ViewPager2. It observes touch events
 * before the child pager and reports a vertical fling as previous/next.
 */
class VerticalSwipeLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    var onVerticalFling: ((Int) -> Unit)? = null

    private val detector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (abs(velocityY) > abs(velocityX) * 1.25f && abs(velocityY) > 260f) {
                    onVerticalFling?.invoke(if (velocityY < 0) 1 else -1)
                    return true
                }
                return false
            }
        },
    )

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount <= 1) detector.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }
}
