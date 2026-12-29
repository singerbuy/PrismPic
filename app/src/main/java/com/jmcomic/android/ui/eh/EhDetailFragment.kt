package com.jmcomic.android.ui.eh

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.chip.Chip
import com.jmcomic.android.R
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaItem
import com.jmcomic.android.databinding.FragmentEhDetailBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.album.AlbumViewModel
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dpf
import com.jmcomic.android.ui.common.showSnack
import kotlinx.coroutines.launch

/** EH gallery detail: JM-style cover hero + tags, then direct reader entry (no preview grid). */
class EhDetailFragment : Fragment() {
    private var _binding: FragmentEhDetailBinding? = null
    private val binding get() = _binding!!
    private val albumViewModel: AlbumViewModel by activityViewModels()
    private val container get() = (requireActivity().application as com.jmcomic.android.JmApp).container
    private var toolbarVisible = true
    private var hideAccumulatedDy = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentEhDetailBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.root.applyTopInset()
        val post = albumViewModel.state.value.post ?: run {
            requireActivity().supportFragmentManager.popBackStack()
            return
        }
        binding.btnBack.setOnClickListener { requireActivity().supportFragmentManager.popBackStack() }
        binding.postTitle.text = post.displayTitle
        binding.postMeta.text = buildString {
            append("EH")
            if (post.author.isNotBlank()) append(" · ").append(post.author)
            if (post.itemCount > 0) append(" · ${post.itemCount} 页")
            post.extra["language"]?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        }
        loadCover(post.previewUrl)
        renderTags(post.tags)
        updateFavorite(post)
        binding.btnFavorite.setOnClickListener {
            val added = container.ehLocal.toggle(post)
            updateFavorite(post)
            binding.root.showSnack(getString(if (added) R.string.jm_favorite_added else R.string.jm_favorite_removed))
        }
        binding.btnStartReading.setOnClickListener {
            if (albumViewModel.state.value.items.isEmpty()) {
                binding.root.showSnack("正在解析页面，请稍候")
                return@setOnClickListener
            }
            albumViewModel.setCurrent(0)
            (requireActivity() as MainActivity).openEhReader(0)
        }
        binding.btnDownload.setOnClickListener {
            val items = albumViewModel.state.value.items
            if (items.isEmpty()) {
                Toast.makeText(requireContext(), "预览尚未解析完成", Toast.LENGTH_SHORT).show()
            } else {
                container.downloads.enqueue(container.enqueueAlbum(post, items))
                binding.root.showSnack(getString(R.string.download_started))
            }
        }
        binding.scroll.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            val dy = scrollY - oldScrollY
            if (dy > 0) {
                hideAccumulatedDy += dy
                if (hideAccumulatedDy >= 24 && toolbarVisible) setToolbarVisible(false)
            } else if (dy < 0) {
                hideAccumulatedDy = 0
                if (!toolbarVisible) setToolbarVisible(true)
            }
            if (scrollY <= 0) {
                hideAccumulatedDy = 0
                if (!toolbarVisible) setToolbarVisible(true)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                albumViewModel.state.collect { state ->
                    binding.progress.visibility = if (state.completing || state.loading) View.VISIBLE else View.GONE
                    binding.progressText.text = when {
                        state.items.isEmpty() && state.error != null -> "解析失败：${state.error}"
                        state.items.isEmpty() -> "正在解析图集…"
                        state.complete -> "共 ${state.items.size} 页 · 点击开始阅读"
                        else -> "已解析 ${state.items.size} 页，继续加载中…"
                    }
                    binding.btnStartReading.isEnabled = state.items.isNotEmpty()
                    binding.btnStartReading.text = if (state.items.isNotEmpty()) {
                        "${getString(R.string.jm_start_reading)} · ${state.items.size} 页"
                    } else {
                        getString(R.string.jm_start_reading)
                    }
                }
            }
        }
    }

    private fun loadCover(url: String) {
        if (url.isBlank()) return
        val item = MediaItem(
            id = "eh-cover-${url.hashCode()}",
            url = url,
            previewUrl = url,
            sampleUrl = url,
            ext = TextUtils.extFromUrl(url, "jpg"),
        )
        container.images.loadThumb(
            siteId = "eh",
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

    private fun renderTags(tags: List<String>) {
        binding.tagGroup.removeAllViews()
        val shown = tags.filter { it.isNotBlank() }.take(24)
        if (shown.isEmpty()) {
            binding.tagGroup.addView(chip("无标签"))
            return
        }
        shown.forEach { tag ->
            val ehTranslated = EhTagTranslator.translateTag(requireContext(), tag)
            val label = if (ehTranslated != tag) {
                ehTranslated
            } else {
                com.jmcomic.android.core.GlobalTagTranslator.translate(tag)
            }
            binding.tagGroup.addView(
                chip(label) {
                    (requireActivity() as MainActivity).searchEhTag(tag)
                },
            )
        }
    }

    private fun chip(text: String, onClick: (() -> Unit)? = null): Chip = Chip(requireContext()).apply {
        this.text = text
        isCheckable = false
        textSize = 11f
        chipMinHeight = 28f
        chipBackgroundColor = android.content.res.ColorStateList.valueOf(
            ContextCompat.getColor(requireContext(), R.color.surface_variant),
        )
        setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
        if (onClick != null) {
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun updateFavorite(post: com.jmcomic.android.data.model.Post) {
        binding.btnFavorite.text = getString(
            if (container.ehLocal.isFavorite(post.id)) R.string.jm_unfavorite else R.string.jm_favorite,
        )
    }

    /** Hide the overlaid action bar on downward scroll; restore on upward scroll. */
    private fun setToolbarVisible(show: Boolean) {
        if (toolbarVisible == show) return
        toolbarVisible = show
        val bar = binding.toolbar
        bar.animate().cancel()
        bar.animate()
            .alpha(if (show) 1f else 0f)
            .translationY(if (show) 0f else -requireContext().dpf(56f))
            .setDuration(160)
            .start()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
