package app.example.pricetracker

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class PriceTrackerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CaptureFiles.sweep(this) // leftovers of an interrupted capture
        SyncBootstrap.start(this) // a no-op in the offline flavour
    }
}
