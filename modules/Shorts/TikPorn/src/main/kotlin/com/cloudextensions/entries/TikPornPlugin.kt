package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.TikPornProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class TikPornPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(TikPornProvider())
    }
}
