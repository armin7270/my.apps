package com.tipstopnetwork.app

import android.app.Application
import android.content.Context
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.core.AppFiles
import com.tipstopnetwork.app.logging.CrashReportStore
import com.tipstopnetwork.app.ui.theme.AppThemeStore
import com.tipstopnetwork.app.widget.UacHomeWidgetProvider

class UacApplication : Application() {
    override fun attachBaseContext(base: Context) {
        UpgradeReset.run(base)
        super.attachBaseContext(base)
    }

    override fun onCreate() {
        super.onCreate()
        AppFiles.selfHeal(this)
        CrashReportStore.install(this)
        AppThemeStore.get(this)
        EngineModeStore.get(this)
        UacHomeWidgetProvider.bind(this)
    }
}
