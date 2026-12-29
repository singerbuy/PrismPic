package com.jmcomic.android.ui.downloads

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.download.DownloadJob
import com.jmcomic.android.download.DownloadManager
import com.jmcomic.android.download.DownloadStatus
import com.jmcomic.android.databinding.ItemDownloadBinding

class DownloadAdapter(
    private val onOpen: (DownloadJob) -> Unit,
    private val onRetry: (DownloadJob) -> Unit,
    private val onCancel: (DownloadJob) -> Unit,
) : ListAdapter<DownloadJob, DownloadAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(job: DownloadJob) {
            binding.title.text = job.title.ifBlank { job.fileName }
            binding.meta.text = "${job.siteName} · ${job.fileName} · ${DownloadManager.kindLabel(job.kind)}"
            val status = DownloadManager.preview(job)
            binding.status.text = when (job.status) {
                DownloadStatus.RUNNING -> "$status · ${job.sizeText}"
                DownloadStatus.COMPLETED, DownloadStatus.SKIPPED -> status + " · " + job.sizeText
                else -> status
            }
            binding.error.visibility = if (job.error.isNotBlank()) View.VISIBLE else View.GONE
            binding.error.text = job.error

            when (job.status) {
                DownloadStatus.COMPLETED, DownloadStatus.SKIPPED -> {
                    binding.progress.isIndeterminate = false
                    binding.progress.setProgressCompat(100, true)
                }
                DownloadStatus.RUNNING -> {
                    if (job.total > 0) {
                        binding.progress.isIndeterminate = false
                        binding.progress.setProgressCompat(job.progress, true)
                    } else {
                        binding.progress.isIndeterminate = true
                    }
                }
                else -> {
                    binding.progress.isIndeterminate = false
                    binding.progress.setProgressCompat(job.progress, false)
                }
            }

            binding.btnOpen.visibility =
                if (job.savedUri.isNotBlank() && job.status.isTerminal) View.VISIBLE else View.GONE
            binding.btnRetry.visibility =
                if (job.status == DownloadStatus.FAILED || job.status == DownloadStatus.CANCELLED) View.VISIBLE else View.GONE
            binding.btnCancel.visibility = if (job.status.isTerminal) View.GONE else View.VISIBLE

            binding.btnOpen.setOnClickListener { onOpen(job) }
            binding.btnRetry.setOnClickListener { onRetry(job) }
            binding.btnCancel.setOnClickListener { onCancel(job) }
            binding.card.setOnClickListener {
                if (job.status.isTerminal && job.savedUri.isNotBlank()) onOpen(job)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<DownloadJob>() {
            override fun areItemsTheSame(oldItem: DownloadJob, newItem: DownloadJob): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DownloadJob, newItem: DownloadJob): Boolean =
                oldItem == newItem
        }
    }
}
