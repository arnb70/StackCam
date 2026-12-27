package com.arnab.stackcam

import android.app.Application
import com.arnab.stackcam.util.CrashLogger

class StackCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
    }
}
