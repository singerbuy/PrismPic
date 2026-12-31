package com.jmcomic.android.ui.home

/** Pure thumbnail decode target calculation based on the real column count. */
object WaterfallDecode {

    fun targetPxFor(screenWidthPx: Int, spanCount: Int, minPx: Int = 640): Int =
        (screenWidthPx / spanCount.coerceAtLeast(1)).coerceAtLeast(minPx)
}
