package com.jmcomic.android.site.rule

import android.content.Context
import com.jmcomic.android.core.Logx
import com.jmcomic.android.core.Settings
import com.jmcomic.android.net.HttpEngine
import org.json.JSONObject
import java.io.File

/** Loads JSON rules from `assets/rules` and the writable user folder. */
class RuleLoader(
    private val context: Context,
    private val http: HttpEngine,
    private val settings: Settings,
) {

    data class Result(val adapters: List<RuleAdapter>, val errors: List<String>)

    fun load(): Result {
        if (!settings.rulesEnabled) return Result(emptyList(), emptyList())
        val adapters = mutableListOf<RuleAdapter>()
        val errors = mutableListOf<String>()
        val sources = mutableListOf<Pair<String, String>>()

        runCatching {
            context.assets.list("rules")?.filter { it.endsWith(".json", true) }?.sorted()
                ?.forEach { name ->
                    val text = context.assets.open("rules/$name").bufferedReader().use { it.readText() }
                    sources.add("assets:$name" to text)
                }
        }.onFailure { Logx.w("Rules", "asset rules unavailable", it) }

        for (directory in listOfNotNull(userDir(), externalDir())) {
            if (!directory.isDirectory) continue
            directory.listFiles { file -> file.isFile && file.name.endsWith(".json", true) }
                ?.sortedBy { it.name }
                ?.forEach { file ->
                    if (file.length() > MAX_RULE_BYTES) {
                        errors.add("${file.name}: 规则文件超过 128 KB")
                        return@forEach
                    }
                    runCatching {
                        sources.add(file.absolutePath to file.readText(Charsets.UTF_8))
                    }.onFailure { errors.add("${file.name}: 读取失败") }
                }
        }

        var count = 0
        for ((source, text) in sources) {
            if (count >= MAX_RULES) {
                errors.add("规则数量超过上限 $MAX_RULES")
                break
            }
            runCatching {
                val rule = JSONObject(text.trimStart('\uFEFF'))
                if (!rule.optBoolean("enabled", true)) return@runCatching
                val ruleId = rule.optString("id").trim()
                if (ruleId.isBlank()) throw IllegalArgumentException("规则缺少 id")
                val base = rule.optString("base_url").trim()
                if (!base.startsWith("http://") && !base.startsWith("https://")) {
                    throw IllegalArgumentException("base_url 必须以 http(s) 开头")
                }
                rule.put("id", ruleId)
                adapters.add(RuleAdapter(http, settings, rule, source))
                count++
            }.onFailure { error ->
                val name = source.substringAfterLast('/').substringAfterLast(':')
                errors.add("$name: ${error.message}")
                Logx.w("Rules", "rule failed: $name", error)
            }
        }
        return Result(adapters, errors)
    }

    fun userDir(): File = File(context.filesDir, "gallery/rules")

    fun externalDir(): File? = context.getExternalFilesDir("rules")

    fun ensureUserDir(): File = userDir().apply { mkdirs() }

    companion object {
        private const val MAX_RULE_BYTES = 128L * 1024
        private const val MAX_RULES = 50
    }
}
