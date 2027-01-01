package com.jmcomic.android.audit

import com.jmcomic.android.site.adapters.JmAdapter
import com.jmcomic.android.ui.jm.JmFeedActivity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Task #9 regression tests for BB-01 (latest feed JSON contract and error copy). */
class S9FixTest {

    private fun summary(id: String, title: String, author: String = "作者"): JSONObject = JSONObject()
        .put("id", id)
        .put("name", title)
        .put("author", author)
        .put("image", "")
        .put("category", JSONObject().put("id", "2").put("title", "單本"))
        .put("liked", false)
        .put("is_favorite", false)
        .put("update_at", 1798814050)

    private fun arrayOf(count: Int, prefix: String = "1500000"): JSONArray = JSONArray().apply {
        for (i in 0 until count) {
            put(summary((prefix.toInt() + i).toString(), "作品-$i"))
        }
    }

    private val cover: (String) -> String = { "https://img.test/$it.jpg" }

    @Test
    fun `latest bare array page parses every summary and reports hasMore for a full page`() {
        val array = arrayOf(80, "1503664")
        val result = JmAdapter.parseLatestPayload(array.toString(), page = 1, coverUrl = cover)

        assertEquals(1, result.page)
        assertEquals(80, result.posts.size)
        assertEquals("1503664", result.posts.first().id)
        assertEquals("作品-0", result.posts.first().title)
        assertEquals("1503743", result.posts.last().id)
        assertEquals("作品-79", result.posts.last().title)
        assertEquals("作者", result.posts.first().author)
        assertEquals("jm", result.posts.first().site)
        assertEquals("https://img.test/1503664.jpg", result.posts.first().previewUrl)
        assertEquals("單本", result.posts.first().extra["category"])
        assertTrue("full 80-item page must allow next page", result.hasMore)
    }

    @Test
    fun `latest bare array stops paging on short or empty page`() {
        val partial = JmAdapter.parseLatestPayload(arrayOf(12).toString(), page = 2, coverUrl = cover)
        assertEquals(12, partial.posts.size)
        assertEquals(2, partial.page)
        assertFalse("short page must not trigger infinite paging", partial.hasMore)

        val empty = JmAdapter.parseLatestPayload("[]", page = 3, coverUrl = cover)
        assertTrue(empty.posts.isEmpty())
        assertFalse(empty.hasMore)
    }

    @Test
    fun `latest object envelope content and list shapes stay compatible`() {
        val contentEnvelope = JSONObject()
            .put("content", arrayOf(3))
            .put("total", 200)
            .toString()
        val first = JmAdapter.parseLatestPayload(contentEnvelope, page = 1, coverUrl = cover)
        assertEquals(3, first.posts.size)
        assertEquals(200, first.total)
        assertTrue(first.hasMore)
        val last = JmAdapter.parseLatestPayload(contentEnvelope, page = 3, coverUrl = cover)
        assertFalse("total bound must stop paging", last.hasMore)

        val listEnvelope = JSONObject().put("list", arrayOf(2)).toString()
        val listed = JmAdapter.parseLatestPayload(listEnvelope, page = 1, coverUrl = cover)
        assertEquals(2, listed.posts.size)
        assertEquals("1500000", listed.posts.first().id)
        assertFalse(listed.hasMore)
    }

    @Test
    fun `feed load failure returns fixed copy and logs raw JSON exception`() {
        val rawJson = "[{\"id\":\"1503664\",\"name\":\"原始作品数据\"}]"
        val error = JSONException("Value $rawJson of type org.json.JSONArray cannot be converted to JSONObject")
        val logged = mutableListOf<Throwable>()
        val message = JmFeedActivity.failureMessage(
            error,
            JmFeedActivity.FAILED_LOAD_MESSAGE,
            log = { logged.add(it) },
        )

        assertEquals(1, logged.size)
        assertSame(error, logged.single())
        assertEquals("加载失败，请稍后重试", message)
        assertFalse(message.contains("Value ["))
        assertFalse(message.contains("org.json.JSONArray"))
        assertFalse(message.contains("\"id\""))
        assertFalse(message.contains("1503664"))
    }

    @Test
    fun `folder picker failure returns fixed copy without exception message`() {
        val error = IllegalStateException("Value [{\"FID\":\"42\"}] of type org.json.JSONArray")
        var logged: Throwable? = null
        val message = JmFeedActivity.failureMessage(
            error,
            JmFeedActivity.FAILED_FOLDERS_MESSAGE,
            log = { logged = it },
        )

        assertSame(error, logged)
        assertEquals("收藏夹加载失败，请稍后重试", message)
        assertFalse(message.contains("Value ["))
        assertFalse(message.contains("org.json.JSONArray"))
        assertFalse(message.contains("FID"))
    }
}
