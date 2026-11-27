package app.example.pricetracker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class) // not PriceTrackerApp: the sync flavour would start WorkManager
class CaptureFilesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun capture(name: String, ageMillis: Long) = File(CaptureFiles.dir(context).apply { mkdirs() }, name).apply {
        writeBytes(byteArrayOf(1)); setLastModified(System.currentTimeMillis() - ageMillis)
    }

    @Test fun clearRemovesEveryCapture() {
        val a = capture("receipt.jpg", 0); val b = capture("capture.jpg", 0)
        CaptureFiles.clear(context)
        assertFalse(a.exists()); assertFalse(b.exists())
    }

    @Test fun sweepRemovesOnlyOldCaptures() {
        val old = capture("receipt.jpg", 60 * 60_000L); val fresh = capture("capture.jpg", 1_000L)
        CaptureFiles.sweep(context)
        assertFalse(old.exists()); assertTrue(fresh.exists())
    }
}
