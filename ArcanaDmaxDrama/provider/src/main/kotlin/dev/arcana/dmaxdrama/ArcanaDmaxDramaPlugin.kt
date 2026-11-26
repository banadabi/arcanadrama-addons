package dev.arcana.dmaxdrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaDmaxDramaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DmaxDramaProvider())
    }
}
