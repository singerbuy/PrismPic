package com.jmcomic.android.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Offloads local history JSON reads/writes from the UI thread in call order. */
object LocalStoreIo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))

    fun run(block: () -> Unit) {
        scope.launch { runCatching(block) }
    }
}
