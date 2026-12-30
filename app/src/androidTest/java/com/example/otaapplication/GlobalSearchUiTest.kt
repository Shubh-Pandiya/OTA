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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.data.AdviceDraft
import com.example.otaapplication.data.BillDetails
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.LocalOrders
import com.example.otaapplication.data.OrderHistoryStore
import com.example.otaapplication.data.OrderJson
import com.example.otaapplication.data.OrderRepository
import com.example.otaapplication.data.OtaDatabase
import com.example.otaapplication.data.PaymentMode
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.data.PhoneSearch
import com.example.otaapplication.data.SearchHit
import com.example.otaapplication.data.SearchKind
import com.example.otaapplication.ui.GlobalSearchScreen
import com.example.otaapplication.ui.theme.OTAApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class GlobalSearchUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun showsAllThreeGroupsAndReturnsTheSelectedRecordId() {
        val context = instrumentation.targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "search-test-").toFile()
        try {
            OtaDatabase(context, name = null).use { db ->
                val orderId = UUID.randomUUID().toString()
                val order = OrderFormData("19-12-2026", "26270021", "Kapoor Garments", "Demo Textile Mill",
                    listOf(OrderItem("1", "Cotton herringbone", "25", "112", "M")), transportTo = "Sample Roadways")
                val local = LocalOrders(OrderHistoryStore(directory), OrderRepository(db))
                local.history.upsert(OrderJson.historyEntry(order, orderId, "", null))
                local.reindex()
                assertEquals(orderId, local.index.order(orderId)?.id)

                val day = LocalDate.of(2026, 12, 20)
                val bill = local.index.saveBill(null, "RL/8812", BillDetails(billDate = day, amount = 2800.0,
                    lrNo = "LR-716", transport = "Sample Roadways", buyer = order.buyer, supplier = order.supplier), listOf(orderId))
                val advice = PaymentRepository(db).save(AdviceDraft(payDate = day, buyer = order.buyer,
                    supplier = order.supplier, mode = PaymentMode.ONLINE, reference = "UTR-017771",
                    balanceAmount = null, balanceSide = null, remarks = "",
                    lines = listOf(bill.id to LineAmounts(paid = 1725.50, claimNote = "Short length"))), "26270048")

                val search = PhoneSearch(db, local)
                val index = search.load()
                assertEquals(orderId, index.find("Roadways ₹2800").getValue(SearchKind.ORDER).single().id)
                assertEquals(bill.id, index.find("LR-716").getValue(SearchKind.BILL).single().id)
                assertEquals(advice.id, index.find("017771 1725.50").getValue(SearchKind.ADVICE).single().id)

                val selected = AtomicReference<SearchHit>()
                ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
                    activity.setContent {
                        OTAApplicationTheme {
                            Surface(Modifier.fillMaxSize().statusBarsPadding()) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("Search", Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.titleLarge)
                                    var query by remember { mutableStateOf("Kapoor") }
                                    GlobalSearchScreen(query, { query = it }, 0, search::load, { throw AssertionError(it) }, selected::set)
                                }
                            }
                        }
                    }
                }.use {
                    find("Orders")
                    find("Bills")
                    find("Payment advices")
                    val result = find("PA-26270048")
                    if (InstrumentationRegistry.getArguments().getString("searchScreenshot") == "true") {
                        context.openFileOutput("global-search.png", 0).use { output ->
                            val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                            check(shot.compress(Bitmap.CompressFormat.PNG, 100, output))
                        }
                    }
                    val clickable = generateSequence(result) { it.parent }.first { it.isClickable }
                    assertTrue(clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    instrumentation.waitForIdleSync()
                    assertEquals(advice.id, selected.get()?.id)
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun find(text: String): AccessibilityNodeInfo {
        fun nodes(root: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
            if (root != null) {
                yield(root)
                for (i in 0 until root.childCount) yieldAll(nodes(root.getChild(i)))
            }
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.uiAutomation.clearCache()
            nodes(instrumentation.uiAutomation.rootInActiveWindow)
                .firstOrNull { it.isVisibleToUser && it.text?.toString()?.contains(text) == true }?.let { return it }
            SystemClock.sleep(100)
        }
        error("Search did not show '$text'")
    }
}
