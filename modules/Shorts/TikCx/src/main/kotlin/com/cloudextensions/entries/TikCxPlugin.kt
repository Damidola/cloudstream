package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.TikCxProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class TikCxPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(TikCxProvider())
    }
}
