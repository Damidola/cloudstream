package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.WaptapProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class WaptapPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(WaptapProvider())
    }
}
