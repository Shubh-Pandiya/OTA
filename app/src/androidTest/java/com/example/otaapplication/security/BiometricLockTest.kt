package com.example.otaapplication.security

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.ui.theme.OTAApplicationTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BiometricLockTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefsName = "biometric_lock_test"
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @After fun clearPreferences() {
        context.deleteSharedPreferences(prefsName)
    }

    @Test fun biometricUnlockRequiresOptInAndDisablingThePinClearsIt() {
        AppLock(context, prefs).setPin("1357")
        val lock = AppLock(context, prefs)
        lock.unlockWithBiometric()
        assertTrue(lock.locked.value)

        lock.biometric = true
        repeat(AppLock.FREE_ATTEMPTS) { lock.check("0000") }
        lock.unlockWithBiometric()
        assertFalse(lock.locked.value)
        assertTrue("Biometric unlock must not reset the PIN attempt limit", lock.waitMs() > 0)
        assertTrue("Biometric unlock must not disable the PIN", lock.enabled)

        lock.disable()
        assertFalse(lock.biometric)
        assertFalse(lock.enabled)
    }

    @Test fun enrolledBiometricsCanRetryAfterBackgroundAndFallBackToPin() {
        assumeTrue(biometricStatus(context) == BiometricStatus.Ready)
        AppLock(context, prefs).apply {
            setPin("1357")
            biometric = true
        }
        val lock = AppLock(context, prefs)
        show {
            OTAApplicationTheme {
                LockWindow(onBack = {}) { LockScreen(lock, "test@example.com") { "Wrong password" } }
            }
        }.use { scenario ->
            find("Use PIN")
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            find("Use PIN")
            tap(find("Use PIN"))
            find("Unlock with biometrics")
            screenshot("lock")

            for (digit in "1357") tap(find(digit.toString()))
            assertUnlocked(lock)

            if (InstrumentationRegistry.getArguments().getString("verifyEmulatorFingerprint") == "true") {
                instrumentation.runOnMainSync {
                    lock.timeoutMs = 0
                    lock.onBackground()
                    lock.onForeground()
                }
                find("Use PIN")
                Log.i("OtaBiometricTest", "Waiting for enrolled emulator fingerprint")
                assertUnlocked(lock, timeoutMs = 20_000)
                assertTrue(lock.enabled)
            }
        }
    }

    @Test fun enrolledBiometricsAreShownInSecuritySettingsWithoutBeingEnabledByDefault() {
        assumeTrue(biometricStatus(context) == BiometricStatus.Ready)
        val lock = AppLock(context, prefs).apply { setPin("1357") }
        show {
            OTAApplicationTheme { Surface(Modifier.safeDrawingPadding()) { SecuritySection(lock) } }
        }.use {
            find("Unlock with biometrics")
            assertFalse(lock.biometric)
            screenshot("settings")
        }
    }

    private fun show(content: @Composable () -> Unit) =
        ActivityScenario.launch(ComponentActivity::class.java).onActivity { it.setContent(content = content) }

    private fun find(label: String): AccessibilityNodeInfo {
        val automation = instrumentation.uiAutomation
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                return node
            }
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            automation.clearCache()
            find(automation.rootInActiveWindow)?.let { return it }
            SystemClock.sleep(150)
        }
        error("Screen did not show '$label'")
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val bounds = Rect().also(node::getBoundsInScreen)
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
        ).use { it.readBytes() }
    }

    private fun assertUnlocked(lock: AppLock, timeoutMs: Long = 5_000) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (lock.locked.value && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        assertFalse(lock.locked.value)
    }

    private fun screenshot(state: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("biometricScreenshot") ?: return
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        context.openFileOutput("$prefix-$state.png", Context.MODE_PRIVATE).use {
            check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
