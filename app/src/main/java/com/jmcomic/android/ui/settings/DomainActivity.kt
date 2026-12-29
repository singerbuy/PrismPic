package com.jmcomic.android.ui.settings

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.databinding.ActivityDomainBinding
import com.jmcomic.android.site.adapters.JmDomainManager
import com.jmcomic.android.ui.common.applyTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DomainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDomainBinding
    private val container get() = (application as JmApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDomainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnTest.setOnClickListener { test() }
        binding.summary.text = currentSummary()
        if (container.settings.jmDomainsTestedAt == 0L) test()
    }

    private fun currentSummary(): String {
        val settings = container.settings
        val time = if (settings.jmDomainsTestedAt > 0) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(settings.jmDomainsTestedAt))
        } else {
            "尚未检测"
        }
        return buildString {
            append(getString(R.string.jm_domains_hint))
            append("\n\n上次检测：").append(time)
            append("\nAPI：").append(JmDomainManager.apiHosts(settings).joinToString(", "))
            append("\nHTML：").append(JmDomainManager.htmlHosts(settings).joinToString(", "))
            append("\n图床：").append(JmDomainManager.imageHosts(settings).joinToString(", "))
        }
    }

    private fun test() {
        if (binding.progress.visibility == android.view.View.VISIBLE) return
        binding.progress.visibility = android.view.View.VISIBLE
        binding.btnTest.isEnabled = false
        binding.results.text = "正在并发检测…"
        lifecycleScope.launch {
            val report = runCatching {
                withContext(Dispatchers.IO) {
                    JmDomainManager.testAll(container.http, container.settings)
                }
            }.getOrNull()
            binding.progress.visibility = android.view.View.GONE
            binding.btnTest.isEnabled = true
            if (report == null) {
                binding.results.text = "检测失败"
            } else {
                binding.summary.text = currentSummary()
                binding.results.text = report.results
                    .sortedWith(compareBy({ it.kind }, { it.latencyMs }))
                    .joinToString("\n") { result ->
                        val mark = if (result.ok) "✓" else "✗"
                        "$mark [${result.kind}] ${result.domain}  ${result.latencyMs}ms" +
                            if (result.ok) "" else "  ${result.error}"
                    }
            }
        }
    }
}
