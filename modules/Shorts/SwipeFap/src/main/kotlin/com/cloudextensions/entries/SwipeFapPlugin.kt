package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.SwipeFapProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SwipeFapPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(SwipeFapProvider())
    }
}
