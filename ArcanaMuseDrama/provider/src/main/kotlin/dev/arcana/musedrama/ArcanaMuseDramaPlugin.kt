package dev.arcana.musedrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaMuseDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MuseDramaProvider())
    }
}
