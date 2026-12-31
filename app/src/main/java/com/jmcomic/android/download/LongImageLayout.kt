package com.jmcomic.android.download

/**
 * Pure layout math for long-image ("一图流") export.
 *
 * The exporter used to decode every page into memory at once before composing;
 * this plan lets it stream pages one by one: pass 1 only reads image bounds to
 * build the plan, pass 2 decodes, draws and recycles a single page.
 */
object LongImageLayout {

    const val DEFAULT_MAX_HEIGHT = 16000

    data class Plan(
        val targetWidth: Int,
        val targetHeight: Int,
        val ratio: Float,
        val pageHeights: List<Int>,
    ) {
        /** True when the page sequence cannot fit the requested cap even at 1px per page. */
        val overflow: Boolean get() = pageHeights.sum() > targetHeight
    }

    /**
     * @return null when there is nothing to compose or any page has invalid bounds.
     */
    fun plan(
        widths: List<Int>,
        heights: List<Int>,
        maxHeight: Int = DEFAULT_MAX_HEIGHT,
    ): Plan? {
        if (widths.isEmpty() || widths.size != heights.size) return null
        if (widths.any { it <= 0 } || heights.any { it <= 0 }) return null
        val width = widths.max()
        val total = heights.sumOf { it.toLong() }
        if (total <= 0L) return null
        val cap = maxHeight.coerceAtLeast(1)
        val ratio = if (total > cap) cap.toFloat() / total.toFloat() else 1f
        val targetWidth = (width * ratio).toInt().coerceAtLeast(1)
        val scaled = heights.map { height ->
            (height * ratio).toInt().coerceAtLeast(1)
        }
        val sum = scaled.sum()
        val targetHeight = sum.coerceAtMost(cap)
        return Plan(
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            ratio = ratio,
            pageHeights = scaled,
        )
    }
}
