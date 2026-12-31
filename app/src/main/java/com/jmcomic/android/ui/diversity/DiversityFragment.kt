package com.jmcomic.android.ui.diversity

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.R
import com.jmcomic.android.databinding.FragmentDiversityBinding
import com.jmcomic.android.ui.MainActivity
import com.jmcomic.android.ui.common.applyBottomInset
import com.jmcomic.android.ui.common.applyTopInset
import com.jmcomic.android.ui.common.dp
import com.jmcomic.android.ui.common.showSnack
import com.jmcomic.android.ui.web.WebLoginActivity
import kotlinx.coroutines.launch

/**
 * Bottom "多样性" module: Gynodiversity filters from JMComicDownloader's
 * diversity page (three main views, contributor requirements, sort, page size,
 * thumbnail size, random shuffle and explicit pagination).
 */
class DiversityFragment : Fragment() {
    private var _binding: FragmentDiversityBinding? = null
    private val binding get() = _binding!!
    private val viewModel: DiversityViewModel by activityViewModels()
    private lateinit var gridAdapter: DiversityGridAdapter
    private var suppress = false
    private var lastKey = ""
    private var lastView = ""
    private var lastRequires: Set<String> = emptySet()

    private var viewButtons: Map<String, MaterialButton> = emptyMap()
    private var requires: Map<String, CheckBox> = emptyMap()

    private val webLoginLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.onVerified() else viewModel.reload()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentDiversityBinding.inflate(inflater, parent, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.root.applyTopInset()
        binding.scroll.applyBottomInset(extra = 16)
        viewButtons = mapOf(
            "VA" to binding.btnViewVa,
            "VF" to binding.btnViewVf,
            "VP" to binding.btnViewVp,
        )
        requires = mapOf(
            "VA" to binding.chkRequireVa,
            "VF" to binding.chkRequireVf,
            "VP" to binding.chkRequireVp,
        )
        binding.btnOpenSite.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DiversityConst.GALLERY_URL)))
            }.onFailure { binding.root.showSnack("无法打开站点") }
        }
        binding.btnVerify.setOnClickListener { openVerification() }
        binding.btnRefresh.setOnClickListener { viewModel.reload() }
        binding.btnBannerAction.setOnClickListener {
            if (viewModel.state.value.challengeUrl.isNotBlank()) openVerification() else viewModel.reload()
        }
        binding.btnShuffle.setOnClickListener { viewModel.shuffle() }
        binding.btnPrevPage.setOnClickListener { viewModel.previousPage() }
        binding.btnNextPage.setOnClickListener { viewModel.nextPage() }
        binding.pageLabel.setOnClickListener { showJumpDialog() }

        viewButtons.forEach { (code, button) ->
            button.setOnClickListener { viewModel.setView(code) }
        }
        requires.forEach { (code, check) ->
            check.setOnCheckedChangeListener { _, _ ->
                if (!suppress) viewModel.toggleRequire(code)
            }
        }
        val sortLabels = DiversityConst.SORTS.values.toList()
        val sizeLabels = DiversityConst.SIZES.map { it.toString() }
        val thumbLabels = DiversityConst.THUMBS.values.toList()
        binding.sortSpinner.adapter = simpleAdapter(sortLabels)
        binding.sizeSpinner.adapter = simpleAdapter(sizeLabels)
        binding.thumbSpinner.adapter = simpleAdapter(thumbLabels)
        binding.sortSpinner.onItemSelectedListener = spinnerListener { position ->
            DiversityConst.SORTS.keys.toList().getOrNull(position)?.let { if (!suppress) viewModel.setSort(it) }
        }
        binding.sizeSpinner.onItemSelectedListener = spinnerListener { position ->
            DiversityConst.SIZES.getOrNull(position)?.let { if (!suppress) viewModel.setSize(it) }
        }
        binding.thumbSpinner.onItemSelectedListener = spinnerListener { position ->
            DiversityConst.THUMBS.keys.toList().getOrNull(position)?.let { if (!suppress) viewModel.setThumb(it) }
        }

        gridAdapter = DiversityGridAdapter(container().images) { post ->
            val index = viewModel.state.value.posts.indexOfFirst { it.key == post.key }
            if (index >= 0) (requireActivity() as MainActivity).openDiversityViewer(index)
        }
        binding.grid.layoutManager = GridLayoutManager(requireContext(), gridColumns("medium"))
        binding.grid.adapter = gridAdapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }
    }

    private fun container() = (requireActivity().application as com.jmcomic.android.JmApp).container

    private fun simpleAdapter(labels: List<String>): ArrayAdapter<String> =
        ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun syncSpinner(spinner: android.widget.Spinner, target: Int) {
        if (spinner.selectedItemPosition != target) spinner.setSelection(target)
    }

    private fun spinnerListener(onSelected: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onSelected(position)
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }

    private fun render(state: DiversityUiState) {
        if (_binding == null) return
        val routeKey = "${state.view}|${state.requires}|${state.sort}|${state.size}|${state.page}"
        if (routeKey != lastKey) {
            lastKey = routeKey
            binding.scroll.post { if (_binding != null) binding.scroll.scrollTo(0, 0) }
        }
        suppress = true
        try {
            if (state.view != lastView || state.requires != lastRequires) {
                lastView = state.view
                lastRequires = state.requires
                viewButtons.forEach { (code, button) ->
                    val selected = code == state.view
                    styleToggle(button, selected)
                    button.alpha = if (selected) 1f else 0.9f
                }
                requires.forEach { (code, check) ->
                    val main = code == state.view
                    check.isEnabled = !main
                    check.alpha = if (main) 0.38f else 1f
                    check.isChecked = !main && code in state.requires
                }
            }
            // setSelection re-triggers layout and callbacks even when unchanged.
            syncSpinner(binding.sortSpinner, DiversityConst.SORTS.keys.toList().indexOf(state.sort).coerceAtLeast(0))
            syncSpinner(binding.sizeSpinner, DiversityConst.SIZES.indexOf(state.size).coerceAtLeast(0))
            syncSpinner(binding.thumbSpinner, DiversityConst.THUMBS.keys.toList().indexOf(state.thumb).coerceAtLeast(0))
        } finally {
            suppress = false
        }
        binding.btnShuffle.visibility = if (state.sort == "random") View.VISIBLE else View.GONE

        val columns = gridColumns(state.thumb)
        val manager = binding.grid.layoutManager as? GridLayoutManager
        if (manager != null && manager.spanCount != columns) manager.spanCount = columns

        gridAdapter.submitList(state.posts)
        binding.progress.visibility = if (state.loading) View.VISIBLE else View.GONE
        binding.status.text = buildStatus(state)
        binding.banner.visibility = if (state.error.isNotBlank()) View.VISIBLE else View.GONE
        binding.bannerText.text = state.error
        binding.btnBannerAction.text = getString(
            if (state.challengeUrl.isNotBlank()) R.string.diversity_open_verify else R.string.diversity_refresh,
        )
        val empty = !state.loading && state.error.isBlank() && state.posts.isEmpty()
        binding.empty.visibility = if (empty) View.VISIBLE else View.GONE
        binding.empty.text = getString(
            if (state.requires.isNotEmpty()) R.string.diversity_empty_requires else R.string.diversity_empty,
        )
        val showPager = state.sort != "random" && state.pageCount > 1
        binding.pagination.visibility = if (showPager) View.VISIBLE else View.GONE
        binding.btnPrevPage.isEnabled = !state.loading && state.page > 1
        binding.btnNextPage.isEnabled = !state.loading && state.page < state.pageCount
        binding.pageLabel.text = "第 ${state.page} / ${state.pageCount} 页 · 点击跳转"
    }

    private fun buildStatus(state: DiversityUiState): String {
        if (state.loading && state.posts.isEmpty()) return getString(R.string.diversity_loading)
        if (state.error.isNotBlank()) return if (state.challengeUrl.isNotBlank()) "需要站点验证" else "加载失败"
        val total = state.total
        val contributors = state.contributors
        if (state.sort == "random") {
            return buildString {
                append("随机展示 ${state.posts.size} 张")
                if (total > 0) append(" · 共 $total 张照片")
                if (contributors > 0) append("，来自 $contributors 位投稿者")
            }
        }
        if (state.posts.isEmpty()) return ""
        val start = (state.page - 1) * state.size + 1
        val end = start + state.posts.size - 1
        return if (contributors > 0) {
            "来自 $contributors 位投稿者的 $total 张照片中的第 $start-$end 张"
        } else {
            "$total 张照片中的第 $start-$end 张"
        }
    }

    private fun styleToggle(button: MaterialButton, selected: Boolean) {
        val accent = ContextCompat.getColor(requireContext(), R.color.accent)
        val surface = ContextCompat.getColor(requireContext(), R.color.surface_variant)
        val white = ContextCompat.getColor(requireContext(), R.color.white)
        val secondary = ContextCompat.getColor(requireContext(), R.color.text_secondary)
        button.backgroundTintList = android.content.res.ColorStateList.valueOf(if (selected) accent else surface)
        button.setTextColor(if (selected) white else secondary)
    }

    private fun gridColumns(thumb: String): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val target = DiversityConst.THUMB_TARGETS[thumb] ?: 168
        val gap = 8f
        return ((widthDp - 24f + gap) / (target + gap)).toInt().coerceAtLeast(1)
    }

    private fun showJumpDialog() {
        val state = viewModel.state.value
        val input = EditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "页码（1 - ${state.pageCount}）"
            setText(state.page.toString())
            setSelectAllOnFocus(true)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("跳转页码")
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("跳转") { _, _ ->
                val page = input.text?.toString()?.trim()?.toIntOrNull()
                if (page != null) viewModel.goToPage(page) else binding.root.showSnack("请输入有效页码")
            }
            .show()
    }

    private fun openVerification() {
        val url = DiversityConst.GALLERY_URL
        webLoginLauncher.launch(
            Intent(requireContext(), WebLoginActivity::class.java)
                .putExtra(WebLoginActivity.EXTRA_SITE_ID, DiversityConst.SITE_ID)
                .putExtra(WebLoginActivity.EXTRA_URL, url)
                .putExtra(WebLoginActivity.EXTRA_COOKIE_URL, DiversityConst.GALLERY_URL)
                .putExtra(WebLoginActivity.EXTRA_AUTO_SAVE, true),
        )
    }

    override fun onDestroyView() {
        binding.grid.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
