package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.EpawgProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class EpawgPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(EpawgProvider())
    }
}
