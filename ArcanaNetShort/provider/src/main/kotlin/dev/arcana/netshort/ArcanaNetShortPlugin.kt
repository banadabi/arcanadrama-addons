package dev.arcana.netshort

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaNetShortPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(NetShortProvider())
    }
}
