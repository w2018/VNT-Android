package com.w2018.vnt.android

import android.app.Application
import com.w2018.vnt.android.core.SettingsStore

class VntApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsStore.get(this).applyTheme()
    }
}