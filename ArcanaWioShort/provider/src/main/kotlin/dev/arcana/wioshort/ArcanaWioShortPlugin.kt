package dev.arcana.wioshort

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaWioShortPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(WioShortProvider())
    }
}
