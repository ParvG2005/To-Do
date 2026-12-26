package com.parvg.daylight

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A denied microphone: Android still asks after the first refusal, then only its settings can turn it on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class MicrophonePermissionTest {
    @Suppress("UNCHECKED_CAST")
    private fun deny(activity: MainActivity, canAskAgain: Boolean) {
        shadowOf(activity.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO, canAskAgain)
        val launcher = MainActivity::class.java.getDeclaredField("permission").apply { isAccessible = true }
            .get(activity) as ActivityResultLauncher<String>
        launcher.launch(Manifest.permission.RECORD_AUDIO)
        activity.onRequestPermissionsResult(shadowOf(activity).lastRequestedPermission.requestCode,
            arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(PackageManager.PERMISSION_DENIED))
    }

    @Test fun permanentDenialOffersSettings() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val model = activity.model
        deny(activity, canAskAgain = true)
        assertNotNull(model.error)
        assertNull(model.confirmation)
        model.error = null
        deny(activity, canAskAgain = false)
        assertNull(model.error)
        assertEquals("Open settings", model.confirmation?.positive)
        while (shadowOf(model.app).nextStartedActivity != null) Unit
        model.confirmation!!.action()
        val opened = shadowOf(model.app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals("package:" + activity.packageName, opened.dataString)
    }
}
