package com.jmcomic.android.ui.diversity

import com.jmcomic.android.net.HttpEngine
import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON client for gynodiversity.com.
 *
 * The site replaced its paginated /api/gallery endpoint with per-view
 * catalogue rows (`/api/gallery/catalogue?view=VA`) + client-side filtering,
 * ordering, random shuffle and pagination (see gallery.js). Keep the same
 * LCG shuffle algorithm so a seed picks the same photographs in a new batch.
 */
class DiversityClient(private val http: HttpEngine) {

    suspend fun fetch(
        view: String,
        sort: String,
        size: Int,
        page: Int,
        seed: Long,
        requires: Set<String>,
    ): DiversityPage {
        val safeView = view.takeIf { it in DiversityConst.VIEW_CODES } ?: "VA"
        val safeSort = sort.takeIf { it in DiversityConst.SORTS } ?: "newest"
        val safeSize = size.takeIf { it in DiversityConst.SIZES } ?: 24
        val req = requires.mapNotNull { it.uppercase().takeIf { c -> c in DiversityConst.VIEW_CODES } }
            .filter { it != safeView }.distinct()
            .sortedBy { DiversityConst.VIEW_CODES.indexOf(it) }
        val body = http.getText(
            siteId = DiversityConst.SITE_ID,
            url = "${DiversityConst.BASE}/api/gallery/catalogue",
            params = mapOf("view" to safeView),
            headers = mapOf(
                "Accept" to "application/json,text/plain,*/*",
                "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
            ),
            referer = DiversityConst.GALLERY_URL,
            timeoutSec = 35,
            retries = 1,
            limiterKey = "gyno",
            limiterIntervalSec = 0.25,
            accept = "application/json,text/plain,*/*",
        )
        val rawRows = runCatching { JSONArray(body) }.getOrElse {
            throw IllegalStateException("多样性接口返回了非 JSON 数据")
        }
        val all = mutableListOf<DiversityPost>()
        for (i in 0 until rawRows.length()) {
            rawRows.optJSONObject(i)?.let { parsePost(it, safeView) }?.let(all::add)
        }
        val contributors = all.map { it.contributor }.distinct().size
        val filtered = all.filter { post ->
            req.all { requiredView -> post.shots.any { it.view == requiredView } }
        }.toMutableList()

        val total = filtered.size
        var outPage = page.coerceAtLeast(1)
        if (safeSort == "random") {
            // Mirrors selectPage() in gallery.js: pick the first `size` slots
            // with the site's 32-bit LCG and a partial Fisher-Yates shuffle.
            var state = seed and 0xFFFFFFFFL
            val steps = minOf(total, safeSize)
            for (i in 0 until steps) {
                state = (1664525L * state + 1013904223L) and 0xFFFFFFFFL
                val j = (i + state % (total - i).toLong()).toInt()
                val swapped = filtered[i]
                filtered[i] = filtered[j]
                filtered[j] = swapped
            }
            outPage = 1
        } else {
            if (safeSort == "newest") filtered.reverse()
            val pages = if (total <= 0) 1 else (total + safeSize - 1) / safeSize
            outPage = outPage.coerceAtMost(pages.coerceAtLeast(1))
        }
        val start = (outPage - 1) * safeSize
        val posts = if (start >= total) emptyList() else filtered.subList(start, minOf(start + safeSize, total))
        return DiversityPage(
            posts = posts,
            page = outPage,
            total = total,
            contributors = contributors,
            hasMore = posts.isNotEmpty() && outPage * safeSize < total,
        )
    }

    private fun parsePost(item: JSONObject, requestedView: String): DiversityPost? {
        val primaryKey = item.optString("key").trim()
        if (primaryKey.isBlank()) return null
        val shots = mutableListOf<DiversityShot>()
        val rawShots = item.optJSONArray("shots")
        if (rawShots != null) {
            for (i in 0 until rawShots.length()) {
                val raw = rawShots.optJSONObject(i) ?: continue
                val key = raw.optString("key").trim()
                val view = raw.optString("view").trim().uppercase()
                    .takeIf { it in DiversityConst.VIEW_CODES }.orEmpty()
                if (key.isNotBlank() && view.isNotBlank()) shots.add(DiversityShot(key, view))
            }
        }
        if (shots.none { it.key == primaryKey }) {
            val fromKey = primaryKey.substringBeforeLast('.', primaryKey)
                .substringAfterLast('_', "").uppercase()
                .takeIf { it in DiversityConst.VIEW_CODES }
            shots.add(0, DiversityShot(primaryKey, fromKey ?: requestedView))
        }
        val contributor = primaryKey.substringBefore('_').ifBlank { primaryKey }
        return DiversityPost(
            key = primaryKey,
            contributor = contributor,
            primaryView = shots.firstOrNull { it.key == primaryKey }?.view ?: requestedView,
            shots = shots,
        )
    }
}
