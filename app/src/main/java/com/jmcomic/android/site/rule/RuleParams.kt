package com.jmcomic.android.site.rule

import org.json.JSONObject

/** Pure parameter rendering shared by `search` and `popular` rule requests. */
object RuleParams {

    fun queryFor(request: JSONObject, fallback: JSONObject): JSONObject =
        request.optJSONObject("query") ?: fallback

    fun offsetFor(page: Int, pageSize: Int): Int =
        (page - 1).coerceAtLeast(0) * pageSize.coerceAtLeast(1)

    fun render(
        source: JSONObject,
        values: Map<String, String>,
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        source.keys().forEach { key ->
            var value = source.optString(key)
            values.forEach { (token, replacement) -> value = value.replace(token, replacement) }
            result[key] = value
        }
        return result
    }
}
