package com.jmcomic.android.ui.eh

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.data.EhLocalStore
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.ActivityEhHistoryBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Injectable runtime seam for the EH history clear result/failure prompt.
 * Production clears via [ioClear] and shows a Toast; JVM tests inject [clear]
 * and [onFailure] to verify the decision without relying on Activity or source text.
 */
internal object EhHistoryClearAction {
    var clear: (suspend () -> Boolean)? = null
    var onFailure: ((String) -> Unit)? = null
    const val FAILURE_MESSAGE = "清空历史失败，请稍后重试"

    suspend fun execute(ioClear: suspend () -> Boolean, showFailure: (String) -> Unit) {
        val cleared = (clear ?: ioClear).invoke()
        if (!cleared) (onFailure ?: showFailure)(FAILURE_MESSAGE)
    }
}

/** EH watch history with the exact last-read page for every gallery. */
class EhHistoryActivity : AppCompatActivity() {
    private lateinit var binding: ActivityEhHistoryBinding
    private val container get() = (application as JmApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEhHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBack.setOnClickListener { finish() }
        binding.btnClear.setOnClickListener { confirmClear() }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        lifecycleScope.launch {
            val history = withContext(Dispatchers.IO) { container.ehLocal.histories() }
            render(history)
        }
    }

    private fun render(history: List<EhLocalStore.History>) {
        binding.listContainer.removeAllViews()
        binding.empty.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
        binding.btnClear.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE
        history.forEach { entry ->
            binding.listContainer.addView(buildRow(entry))
        }
    }

    private fun buildRow(entry: EhLocalStore.History): View {
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
            radius = dp(12).toFloat()
            setCardBackgroundColor(androidx.core.content.ContextCompat.getColor(context, R.color.surface))
            strokeWidth = dp(1)
            strokeColor = androidx.core.content.ContextCompat.getColor(context, R.color.divider)
            isClickable = true
            isFocusable = true
            setOnClickListener { resume(entry) }
            setOnLongClickListener { confirmRemove(entry); true }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(12), dp(10))
        }
        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(96))
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(context, R.color.surface_variant))
        }
        row.addView(cover)
        if (entry.post.previewUrl.isNotBlank()) {
            container.images.loadThumb(
                siteId = "eh",
                item = MediaItem(
                    id = "history-${entry.post.id}",
                    url = entry.post.previewUrl,
                    previewUrl = entry.post.previewUrl,
                    sampleUrl = entry.post.previewUrl,
                    ext = com.jmcomic.android.core.TextUtils.extFromUrl(entry.post.previewUrl),
                ),
                targetPx = 360,
                isActive = { true },
            ) { bitmap -> cover.setImageBitmap(bitmap) }
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        text.addView(TextView(this).apply {
            this.text = entry.post.displayTitle
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        text.addView(TextView(this).apply {
            val total = maxOf(entry.total, entry.post.itemCount)
            this.text = "上次阅读：第 ${entry.page + 1} / $total 页"
            textSize = 13f
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.accent))
            setPadding(0, dp(6), 0, 0)
        })
        text.addView(TextView(this).apply {
            this.text = buildString {
                if (entry.post.author.isNotBlank()) append(entry.post.author).append(" · ")
                append(SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(entry.updatedAt)))
            }
            textSize = 11f
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_tertiary))
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(text)
        card.addView(row)
        return card
    }

    private fun resume(entry: EhLocalStore.History) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_EH_ID, entry.post.id)
                .putExtra(MainActivity.EXTRA_OPEN_ALBUM_TITLE, entry.post.title)
                .putExtra(MainActivity.EXTRA_OPEN_ALBUM_AUTHOR, entry.post.author)
                .putExtra(MainActivity.EXTRA_OPEN_ALBUM_COVER, entry.post.previewUrl)
                .putExtra(MainActivity.EXTRA_OPEN_EH_PAGE_URL, entry.post.pageUrl)
                .putExtra(MainActivity.EXTRA_OPEN_EH_PAGES, entry.post.itemCount)
                .putExtra(MainActivity.EXTRA_OPEN_PAGE, entry.page)
                .putExtra(MainActivity.EXTRA_OPEN_EH_RESUME, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.eh_history_clear)
            .setMessage("清空全部 EH 观看历史？")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.eh_history_clear) { _, _ ->
                lifecycleScope.launch {
                    EhHistoryClearAction.execute(
                        ioClear = { withContext(Dispatchers.IO) { container.ehLocal.clearHistory() } },
                        showFailure = { message ->
                            Toast.makeText(this@EhHistoryActivity, message, Toast.LENGTH_LONG).show()
                        },
                    )
                    reload()
                }
            }
            .show()
    }

    private fun confirmRemove(entry: EhLocalStore.History) {
        MaterialAlertDialogBuilder(this)
            .setTitle("删除历史")
            .setMessage("从观看历史中移除《${entry.post.displayTitle}》？")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("删除") { _, _ ->
                container.ehLocal.removeHistory(entry.post.id)
                reload()
            }
            .show()
    }
}
