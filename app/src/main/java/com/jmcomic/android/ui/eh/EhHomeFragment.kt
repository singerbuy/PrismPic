package com.jmcomic.android.ui.eh

import android.os.Bundle
import com.jmcomic.android.ui.home.HomeFragment

/** EH tab entry (E-Hentai / ExHentai module). */
class EhHomeFragment : HomeFragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments = (arguments ?: Bundle()).apply {
            putString(ARG_MODULE, MODULE_EH)
        }
    }
}
