package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.EpornerFapsProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class EpornerFapsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(EpornerFapsProvider())
    }
}
