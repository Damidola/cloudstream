package com.cloudextensions.entries

import android.content.Context
import com.cloudextensions.shorts.PornhubShortiesProvider
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PornhubShortiesPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PornhubShortiesProvider())
    }
}
