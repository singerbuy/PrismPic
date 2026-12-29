package com.jmcomic.android.core

import android.util.Log
import com.jmcomic.android.BuildConfig

/** Thin logging facade; debug builds keep verbose adapter traces. */
object Logx {
    private const val TAG = "JM"

    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) Log.d("$TAG/$tag", message)
    }

    fun i(tag: String, message: String) = Log.i("$TAG/$tag", message)

    fun w(tag: String, message: String, error: Throwable? = null) {
        Log.w("$TAG/$tag", message, error)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        Log.e("$TAG/$tag", message, error)
    }
}
