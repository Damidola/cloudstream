package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.SharesomeProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SharesomePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(SharesomeProvider())
    }
}
