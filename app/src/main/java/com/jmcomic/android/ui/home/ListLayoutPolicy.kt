package com.jmcomic.android.ui.home

/** Pure layout identity check used before reusing the current RecyclerView adapter. */
object ListLayoutPolicy {

    fun canReuseAdapter(
        hasAdapter: Boolean,
        list: Boolean,
        prevList: Boolean,
        ehCards: Boolean,
        prevEhCards: Boolean,
        singleColumn: Boolean,
        prevSingleColumn: Boolean,
    ): Boolean = hasAdapter &&
        list == prevList &&
        ehCards == prevEhCards &&
        singleColumn == prevSingleColumn
}
