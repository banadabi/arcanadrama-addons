package dev.arcana.dramawavetr

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaDramaWaveTRPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DramaWaveTRProvider())
    }
}
