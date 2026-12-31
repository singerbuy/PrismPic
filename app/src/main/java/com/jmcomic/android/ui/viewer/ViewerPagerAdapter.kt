package com.jmcomic.android.ui.viewer

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.media.ImageEngine

/** Common page contract so switching pages can explicitly stop media work. */
interface ViewerPage {
    val view: View
    val isVideo: Boolean
    fun bind(siteId: String, item: MediaItem)
    fun attach()
    fun detach()
    fun pause() = Unit
}

/** ViewPager2 adapter that builds image/video pages lazily and tracks them. */
class ViewerPagerAdapter(
    private val siteId: String,
    items: List<MediaItem>,
    private val images: ImageEngine,
    private val videoHost: VideoHost,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
    private val onTapAt: ((Float, Float) -> Unit)? = null,
) : RecyclerView.Adapter<ViewerPagerAdapter.Holder>() {

    private var items: List<MediaItem> = items

    /** EH streams more pages while the user may already be reading; grow in place. */
    fun updateItems(newItems: List<MediaItem>) {
        if (newItems.isEmpty() || newItems.size == items.size) return
        val old = items
        items = newItems
        if (newItems.size > old.size && newItems.take(old.size) == old) {
            notifyItemRangeInserted(old.size, newItems.size - old.size)
        } else {
            notifyDataSetChanged()
        }
    }

    private val pages = mutableMapOf<Int, ViewerPage>()
    private var currentIndex: Int = -1
    private var scaleMode: String = "fit_screen"
    private var startPosition: Int = 4

    fun setDisplayOptions(scaleMode: String, startPosition: Int) {
        this.scaleMode = scaleMode
        this.startPosition = startPosition
        pages.values.forEach { page ->
            (page as? ImagePageView)?.setDisplayMode(scaleMode, startPosition)
        }
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = if (items[position].isVideo) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val container = FrameLayout(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        return Holder(container)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        // Reuse the page view already owned by this holder when the media kind
        // matches; only rebuild the view when switching image <-> video.
        val existing = holder.page
        val page: ViewerPage = if (existing != null && existing.isVideo == item.isVideo) {
            existing
        } else {
            holder.container.removeAllViews()
            val created: ViewerPage = if (item.isVideo) {
                VideoPageView(holder.container.context, videoHost).also {
                    it.onLongPress = onLongPress
                }
            } else {
                ImagePageView(holder.container.context, images).also {
                    it.onTap = onTap
                    it.onTapAt = onTapAt
                    it.onLongPress = onLongPress
                    it.setDisplayMode(scaleMode, startPosition)
                }
            }
            holder.container.addView(
                created.view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            created
        }
        if (holder.index != RecyclerView.NO_POSITION && holder.index != position) {
            pages.remove(holder.index)
        }
        page.bind(siteId, item)
        holder.page = page
        holder.index = position
        pages[position] = page
        if (position == currentIndex && item.isVideo) page.attach()
    }

    override fun onViewRecycled(holder: Holder) {
        holder.page?.detach()
        pages.remove(holder.index)
        holder.page = null
        super.onViewRecycled(holder)
    }

    fun onPageSelected(index: Int) {
        currentIndex = index
        pages[index]?.attach()
        pages.forEach { (position, page) ->
            // Keep images loading offscreen (preload); only media playback stops.
            if (position != index && page.isVideo) page.detach()
        }
    }

    fun detachAll() {
        pages.values.forEach { it.detach() }
        pages.clear()
    }

    fun pauseAll() {
        pages.values.forEach { it.pause() }
    }

    fun retry(index: Int) {
        (pages[index] as? ImagePageView)?.retry()
    }

    fun pageAt(index: Int): ViewerPage? = pages[index]

    class Holder(val container: FrameLayout) : RecyclerView.ViewHolder(container) {
        var page: ViewerPage? = null
        var index: Int = RecyclerView.NO_POSITION
    }
}
