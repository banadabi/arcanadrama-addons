package dev.arcana.hidrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaHiDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(HiDramaProvider())
    }
}
