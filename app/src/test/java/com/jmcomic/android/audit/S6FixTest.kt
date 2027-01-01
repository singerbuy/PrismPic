package com.jmcomic.android.audit

import com.jmcomic.android.WarmWebViewHostLifecycle
import com.jmcomic.android.download.MediaLikePattern
import com.jmcomic.android.download.MediaStorePathMatcher
import com.jmcomic.android.net.FetchJsonState
import com.jmcomic.android.net.WarmOriginPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Task #6 regression tests for TD-9~TD-13 (in-flight WebView lease & final hardening). */
class S6FixTest {

    @Test
    fun `leased origin survives LRU eviction and clear until its last lease is released`() {
        val evicted = CopyOnWriteArrayList<Pair<String, String>>()
        val idleEvents = AtomicInteger(0)
        val pool = WarmOriginPool<String>(
            maxEntries = 2,
            onIdle = { idleEvents.incrementAndGet() },
        ) { origin, value -> evicted.add(origin to value) }

        pool.releaseLease("a")
        assertEquals("a1", pool.acquire("a") { "a1" })
        pool.releaseLease("a")
        pool.releaseLease("b")
        assertEquals("b1", pool.acquire("b") { "b1" })
        pool.releaseLease("b")

        assertEquals("c1", pool.acquire("c") { "c1" })
        assertEquals("only the idle eldest entry may be evicted", listOf("a" to "a1"), evicted)
        assertTrue("idle b must remain", pool.contains("b"))
        assertTrue("leased c must remain in the pool", pool.contains("c"))
        assertEquals("leased origin must be pinned", 1, pool.activeLeaseCount())
        val idleBeforeRelease = idleEvents.get()
        assertEquals("no idle callback while a lease is active", 4, idleBeforeRelease)

        pool.releaseLease("c")
        assertEquals("all leases released", 0, pool.activeLeaseCount())
        assertEquals("idle callback must fire when last lease ends", idleBeforeRelease + 1, idleEvents.get())
        assertEquals("released c must be evictable later", 2, pool.size())

        pool.releaseLease("d")
        assertEquals("d1", pool.acquire("d") { "d1" })
        assertEquals("after lease end c becomes the LRU victim", listOf("a" to "a1", "b" to "b1"), evicted)
        assertTrue("c must survive one more access", pool.contains("c"))
        assertTrue(pool.contains("d"))
        pool.releaseLease("d")

        pool.releaseLease("b")
        val leasedB = pool.acquire("b") { "b1" }
        assertEquals("b1", leasedB)
        pool.clear()
        assertEquals("clear must skip leased b", listOf("a" to "a1", "b" to "b1", "c" to "c1", "d" to "d1"), evicted)
        assertTrue("leased b must not be destroyed by release()", pool.contains("b"))
        pool.releaseLease("b")
        assertEquals("deferred clear must destroy b after its lease ends",
            listOf("a" to "a1", "b" to "b1", "c" to "c1", "d" to "d1", "b" to "b1"), evicted)
        assertEquals(0, pool.size())
    }

    @Test
    fun `create failure and repeated lease release never leak or over-release leases`() {
        val evicted = CopyOnWriteArrayList<String>()
        val pool = WarmOriginPool<String>(1) { origin, _ -> evicted.add(origin) }
        val failure = runCatching {
            pool.acquire("broken") { throw IllegalStateException("webview init failed") }
        }.exceptionOrNull()
        assertTrue("create failure must propagate", failure is IllegalStateException)
        assertEquals("failed acquire must not leak a lease", 0, pool.activeLeaseCount())
        assertFalse("failed acquire must not insert a broken entry", pool.contains("broken"))
        assertTrue("failed acquire must not destroy other entries", evicted.isEmpty())

        assertEquals("x1", pool.acquire("x") { "x1" })
        assertEquals("x1", pool.acquire("x") { error("must reuse existing entry") })
        assertEquals("nested leases must be counted", 2, pool.activeLeaseCount())
        pool.clear()
        assertTrue("multiple leases must still protect the entry", pool.contains("x"))
        pool.releaseLease("x")
        assertEquals("one remaining lease still protects x", 1, pool.activeLeaseCount())
        assertTrue("x must not be destroyed before the last lease", evicted.isEmpty())
        pool.releaseLease("x")
        assertEquals("deferred clear destroys x after the last lease", listOf("x"), evicted)
        pool.releaseLease("x")
        assertEquals("extra release must be a no-op", 0, pool.activeLeaseCount())
    }

    @Test
    fun `fetchJson success refreshes LRU touch and keeps lease release in finally`() {
        // 变更提示：调整 fetchJson 租约/访问序接线时同步更新本结构化断言，勿退化为恒真检查。
        val sourceRoot = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/java").isDirectory }
        val fetcherSource = File(sourceRoot, "app/src/main/java/com/jmcomic/android/net/WebHtmlFetcher.kt").readText()
        val fetchJsonBody = Regex("""suspend fun fetchJson\([\s\S]*?\n    \}""")
            .find(fetcherSource)?.value ?: error("fetchJson must exist")
        assertTrue("fetchJson must acquire an origin lease",
            fetchJsonBody.contains("apiWebViews.acquire(origin)"))
        assertTrue("fetchJson must release its lease in finally",
            Regex("""finally\s*\{\s*apiWebViews\.releaseLease\(origin\)\s*\}""").containsMatchIn(fetchJsonBody))
        assertTrue("successful FINISH branch must refresh access order with touch",
            Regex("""FetchJsonState\.Action\.FINISH\s*->\s*\{[\s\S]*?apiWebViews\.touch\(origin\)""")
                .containsMatchIn(fetchJsonBody))
        assertEquals(FetchJsonState.Action.FINISH, FetchJsonState.action("{\"items\":[]}", false))
        assertEquals(FetchJsonState.Action.RELOAD_ORIGIN, FetchJsonState.action("just a moment", false))
        assertEquals(FetchJsonState.Action.FAIL, FetchJsonState.action("just a moment", true))

        val evicted = CopyOnWriteArrayList<String>()
        val pool = WarmOriginPool<String>(2) { origin, _ -> evicted.add(origin) }
        pool.releaseLease("a")
        assertEquals("a1", pool.acquire("a") { "a1" })
        pool.releaseLease("a")
        pool.releaseLease("b")
        assertEquals("b1", pool.acquire("b") { "b1" })
        pool.releaseLease("b")
        pool.releaseLease("c")
        assertEquals("c1", pool.acquire("c") { "c1" })
        pool.releaseLease("c")
        assertEquals("first eviction drops idle a", listOf("a"), evicted)
        pool.touch("b")
        pool.releaseLease("d")
        assertEquals("d1", pool.acquire("d") { "d1" })
        pool.releaseLease("d")
        assertEquals("touch on b must make c the LRU victim", listOf("a", "c"), evicted)
        assertTrue("recently touched b must stay", pool.contains("b"))
        assertTrue("newly fetched d must stay", pool.contains("d"))
    }

    @Test
    fun `host lifecycle avoids release on config change and defers while requests are in flight`() {
        var activeRequests = true
        val releases = AtomicInteger(0)
        val lifecycle = WarmWebViewHostLifecycle(
            release = { releases.incrementAndGet() },
            hasActiveRequests = { activeRequests },
        )

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = true)
        assertEquals("configuration change must not release warm WebViews", 0, releases.get())

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("first of two activities must not release", 0, releases.get())
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("in-flight request must defer release", 0, releases.get())

        activeRequests = false
        lifecycle.onRequestsIdle()
        assertEquals("idle hook must perform the pending release", 1, releases.get())
        lifecycle.onRequestsIdle()
        assertEquals("release must not repeat", 1, releases.get())

        lifecycle.onActivityCreated()
        lifecycle.onActivityDestroyed(isChangingConfigurations = false)
        assertEquals("a fresh teardown after release may release again", 2, releases.get())
    }

    @Test
    fun `release then recreate warm entry restores fetch capability`() {
        val evicted = CopyOnWriteArrayList<String>()
        val creations = AtomicInteger(0)
        val pool = WarmOriginPool<String>(2) { origin, _ -> evicted.add(origin) }

        val first = pool.acquire("https://a.example/") { "view-${creations.incrementAndGet()}" }
        pool.releaseLease("https://a.example/")
        pool.clear()
        assertEquals(listOf("https://a.example/"), evicted)
        assertFalse("released origin must be gone", pool.contains("https://a.example/"))

        val rebuilt = pool.acquire("https://a.example/") { "view-${creations.incrementAndGet()}" }
        assertEquals("old warm entry was destroyed", "view-1", first)
        assertEquals("new warm entry must be rebuilt", "view-2", rebuilt)
        assertEquals(2, creations.get())
        assertEquals("new entry must be pinned by its lease", rebuilt,
            pool.acquire("https://a.example/") { error("must not recreate") })
        pool.releaseLease("https://a.example/")
        pool.releaseLease("https://a.example/")
    }

    @Test
    fun `recorded mediaStore path samples cover backslash percent underscore and ASCII case boundaries`() {
        // 模拟假设：SQLite LIKE ... ESCAPE '\' 默认 ASCII 大小写不敏感（等价于 COLLATE NOCASE
        // 的 ASCII 子集），本 JVM 用例用 sqlLike(..., ignoreCase=true) 模拟该行为；MediaLikePattern.prefix()
        // 按 \ -> % -> _ 顺序转义并以 % 结尾，精确兜底 MediaStorePathMatcher 保持大小写敏感。
        // 偏差与限制：模拟器不覆盖 SQLite 实际执行计划、MediaStore ContentResolver 查询、Unicode
        // 大小写折叠、文件系统路径规范化与真机行为；本用例不是真机验证，禁止宣称真机已验证。
        val escape = MediaLikePattern.ESCAPE.single()
        assertTrue("selection must declare ESCAPE clause", MediaLikePattern.SELECTION.contains("ESCAPE '\\'"))

        val samples = listOf(
            "Pictures/JMComic/Artist_01%/",
            "Pictures/JMComic/100%_art/",
            "DCIM/Camera/a\\b_2027/",
            "Download/Comic\\%_v2/",
        )
        for (sample in samples) {
            val pattern = MediaLikePattern.prefix(sample)
            assertTrue("literal subtree must match for $sample",
                sqlLike(pattern, "${sample}001.jpg", escape, ignoreCase = true))
            assertFalse("escaped metacharacters must not widen the LIKE scan for $sample",
                sqlLike(pattern, "Pictures/JMComic/ANYTHING/001.jpg", escape, ignoreCase = true))
            val asciiVariant = sample.map { ch ->
                when (ch) {
                    in 'a'..'z' -> ch.uppercaseChar()
                    in 'A'..'Z' -> ch.lowercaseChar()
                    else -> ch
                }
            }.joinToString("")
            assertTrue("SQLite ASCII NOCASE LIKE must hit case variant for $sample",
                sqlLike(pattern, "${asciiVariant}002.jpg", escape, ignoreCase = true))
            assertFalse("exact fallback must conservatively reject case variant for $sample",
                MediaStorePathMatcher.matches(sample, asciiVariant))
            assertTrue("exact fallback accepts equal relative path for $sample",
                MediaStorePathMatcher.matches(sample, sample))
        }

        val underscore = "Pictures/JMComic/artist_a"
        val percent = "Pictures/JMComic/100%_art"
        val backslash = "DCIM/Camera/a\\b"
        assertFalse("escaped underscore must not match another letter",
            sqlLike(MediaLikePattern.prefix(underscore), "Pictures/JMComic/artistXa/001.jpg", escape, ignoreCase = true))
        assertFalse("escaped percent must not match arbitrary text",
            sqlLike(MediaLikePattern.prefix(percent), "Pictures/JMComic/100ZZZ_art/001.jpg", escape, ignoreCase = true))
        assertFalse("escaped backslash must not vanish",
            sqlLike(MediaLikePattern.prefix(backslash), "DCIM/Camera/ab/001.jpg", escape, ignoreCase = true))
    }

    /** Minimal SQLite LIKE ... ESCAPE simulator; see TD-13 comment for assumptions and deviations. */
    private fun sqlLike(pattern: String, value: String, escape: Char, ignoreCase: Boolean = false): Boolean {
        data class Token(val ch: Char, val wildcard: Boolean)
        val tokens = ArrayList<Token>(pattern.length)
        var i = 0
        while (i < pattern.length) {
            if (pattern[i] == escape && i + 1 < pattern.length) {
                tokens.add(Token(pattern[i + 1], wildcard = false))
                i += 2
            } else {
                val ch = pattern[i]
                tokens.add(Token(ch, wildcard = ch == '%' || ch == '_'))
                i++
            }
        }
        var prev = BooleanArray(value.length + 1).also { it[0] = true }
        for (token in tokens) {
            val next = BooleanArray(value.length + 1)
            if (token.wildcard && token.ch == '%') {
                next[0] = prev[0]
                for (j in 1..value.length) next[j] = prev[j] || next[j - 1]
            } else {
                for (j in 1..value.length) {
                    val match = if (token.wildcard && token.ch == '_') true
                    else if (ignoreCase) token.ch.equals(value[j - 1], ignoreCase = true)
                    else token.ch == value[j - 1]
                    if (prev[j - 1] && match) next[j] = true
                }
            }
            prev = next
        }
        return prev[value.length]
    }
}
