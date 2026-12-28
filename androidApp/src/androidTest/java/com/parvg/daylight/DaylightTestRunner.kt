package com.parvg.daylight

import android.app.Application
import androidx.test.runner.AndroidJUnitRunner
import daylight.store.openStore
import daylight.store.skipName

/** Answers the question about a name before any test starts, so that the app opens on its usual screen. */
class DaylightTestRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        openStore(app).skipName()
    }
}
