package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.TubeBDSMShortsProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class TubeBDSMShortsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(TubeBDSMShortsProvider())
    }
}
