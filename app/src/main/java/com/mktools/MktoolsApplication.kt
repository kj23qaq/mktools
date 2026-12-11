package com.mktools

import android.app.Application
import org.mozilla.geckoview.GeckoRuntime

class MktoolsApplication : Application() {
    val geckoRuntime: GeckoRuntime by lazy {
        GeckoRuntime.getDefault(applicationContext)
    }
}
