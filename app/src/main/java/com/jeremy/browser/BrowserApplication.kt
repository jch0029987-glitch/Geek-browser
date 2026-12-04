package com.jeremy.browser

import android.app.Application
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

class BrowserApplication : Application() {
    lateinit var geckoRuntime: GeckoRuntime
        private set

    override fun onCreate() {
        super.onCreate()

        val settings = GeckoRuntimeSettings.Builder()
            .aboutConfigEnabled(true)
            .build()

        geckoRuntime = GeckoRuntime.create(this, settings)
    }
}
