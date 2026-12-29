package com.jmcomic.android.ui.viewer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.jmcomic.android.data.model.Post

/**
 * Holds the single-image post playlist for non-album gallery browsing.
 * Activity-scoped so rotation keeps the current neighbours and index.
 */
class SinglePostViewerViewModel(application: Application) : AndroidViewModel(application) {
    var posts: List<Post> = emptyList()
        private set
    var index: Int = 0
        private set

    fun open(posts: List<Post>, index: Int) {
        this.posts = posts
        this.index = index.coerceIn(0, (posts.size - 1).coerceAtLeast(0))
    }

    fun setIndex(index: Int) {
        this.index = index.coerceIn(0, (posts.size - 1).coerceAtLeast(0))
    }

    fun setPosts(posts: List<Post>) {
        this.posts = posts
        this.index = this.index.coerceIn(0, (posts.size - 1).coerceAtLeast(0))
    }
}
