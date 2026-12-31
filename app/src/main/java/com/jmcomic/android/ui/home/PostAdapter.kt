package com.jmcomic.android.ui.home

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.R
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.ItemPostBinding
import com.jmcomic.android.media.ImageEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Layer-1 cards: cover, title/tags, album/video badges, one-tap download. */
class PostAdapter(
    private val siteNames: Map<String, String>,
    private val images: ImageEngine,
    private val showMeta: () -> Boolean,
    private val onClick: (Post) -> Unit,
    private val onDownload: (Post) -> Unit,
    private val tagLoader: (suspend (Post) -> List<String>)? = null,
) : ListAdapter<Post, PostAdapter.Holder>(DIFF) {

    private val tagScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tagCache = ConcurrentHashMap<String, List<String>>()
    private val tagLoading = ConcurrentHashMap.newKeySet<String>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemPostBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemPostBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundKey: String = ""

        fun bind(post: Post) {
            boundKey = post.key
            binding.title.text = post.displayTitle
            if (binding.cover.drawable != null) binding.cover.setImageDrawable(null)

            val siteName = siteNames[post.site] ?: post.site
            val meta = buildList {
                add(siteName)
                if (post.author.isNotBlank()) add(post.author)
                if (post.width > 0 && post.height > 0) add("${post.width}×${post.height}")
                if (post.isAlbum) add("${post.albumSize} 项")
            }.joinToString(" · ")
            binding.meta.text = meta

            val cachedTags = tagCache[post.key] ?: post.tags
            val showTags = showMeta() && cachedTags.isNotEmpty()
            binding.tags.visibility = if (showTags) android.view.View.VISIBLE else android.view.View.GONE
            if (showTags) {
                binding.tags.text = cachedTags.take(6)
                    .joinToString(" ") { com.jmcomic.android.core.GlobalTagTranslator.translate(it) }
            }
            if (showMeta() && post.tags.isEmpty() && tagLoader != null &&
                tagCache[post.key] == null && tagLoading.add(post.key)
            ) {
                val loader = tagLoader
                if (loader != null) {
                    tagScope.launch {
                        val loaded = runCatching { loader(post) }.getOrDefault(emptyList())
                        tagLoading.remove(post.key)
                        tagCache[post.key] = loaded
                        val position = currentList.indexOfFirst { it.key == post.key }
                        if (position >= 0) {
                            withContext(Dispatchers.Main) { notifyItemChanged(position) }
                        }
                    }
                }
            }

            binding.kindBadge.visibility =
                if (post.isVideo && !post.isAlbum) android.view.View.VISIBLE else android.view.View.GONE
            binding.countBadge.visibility =
                if (post.isAlbum) android.view.View.VISIBLE else android.view.View.GONE
            if (post.isAlbum) {
                binding.countBadge.text =
                    if (post.videoCount > 0) "${post.albumSize} 项 · ${post.videoCount} 视频"
                    else "${post.albumSize} 项"
            }

            val context = binding.root.context
            binding.badgeRating.visibility = android.view.View.GONE
            when (post.rating) {
                "q", "e" -> {
                    binding.badgeRating.visibility = android.view.View.VISIBLE
                    binding.badgeRating.text =
                        context.getString(if (post.rating == "q") R.string.rating_questionable else R.string.rating_explicit)
                    binding.badgeRating.setTextColor(
                        ContextCompat.getColor(
                            context,
                            if (post.rating == "q") R.color.rating_questionable else R.color.rating_explicit,
                        )
                    )
                }
                else -> Unit
            }

            if (post.coverUrl.isBlank()) {
                binding.card.setOnClickListener { onClick(post) }
                binding.btnDownload.setOnClickListener { onDownload(post) }
                return
            }
            val coverWidth = context.resources.getDimensionPixelSize(R.dimen.home_cover_width)
            val coverExt = com.jmcomic.android.core.TextUtils.extFromUrl(post.coverUrl, post.ext)
            val coverKind = if (com.jmcomic.android.core.TextUtils.isVideoExt(coverExt)) {
                MediaKind.VIDEO
            } else {
                MediaKind.IMAGE
            }
            val item = MediaItem(
                id = post.key,
                url = post.coverUrl,
                previewUrl = post.coverUrl,
                sampleUrl = post.sampleUrl,
                fallbackUrl = post.fallbackCoverUrl.ifBlank { post.previewUrl },
                width = post.width,
                height = post.height,
                ext = post.ext,
                kind = coverKind,
            )
            // coverWidth is in pixels (~312px on a 3x 104dp card); a 2x
            // supersample selects the 720px bucket instead of 1080px, cutting
            // the decoded/disk-cached bitmap ceiling by ~2.25x while staying
            // more than 2x sharper than the displayed card.
            images.loadThumb(
                siteId = post.site,
                item = item,
                targetPx = coverWidth * 2,
                isActive = {
                    boundKey == post.key
                },
            ) { bitmap ->
                if (boundKey == post.key) binding.cover.setImageBitmap(bitmap)
            }

            binding.card.setOnClickListener { onClick(post) }
            binding.btnDownload.setOnClickListener { onDownload(post) }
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
