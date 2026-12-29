package com.jmcomic.android.ui.jm

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.ui.viewer.ImagePageView

/** Horizontal single-page reading mode for a JM chapter. */
class JmPagerAdapter(
    private val images: ImageEngine,
    private val onTap: () -> Unit,
) : RecyclerView.Adapter<JmPagerAdapter.Holder>() {

    var items: List<MediaItem> = emptyList()
        private set

    fun setItems(value: List<MediaItem>) {
        items = value
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(
            ImagePageView(parent.context, images).also {
                it.onTap = onTap
                it.layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            },
        )
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.page.bind("jm", items[position])
    }

    override fun onViewRecycled(holder: Holder) {
        holder.page.release()
        super.onViewRecycled(holder)
    }

    class Holder(val page: ImagePageView) : RecyclerView.ViewHolder(page)
}
