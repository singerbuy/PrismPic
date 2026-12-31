package com.jmcomic.android.audit

import com.jmcomic.android.site.SiteRuleMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audit finding #24 (round 2). */
class FixGroup15Test {

    private data class Adapter(val id: String, val overrideBuiltin: Boolean, val tag: String)

    private fun merge(
        builtins: List<Adapter>,
        rules: List<Adapter>,
        loadErrors: List<String> = emptyList(),
    ): SiteRuleMerge.Merged<Adapter> = SiteRuleMerge.merge(
        builtins = builtins,
        builtinId = { it.id },
        rules = rules,
        ruleId = { it.id },
        ruleOverride = { it.overrideBuiltin },
        loadErrors = loadErrors,
    )

    @Test
    fun `builtins keep order and rules with new ids are appended`() {
        val builtins = listOf(Adapter("yande", false, "builtin"), Adapter("jm", false, "builtin"))
        val rule = Adapter("custom", false, "rule")
        val merged = merge(builtins, listOf(rule))
        assertEquals(listOf("yande", "jm", "custom"), merged.adapters.map { it.id })
        assertSame(builtins[0], merged.adapters[0])
        assertSame(rule, merged.adapters[2])
        assertTrue(merged.errors.isEmpty())
    }

    @Test
    fun `same id without override is rejected and reports one error`() {
        val builtin = Adapter("jm", false, "builtin")
        val rule = Adapter("jm", false, "rule")
        val merged = merge(listOf(builtin), listOf(rule))
        assertEquals(1, merged.adapters.size)
        assertSame(builtin, merged.adapters[0])
        assertEquals(listOf("jm: 与内置站点同名，需 override=true"), merged.errors)
    }

    @Test
    fun `same id with override replaces builtin without error`() {
        val builtin = Adapter("jm", false, "builtin")
        val rule = Adapter("jm", true, "rule")
        val merged = merge(listOf(builtin), listOf(rule))
        assertEquals(1, merged.adapters.size)
        assertSame(rule, merged.adapters[0])
        assertTrue(merged.errors.isEmpty())
    }

    @Test
    fun `load errors are preserved in order and the input list is not mutated`() {
        val loadErrors = mutableListOf("bad.json: 解析失败", "limit.json: 规则数量超过上限")
        val builtins = listOf(Adapter("yande", false, "builtin"))
        val rules = listOf(
            Adapter("yande", false, "conflict"),
            Adapter("extra", false, "extra"),
            Adapter("yande", true, "override"),
        )
        val merged = merge(builtins, rules, loadErrors)
        assertEquals(
            listOf(
                "bad.json: 解析失败",
                "limit.json: 规则数量超过上限",
                "yande: 与内置站点同名，需 override=true",
            ),
            merged.errors,
        )
        assertEquals(2, loadErrors.size)
        // Later override wins, and conflict rule never replaced the builtin.
        assertEquals(listOf("yande", "extra"), merged.adapters.map { it.id })
        assertEquals("override", merged.adapters[0].tag)
    }
}
