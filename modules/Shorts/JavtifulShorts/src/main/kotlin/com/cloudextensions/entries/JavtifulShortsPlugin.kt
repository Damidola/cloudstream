package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.JavtifulShortsProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavtifulShortsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(JavtifulShortsProvider())
    }
}
