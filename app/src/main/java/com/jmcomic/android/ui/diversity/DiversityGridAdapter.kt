package com.jmcomic.android.ui.diversity

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.databinding.ItemDiversityTileBinding
import com.jmcomic.android.media.ImageEngine

class DiversityGridAdapter(
    private val images: ImageEngine,
    private val onClick: (DiversityPost) -> Unit,
) : ListAdapter<DiversityPost, DiversityGridAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemDiversityTileBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemDiversityTileBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundKey = ""

        fun bind(post: DiversityPost) {
            boundKey = post.key
            binding.views.text = post.availableViews.joinToString(" · ") {
                DiversityConst.VIEW_LABELS[it] ?: it
            }
            binding.cover.setImageDrawable(null)
            val primary = post.primaryShot
            images.loadThumb(
                siteId = DiversityConst.SITE_ID,
                item = primary.media(preview = true),
                targetPx = 480,
                isActive = { boundKey == post.key },
            ) { bitmap ->
                if (boundKey == post.key) binding.cover.setImageBitmap(bitmap)
            }
            binding.card.setOnClickListener { onClick(post) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<DiversityPost>() {
            override fun areItemsTheSame(oldItem: DiversityPost, newItem: DiversityPost): Boolean =
                oldItem.key == newItem.key
            override fun areContentsTheSame(oldItem: DiversityPost, newItem: DiversityPost): Boolean =
                oldItem == newItem
        }
    }
}
