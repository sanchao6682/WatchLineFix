package com.watchlinefix

import android.app.Application
import com.watchlinefix.bridge.WatchNotificationBridge
import com.watchlinefix.config.AppPreferences
import com.watchlinefix.wear.WearBridgeClient

class WatchLineFixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppPreferences.init(this)
        WatchNotificationBridge.ensureChannels(this)
        WearBridgeClient.warmUp(this)
    }
}
