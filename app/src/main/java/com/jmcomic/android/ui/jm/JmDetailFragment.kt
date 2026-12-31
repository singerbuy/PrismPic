package com.jmcomic.android.ui.jm

import android.os.Bundle
import android.content.Intent
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.data.model.Post
import com.jmcomic.android.databinding.FragmentJmDetailBinding
import com.jmcomic.android.databinding.ItemJmChapterCardBinding
import com.jmcomic.android.site.adapters.JmAlbumInfo
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.common.showSnack
import com.jmcomic.android.ui.common.tintMenuIcons
import com.jmcomic.android.data.LocalStoreIo
import com.jmcomic.android.data.JmFavoriteEntry
import com.jmcomic.android.data.JmHistoryEntry
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import android.widget.Toast
import org.json.JSONObject
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.GridLayout
import android.widget.TextView
import com.google.android.material.tabs.TabLayout
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.download.DownloadRequest

/** JM album detail: metadata + chapter list; chapter click opens the vertical reader. */
class JmDetailFragment : Fragment() {

    private var _binding: FragmentJmDetailBinding? = null
    private val binding get() = _binding!!
    private val viewModel: JmDetailViewModel by viewModels()
    private val container get() = (requireActivity().application as JmApp).container
    private var currentInfo: JmAlbumInfo? = null
    private var resumeHistory: JmHistoryEntry? = null
    private var previewLoaded = false
    private var previewAlbumId = ""
    private var commentsLoaded = false
    private val renderGate = DetailRenderGate()

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentJmDetailBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val albumId = arguments?.getString(ARG_ALBUM_ID).orEmpty()
        val fallbackTitle = arguments?.getString(ARG_TITLE).orEmpty()
        val fallbackCover = arguments?.getString(ARG_COVER).orEmpty()

        binding.root.applyTopInset()
        binding.toolbar.setNavigationOnClickListener {
            requireActivity().supportFragmentManager.popBackStack()
        }
        binding.toolbar.inflateMenu(R.menu.menu_jm_detail)
        binding.toolbar.tintMenuIcons(R.color.white)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_favorite -> {
                    toggleFavorite()
                    true
                }
                R.id.action_download_cover -> {
                    downloadCover()
                    true
                }
                R.id.action_account_favorite -> {
                    val id = currentInfo?.id ?: arguments?.getString(ARG_ALBUM_ID).orEmpty()
                    userAction("账号收藏") { adapter -> adapter.toggleFavorite(id) }
                    true
                }
                else -> false
            }
        }
        binding.toolbar.title = ""
        binding.detailTabs.addOnTabSelectedListener(
            object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    showDetailTab(tab.position)
                }

                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
            },
        )
        setupDetailTabs()
        showDetailTab(0)
        binding.retryButton.setOnClickListener { viewModel.load(albumId, force = true) }
        if (albumId.isBlank()) {
            showError("缺少作品 ID")
            return
        }
        binding.btnComments.setOnClickListener {
            startActivity(
                Intent(requireContext(), JmCommentsActivity::class.java)
                    .putExtra(JmCommentsActivity.EXTRA_ALBUM_ID, albumId),
            )
        }
        binding.btnLike.setOnClickListener {
            userAction("点赞") { adapter -> adapter.likeAlbum(albumId) }
        }
        binding.btnTracking.setOnClickListener {
            userAction("追更") { adapter -> adapter.toggleTracking(albumId) }
        }
        binding.btnDownloadAlbum.setOnClickListener {
            currentInfo?.let { info -> chooseDownloadChapter(info) }
        }
        binding.btnBatchDownload.setOnClickListener {
            currentInfo?.let { info -> confirmBatchDownload(info) }
        }
        if (fallbackCover.isNotBlank()) loadCover(fallbackCover, fallbackTitle)
        viewModel.load(albumId)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    binding.progress.visibility = if (state.loading) View.VISIBLE else View.GONE
                    binding.errorView.visibility = if (state.error != null) View.VISIBLE else View.GONE
                    binding.errorText.text = state.error
                    state.info?.let { render(it) }
                }
            }
        }
    }

    private fun render(info: JmAlbumInfo) {
        currentInfo = info
        if (previewAlbumId != info.id) {
            previewLoaded = false
            previewAlbumId = info.id
            binding.previewContainer.removeAllViews()
        }
        binding.scroll.visibility = View.VISIBLE
        binding.title.text = info.title
        binding.toolbar.title = ""
        binding.toolbar.subtitle = ""
        binding.meta.text = getString(
            R.string.jm_meta,
            displayAuthors(info.author),
            info.pageCount,
            info.chapters.size,
        )
        binding.jmId.text = getString(R.string.jm_id, info.id)
        updateFavoriteIcon(info)
        val metadataId = info.id
        val metadataTitle = info.title
        val metadataAuthor = info.author
        val metadataCover = info.coverUrl
        if (renderGate.shouldWriteMetadata(metadataId, metadataTitle, metadataAuthor, metadataCover)) {
            LocalStoreIo.run {
                container.jmLocal.recordAlbumMetadata(
                    albumId = metadataId,
                    title = metadataTitle,
                    author = metadataAuthor,
                    coverUrl = metadataCover,
                )
            }
        }
        binding.tags.visibility = if (info.tags.isEmpty()) View.GONE else View.VISIBLE
        binding.tags.text = info.tags.take(16).joinToString("  ") {
            com.jmcomic.android.core.GlobalTagTranslator.translate(it)
        }
        binding.description.visibility = if (info.description.isBlank()) View.GONE else View.VISIBLE
        binding.description.text = info.description
        binding.chapterCount.text = getString(R.string.jm_chapter_count, info.chapters.size)
        binding.detailTabs.getTabAt(1)?.text =
            getString(R.string.jm_chapters) + " (${info.chapters.size})"
        (binding.detailTabs.getTabAt(1)?.customView as? TextView)?.text =
            getString(R.string.jm_chapters) + " (${info.chapters.size})"
        val historyAlbumId = info.id
        if (renderGate.shouldLoadResume(historyAlbumId)) {
            viewLifecycleOwner.lifecycleScope.launch {
                val resume = withContext(Dispatchers.IO) {
                    container.jmLocal.histories().firstOrNull {
                        it.albumId == historyAlbumId && it.chapterId.isNotBlank()
                    }
                }
                if (_binding == null || !isAdded) return@launch
                resumeHistory = resume
                binding.resumeButton.visibility = if (resume == null) View.GONE else View.VISIBLE
                binding.resumeButton.text = resume?.let {
                    getString(R.string.jm_resume_reading, it.chapterIndex.coerceAtLeast(1), it.page + 1)
                }
            }
        }
        binding.resumeButton.setOnClickListener {
            val history = resumeHistory ?: return@setOnClickListener
            val chapter = info.chapters.firstOrNull { it.id == history.chapterId }
                ?: info.chapters.getOrNull(history.chapterIndex - 1)
                ?: return@setOnClickListener
            (requireActivity() as MainActivity).openJmReader(info, chapter, history.page)
        }
        binding.btnStartReading.setOnClickListener {
            val history = resumeHistory
            val chapter = history?.let {
                info.chapters.firstOrNull { chapter -> chapter.id == it.chapterId }
                    ?: info.chapters.getOrNull(it.chapterIndex - 1)
            } ?: info.chapters.firstOrNull()
            if (chapter == null) {
                binding.root.showSnack("没有可阅读的章节")
            } else {
                (requireActivity() as MainActivity).openJmReader(
                    info,
                    chapter,
                    history?.takeIf { it.chapterId == chapter.id }?.page ?: 0,
                )
            }
        }
        if (renderGate.shouldLoadCover(info.coverUrl)) loadCover(info.coverUrl, info.title)
        if (renderGate.shouldRenderChapters(info.id, info.chapters)) renderChapters(info)
    }

    private fun showDetailTab(index: Int) {
        binding.infoPanel.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.chaptersPanel.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.previewPanel.visibility = if (index == 2) View.VISIBLE else View.GONE
        binding.commentsPanel.visibility = if (index == 3) View.VISIBLE else View.GONE
        if (index == 2) loadPreview()
        if (index == 3) loadComments()
        for (i in 0 until binding.detailTabs.tabCount) {
            val view = binding.detailTabs.getTabAt(i)?.customView as? TextView ?: continue
            val active = i == index
            view.setBackgroundResource(if (active) R.drawable.bg_tab_selected else 0)
            view.setTextColor(
                androidx.core.content.ContextCompat.getColor(
                    requireContext(),
                    if (active) R.color.white else R.color.text_secondary,
                ),
            )
        }
    }

    private fun setupDetailTabs() {
        val labels = listOf(
            getString(R.string.jm_tab_info),
            getString(R.string.jm_chapters),
            getString(R.string.jm_tab_preview),
            getString(R.string.jm_tab_comments),
        )
        for (i in 0 until binding.detailTabs.tabCount) {
            val tab = binding.detailTabs.getTabAt(i) ?: continue
            tab.customView = TextView(requireContext()).apply {
                text = labels.getOrElse(i) { "" }
                gravity = android.view.Gravity.CENTER
                textSize = 13f
                setPadding(requireContext().dp(12), 0, requireContext().dp(12), 0)
                layoutParams = android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        }
    }

    private fun loadComments() {
        if (commentsLoaded) return
        val albumId = currentInfo?.id ?: arguments?.getString(ARG_ALBUM_ID).orEmpty()
        if (albumId.isBlank()) return
        commentsLoaded = true
        viewLifecycleOwner.lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                runCatching { container.jmAdapter()?.comments(albumId, 1) }.getOrNull()
            }
            if (_binding == null || !isAdded) return@launch
            if (data == null) {
                // Allow the next visit to the comments tab to retry after a failure.
                commentsLoaded = false
                return@launch
            }
            binding.commentsContainer.removeAllViews()
            val list = data?.optJSONArray("list") ?: org.json.JSONArray()
            (binding.detailTabs.getTabAt(3)?.customView as? TextView)?.text =
                getString(R.string.jm_tab_comments) + " (${list.length()})"
            if (list.length() == 0) {
                addCommentLabel("暂无评论")
                return@launch
            }
            for (i in 0 until list.length()) {
                list.optJSONObject(i)?.let { addCommentView(it, 0) }
            }
        }
    }

    private fun addCommentView(item: JSONObject, depth: Int) {
        val user = item.optString("username").ifBlank {
            item.optString("nickname").ifBlank { "匿名" }
        }
        val content = item.optString("content").ifBlank { item.optString("comment") }
            .replace(COMMENT_BR, "\n")
            .replace(COMMENT_TAG, "")
            .replace("&nbsp;", " ")
            .trim()
        val date = item.optString("created_at").ifBlank {
            item.optString("date").ifBlank { item.optString("create_time") }
        }
        val likes = item.opt("likes") ?: item.opt("like") ?: 0
        val view = android.widget.TextView(requireContext()).apply {
            text = buildString {
                append("　".repeat(depth)).append(user)
                if (date.isNotBlank()) append("  ").append(date)
                append("\n").append(content)
                append("\n赞 ").append(likes)
            }
            textSize = 13f
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(context, R.color.surface))
            setPadding(24, 20, 24, 20)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = requireContext().dp(8) }
        }
        binding.commentsContainer.addView(view)
        val replies = item.optJSONArray("replies") ?: org.json.JSONArray()
        for (i in 0 until replies.length()) {
            replies.optJSONObject(i)?.let { addCommentView(it, depth + 1) }
        }
    }

    private fun addCommentLabel(text: String) {
        binding.commentsContainer.addView(android.widget.TextView(requireContext()).apply {
            this.text = text
            textSize = 13f
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_tertiary))
            gravity = android.view.Gravity.CENTER
            setPadding(0, 40, 0, 40)
        })
    }

    private fun loadPreview() {
        val info = currentInfo ?: return
        if (previewLoaded) return
        val history = resumeHistory
        val chapter = history?.let {
            info.chapters.firstOrNull { chapter -> chapter.id == it.chapterId }
                ?: info.chapters.getOrNull(it.chapterIndex - 1)
        } ?: info.chapters.firstOrNull() ?: return
        previewLoaded = true
        binding.previewText.visibility = View.VISIBLE
        binding.previewText.text = "正在加载预览…"
        viewLifecycleOwner.lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                runCatching {
                    container.jmAdapter()?.chapterItems(chapter.id, chapter.name).orEmpty()
                }.getOrDefault(emptyList())
            }
            binding.previewContainer.removeAllViews()
            items.take(12).forEach { item ->
                val image = ImageView(requireContext()).apply {
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        height = GridLayout.LayoutParams.WRAP_CONTENT
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                        rowSpec = GridLayout.spec(GridLayout.UNDEFINED)
                        setMargins(
                            requireContext().dp(4),
                            requireContext().dp(4),
                            requireContext().dp(4),
                            requireContext().dp(4),
                        )
                    }
                }
                binding.previewContainer.addView(image)
                container.images.loadThumb(
                    siteId = "jm",
                    item = item,
                    targetPx = 520,
                    isActive = { _binding != null },
                ) { bitmap -> image.setImageBitmap(bitmap) }
            }
            if (items.isEmpty()) {
                binding.previewText.text = "暂无预览"
            } else {
                binding.previewText.visibility = View.GONE
            }
        }
    }

    private fun displayAuthors(raw: String): String {
        val cleaned = raw.trim().removePrefix("[").removeSuffix("]").replace("\"", "")
        return cleaned.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(" / ").ifBlank { "未知作者" }
    }

    private fun updateFavoriteIcon(info: JmAlbumInfo) {
        val favorite = container.jmLocal.isFavorite(info.id)
        binding.toolbar.menu.findItem(R.id.action_favorite)?.apply {
            iconTintList = ColorStateList.valueOf(
                ContextCompat.getColor(requireContext(), R.color.accent),
            )
            setIcon(if (favorite) R.drawable.ic_star else R.drawable.ic_star_border)
            title = getString(if (favorite) R.string.jm_unfavorite else R.string.jm_favorite)
        }
    }

    private fun toggleFavorite() {
        val info = currentInfo ?: return
        val added = container.jmLocal.toggleFavorite(
            JmFavoriteEntry(
                albumId = info.id,
                title = info.title,
                author = info.author,
                coverUrl = info.coverUrl,
            ),
        )
        updateFavoriteIcon(info)
        binding.root.showSnack(
            getString(if (added) R.string.jm_favorite_added else R.string.jm_favorite_removed),
        )
    }

    private fun renderChapters(info: JmAlbumInfo) {
        binding.chapterContainer.removeAllViews()
        if (info.chapters.isEmpty()) {
            binding.chapterContainer.addView(android.widget.TextView(requireContext()).apply {
                text = getString(R.string.jm_no_chapters)
                setTextColor(0xFF8C93AA.toInt())
                textSize = 13f
                setPadding(0, requireContext().dp(12), 0, requireContext().dp(12))
            })
            return
        }
        info.chapters.forEach { chapter ->
            val row = ItemJmChapterCardBinding.inflate(layoutInflater, binding.chapterContainer, false)
            row.chapterIndex.text = getString(R.string.jm_reader_chapter, chapter.index)
            row.chapterName.text = chapter.name
            row.root.setOnClickListener {
                val latest = currentInfo ?: info
                val target = latest.chapters.firstOrNull { it.id == chapter.id } ?: chapter
                val page = resumeHistory
                    ?.takeIf { it.chapterId == target.id }
                    ?.page ?: 0
                (requireActivity() as MainActivity).openJmReader(latest, target, page)
            }
            row.root.layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                rowSpec = GridLayout.spec(GridLayout.UNDEFINED)
                setMargins(
                    requireContext().dp(5),
                    requireContext().dp(5),
                    requireContext().dp(5),
                    requireContext().dp(5),
                )
            }
            binding.chapterContainer.addView(row.root)
        }
    }

    private fun confirmBatchDownload(info: JmAlbumInfo) {
        if (info.chapters.isEmpty()) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.jm_batch_download)
            .setMessage("将 ${info.chapters.size} 个章节全部加入下载队列？")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_batch_download) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val post = Post(
                        site = "jm",
                        id = info.id,
                        title = info.title,
                        previewUrl = info.coverUrl,
                        author = info.author,
                    )
                    // Resolve chapters with bounded concurrency instead of one
                    // serial round-trip per chapter, and actually enqueue the
                    // planned requests (the planner result used to be discarded).
                    val gate = Semaphore(4)
                    val perChapter = coroutineScope {
                        info.chapters.map { chapter ->
                            async {
                                gate.withPermit {
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            container.jmAdapter()?.chapterItems(chapter.id, chapter.name).orEmpty()
                                        }.getOrDefault(emptyList())
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    var count = 0
                    var total = 0
                    perChapter.forEach { items ->
                        if (items.isNotEmpty()) {
                            val requests = container.enqueueAlbum(post, items)
                            if (requests.isNotEmpty()) {
                                container.downloads.enqueue(requests)
                                count++
                                total += requests.size
                            }
                        }
                    }
                    binding.root.showSnack("已加入 $count 个章节（$total 项）")
                }
            }
            .show()
    }

    private fun userAction(label: String, block: suspend (com.jmcomic.android.site.adapters.JmAdapter) -> String) {
        if (container.jmAdapter()?.hasSession() != true) {
            Toast.makeText(requireContext(), "请先登录 JM 账号", Toast.LENGTH_SHORT).show()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    block(container.jmAdapter()!!)
                }
            }
            Toast.makeText(
                requireContext(),
                result.getOrElse { error -> "$label 失败：${error.message}" },
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun chooseDownloadChapter(info: JmAlbumInfo) {
        if (info.chapters.isEmpty()) {
            binding.root.showSnack("没有可下载章节")
            return
        }
        val names = info.chapters.map { it.name.ifBlank { "第 ${it.index} 话" } }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.jm_select_download_chapter)
            .setItems(names) { _, index ->
                val chapter = info.chapters.getOrNull(index) ?: return@setItems
                viewLifecycleOwner.lifecycleScope.launch {
                    val items = withContext(Dispatchers.IO) {
                        runCatching {
                            container.jmAdapter()?.chapterItems(chapter.id, chapter.name).orEmpty()
                        }.getOrDefault(emptyList())
                    }
                    if (items.isEmpty()) {
                        binding.root.showSnack("该章节没有可下载图片")
                        return@launch
                    }
                    val post = Post(
                        site = "jm",
                        id = info.id,
                        title = info.title,
                        previewUrl = info.coverUrl,
                        author = info.author,
                    )
                    container.downloads.enqueue(container.enqueueAlbum(post, items))
                    binding.root.showSnack(getString(R.string.download_enqueued))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun downloadCover() {
        val info = currentInfo ?: return
        if (info.coverUrl.isBlank()) {
            Toast.makeText(requireContext(), "封面暂不可用", Toast.LENGTH_SHORT).show()
            return
        }
        val safe = info.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { info.id }
        val request = DownloadRequest(
            site = "jm",
            siteName = "JM",
            title = info.title,
            url = info.coverUrl,
            referer = container.jmAdapter()?.referer.orEmpty(),
            relativeDir = "JM/$safe",
            fileName = "cover_${info.id}.jpg",
            mime = "image/jpeg",
            kind = MediaKind.IMAGE,
        )
        container.downloads.enqueue(listOf(request))
        Toast.makeText(requireContext(), R.string.download_enqueued, Toast.LENGTH_SHORT).show()
    }

    private fun loadCover(url: String, title: String) {
        binding.cover.contentDescription = title
        val item = MediaItem(
            id = "jm-cover-${url.hashCode()}",
            url = url,
            previewUrl = url,
            sampleUrl = url,
            ext = "jpg",
        )
        container.images.loadThumb(
            siteId = "jm",
            item = item,
            targetPx = 900,
            isActive = { _binding != null },
        ) { bitmap ->
            if (bitmap != null) {
                binding.cover.setImageBitmap(bitmap)
                binding.coverBg.setImageBitmap(bitmap)
            }
        }
    }

    private fun showError(message: String) {
        binding.progress.visibility = View.GONE
        binding.scroll.visibility = View.GONE
        binding.errorView.visibility = View.VISIBLE
        binding.errorText.text = message
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val ARG_ALBUM_ID = "album_id"
        const val ARG_TITLE = "title"
        const val ARG_COVER = "cover"
        private val COMMENT_BR = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        private val COMMENT_TAG = Regex("<[^>]+>")

        fun newInstance(albumId: String, title: String, cover: String): JmDetailFragment =
            JmDetailFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_ALBUM_ID, albumId)
                    putString(ARG_TITLE, title)
                    putString(ARG_COVER, cover)
                }
            }
    }
}
