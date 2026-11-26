package dev.arcana.bamcle

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ArcanaBamclePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(BamcleProvider())
    }
}
