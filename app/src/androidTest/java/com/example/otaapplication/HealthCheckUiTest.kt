package com.example.otaapplication

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.cloud.CloudStatus
import com.example.otaapplication.cloud.HealthItem
import com.example.otaapplication.cloud.HealthKind
import com.example.otaapplication.cloud.HealthReport
import com.example.otaapplication.ui.theme.OTAApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class HealthCheckUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun find(text: String): AccessibilityNodeInfo {
        fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
            if (node != null) {
                yield(node)
                for (i in 0 until node.childCount) yieldAll(nodes(node.getChild(i)))
            }
        }
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            automation.clearCache()
            nodes(automation.rootInActiveWindow).firstOrNull { it.isVisibleToUser && it.text?.toString() == text }?.let { return it }
            SystemClock.sleep(100)
        }
        error("Could not find '$text'")
    }

    private fun tap(text: String) {
        val node = find(text)
        val clickable = generateSequence(node) { it.parent }.first { it.isClickable }
        assertTrue(clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test fun resultDetailsAndManualCheck() {
        val now = System.currentTimeMillis()
        val report = HealthReport(now - 120_000, checked = 27, cleanedUp = 5, items = listOf(
            HealthItem(HealthKind.DIFFERENT, "orders", "demo-order", "T26270012"),
            HealthItem(HealthKind.DOWNLOADED, "bills", "demo-bill", "DEMO-17")
        ))
        val requests = AtomicInteger()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    OTAApplicationTheme {
                        Surface(Modifier.fillMaxSize().statusBarsPadding()) {
                            Column(Modifier.padding(20.dp)) {
                                Text("Sync status")
                                HealthCheckLine(CloudStatus(configured = true, health = report), now) { requests.incrementAndGet() }
                            }
                        }
                    }
                }
            }
            find(report.summary())
            tap("Show details")
            find("Versions differ: orders · T26270012")
            tap("Check now")
            instrumentation.waitForIdleSync()
            assertEquals(1, requests.get())
            if (InstrumentationRegistry.getArguments().getString("healthScreenshot") == "true") {
                instrumentation.targetContext.openFileOutput("sync-health.png", 0).use {
                    check(instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
    }
}
