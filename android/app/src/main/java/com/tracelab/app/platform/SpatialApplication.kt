package com.tracelab.app.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.tracelab.app.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}
