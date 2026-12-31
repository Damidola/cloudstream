package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.JavTrailersShortsProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavTrailersShortsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(JavTrailersShortsProvider())
    }
}
