package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.XnxxShortsProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class XnxxShortsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(XnxxShortsProvider())
    }
}
