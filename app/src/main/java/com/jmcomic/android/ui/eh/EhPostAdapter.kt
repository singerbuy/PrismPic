package com.jmcomic.android.ui.eh

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.ItemEhGalleryBinding
import com.jmcomic.android.media.ImageEngine

/**
 * EhViewer-style gallery card: left thumb, title/uploader, colored category,
 * simple language + pages on the right, and upload time at the lower right.
 */
class EhPostAdapter(
    private val images: ImageEngine,
    private val onClick: (Post) -> Unit,
) : ListAdapter<Post, EhPostAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemEhGalleryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemEhGalleryBinding) : RecyclerView.ViewHolder(binding.root) {
        private var boundKey = ""

        fun bind(post: Post) {
            boundKey = post.key
            binding.title.text = post.displayTitle
            binding.uploader.text = post.author.ifBlank { "" }
            binding.uploader.visibility = if (post.author.isBlank()) View.GONE else View.VISIBLE

            val category = post.extra["category"].orEmpty().ifBlank { "Misc" }
            binding.category.text = category.uppercase()
            binding.category.setBackgroundColor(categoryColor(category))

            val posted = post.extra["posted"].orEmpty()
            binding.posted.text = posted
            binding.posted.visibility = if (posted.isBlank()) View.GONE else View.VISIBLE

            val language = post.extra["language"].orEmpty()
            binding.language.text = language
            binding.language.visibility = if (language.isBlank()) View.GONE else View.VISIBLE

            binding.pages.text = if (post.itemCount > 0) "${post.itemCount} 页" else ""
            binding.pages.visibility = if (post.itemCount > 0) View.VISIBLE else View.GONE
            binding.metaRow.visibility =
                if (language.isBlank() && post.itemCount <= 0 && posted.isBlank()) View.GONE else View.VISIBLE

            binding.cover.setImageDrawable(null)
            if (post.coverUrl.isNotBlank()) {
                val width = binding.cover.resources.getDimensionPixelSize(
                    com.jmcomic.android.R.dimen.home_cover_width,
                )
                images.loadThumb(
                    siteId = post.site,
                    item = MediaItem(
                        id = post.key,
                        url = post.coverUrl,
                        previewUrl = post.coverUrl,
                        sampleUrl = post.sampleUrl,
                        fallbackUrl = post.fallbackCoverUrl.ifBlank { post.previewUrl },
                        ext = TextUtils.extFromUrl(post.coverUrl, post.ext),
                    ),
                    targetPx = width * 3,
                    isActive = { boundKey == post.key },
                ) { bitmap -> if (boundKey == post.key) binding.cover.setImageBitmap(bitmap) }
            }
            binding.card.setOnClickListener { onClick(post) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Post>() {
            override fun areItemsTheSame(oldItem: Post, newItem: Post): Boolean = oldItem.key == newItem.key
            override fun areContentsTheSame(oldItem: Post, newItem: Post): Boolean = oldItem == newItem
        }

        /** Colors are the exact EhUtils.BG_COLOR_* values from Ehviewer_CN_SXJ. */
        fun categoryColor(category: String): Int = when (category.trim().lowercase()) {
            "doujinshi" -> Color.parseColor("#F44336")
            "manga" -> Color.parseColor("#FF9800")
            "artist cg", "artistcg" -> Color.parseColor("#FBC02D")
            "game cg", "gamecg" -> Color.parseColor("#4CAF50")
            "western" -> Color.parseColor("#8BC34A")
            "non-h" -> Color.parseColor("#2196F3")
            "image set", "imageset" -> Color.parseColor("#3F51B5")
            "cosplay" -> Color.parseColor("#9C27B0")
            "asian porn", "asianporn" -> Color.parseColor("#9575CD")
            "misc" -> Color.parseColor("#F06292")
            else -> Color.BLACK
        }
    }
}
