package com.example.otaapplication.update

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdaterTest {
    @Test
    fun unsupportedUpdateStopsBeforePermissionOrSync() = runBlocking {
        val updater = AppUpdater.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val requiredSdk = Build.VERSION.SDK_INT + 1
        val release = PhoneRelease(
            PhoneVersion(99, 0, 0), "phone-v99.0.0", "", "",
            ApkAsset("update.apk", "", 0, null), checksumsUrl = null, minSdk = requiredSdk
        )

        try {
            updater.update(release) { error("An incompatible update must not start syncing") }
            assertEquals(UpdateState.UnsupportedAndroid(requiredSdk), updater.state.value)
        } finally {
            updater.dismiss()
        }
    }
}
