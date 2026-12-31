package com.jmcomic.android.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.ItemWaterfallBinding
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.R
import androidx.core.content.ContextCompat

/**
 * Thumbnail-only waterfall cell for non-JM sites. No title/tags/author/score:
 * the post's aspect ratio drives the staggered height.
 */
class WaterfallAdapter(
    private val images: ImageEngine,
    private val onClick: (Post) -> Unit,
) : ListAdapter<Post, WaterfallAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemWaterfallBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemWaterfallBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundKey: String = ""

        fun bind(post: Post) {
            boundKey = post.key
            binding.image.setImageDrawable(null)
            binding.image.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            binding.image.clearColorFilter()
            binding.videoIcon.visibility = if (post.isVideo) View.VISIBLE else View.GONE
            binding.root.aspectRatio = when {
                post.width > 0 && post.height > 0 ->
                    (post.width.toFloat() / post.height).coerceIn(0.32f, 2.4f)

                else -> 0.75f
            }
            binding.loading.visibility = View.VISIBLE

            if (post.coverUrl.isBlank()) {
                binding.loading.visibility = View.GONE
                binding.image.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                binding.image.setImageResource(R.drawable.ic_image)
                binding.image.setColorFilter(
                    ContextCompat.getColor(binding.root.context, R.color.text_tertiary),
                )
                binding.root.setOnClickListener { onClick(post) }
                return
            }

            val context = binding.root.context
            val spans = (binding.root.parent as? androidx.recyclerview.widget.RecyclerView)
                ?.layoutManager
                ?.let { (it as? androidx.recyclerview.widget.StaggeredGridLayoutManager)?.spanCount }
                ?: 2
            val target = WaterfallDecode.targetPxFor(
                context.resources.displayMetrics.widthPixels,
                spans,
            )
            val item = MediaItem(
                id = post.key,
                url = post.coverUrl,
                previewUrl = post.coverUrl,
                sampleUrl = post.sampleUrl,
                fallbackUrl = post.fallbackCoverUrl.ifBlank { post.previewUrl },
                width = post.width,
                height = post.height,
                ext = post.ext,
                kind = MediaKind.IMAGE,
            )
            images.loadThumb(
                siteId = post.site,
                item = item,
                targetPx = target,
                isActive = { boundKey == post.key },
            ) { bitmap ->
                binding.loading.visibility = View.GONE
                if (boundKey == post.key) {
                    // Some APIs (notably Wallhaven) report dimensions for the
                    // original file while serving a differently proportioned
                    // preview, or serve extreme tall wallpapers. Match the cell
                    // to the decoded bitmap so centerCrop never cuts off a
                    // portrait thumbnail.
                    if (bitmap != null && bitmap.height > 0) {
                        val actual = (bitmap.width.toFloat() / bitmap.height).coerceIn(0.28f, 2.6f)
                        if (kotlin.math.abs(actual - binding.root.aspectRatio) > 0.06f) {
                            binding.root.post {
                                if (boundKey == post.key) binding.root.aspectRatio = actual
                            }
                        }
                    }
                    if (bitmap != null) binding.image.setImageBitmap(bitmap)
                }
            }
            binding.root.setOnClickListener { onClick(post) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Post>() {
            override fun areItemsTheSame(oldItem: Post, newItem: Post): Boolean =
                oldItem.key == newItem.key

            override fun areContentsTheSame(oldItem: Post, newItem: Post): Boolean =
                oldItem == newItem
        }
    }
}
