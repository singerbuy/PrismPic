package com.jmcomic.android.site.rule

import org.json.JSONArray
import org.json.JSONObject

/**
 * Restricted JSONPath subset used by declarative rules: `$`, `.field`,
 * `['field']`, `[0]`, `[*]`. Deliberately no recursive/filter/slice support.
 */
object JsonPath {

    private sealed interface Token {
        data class Field(val name: String) : Token
        data class Index(val index: Int) : Token
        data object Star : Token
    }

    private fun parse(path: String): List<Token> {
        val text = path.ifBlank { "\$" }.trim()
        require(text.startsWith("\$")) { "JSONPath 必须以 \$ 开头：$path" }
        val tokens = mutableListOf<Token>()
        var index = 1
        while (index < text.length) {
            when (val char = text[index]) {
                '.' -> {
                    index++
                    val start = index
                    while (index < text.length && text[index] != '.' && text[index] != '[') index++
                    val name = text.substring(start, index)
                    if (name.isNotEmpty()) tokens.add(Token.Field(name))
                }
                '[' -> {
                    val end = text.indexOf(']', index)
                    require(end > 0) { "JSONPath 括号不匹配：$path" }
                    val inner = text.substring(index + 1, end).trim()
                    when {
                        inner == "*" -> tokens.add(Token.Star)
                        inner.startsWith("'") && inner.endsWith("'") ->
                            tokens.add(Token.Field(inner.substring(1, inner.length - 1)))
                        inner.startsWith("\"") && inner.endsWith("\"") ->
                            tokens.add(Token.Field(inner.substring(1, inner.length - 1)))
                        else -> tokens.add(Token.Index(inner.toIntOrNull() ?: 0))
                    }
                    index = end + 1
                }
                else -> throw IllegalArgumentException("JSONPath 不支持的字符：$char")
            }
        }
        return tokens
    }

    fun select(root: Any?, path: String): List<Any?> {
        if (path.isBlank()) return emptyList()
        val tokens = runCatching { parse(path) }.getOrElse { return emptyList() }
        var current: List<Any?> = listOf(root)
        for (token in tokens) {
            val next = ArrayList<Any?>()
            for (value in current) {
                when (token) {
                    is Token.Star -> when (value) {
                        is JSONArray -> for (i in 0 until value.length()) next.add(value.opt(i))
                        is JSONObject -> value.keys().forEach { key -> next.add(value.opt(key)) }
                    }
                    is Token.Index -> if (value is JSONArray && token.index in 0 until value.length()) {
                        next.add(value.opt(token.index))
                    }
                    is Token.Field -> if (value is JSONObject && value.has(token.name)) {
                        next.add(value.opt(token.name))
                    }
                }
            }
            current = next
            if (current.isEmpty()) break
        }
        return current
    }

    fun first(root: Any?, path: String): Any? = select(root, path).firstOrNull()

    /** Resolve a path that may terminate at an array (rules often do this). */
    fun array(root: Any?, path: String): List<Any?> {
        val values = select(root, path)
        if (values.size == 1) {
            val value = values[0]
            if (value is JSONArray) {
                return (0 until value.length()).map { value.opt(it) }
            }
        }
        return values
    }
}
