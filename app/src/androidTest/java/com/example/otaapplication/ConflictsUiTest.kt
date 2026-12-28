package com.example.otaapplication

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.test.core.app.ActivityScenario
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.cloud.EditConflict
import com.example.otaapplication.cloud.EditGuard
import com.example.otaapplication.cloud.EditRecords
import com.example.otaapplication.cloud.OrderTable
import com.example.otaapplication.cloud.RecordRow
import com.example.otaapplication.ui.theme.OTAApplicationTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The conflict screen: both versions, changed fields marked, and a choice that deletes asks first. */
@RunWith(AndroidJUnit4::class)
class ConflictsUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private val orderId = "11111111-1111-4111-8111-111111111111"
    private val adviceId = "22222222-2222-4222-8222-222222222222"
    private val now = System.currentTimeMillis()

    private fun conflicts(): List<EditConflict> {
        val base = OrderFormData(
            date = "27-10-2026", offerNo = "26270014", buyer = "Shree Ganesh Garments", supplier = "Bombay Dyeing",
            items = listOf(OrderItem("1", "Formal shirt pieces", "50", "181", "P"), OrderItem("2", "Cotton shirting 58\" white", "300", "188", "M")),
            deliveryReady = "26 days", transportTo = "Indore", cashPayment = "30 days"
        )
        fun json(d: OrderFormData) = EditRecords.toJson(OrderTable.ORDERS, orderId, d)
        val mine = base.copy(remarks = "Deliver by Friday", items = listOf(base.items[0].copy(rate = "135"), base.items[1]))
        val theirs = base.copy(remarks = "Hold until payment", transportTo = "VRL Logistics")
        val advice = JSONObject().put("id", adviceId).put("advice_no", "26270042").put("pay_date", "2026-11-08")
            .put("buyer", "New Style Shirts").put("supplier", "Siyaram Silk Mills").put("mode", "ONLINE").put("reference", "UTR 4410 2291")
            .put("balance", JSONObject.NULL).put("balance_side", JSONObject.NULL).put("remarks", "Paid in full")
        return listOf(
            EditConflict("orders", orderId,
                listOf(RecordRow("orders", orderId, json(mine), 41, null, now - 25 * 60_000, true)),
                listOf(RecordRow("orders", orderId, json(theirs), 44, "u", now - 9 * 60_000)), "Varun", now - 120_000),
            EditConflict("payment_advices", adviceId,
                listOf(RecordRow("payment_advices", adviceId, advice, 17, null, now - 40 * 60_000, true)),
                listOf(RecordRow("payment_advices", adviceId, null, 19, "u", now - 30 * 60_000)), "You, on another device", now - 60_000)
        )
    }

    private fun screenshot(state: String) {
        val name = InstrumentationRegistry.getArguments().getString("conflictScreenshot") ?: return
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        instrumentation.targetContext.openFileOutput("$name-$state.png", 0).use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node != null) {
            yield(node)
            for (i in 0 until node.childCount) yieldAll(nodes(node.getChild(i)))
        }
    }

    private fun visible(text: String): AccessibilityNodeInfo? {
        instrumentation.uiAutomation.clearCache()
        return nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { it.isVisibleToUser && it.text?.toString() == text }
    }

    private fun find(text: String, scroll: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            visible(text)?.let { return it }
            if (scroll) input("swipe 540 1700 540 900 400")
            SystemClock.sleep(300)
        }
        error("Could not find '$text'")
    }

    private fun input(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input $command")).use { it.readBytes() }
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val r = Rect().also { node.getBoundsInScreen(it) }
        input("tap ${r.centerX()} ${r.centerY()}")
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) =
        ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
            activity.setContent { OTAApplicationTheme { Surface(Modifier.statusBarsPadding()) { content() } } }
        }

    @Test fun showsBothVersionsAndAsksBeforeADelete() {
        val chosen = java.util.concurrent.CopyOnWriteArrayList<Pair<String, EditGuard.Choice>>()
        show { ConflictsPage(conflicts(), resolve = { c, choice -> chosen += c.id to choice; "Kept the other version." }, rowLabel = { _, _, _ -> null }, onBack = {}) }.use {
            find("Conflicts (2)")
            find("Hold until payment", scroll = true)
            find("Deliver by Friday")
            screenshot("list")
            find("Keep theirs + copy mine to a new order", scroll = true)
            SystemClock.sleep(500)
            screenshot("choices")

            tap(find("Keep theirs: delete it", scroll = true))
            find("Cancel")
            SystemClock.sleep(500)
            screenshot("confirm-delete")
            assertEquals("nothing happens before the delete is confirmed", emptyList<Any>(), chosen.toList())
            tap(find("Delete"))
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (chosen.isEmpty() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
            assertEquals(listOf(adviceId to EditGuard.Choice.KEEP_THEIRS), chosen.toList())
        }
    }

    @Test fun homeBanner() {
        show { Column(Modifier.padding(16.dp)) { ConflictsBanner(2, {}) } }.use {
            find("Conflicts (2)")
            screenshot("home-banner")
        }
    }
}
