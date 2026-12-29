package com.jmcomic.android.ui.viewer

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.R
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.ItemThumbBinding
import com.jmcomic.android.media.ImageEngine

/** Bottom thumbnail strip; free scrolling, click to jump, selected outline. */
class ThumbStripAdapter(
    private val siteId: String,
    private val images: ImageEngine,
    private val onClick: (Int) -> Unit,
) : ListAdapter<MediaItem, ThumbStripAdapter.Holder>(DIFF) {

    var selectedIndex: Int = -1
        set(value) {
            if (field == value) return
            val old = field
            field = value
            if (old in 0 until itemCount) notifyItemChanged(old)
            if (value in 0 until itemCount) notifyItemChanged(value)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemThumbBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position), position)
    }

    inner class Holder(private val binding: ItemThumbBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundKey: String = ""

        fun bind(item: MediaItem, position: Int) {
            boundKey = item.id
            binding.thumb.setImageDrawable(null)
            binding.videoIcon.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            binding.root.isSelected = position == selectedIndex
            val size = binding.root.resources.getDimensionPixelSize(R.dimen.viewer_thumb_size) * 2
            images.loadThumb(
                siteId = siteId,
                item = item,
                targetPx = size,
                isActive = { boundKey == item.id },
            ) { bitmap ->
                if (boundKey == item.id) binding.thumb.setImageBitmap(bitmap)
            }
            binding.root.setOnClickListener { onClick(bindingAdapterPosition) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<MediaItem>() {
            override fun areItemsTheSame(oldItem: MediaItem, newItem: MediaItem): Boolean =
                oldItem.id == newItem.id || oldItem.url == newItem.url

            override fun areContentsTheSame(oldItem: MediaItem, newItem: MediaItem): Boolean =
                oldItem == newItem
        }
    }
}
