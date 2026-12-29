package com.jmcomic.android.ui.eh

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.R
import com.jmcomic.android.core.Settings
import com.jmcomic.android.databinding.DialogEhReaderMenuBinding

/** The EhViewer reader "菜单" dialog, matching dialog_gallery_menu.xml. */
object EhReaderMenuDialog {
    fun show(context: Context, settings: Settings, onChanged: () -> Unit = {}) {
        val binding = DialogEhReaderMenuBinding.inflate(android.view.LayoutInflater.from(context))
        binding.screenRotation.setSelection(
            listOf("auto", "portrait", "landscape", "sensor").indexOf(settings.ehScreenRotation).coerceAtLeast(0),
        )
        binding.refreshRate.setSelection(
            listOf(0, 60, 90, 120, -1).indexOf(settings.ehRefreshRate).coerceAtLeast(0),
        )
        binding.readingDirection.setSelection(
            listOf("ltr", "rtl", "ttb").indexOf(settings.ehReadingDirection).coerceAtLeast(0),
        )
        binding.pageScaling.setSelection(
            listOf("actual", "fit_width", "fit_height", "fit_screen", "fixed").indexOf(settings.ehPageScaling)
                .coerceAtLeast(0),
        )
        binding.startPosition.setSelection(settings.ehStartPosition)
        binding.startTransferTime.progress = settings.ehAutoTransferTime
        binding.keepScreenOn.isChecked = settings.ehKeepScreenOn
        binding.showClock.isChecked = settings.ehShowClock
        binding.showProgress.isChecked = settings.ehShowProgress
        binding.showBattery.isChecked = settings.ehShowBattery
        binding.showPageInterval.isChecked = settings.ehShowPageInterval
        binding.volumePage.isChecked = settings.ehVolumePage
        binding.reverseVolumePage.isChecked = settings.ehReverseVolume
        binding.readingFullscreen.isChecked = settings.ehFullscreen
        binding.customScreenLightness.isChecked = settings.ehCustomLightness
        binding.screenLightness.progress = settings.ehLightness
        binding.screenLightness.isEnabled = settings.ehCustomLightness
        binding.customScreenLightness.setOnCheckedChangeListener { _, checked ->
            binding.screenLightness.isEnabled = checked
        }
        binding.volumePage.setOnCheckedChangeListener { _, checked ->
            binding.reverseVolumePage.visibility = if (checked) android.view.View.VISIBLE else android.view.View.GONE
        }
        binding.reverseVolumePage.visibility =
            if (settings.ehVolumePage) android.view.View.VISIBLE else android.view.View.GONE
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.eh_reader_menu)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_filter_apply) { _, _ ->
                settings.ehScreenRotation =
                    listOf("auto", "portrait", "landscape", "sensor")[binding.screenRotation.selectedItemPosition]
                settings.ehRefreshRate = listOf(0, 60, 90, 120, -1)[binding.refreshRate.selectedItemPosition]
                settings.ehReadingDirection =
                    listOf("ltr", "rtl", "ttb")[binding.readingDirection.selectedItemPosition]
                settings.ehPageScaling = listOf("actual", "fit_width", "fit_height", "fit_screen", "fixed")[
                    binding.pageScaling.selectedItemPosition
                ]
                settings.ehStartPosition = binding.startPosition.selectedItemPosition
                settings.ehAutoTransferTime = binding.startTransferTime.progress.coerceAtLeast(1)
                settings.ehKeepScreenOn = binding.keepScreenOn.isChecked
                settings.ehShowClock = binding.showClock.isChecked
                settings.ehShowProgress = binding.showProgress.isChecked
                settings.ehShowBattery = binding.showBattery.isChecked
                settings.ehShowPageInterval = binding.showPageInterval.isChecked
                settings.ehVolumePage = binding.volumePage.isChecked
                settings.ehReverseVolume = binding.reverseVolumePage.isChecked
                settings.ehFullscreen = binding.readingFullscreen.isChecked
                settings.ehCustomLightness = binding.customScreenLightness.isChecked
                settings.ehLightness = binding.screenLightness.progress
                onChanged()
            }
            .show()
    }
}
