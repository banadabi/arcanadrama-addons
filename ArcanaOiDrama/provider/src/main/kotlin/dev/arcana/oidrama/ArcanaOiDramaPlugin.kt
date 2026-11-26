package dev.arcana.oidrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaOiDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(OiDramaProvider())
    }
}
