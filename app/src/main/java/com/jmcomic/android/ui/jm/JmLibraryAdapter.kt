package com.jmcomic.android.ui.jm

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.ItemJmShelfBinding
import com.jmcomic.android.media.ImageEngine

data class JmShelfRow(
    val albumId: String,
    val title: String,
    val author: String,
    val coverUrl: String,
    val chapterId: String = "",
    val chapterName: String = "",
    val chapterIndex: Int = 0,
    val page: Int = 0,
    val isFavorite: Boolean = false,
)

class JmLibraryAdapter(
    private val images: ImageEngine,
    private val onClick: (JmShelfRow, Boolean) -> Unit,
) : ListAdapter<JmShelfRow, JmLibraryAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ItemJmShelfBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemJmShelfBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundId = ""

        fun bind(row: JmShelfRow) {
            boundId = row.albumId
            binding.title.text = row.title.ifBlank { "#${row.albumId}" }
            binding.meta.text = if (row.isFavorite) {
                "本地收藏"
            } else if (row.chapterId.isNotBlank()) {
                "第 ${row.chapterIndex.coerceAtLeast(1)} 话" +
                    if (row.page > 0) " · 第 ${row.page + 1} 页" else ""
            } else {
                "尚未阅读"
            }
            binding.subtitle.text = buildString {
                if (row.author.isNotBlank()) append(row.author)
                if (row.chapterName.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(row.chapterName)
                }
            }
            binding.btnContinue.visibility =
                if (!row.isFavorite && row.chapterId.isNotBlank()) View.VISIBLE else View.GONE
            binding.btnContinue.setOnClickListener { onClick(row, true) }
            binding.cover.setImageDrawable(null)
            if (row.coverUrl.isBlank()) {
                binding.cover.setImageResource(com.jmcomic.android.R.drawable.ic_image)
                binding.cover.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                binding.cover.setColorFilter(
                    androidx.core.content.ContextCompat.getColor(
                        binding.root.context,
                        com.jmcomic.android.R.color.text_tertiary,
                    ),
                )
            } else {
                binding.cover.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                binding.cover.clearColorFilter()
                val item = MediaItem(
                    id = row.albumId,
                    url = row.coverUrl,
                    previewUrl = row.coverUrl,
                    sampleUrl = row.coverUrl,
                    ext = "jpg",
                )
                images.loadThumb(
                    siteId = "jm",
                    item = item,
                    targetPx = 240,
                    isActive = { boundId == row.albumId },
                ) { bitmap ->
                    if (boundId == row.albumId) binding.cover.setImageBitmap(bitmap)
                }
            }
            binding.root.setOnClickListener { onClick(row, false) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<JmShelfRow>() {
            override fun areItemsTheSame(oldItem: JmShelfRow, newItem: JmShelfRow): Boolean =
                oldItem.albumId == newItem.albumId && oldItem.isFavorite == newItem.isFavorite

            override fun areContentsTheSame(oldItem: JmShelfRow, newItem: JmShelfRow): Boolean =
                oldItem == newItem
        }
    }
}
