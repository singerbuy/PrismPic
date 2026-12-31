package com.jmcomic.android.audit

import com.jmcomic.android.data.HistoryJsonFiles
import com.jmcomic.android.site.rule.RuleParams
import com.jmcomic.android.ui.home.ListLayoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONObject
import java.io.File

/** Regression tests for audit findings #4-#6. */
class FixGroup2Test {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `atomic history write replaces existing content without truncation`() {
        val target = temp.newFile("history.json").apply { writeText("{\"very_long_old\":\"payload\"}") }

        assertTrue(HistoryJsonFiles.writeAtomically(target, "[]"))

        assertEquals("[]", target.readText())
        assertFalse(File(target.parentFile, target.name + ".tmp").exists())
    }

    @Test
    fun `atomic history write creates missing parent directory`() {
        val target = java.io.File(temp.root, "nested/history.json")
        assertTrue(HistoryJsonFiles.writeAtomically(target, "{\"ok\":true}"))
        assertEquals("{\"ok\":true}", target.readText())
    }

    @Test
    fun `popular rule uses its own query object and falls back when absent`() {
        val searchQuery = JSONObject().put("tags", "@tags")
        val popularRequest = JSONObject().put("query", JSONObject().put("range", "@period"))

        assertEquals("@period", RuleParams.queryFor(popularRequest, searchQuery).optString("range"))
        assertEquals("@tags", RuleParams.queryFor(JSONObject(), searchQuery).optString("tags"))
    }

    @Test
    fun `offset token advances by full page size`() {
        assertEquals(0, RuleParams.offsetFor(1, 40))
        assertEquals(40, RuleParams.offsetFor(2, 40))
        assertEquals(80, RuleParams.offsetFor(3, 40))
        assertEquals(1, RuleParams.offsetFor(2, 0))
    }

    @Test
    fun `rule params render all tokens`() {
        val source = JSONObject()
            .put("pid", "@offset")
            .put("page", "@page")
            .put("limit", "@limit")
            .put("tags", "@tags")
        val rendered = RuleParams.render(
            source,
            mapOf("@page" to "2", "@offset" to "40", "@limit" to "40", "@tags" to "solo"),
        )
        assertEquals("40", rendered["pid"])
        assertEquals("2", rendered["page"])
        assertEquals("40", rendered["limit"])
        assertEquals("solo", rendered["tags"])
    }

    @Test
    fun `layout policy detects single column site switch`() {
        assertTrue(
            ListLayoutPolicy.canReuseAdapter(
                hasAdapter = true, list = true, prevList = true,
                ehCards = false, prevEhCards = false,
                singleColumn = false, prevSingleColumn = false,
            ),
        )
        assertFalse(
            ListLayoutPolicy.canReuseAdapter(
                hasAdapter = true, list = true, prevList = true,
                ehCards = false, prevEhCards = false,
                singleColumn = true, prevSingleColumn = false,
            ),
        )
        assertFalse(
            ListLayoutPolicy.canReuseAdapter(
                hasAdapter = false, list = true, prevList = true,
                ehCards = false, prevEhCards = false,
                singleColumn = false, prevSingleColumn = false,
            ),
        )
    }
}
