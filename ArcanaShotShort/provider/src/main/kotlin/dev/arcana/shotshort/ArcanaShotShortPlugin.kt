package dev.arcana.shotshort

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaShotShortPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(ShotShortProvider())
    }
}
