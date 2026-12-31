package com.jmcomic.android.ui.settings

import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jmcomic.android.BuildConfig
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.databinding.ActivitySettingsBinding
import com.jmcomic.android.net.ProxyMode
import com.jmcomic.android.net.UserAgents
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.applyBottomInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.textfield.TextInputEditText

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val container get() = (application as JmApp).container
    private val settings get() = container.settings
    private var cacheSizeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.settingsScroll.applyBottomInset(extra = 24)
        binding.toolbar.setNavigationOnClickListener { finish() }
        bindValues()
        bindActions()
        updateCacheSizes()
        updateRulesInfo()
    }

    private fun bindValues() {
        when (settings.proxyMode) {
            ProxyMode.SYSTEM -> binding.rbProxySystem.isChecked = true
            ProxyMode.MANUAL -> binding.rbProxyManual.isChecked = true
            ProxyMode.OFF -> binding.rbProxyOff.isChecked = true
        }
        binding.inputProxyUrl.setText(settings.proxyUrl)
        binding.inputProxyBypass.setText(settings.proxyBypass)
        binding.switchProxyFallback.isChecked = settings.proxyFallback
        binding.textProxyState.text = getString(R.string.proxy_state, container.proxy.describe())

        binding.inputUa.setText(settings.defaultUa)

        binding.switchSafeMode.isChecked = settings.safeMode
        binding.switchShowMeta.isChecked = settings.showMeta
        binding.switchHighQualityThumb.isChecked = settings.highQualityThumb
        binding.seekColumns.progress = settings.gridColumns
        updateColumnsLabel(settings.gridColumns)

        if (settings.useMediaStore) binding.rbStorageMedia.isChecked = true else binding.rbStorageApp.isChecked = true
        binding.switchGroupSite.isChecked = settings.groupBySite
        binding.switchOverwrite.isChecked = settings.overwriteExisting
        binding.seekThreads.progress = settings.downloadThreads
        updateThreadsLabel(settings.downloadThreads)

        binding.switchRules.isChecked = settings.rulesEnabled
        when (settings.themeMode) {
            "dark" -> binding.rbThemeDark.isChecked = true
            "light" -> binding.rbThemeLight.isChecked = true
            else -> binding.rbThemeSystem.isChecked = true
        }
        binding.textVersion.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        binding.textVersion.setOnClickListener {
            startActivity(android.content.Intent(this, AboutActivity::class.java))
        }
    }

    private fun bindActions() {
        binding.proxyModeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rb_proxy_manual -> ProxyMode.MANUAL
                R.id.rb_proxy_off -> ProxyMode.OFF
                else -> ProxyMode.SYSTEM
            }
            if (mode == settings.proxyMode) return@setOnCheckedChangeListener
            settings.proxyMode = mode
            container.proxy.refresh()
            container.proxy.forgetRoutes()
            container.repository.invalidate()
            binding.textProxyState.text = getString(R.string.proxy_state, container.proxy.describe())
        }

        commitOnFocus(binding.inputProxyUrl) { value ->
            settings.proxyUrl = value.trim()
            container.proxy.refresh()
            container.proxy.forgetRoutes()
            container.repository.invalidate()
            binding.textProxyState.text = getString(R.string.proxy_state, container.proxy.describe())
        }
        commitOnFocus(binding.inputProxyBypass) { value ->
            settings.proxyBypass = value.trim()
            container.proxy.refresh()
        }
        binding.switchProxyFallback.setOnCheckedChangeListener { _, checked ->
            settings.proxyFallback = checked
            container.proxy.forgetRoutes()
        }

        commitOnFocus(binding.inputUa) { value ->
            settings.defaultUa = value.trim().ifBlank { UserAgents.DEFAULT }
        }

        binding.switchSafeMode.setOnCheckedChangeListener { _, checked -> settings.safeMode = checked }
        binding.switchShowMeta.setOnCheckedChangeListener { _, checked -> settings.showMeta = checked }
        binding.switchHighQualityThumb.setOnCheckedChangeListener { _, checked ->
            settings.highQualityThumb = checked
            container.repository.invalidate()
        }
        binding.seekColumns.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                settings.gridColumns = progress
                updateColumnsLabel(progress)
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })

        binding.storageGroup.setOnCheckedChangeListener { _, checkedId ->
            settings.useMediaStore = checkedId == R.id.rb_storage_media
        }
        binding.switchGroupSite.setOnCheckedChangeListener { _, checked -> settings.groupBySite = checked }
        binding.switchOverwrite.setOnCheckedChangeListener { _, checked -> settings.overwriteExisting = checked }
        binding.seekThreads.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                settings.downloadThreads = progress.coerceAtLeast(1)
                updateThreadsLabel(settings.downloadThreads)
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })

        binding.btnClearThumbs.setOnClickListener {
            container.images.clearThumbnails()
            updateCacheSizes()
            toast(getString(R.string.cache_cleared))
        }
        binding.btnClearMedia.setOnClickListener {
            container.images.clearMediaCache()
            updateCacheSizes()
            toast(getString(R.string.cache_cleared))
        }

        binding.switchRules.setOnCheckedChangeListener { _, checked ->
            settings.rulesEnabled = checked
            container.reloadRules()
            updateRulesInfo()
        }
        binding.btnReloadRules.setOnClickListener {
            val count = container.reloadRules()
            updateRulesInfo()
            toast(getString(R.string.rules_loaded, count))
        }

        binding.themeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rb_theme_dark -> "dark"
                R.id.rb_theme_light -> "light"
                else -> "system"
            }
            if (mode == settings.themeMode) return@setOnCheckedChangeListener
            settings.themeMode = mode
            (application as JmApp).applyTheme(mode)
        }
    }

    private fun updateColumnsLabel(value: Int) {
        binding.textColumns.text = if (value <= 0) {
            getString(R.string.grid_columns) + "：" + getString(R.string.grid_columns_auto)
        } else {
            getString(R.string.grid_columns) + "：$value"
        }
    }

    private fun updateThreadsLabel(value: Int) {
        binding.textThreads.text = getString(R.string.download_threads) + "：$value"
    }

    private fun updateRulesInfo() {
        val errors = container.registry.ruleErrors.value
        val text = buildString {
            append(
                getString(
                    R.string.rules_dir_missing,
                    java.io.File(filesDir, "gallery/rules").absolutePath,
                )
            )
            append("\n")
            append(getString(R.string.rules_loaded, container.registry.ruleCount.value))
            if (errors.isNotEmpty()) {
                append("\n")
                append(getString(R.string.rules_errors, errors.size))
                append("\n")
                append(errors.joinToString("\n"))
            }
        }
        binding.textRulesInfo.text = text
    }

    private fun updateCacheSizes() {
        binding.textCacheThumbs.text = getString(R.string.cache_thumb) + " · …"
        binding.textCacheMedia.text = getString(R.string.cache_media) + " · …"
        // Coalesce repeated refreshes (e.g. clearing thumbnails then media).
        cacheSizeJob?.cancel()
        cacheSizeJob = lifecycleScope.launch {
            val sizes = withContext(Dispatchers.IO) {
                container.images.thumbSizeOnDisk() to container.images.mediaSizeOnDisk()
            }
            if (!isFinishing && !isDestroyed) {
                binding.textCacheThumbs.text = getString(R.string.cache_thumb) + " · " + format(sizes.first)
                binding.textCacheMedia.text = getString(R.string.cache_media) + " · " + format(sizes.second)
            }
        }
    }

    private fun format(bytes: Long): String = com.jmcomic.android.core.TextUtils.formatBytes(bytes)

    private fun commitOnFocus(input: TextInputEditText, commit: (String) -> Unit) {
        input.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commit(input.text?.toString().orEmpty()) }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                input.clearFocus()
                commit(input.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        // Only write back fields that actually changed so onPause does not
        // schedule redundant SharedPreferences commits.
        val proxyUrl = binding.inputProxyUrl.text?.toString().orEmpty().trim()
        if (proxyUrl != settings.proxyUrl) settings.proxyUrl = proxyUrl
        val proxyBypass = binding.inputProxyBypass.text?.toString().orEmpty().trim()
        if (proxyBypass != settings.proxyBypass) settings.proxyBypass = proxyBypass
        val defaultUa = binding.inputUa.text?.toString().orEmpty().trim()
            .ifBlank { UserAgents.DEFAULT }
        if (defaultUa != settings.defaultUa) settings.defaultUa = defaultUa
        super.onPause()
    }
}
