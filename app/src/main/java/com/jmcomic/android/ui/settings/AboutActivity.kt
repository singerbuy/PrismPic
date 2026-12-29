package com.jmcomic.android.ui.settings

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jmcomic.android.BuildConfig
import com.jmcomic.android.R
import com.jmcomic.android.core.UpdateChecker
import com.jmcomic.android.databinding.ActivityAboutBinding
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyTopInset
import kotlinx.coroutines.launch

class AboutActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAboutBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.scroll.applyBottomInset(extra = 24)
        binding.btnBack.setOnClickListener { finish() }
        binding.version.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        binding.btnCheckUpdate.setOnClickListener { checkUpdate() }
    }

    private fun checkUpdate() {
        binding.btnCheckUpdate.isEnabled = false
        binding.btnCheckUpdate.setText(R.string.update_checking)
        lifecycleScope.launch {
            UpdateChecker.manualCheck(this@AboutActivity)
            binding.btnCheckUpdate.isEnabled = true
            binding.btnCheckUpdate.setText(R.string.update_check)
        }
    }
}
