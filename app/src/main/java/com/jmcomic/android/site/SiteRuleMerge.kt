package com.jmcomic.android.site

/**
 * Pure merge of user JSON rules over built-in adapters, kept separate from
 * [SiteRegistry] so the conflict rules are unit-testable. The error list is
 * built once in a single pass instead of being copied per rule.
 */
object SiteRuleMerge {

    data class Merged<T>(val adapters: List<T>, val errors: List<String>)

    fun <T, R : T> merge(
        builtins: List<T>,
        builtinId: (T) -> String,
        rules: List<R>,
        ruleId: (R) -> String,
        ruleOverride: (R) -> Boolean,
        loadErrors: List<String>,
    ): Merged<T> {
        val merged = LinkedHashMap<String, T>(builtins.size + rules.size)
        for (builtin in builtins) merged[builtinId(builtin)] = builtin
        val errors = ArrayList<String>(loadErrors.size + rules.size)
        errors.addAll(loadErrors)
        for (rule in rules) {
            val id = ruleId(rule)
            if (merged.containsKey(id) && !ruleOverride(rule)) {
                errors.add("$id: 与内置站点同名，需 override=true")
                continue
            }
            merged[id] = rule
        }
        return Merged(merged.values.toList(), errors)
    }
}
