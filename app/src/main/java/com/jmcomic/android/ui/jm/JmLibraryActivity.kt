package com.jmcomic.android.ui.jm

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.tabs.TabLayout
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.databinding.ActivityJmLibraryBinding
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.MainActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * JM local shelf: reading history and local-only favourites. Account
 * favourites are intentionally not fetched or mixed in here.
 */
class JmLibraryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityJmLibraryBinding
    private val container get() = (application as JmApp).container
    private lateinit var adapter: JmLibraryAdapter
    private var tab: Int = TAB_HISTORY
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityJmLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener { finish() }

        tab = intent.getIntExtra(EXTRA_TAB, TAB_HISTORY).coerceIn(0, 1)
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.jm_history))
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.jm_favorites))
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                this@JmLibraryActivity.tab = tab.position
                load()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        adapter = JmLibraryAdapter(container.images) { row, continueRead ->
            open(row, continueRead)
        }
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter
        binding.tabs.getTabAt(tab)?.select()
        load()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        val targetTab = tab
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) { readRows(targetTab) }
            if (tab != targetTab) return@launch
            renderRows(targetTab, rows)
            if (targetTab != TAB_HISTORY) return@launch
            val jm = container.jmAdapter() ?: return@launch
            if (!jm.hasSession()) return@launch
            val page = withContext(Dispatchers.IO) {
                runCatching { jm.watchList(1) }.getOrNull()
            } ?: return@launch
            withContext(Dispatchers.IO) {
                container.jmLocal.mergeAccountHistory(
                    page.posts.map { post ->
                        com.jmcomic.android.data.JmHistoryEntry(
                            albumId = post.id,
                            title = post.title,
                            author = post.author,
                            coverUrl = post.previewUrl,
                            updatedAt = 0L,
                        )
                    },
                )
            }
            if (tab != targetTab) return@launch
            val merged = withContext(Dispatchers.IO) { readRows(targetTab) }
            if (tab == targetTab) renderRows(targetTab, merged)
        }
    }

    private fun readRows(targetTab: Int): List<JmShelfRow> =
        if (targetTab == TAB_HISTORY) {
            container.jmLocal.histories().map { entry ->
                JmShelfRow(
                    albumId = entry.albumId,
                    title = entry.title,
                    author = entry.author,
                    coverUrl = entry.coverUrl,
                    chapterId = entry.chapterId,
                    chapterName = entry.chapterName,
                    chapterIndex = entry.chapterIndex,
                    page = entry.page,
                )
            }
        } else {
            container.jmLocal.favorites().map { entry ->
                JmShelfRow(
                    albumId = entry.albumId,
                    title = entry.title,
                    author = entry.author,
                    coverUrl = entry.coverUrl,
                    isFavorite = true,
                )
            }
        }

    private fun renderRows(targetTab: Int, rows: List<JmShelfRow>) {
        binding.progress.visibility = android.view.View.GONE
        adapter.submitList(rows)
        val empty = rows.isEmpty()
        binding.empty.visibility = if (empty) android.view.View.VISIBLE else android.view.View.GONE
        binding.empty.text = getString(
            if (targetTab == TAB_HISTORY) R.string.jm_history_empty else R.string.jm_favorites_empty,
        )
        binding.recycler.visibility = if (empty) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun open(row: JmShelfRow, continueRead: Boolean) {
        val target = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_ALBUM_ID, row.albumId)
            putExtra(MainActivity.EXTRA_OPEN_ALBUM_TITLE, row.title)
            putExtra(MainActivity.EXTRA_OPEN_ALBUM_AUTHOR, row.author)
            putExtra(MainActivity.EXTRA_OPEN_ALBUM_COVER, row.coverUrl)
            if (continueRead && row.chapterId.isNotBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_CHAPTER_ID, row.chapterId)
                putExtra(MainActivity.EXTRA_OPEN_CHAPTER_NAME, row.chapterName)
                putExtra(MainActivity.EXTRA_OPEN_CHAPTER_INDEX, row.chapterIndex)
                putExtra(MainActivity.EXTRA_OPEN_PAGE, row.page)
            }
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(target)
        finish()
    }

    companion object {
        const val EXTRA_TAB = "tab"
        const val TAB_HISTORY = 0
        const val TAB_FAVORITES = 1

        const val EXTRA_ALBUM_ID = "album_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUTHOR = "author"
        const val EXTRA_COVER = "cover"
        const val EXTRA_CHAPTER_ID = "chapter_id"
        const val EXTRA_CHAPTER_NAME = "chapter_name"
        const val EXTRA_CHAPTER_INDEX = "chapter_index"
        const val EXTRA_PAGE = "page"
        const val EXTRA_CONTINUE = "continue"

        fun intent(context: android.content.Context, tab: Int): Intent =
            Intent(context, JmLibraryActivity::class.java).putExtra(EXTRA_TAB, tab)
    }
}
