package com.jmcomic.android.ui.viewer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.animation.doOnEnd
import kotlin.math.abs
import kotlin.math.min

/**
 * High-resolution image viewer with fit-to-screen base scale, pinch zoom,
 * double-tap zoom, panning constrained to the image bounds and single-tap
 * callbacks for chrome toggling.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    private val baseMatrix = Matrix()
    private val suppMatrix = Matrix()
    private val finalMatrix = Matrix()
    private var bitmap: Bitmap? = null
    private var currentScale = 1f
    private var animator: ValueAnimator? = null

    var onTap: (() -> Unit)? = null
    var onTapAt: ((Float, Float) -> Unit)? = null
    var onLongPress: (() -> Unit)? = null
    private var scaleMode: String = "fit_screen"
    private var startPosition: Int = 4

    fun setDisplayMode(mode: String, start: Int) {
        scaleMode = mode
        startPosition = start
        if (bitmap != null) updateBase()
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (bitmap == null) return false
                val target = (currentScale * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                val factor = target / currentScale
                if (abs(factor - 1f) < 0.001f) return true
                suppMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                currentScale = target
                constrain()
                applyMatrix()
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap?.invoke()
                onTapAt?.invoke(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale > 1.01f) MIN_SCALE else DOUBLE_TAP_SCALE
                animateScale(target, e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                onLongPress?.invoke()
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (currentScale <= 1.01f) return false
                suppMatrix.postTranslate(-distanceX, -distanceY)
                constrain()
                applyMatrix()
                return true
            }
        },
    )

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
    }

    fun setBitmap(bitmap: Bitmap) {
        animator?.cancel()
        this.bitmap = bitmap
        setImageBitmap(bitmap)
        currentScale = MIN_SCALE
        suppMatrix.reset()
        updateBase()
    }

    fun clear() {
        animator?.cancel()
        bitmap = null
        setImageDrawable(null)
        suppMatrix.reset()
        currentScale = MIN_SCALE
    }

    fun resetZoom() {
        animator?.cancel()
        currentScale = MIN_SCALE
        suppMatrix.reset()
        applyMatrix()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBase()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> notifyParentIntercept(currentScale > 1.01f)
            MotionEvent.ACTION_POINTER_DOWN -> notifyParentIntercept(true)
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun notifyParentIntercept(disallow: Boolean) {
        parent?.requestDisallowInterceptTouchEvent(disallow)
    }

    private fun updateBase() {
        val image = bitmap ?: return
        if (width == 0 || height == 0) return
        val fitWidth = width.toFloat() / image.width
        val fitHeight = height.toFloat() / image.height
        val fitScreen = min(fitWidth, fitHeight)
        val scale = when (scaleMode) {
            "actual" -> 1f
            "fit_width" -> fitWidth
            "fit_height" -> fitHeight
            "fixed" -> fitScreen * 1.5f
            else -> fitScreen
        }
        val scaledWidth = image.width * scale
        val scaledHeight = image.height * scale
        val dx = if (scaledWidth <= width) (width - scaledWidth) / 2f
        else if (startPosition % 2 == 1) width - scaledWidth else 0f
        val dy = if (scaledHeight <= height) (height - scaledHeight) / 2f
        else if (startPosition >= 2) height - scaledHeight else 0f
        baseMatrix.reset()
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate(dx, dy)
        applyMatrix()
    }

    private fun applyMatrix() {
        finalMatrix.set(baseMatrix)
        finalMatrix.postConcat(suppMatrix)
        imageMatrix = finalMatrix
    }

    /** Keep the visible image anchored: center when smaller, clamp edges when larger. */
    private fun constrain() {
        val image = bitmap ?: return
        finalMatrix.set(baseMatrix)
        finalMatrix.postConcat(suppMatrix)
        val rect = RectF(0f, 0f, image.width.toFloat(), image.height.toFloat())
        finalMatrix.mapRect(rect)
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        var dx = 0f
        var dy = 0f
        if (rect.width() <= viewWidth) {
            dx = (viewWidth - rect.width()) / 2f - rect.left
        } else if (rect.left > 0f) {
            dx = -rect.left
        } else if (rect.right < viewWidth) {
            dx = viewWidth - rect.right
        }
        if (rect.height() <= viewHeight) {
            dy = (viewHeight - rect.height()) / 2f - rect.top
        } else if (rect.top > 0f) {
            dy = -rect.top
        } else if (rect.bottom < viewHeight) {
            dy = viewHeight - rect.bottom
        }
        if (dx != 0f || dy != 0f) suppMatrix.postTranslate(dx, dy)
    }

    private fun animateScale(target: Float, focusX: Float, focusY: Float) {
        animator?.cancel()
        val start = currentScale
        val end = target.coerceIn(MIN_SCALE, MAX_SCALE)
        if (abs(end - start) < 0.01f) return
        var last = start
        val valueAnimator = ValueAnimator.ofFloat(0f, 1f).setDuration(220)
        valueAnimator.addUpdateListener { animation ->
            val progress = animation.animatedValue as Float
            val desired = start + (end - start) * progress
            val factor = desired / last
            if (abs(factor - 1f) > 0.0001f) {
                suppMatrix.postScale(factor, factor, focusX, focusY)
                last = desired
                currentScale = desired
                constrain()
                applyMatrix()
            }
        }
        valueAnimator.doOnEnd {
            currentScale = end
            constrain()
            applyMatrix()
            notifyParentIntercept(end > 1.01f)
        }
        animator = valueAnimator
        valueAnimator.start()
    }

    companion object {
        private const val MIN_SCALE = 1f
        private const val DOUBLE_TAP_SCALE = 2.5f
        private const val MAX_SCALE = 4f
    }
}
