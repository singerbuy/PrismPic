package com.jmcomic.android.ui.jm

import android.os.Bundle
import com.jmcomic.android.ui.home.HomeFragment

/** JM tab entry. The shared HomeFragment implementation is locked to the JM module. */
class JmHomeFragment : HomeFragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments = (arguments ?: Bundle()).apply {
            putString(ARG_MODULE, MODULE_JM)
        }
    }
}
