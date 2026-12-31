package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.OnlyTikProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class OnlyTikPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(OnlyTikProvider())
    }
}
