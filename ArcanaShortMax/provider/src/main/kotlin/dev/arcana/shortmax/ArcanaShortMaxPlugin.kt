package dev.arcana.shortmax

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaShortMaxPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(ShortMaxProvider())
    }
}
