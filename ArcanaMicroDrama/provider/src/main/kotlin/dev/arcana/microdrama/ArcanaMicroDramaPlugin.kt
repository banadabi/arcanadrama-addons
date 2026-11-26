package dev.arcana.microdrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaMicroDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MicroDramaProvider())
    }
}
