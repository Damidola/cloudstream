package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.PornTokProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PornTokPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PornTokProvider())
    }
}
