package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.OGFapProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class OGFapPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(OGFapProvider())
    }
}
