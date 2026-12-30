package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.XHamsterShortsProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class XHamsterShortsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(XHamsterShortsProvider())
    }
}
