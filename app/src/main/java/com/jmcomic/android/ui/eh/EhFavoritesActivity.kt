package com.jmcomic.android.ui.eh

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.databinding.ActivityEhFavoritesBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.home.WaterfallAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local EH favourites list. Server-side EH favourite sync is a later step. */
class EhFavoritesActivity : AppCompatActivity() {
    private lateinit var binding: ActivityEhFavoritesBinding
    private val container get() = (application as JmApp).container
    private lateinit var adapter: WaterfallAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEhFavoritesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        adapter = WaterfallAdapter(container.images) { post -> open(post) }
        binding.recycler.layoutManager = GridLayoutManager(this, 3)
        binding.recycler.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { container.ehLocal.list() }
            adapter.submitList(entries.map { it.toPost() })
            binding.empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun open(post: com.jmcomic.android.data.model.Post) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_EH_ID, post.id)
                .putExtra(MainActivity.EXTRA_OPEN_ALBUM_TITLE, post.title)
                .putExtra(MainActivity.EXTRA_OPEN_ALBUM_AUTHOR, post.author)
                .putExtra(MainActivity.EXTRA_OPEN_ALBUM_COVER, post.previewUrl)
                .putExtra(MainActivity.EXTRA_OPEN_EH_PAGE_URL, post.pageUrl)
                .putExtra(MainActivity.EXTRA_OPEN_EH_PAGES, post.itemCount)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
