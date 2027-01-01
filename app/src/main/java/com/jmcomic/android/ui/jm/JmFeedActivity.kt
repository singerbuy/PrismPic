package com.jmcomic.android.ui.jm

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.core.Logx
import com.jmcomic.android.data.model.GalleryPage
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.data.model.SearchQuery
import com.jmcomic.android.databinding.ActivityJmFeedBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.home.PostAdapter
import kotlinx.coroutines.launch

/** Generic JM discovery/account feed (favorites, tracking, watchlist, week, random, search). */
class JmFeedActivity : AppCompatActivity() {

    private lateinit var binding: ActivityJmFeedBinding
    private val container get() = (application as JmApp).container
    private lateinit var adapter: PostAdapter
    private var mode = MODE_RANDOM
    private var query = ""
    private var page = 1
    private var loading = false
    private var hasMore = true
    private var batchIds: List<String> = emptyList()
    private var folderId = "0"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityJmFeedBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener { finish() }
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_RANDOM
        query = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        batchIds = intent.getStringArrayListExtra(EXTRA_IDS).orEmpty()
        binding.toolbar.title = titleFor(mode)
        if (mode == MODE_FAVORITES) {
            binding.toolbar.inflateMenu(R.menu.menu_jm_feed)
            binding.toolbar.setOnMenuItemClickListener { item ->
                if (item.itemId == R.id.action_jm_folders) {
                    showFolderPicker()
                    true
                } else {
                    false
                }
            }
        }

        adapter = PostAdapter(
            siteNames = mapOf("jm" to "JM"),
            images = container.images,
            showMeta = { true },
            onClick = { openDetail(it) },
            onDownload = { post ->
                container.downloads.enqueue(container.enqueuePost(post))
                Toast.makeText(this, R.string.download_enqueued, Toast.LENGTH_SHORT).show()
            },
        )
        binding.recycler.layoutManager = GridLayoutManager(
            this,
            if (resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            ) 2 else 1,
        )
        binding.recycler.adapter = adapter
        binding.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (loading || !hasMore) return
                val last = (recyclerView.layoutManager as? GridLayoutManager)
                    ?.findLastVisibleItemPosition() ?: 0
                val count = adapter.itemCount
                if (count > 0 && last >= count - 6) load(false)
            }
        })
        load(true)
    }

    private fun titleFor(mode: String): String = when (mode) {
        MODE_FAVORITES -> getString(R.string.jm_account_favorites)
        MODE_TRACKING -> getString(R.string.jm_tracking)
        MODE_WATCHLIST -> getString(R.string.jm_watchlist)
        MODE_WEEK -> getString(R.string.jm_week)
        MODE_LATEST -> getString(R.string.jm_latest_updates)
        MODE_SERIAL -> getString(R.string.jm_weekly_serial)
        MODE_BATCH -> "批量解析"
        MODE_RANKING -> getString(R.string.jm_ranking)
        MODE_SEARCH -> query.ifBlank { getString(R.string.search) }
        else -> getString(R.string.jm_random)
    }

    private fun load(reset: Boolean) {
        if (loading) return
        if (reset) {
            page = 1
            hasMore = true
            adapter.submitList(emptyList())
        }
        loading = true
        binding.progress.visibility = View.VISIBLE
        binding.empty.visibility = View.GONE
        lifecycleScope.launch {
            val result = runCatching {
                // Adapter methods parse JSON envelopes; keep them off the main thread.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val jm = container.jmAdapter() ?: error("JM 模块不可用")
                    when (mode) {
                        MODE_FAVORITES -> jm.accountFavorites(page, folderId)
                        MODE_TRACKING -> jm.tracking(page)
                        MODE_WATCHLIST -> jm.watchList(page)
                        MODE_WEEK -> jm.weekPage(page)
                        MODE_LATEST -> jm.latestPage(page)
                        MODE_SERIAL -> jm.weekPage(page, "another")
                        MODE_BATCH -> jm.postsByIds(batchIds)
                        MODE_RANKING -> jm.ranking("week", page)
                        MODE_SEARCH -> jm.search(SearchQuery(tags = query, page = page))
                        else -> jm.randomPage()
                    }
                }
            }
            loading = false
            binding.progress.visibility = View.GONE
            result.onSuccess { data: GalleryPage ->
                hasMore = data.hasMore && mode != MODE_RANDOM && mode != MODE_BATCH
                page += 1
                val merged = if (reset) {
                    FeedListMerge.merge(emptyList(), data.posts)
                } else {
                    FeedListMerge.merge(adapter.currentList, data.posts)
                }
                adapter.submitList(merged)
                if (merged.isEmpty()) {
                    binding.empty.visibility = View.VISIBLE
                    binding.empty.text = "暂无内容"
                }
            }.onFailure { error ->
                val message = failureMessage(error, FAILED_LOAD_MESSAGE) {
                    Logx.e("JmFeed", "load failed: mode=$mode page=$page", it)
                }
                binding.empty.visibility = View.VISIBLE
                binding.empty.text = message
            }
        }
    }

    private fun openDetail(post: Post) {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_ALBUM_ID, post.id)
                putExtra(MainActivity.EXTRA_OPEN_ALBUM_TITLE, post.title)
                putExtra(MainActivity.EXTRA_OPEN_ALBUM_COVER, post.previewUrl)
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
        )
    }

    private fun showFolderPicker() {
        lifecycleScope.launch {
            val folders = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    container.jmAdapter()?.favoriteFolders().orEmpty()
                }
            }.getOrElse { error ->
                val message = failureMessage(error, FAILED_FOLDERS_MESSAGE) {
                    Logx.e("JmFeed", "favoriteFolders failed", it)
                }
                Toast.makeText(this@JmFeedActivity, message, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = listOf("全部收藏") + folders.map { it.second }
            androidx.appcompat.app.AlertDialog.Builder(this@JmFeedActivity)
                .setTitle(R.string.jm_favorite_folders)
                .setItems(labels.toTypedArray()) { _, index ->
                    folderId = if (index == 0) "0" else folders[index - 1].first
                    binding.toolbar.title =
                        if (index == 0) getString(R.string.jm_account_favorites)
                        else getString(R.string.jm_favorite_folders) + " · " + labels[index]
                    load(true)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    companion object {
        const val FAILED_LOAD_MESSAGE = "加载失败，请稍后重试"
        const val FAILED_FOLDERS_MESSAGE = "收藏夹加载失败，请稍后重试"

        /** Log the raw exception for diagnosis and return fixed, safe user-facing copy. */
        internal fun failureMessage(
            error: Throwable,
            fallback: String,
            log: (Throwable) -> Unit,
        ): String {
            log(error)
            return fallback
        }

        const val EXTRA_MODE = "mode"
        const val EXTRA_QUERY = "query"
        const val EXTRA_IDS = "ids"
        const val MODE_FAVORITES = "favorites"
        const val MODE_TRACKING = "tracking"
        const val MODE_WATCHLIST = "watchlist"
        const val MODE_WEEK = "week"
        const val MODE_RANDOM = "random"
        const val MODE_SEARCH = "search"
        const val MODE_RANKING = "ranking"
        const val MODE_LATEST = "latest"
        const val MODE_SERIAL = "serial"
        const val MODE_BATCH = "batch"

        fun intent(context: android.content.Context, mode: String, query: String = ""): Intent =
            Intent(context, JmFeedActivity::class.java)
                .putExtra(EXTRA_MODE, mode)
                .putExtra(EXTRA_QUERY, query)

        fun batchIntent(context: android.content.Context, ids: List<String>): Intent =
            Intent(context, JmFeedActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_BATCH)
                .putStringArrayListExtra(EXTRA_IDS, ArrayList(ids))
    }
}
