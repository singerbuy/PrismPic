package com.jmcomic.android.ui.jm

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.ItemJmReaderPageBinding
import com.jmcomic.android.media.ImageEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Vertical long-strip reader adapter: pages are stacked with zero spacing and
 * each page keeps the original bitmap (no sampling / compression).
 *
 * Page loads share one adapter-level scope that is cancelled when the adapter
 * leaves its RecyclerView, so recycled holders never leave orphaned
 * SupervisorJobs behind.
 */
class JmReaderAdapter(
    private val images: ImageEngine,
    private val siteId: String,
    private val onTap: () -> Unit,
) : ListAdapter<MediaItem, JmReaderAdapter.Holder>(DIFF) {

    private var scope = newScope()

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        if (!scope.isActive) scope = newScope()
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        scope.cancel()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemJmReaderPageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: Holder) {
        holder.release()
        super.onViewRecycled(holder)
    }

    inner class Holder(private val binding: ItemJmReaderPageBinding) : RecyclerView.ViewHolder(binding.root) {
        private var job: Job? = null
        private var boundUrl: String = ""

        fun bind(item: MediaItem) {
            job?.cancel()
            boundUrl = item.url
            binding.page.setImageDrawable(null)
            binding.root.setOnClickListener { onTap() }
            binding.loading.visibility = View.VISIBLE
            binding.error.visibility = View.GONE
            job = scope.launch {
                try {
                    val bitmap = withContext(Dispatchers.IO) { images.loadOriginal(siteId, item) }
                    if (boundUrl != item.url) return@launch
                    binding.page.setImageBitmap(bitmap)
                    binding.page.requestLayout()
                    binding.loading.visibility = View.GONE
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    binding.loading.visibility = View.GONE
                    binding.error.visibility = View.VISIBLE
                    binding.error.text = error.message ?: "加载失败"
                }
            }
        }

        fun release() {
            job?.cancel()
            job = null
            boundUrl = ""
            binding.root.setOnClickListener(null)
            binding.page.setImageDrawable(null)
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
