package com.jmcomic.android.ui.downloads

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.databinding.ActivityDownloadsBinding
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.download.DownloadExporter
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Download center backed by the process-wide DownloadManager. */
class DownloadsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDownloadsBinding
    private lateinit var adapter: DownloadAdapter
    private val container get() = (application as JmApp).container
    private var currentJobs: List<com.jmcomic.android.download.DownloadJob> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_downloads_export)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_export_pdf -> {
                    export(DownloadExporter.Format.PDF)
                    true
                }
                R.id.action_export_zip -> {
                    export(DownloadExporter.Format.ZIP)
                    true
                }
                R.id.action_export_long -> {
                    export(DownloadExporter.Format.LONG_IMAGE)
                    true
                }
                else -> false
            }
        }

        adapter = DownloadAdapter(
            onOpen = { job -> container.downloads.open(this, job) },
            onRetry = { job -> container.downloads.retry(job.id) },
            onCancel = { job -> container.downloads.cancel(job.id) },
        )
        binding.recycler.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        binding.recycler.adapter = adapter
        binding.recycler.applyBottomInset(extra = 8)

        binding.btnClearFinished.setOnClickListener {
            container.downloads.clearFinished()
        }
        binding.btnCancelAll.setOnClickListener {
            container.downloads.cancelAll()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.downloads.jobs.collect { jobs ->
                    currentJobs = jobs
                    adapter.submitList(jobs)
                    binding.emptyView.visibility = if (jobs.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun export(format: DownloadExporter.Format) {
        val jobs = currentJobs
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    DownloadExporter.export(applicationContext, jobs, format)
                }
            }
            result.onSuccess { file ->
                Toast.makeText(
                    this@DownloadsActivity,
                    getString(R.string.export_done, file.absolutePath),
                    Toast.LENGTH_LONG,
                ).show()
            }.onFailure { error ->
                Toast.makeText(
                    this@DownloadsActivity,
                    error.message ?: getString(R.string.export_empty),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
