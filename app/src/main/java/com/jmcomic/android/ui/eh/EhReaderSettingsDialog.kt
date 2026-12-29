package com.jmcomic.android.ui.eh

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.jmcomic.android.R
import com.jmcomic.android.core.Settings
import com.jmcomic.android.ui.common.dp

/** EhViewer-style native reader setting entries, persisted in Settings. */
object EhReaderSettingsDialog {
    fun show(context: Context, settings: Settings) {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(8), context.dp(20), context.dp(4))
        }
        fun heading(text: String) {
            root.addView(TextView(context).apply {
                this.text = text
                textSize = 13f
                setPadding(0, context.dp(10), 0, context.dp(2))
            })
        }
        fun radioGroup(title: String, labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
            heading(title)
            val group = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
            val buttons = labels.mapIndexed { index, label ->
                RadioButton(context).apply {
                    id = View.generateViewId()
                    text = label
                    isChecked = index == selected
                }.also { group.addView(it) }
            }
            group.setOnCheckedChangeListener { _, id ->
                val index = buttons.indexOfFirst { it.id == id }
                if (index >= 0) onSelect(index)
            }
            root.addView(group)
        }
        fun toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            root.addView(MaterialSwitch(context).apply {
                text = label
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChange(value) }
            })
        }
        radioGroup(
            "阅读方向",
            listOf("从左到右", "从右到左"),
            if (settings.ehReadingDirection == "rtl") 1 else 0,
        ) { settings.ehReadingDirection = if (it == 1) "rtl" else "ltr" }
        radioGroup(
            "屏幕方向",
            listOf("自动", "竖屏", "横屏"),
            when (settings.ehScreenRotation) {
                "portrait" -> 1
                "landscape" -> 2
                else -> 0
            },
        ) { settings.ehScreenRotation = listOf("auto", "portrait", "landscape")[it] }
        radioGroup(
            "页面缩放",
            listOf("适应宽度", "适应高度", "原始大小"),
            when (settings.ehPageScaling) {
                "fit_height" -> 1
                "original" -> 2
                else -> 0
            },
        ) { settings.ehPageScaling = listOf("fit_width", "fit_height", "original")[it] }
        toggle("防止熄屏", settings.ehKeepScreenOn) { settings.ehKeepScreenOn = it }
        toggle("音量键翻页", settings.ehVolumePage) { settings.ehVolumePage = it }
        toggle("反向音量键", settings.ehReverseVolume) { settings.ehReverseVolume = it }
        toggle("全屏阅读", settings.ehFullscreen) { settings.ehFullscreen = it }
        toggle("显示阅读进度", settings.ehShowProgress) { settings.ehShowProgress = it }
        toggle("自定义亮度", settings.ehCustomLightness) { settings.ehCustomLightness = it }
        heading("亮度")
        root.addView(SeekBar(context).apply {
            max = 200
            progress = settings.ehLightness
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) settings.ehLightness = progress
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        })
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.eh_reader_settings)
            .setView(ScrollView(context).apply { addView(root) })
            .setNegativeButton(R.string.close, null)
            .show()
    }
}
