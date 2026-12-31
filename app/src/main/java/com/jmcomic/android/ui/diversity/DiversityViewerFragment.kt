package com.jmcomic.android.ui.diversity

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.R
import com.jmcomic.android.core.TextUtils
import com.jmcomic.android.data.model.MediaKind
import com.jmcomic.android.download.DownloadRequest
import com.jmcomic.android.databinding.FragmentDiversityViewerBinding
import com.jmcomic.android.media.ImageEngine
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.web.WebLoginActivity
import com.jmcomic.android.ui.viewer.ZoomableImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Diversity viewer ported from JMComicDownloader's DiversityViewerDialog:
 * same contributor's related views can be shown as single / diptych / triptych,
 * with a primary-view selector, compare selector for diptych and prev/next post.
 */
class DiversityViewerFragment : Fragment() {
    private var _binding: FragmentDiversityViewerBinding? = null
    private val binding get() = _binding!!
    private val viewModel: DiversityViewModel by activityViewModels()
    private val container get() = (requireActivity().application as com.jmcomic.android.JmApp).container

    private var posts: List<DiversityPost> = emptyList()
    private var index = 0
    private var primaryKey = ""
    private var secondaryKey = ""
    private var layoutMode = "single"
    private var suppress = false
    private var compareShots: List<DiversityShot> = emptyList()
    private var controlsVisible = true
    private val viewButtons = linkedMapOf<String, MaterialButton>()
    private val frames = linkedMapOf<String, FrameRef>()
    private val bitmaps = mutableMapOf<String, Bitmap>()
    private val loading = mutableSetOf<String>()

    private data class FrameRef(
        val shot: DiversityShot,
        val image: ZoomableImageView,
        val caption: TextView,
        val captionText: String,
    )

    private val webLoginLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            bitmaps.clear()
            loading.clear()
            binding.imageStatus.visibility = View.GONE
            render()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentDiversityViewerBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        posts = viewModel.state.value.posts
        if (posts.isEmpty()) {
            requireActivity().supportFragmentManager.popBackStack()
            return
        }
        binding.root.applyTopInset()
        binding.tools.applyBottomInset()
        binding.btnClose.setOnClickListener { requireActivity().supportFragmentManager.popBackStack() }
        binding.btnPrevPost.setOnClickListener { stepPost(-1) }
        binding.btnNextPost.setOnClickListener { stepPost(1) }
        binding.btnVerifyViewer.setOnClickListener { openVerification() }
        binding.btnOpenSource.setOnClickListener { openSource() }
        binding.btnDownloadViewer.setOnClickListener { confirmDownloadAll() }
        binding.btnLayoutSingle.setOnClickListener { chooseLayout("single") }
        binding.btnLayoutDiptych.setOnClickListener { chooseLayout("diptych") }
        binding.btnLayoutTriptych.setOnClickListener { chooseLayout("triptych") }
        binding.compareSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppress) return
                val key = compareShots.getOrNull(position)?.key ?: return
                if (key == secondaryKey) return
                secondaryKey = key
                if (layoutMode == "diptych") render()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        val start = arguments?.getInt(ARG_INDEX, 0) ?: 0
        showIndex(start)
    }

    private fun currentPost(): DiversityPost? = posts.getOrNull(index)

    private fun primaryShot(post: DiversityPost): DiversityShot =
        post.shots.firstOrNull { it.key == primaryKey } ?: post.primaryShot

    private fun alternatives(post: DiversityPost): List<DiversityShot> {
        val primary = primaryShot(post)
        return post.shots.filter { it.view != primary.view }
    }

    private fun showIndex(target: Int) {
        if (posts.isEmpty()) return
        index = target.coerceIn(0, posts.lastIndex)
        val post = currentPost() ?: return
        primaryKey = post.primaryShot.key
        secondaryKey = ""
        layoutMode = "single"
        binding.imageStatus.visibility = View.GONE
        rebuildViewButtons(post)
        updatePosition()
        updateControls()
        render()
    }

    private fun stepPost(delta: Int) {
        val target = index + delta
        if (target in posts.indices) showIndex(target)
    }

    private fun updatePosition() {
        binding.position.text = "${index + 1} / ${posts.size}"
        binding.btnPrevPost.isEnabled = index > 0
        binding.btnNextPost.isEnabled = index < posts.lastIndex
        binding.contributor.text = currentPost()?.let { "投稿者 ${it.contributor}" }.orEmpty()
    }

    private fun rebuildViewButtons(post: DiversityPost) {
        while (binding.viewRow.childCount > 1) binding.viewRow.removeViewAt(1)
        viewButtons.clear()
        post.shots.forEach { shot ->
            val button = makeToolButton(post.labelFor(shot))
            button.setOnClickListener { choosePrimary(post, shot) }
            binding.viewRow.addView(button, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = requireContext().dp(6) })
            viewButtons[shot.key] = button
        }
    }

    private fun makeToolButton(text: String): MaterialButton =
        MaterialButton(
            requireContext(), null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            this.text = text
            textSize = 12f
            minHeight = requireContext().dp(36)
            minimumHeight = requireContext().dp(36)
            minWidth = 0
            minimumWidth = 0
            setPadding(requireContext().dp(12), 0, requireContext().dp(12), 0)
            insetTop = 0
            insetBottom = 0
        }

    private fun styleButton(button: MaterialButton, selected: Boolean) {
        val accent = Color.parseColor("#E8843C")
        val idleBg = Color.parseColor("#22FFFFFF")
        button.backgroundTintList = android.content.res.ColorStateList.valueOf(if (selected) accent else idleBg)
        button.setTextColor(if (selected) Color.WHITE else Color.parseColor("#CDD2E0"))
    }

    private fun choosePrimary(post: DiversityPost, shot: DiversityShot) {
        if (shot.key == primaryKey) return
        primaryKey = shot.key
        secondaryKey = ""
        updateControls()
        render()
    }

    private fun chooseLayout(mode: String) {
        if (mode !in listOf("single", "diptych", "triptych") || mode == layoutMode) return
        val post = currentPost() ?: return
        val alts = alternatives(post)
        if (mode in listOf("diptych", "triptych") && alts.isEmpty()) return
        if (mode == "triptych" && alts.map { it.view }.distinct().size < 2) return
        layoutMode = mode
        updateControls()
        render()
    }

    private fun updateControls() {
        val post = currentPost() ?: return
        val primary = primaryShot(post)
        val alts = alternatives(post)
        val otherViews = alts.map { it.view }.distinct()
        val canCompare = alts.isNotEmpty()
        val canTriptych = otherViews.size >= 2
        if (layoutMode == "diptych" && !canCompare) layoutMode = "single"
        if (layoutMode == "triptych" && !canTriptych) layoutMode = "single"

        viewButtons.forEach { (key, button) -> styleButton(button, key == primaryKey) }
        binding.layoutRow.visibility = if (canCompare) View.VISIBLE else View.GONE
        binding.btnLayoutDiptych.visibility = if (canCompare) View.VISIBLE else View.GONE
        binding.btnLayoutTriptych.visibility = if (canTriptych) View.VISIBLE else View.GONE
        styleButton(binding.btnLayoutSingle, layoutMode == "single")
        styleButton(binding.btnLayoutDiptych, layoutMode == "diptych")
        styleButton(binding.btnLayoutTriptych, layoutMode == "triptych")

        compareShots = alts
        binding.compareRow.visibility = if (layoutMode == "diptych" && alts.size > 1) View.VISIBLE else View.GONE
        if (binding.compareRow.visibility == View.VISIBLE) {
            suppress = true
            try {
                val labels = alts.map { post.labelFor(it) }
                binding.compareSpinner.adapter = darkSpinnerAdapter(labels)
                val selected = alts.indexOfFirst { it.key == secondaryKey }
                    .takeIf { it >= 0 } ?: 0
                if (secondaryKey.isBlank()) secondaryKey = alts.getOrNull(selected)?.key.orEmpty()
                binding.compareSpinner.setSelection(selected, false)
            } finally {
                suppress = false
            }
        }
        binding.imageStatus.visibility = View.GONE
    }

    private fun darkSpinnerAdapter(labels: List<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(requireContext(), android.R.layout.simple_spinner_item, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent) as TextView
                view.setTextColor(Color.parseColor("#E6E6E6"))
                view.textSize = 12f
                view.setPadding(0, 0, 0, 0)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent) as TextView
                view.setTextColor(Color.BLACK)
                view.textSize = 14f
                view.setPadding(requireContext().dp(16), requireContext().dp(10), requireContext().dp(16), requireContext().dp(10))
                return view
            }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun visibleShots(): List<DiversityShot> {
        val post = currentPost() ?: return emptyList()
        val primary = primaryShot(post)
        val alts = alternatives(post)
        if (layoutMode == "single") return listOf(primary)
        if (layoutMode == "diptych") {
            val secondary = alts.firstOrNull { it.key == secondaryKey } ?: alts.firstOrNull()
                ?: return listOf(primary)
            if (secondaryKey.isBlank()) secondaryKey = secondary.key
            return listOf(primary, secondary)
        }
        val distinct = linkedMapOf<String, DiversityShot>()
        alts.forEach { if (it.view !in distinct) distinct[it.view] = it }
        val ordered = distinct.values.sortedBy { DiversityConst.VIEW_CODES.indexOf(it.view).let { i -> if (i < 0) 99 else i } }
        return listOf(primary) + ordered.take(2)
    }

    private fun render() {
        if (_binding == null) return
        binding.framesLayout.removeAllViews()
        frames.clear()
        val post = currentPost() ?: return
        visibleShots().forEach { shot ->
            addFrame(shot, post.labelFor(shot))
        }
    }

    private fun addFrame(shot: DiversityShot, captionText: String) {
        val ctx = requireContext()
        val frame = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = ctx.dp(4)
                marginEnd = ctx.dp(4)
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B0D16"))
                cornerRadius = ctx.dp(10).toFloat()
                setStroke(ctx.dp(1), Color.parseColor("#24FFFFFF"))
            }
            clipToOutline = true
        }
        val image = ZoomableImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            )
            setDisplayMode("fit_screen", 4)
            onTap = { toggleImmersive() }
            setBackgroundColor(Color.TRANSPARENT)
        }
        val caption = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(30))
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#AEB4C7"))
            textSize = 12f
            setText(captionText)
            setBackgroundColor(Color.parseColor("#0E111B"))
        }
        frame.addView(image)
        frame.addView(caption)
        binding.framesLayout.addView(frame)
        val ref = FrameRef(shot, image, caption, captionText)
        frames[shot.key] = ref
        bitmaps[shot.key]?.let { image.setBitmap(it) } ?: loadImage(shot)
    }

    private fun loadImage(shot: DiversityShot) {
        val ref = frames[shot.key] ?: return
        bitmaps[shot.key]?.let { ref.image.setBitmap(it); return }
        if (!loading.add(shot.key)) return
        ref.caption.text = "${ref.captionText} · ${getString(R.string.diversity_viewer_loading)}"
        ref.image.setOnClickListener(null)
        // viewLifecycleOwner: a page teardown must cancel the load instead of
        // letting the fragment scope store a fresh bitmap into `bitmaps` after
        // the view is gone.
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    container.images.loadOriginalImage(DiversityConst.SITE_ID, shot.media(false))
                }
                bitmaps[shot.key] = result.bitmap
                val current = frames[shot.key]
                if (current != null && _binding != null) {
                    current.image.setBitmap(result.bitmap)
                    current.caption.text = current.captionText
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                val msg = error.message.orEmpty()
                val current = frames[shot.key]
                if (current != null && _binding != null) {
                    current.caption.text = current.captionText + " · " + getString(R.string.diversity_viewer_load_failed)
                    current.image.setOnClickListener { loadImage(shot) }
                    if (msg.contains("403") || msg.contains("验证") || msg.contains("challenge", true) ||
                        msg.contains("forbidden", true)
                    ) binding.imageStatus.visibility = View.VISIBLE
                }
            } finally {
                loading.remove(shot.key)
            }
        }
    }

    private fun openVerification() {
        webLoginLauncher.launch(
            Intent(requireContext(), WebLoginActivity::class.java)
                .putExtra(WebLoginActivity.EXTRA_SITE_ID, DiversityConst.SITE_ID)
                .putExtra(WebLoginActivity.EXTRA_URL, DiversityConst.GALLERY_URL)
                .putExtra(WebLoginActivity.EXTRA_COOKIE_URL, DiversityConst.GALLERY_URL)
                .putExtra(WebLoginActivity.EXTRA_AUTO_SAVE, true),
        )
    }

    private fun openSource() {
        val post = currentPost() ?: return
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("${DiversityConst.GALLERY_URL}?contributor=${post.contributor}")))
        }
    }

    private fun toggleImmersive() {
        setControlsVisible(!controlsVisible)
    }

    private fun setControlsVisible(visible: Boolean) {
        if (_binding == null) return
        controlsVisible = visible
        val visibility = if (visible) View.VISIBLE else View.GONE
        binding.topBar.visibility = visibility
        binding.tools.visibility = visibility
        if (!visible) binding.imageStatus.visibility = View.GONE
        val activity = requireActivity() as MainActivity
        if (visible) activity.exitImmersive() else activity.enterImmersive()
    }

    override fun onStart() {
        super.onStart()
        if (_binding != null && !controlsVisible) {
            (requireActivity() as MainActivity).enterImmersive()
        }
    }

    override fun onStop() {
        (activity as? MainActivity)?.exitImmersive()
        super.onStop()
    }

    private fun confirmDownloadAll() {
        val post = currentPost() ?: return
        val shots = post.shots
        if (shots.isEmpty()) return
        val views = shots.map { post.labelFor(it) }.joinToString(" / ")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.diversity_viewer_download_title)
            .setMessage(getString(
                R.string.diversity_viewer_download_confirm,
                post.contributor, shots.size, views,
            ))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.download) { _, _ -> enqueueDownloads(post) }
            .show()
    }

    private fun enqueueDownloads(post: DiversityPost) {
        val dir = buildString {
            if (container.settings.groupBySite) append("多样性/")
            append(TextUtils.safeName(post.contributor))
        }
        val requests = post.shots.mapNotNull { shot ->
            val ext = TextUtils.extFromUrl(shot.key).ifBlank { "webp" }
            DownloadRequest(
                site = DiversityConst.SITE_ID,
                siteName = "多样性",
                title = "多样性 · ${post.contributor}",
                url = shot.imageUrl,
                referer = DiversityConst.GALLERY_URL,
                relativeDir = dir,
                fileName = TextUtils.safeName("${post.contributor}_${shot.key}", 140),
                mime = "image/$ext",
                kind = MediaKind.IMAGE,
            )
        }
        val jobs = container.downloads.enqueue(requests)
        android.widget.Toast.makeText(
            requireContext(),
            getString(R.string.diversity_viewer_download_queued, jobs.size),
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    override fun onDestroyView() {
        if (!controlsVisible) (activity as? MainActivity)?.exitImmersive()
        frames.clear()
        loading.clear()
        // Bitmaps are shared with ImageEngine's LRU cache, so they must not be
        // recycled here; dropping the map reference lets them be collected as
        // soon as the cache evicts them.
        bitmaps.clear()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_INDEX = "diversity_index"
        fun newInstance(index: Int): DiversityViewerFragment = DiversityViewerFragment().apply {
            arguments = Bundle().apply { putInt(ARG_INDEX, index) }
        }
    }
}
