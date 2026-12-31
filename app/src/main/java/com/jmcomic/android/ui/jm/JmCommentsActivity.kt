package com.jmcomic.android.ui.jm

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jmcomic.android.JmApp
import com.jmcomic.android.R
import com.jmcomic.android.databinding.ActivityJmCommentsBinding
import com.jmcomic.android.ui.common.applyTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Album comments (or site-wide forum) with reply and delete actions. */
class JmCommentsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityJmCommentsBinding
    private val container get() = (application as JmApp).container
    private var albumId = ""
    private var replyTarget: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityJmCommentsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applyTopInset()
        albumId = intent.getStringExtra(EXTRA_ALBUM_ID).orEmpty()
        binding.toolbar.title = if (albumId.isBlank()) {
            getString(R.string.jm_forum_comments)
        } else {
            getString(R.string.jm_album_comments)
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        if (albumId.isBlank()) {
            binding.commentInput.visibility = View.GONE
            binding.btnSend.visibility = View.GONE
        }
        binding.btnSend.setOnClickListener { send() }
        load()
    }

    private fun load() {
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    container.jmAdapter()?.comments(albumId, 1)
                }
            }
            binding.progress.visibility = View.GONE
            binding.commentList.removeAllViews()
            result.onSuccess { data ->
                val list = data?.optJSONArray("list") ?: JSONArray()
                if (list.length() == 0) {
                    addLabel("暂无评论")
                } else {
                    for (i in 0 until list.length()) {
                        val item = list.optJSONObject(i) ?: continue
                        addComment(item, 0)
                    }
                }
            }.onFailure { error ->
                addLabel(error.message ?: "评论加载失败")
            }
        }
    }

    private fun addComment(item: JSONObject, depth: Int) {
        val id = item.optString("id").ifBlank {
            item.optString("cid").ifBlank { item.optString("comment_id") }
        }
        val user = item.optString("username").ifBlank {
            item.optString("nickname").ifBlank { "匿名" }
        }
        val content = stripHtml(item.optString("content").ifBlank { item.optString("comment") })
        val view = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            text = "${"　".repeat(depth)}${user}：${content.ifBlank { "(空)" }}"
            textSize = 13f
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = 6 }
        }
        if (id.isNotBlank()) {
            view.setOnLongClickListener {
                showActions(id)
                true
            }
        }
        binding.commentList.addView(view)
        val replies = item.optJSONArray("replies") ?: JSONArray()
        for (i in 0 until replies.length()) {
            replies.optJSONObject(i)?.let { addComment(it, depth + 1) }
        }
    }

    private fun addLabel(text: String) {
        binding.commentList.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setPadding(0, 24, 0, 24)
        })
    }

    private fun showActions(commentId: String) {
        val actions = mutableListOf<String>()
        if (albumId.isNotBlank()) actions += getString(R.string.jm_reply)
        actions += getString(R.string.jm_delete_comment)
        MaterialAlertDialogBuilder(this)
            .setTitle("评论 #$commentId")
            .setItems(actions.toTypedArray()) { _, index ->
                val action = actions[index]
                when (action) {
                    getString(R.string.jm_reply) -> {
                        replyTarget = commentId
                        binding.commentInput.requestFocus()
                        binding.commentInput.hint = "回复 #$commentId"
                    }
                    getString(R.string.jm_delete_comment) -> delete(commentId)
                }
            }
            .show()
    }

    private fun send() {
        val text = binding.commentInput.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            toast("请输入评论内容")
            return
        }
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    container.jmAdapter()?.postComment(albumId, text, replyTarget)
                }
            }
            binding.progress.visibility = View.GONE
            result.onSuccess {
                binding.commentInput.setText("")
                binding.commentInput.hint = getString(R.string.jm_comment_hint)
                replyTarget = null
                toast("评论已发布")
                load()
            }.onFailure { toast(it.message ?: "评论失败") }
        }
    }

    private fun delete(commentId: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.jm_delete_comment)
            .setMessage("确定删除评论 #$commentId？")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.jm_delete_comment) { _, _ ->
                binding.progress.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            container.jmAdapter()?.deleteComment(commentId, albumId)
                        }
                    }
                    binding.progress.visibility = View.GONE
                    result.onSuccess {
                        toast("评论已删除")
                        load()
                    }.onFailure { toast(it.message ?: "删除失败") }
                }
            }
            .show()
    }

    private fun stripHtml(text: String): String = text
        .replace(HTML_BR, "\n")
        .replace(HTML_TAG, "")
        .replace("&nbsp;", " ")
        .trim()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_ALBUM_ID = "album_id"
        private val HTML_BR = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        private val HTML_TAG = Regex("<[^>]+>")
    }
}
