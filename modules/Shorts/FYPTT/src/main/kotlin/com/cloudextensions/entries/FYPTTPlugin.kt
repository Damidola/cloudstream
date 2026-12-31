package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.FYPTTProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FYPTTPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FYPTTProvider())
    }
}
