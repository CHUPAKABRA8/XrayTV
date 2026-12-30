package com.xraytv.android

import android.app.Application
import com.xraytv.android.core.GeoAssetManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class XrayTvApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            GeoAssetManager.ensureAssetsExtracted(applicationContext)
        }
    }
}
