package dev.arcana.freedrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaFreeDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FreeDramaProvider())
    }
}
