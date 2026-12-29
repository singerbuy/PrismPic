package com.jmcomic.android.ui.viewer

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout

/**
 * Full-screen video container with two-finger zoom. Single-finger events are
 * forwarded to the PlayerView (controller / play button), while a second
 * pointer is consumed by the scale detector so the video can be zoomed/paned.
 */
class ZoomableVideoLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    var zoomTarget: View? = null

    private var scale = 1f
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val detector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (zoomTarget == null) return false
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = zoomTarget ?: return false
                val next = (scale * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                val factor = next / scale
                if (kotlin.math.abs(factor - 1f) < 0.0005f) return true
                scale = next
                target.pivotX = width / 2f
                target.pivotY = height / 2f
                target.scaleX = scale
                target.scaleY = scale
                target.translationX = (target.translationX + detector.focusX - lastFocusX)
                    .coerceIn(-(scale - 1f) * width / 2f, (scale - 1f) * width / 2f)
                target.translationY = (target.translationY + detector.focusY - lastFocusY)
                    .coerceIn(-(scale - 1f) * height / 2f, (scale - 1f) * height / 2f)
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (scale <= MIN_SCALE + 0.01f) resetZoom()
            }
        },
    )

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        if (event.pointerCount >= 2) return true
        return super.dispatchTouchEvent(event)
    }

    fun resetZoom() {
        scale = MIN_SCALE
        zoomTarget?.let {
            it.scaleX = 1f
            it.scaleY = 1f
            it.translationX = 0f
            it.translationY = 0f
        }
    }

    companion object {
        private const val MIN_SCALE = 1f
        private const val MAX_SCALE = 4f
    }
}
