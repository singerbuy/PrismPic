package com.jmcomic.android.ui.jm

import com.jmcomic.android.data.model.Post

/** Order-preserving de-duplication when appending a feed page to the list. */
object FeedListMerge {

    fun merge(existing: List<Post>, incoming: List<Post>): List<Post> {
        if (incoming.isEmpty()) return existing
        if (existing.isEmpty()) return incoming.distinctBy { it.key }
        val seen = HashSet<String>(existing.size + incoming.size)
        val out = ArrayList<Post>(existing.size + incoming.size)
        existing.forEach { post -> if (seen.add(post.key)) out.add(post) }
        incoming.forEach { post -> if (seen.add(post.key)) out.add(post) }
        return out
    }
}
