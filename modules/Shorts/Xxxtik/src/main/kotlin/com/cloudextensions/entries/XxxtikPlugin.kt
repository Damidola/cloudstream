package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.XxxtikProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class XxxtikPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(XxxtikProvider())
    }
}
