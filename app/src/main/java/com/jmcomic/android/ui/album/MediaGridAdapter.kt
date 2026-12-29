package com.jmcomic.android.ui.album

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.R
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.ItemMediaBinding
import com.jmcomic.android.media.ImageEngine

/** Pure grid of images and videos for layer 2. */
class MediaGridAdapter(
    private val siteId: String,
    private val images: ImageEngine,
    private val onClick: (Int) -> Unit,
) : ListAdapter<MediaItem, MediaGridAdapter.Holder>(DIFF) {

    var selectedIndex: Int = -1
        set(value) {
            if (field == value) return
            val old = field
            field = value
            if (old in 0 until itemCount) notifyItemChanged(old)
            if (value in 0 until itemCount) notifyItemChanged(value)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position), position)
    }

    inner class Holder(private val binding: ItemMediaBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundKey: String = ""

        fun bind(item: MediaItem, position: Int) {
            boundKey = item.id
            binding.image.setImageDrawable(null)
            binding.indexLabel.text = (position + 1).toString()
            binding.videoBadge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            binding.check.visibility = if (position == selectedIndex) View.VISIBLE else View.GONE
            binding.root.isSelected = position == selectedIndex
            binding.loading.visibility = View.VISIBLE

            val target = binding.root.context.resources.getDimensionPixelSize(R.dimen.grid_target_cell) * 2
            images.loadThumb(
                siteId = siteId,
                item = item,
                targetPx = target,
                isActive = { boundKey == item.id },
            ) { bitmap ->
                binding.loading.visibility = View.GONE
                if (boundKey == item.id) binding.image.setImageBitmap(bitmap)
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
