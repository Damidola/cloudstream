package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.OnlyScrollProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class OnlyScrollPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(OnlyScrollProvider())
    }
}
