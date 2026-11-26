package dev.arcana.mydrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaMyDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MyDramaProvider())
    }
}
