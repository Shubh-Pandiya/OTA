package com.example.otaapplication

import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.data.BillDetails
import com.example.otaapplication.data.CatalogRepository
import com.example.otaapplication.data.HistoryIndexEntry
import com.example.otaapplication.data.OrderRepository
import com.example.otaapplication.data.OtaDatabase
import com.example.otaapplication.data.Party
import com.example.otaapplication.data.PartyBook
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.ui.theme.OTAApplicationTheme
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class PartyDetailTabsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val db = OtaDatabase(instrumentation.targetContext, name = null)
    private val orders = OrderRepository(db)
    private val catalog = CatalogRepository(db)
    private val payments = PaymentRepository(db)

    @After fun close() = db.close()

    private fun showParty(withBills: Boolean = true): ActivityScenario<ComponentActivity> {
        val party = catalog.save(Party(type = PartyType.BUYER, name = "Demo Textile Buyers", city = "Indore"))
        val suppliers = listOf("Demo Cotton Mills", "Sample Fabric Works")
        suppliers.forEach { catalog.save(Party(type = PartyType.SUPPLIER, name = it)) }
        val day = LocalDate.now().minusDays(12)
        orders.reconcile((1..14).map { i ->
            val id = "demo-$i"
            HistoryIndexEntry(id, id, "120261201%03d".format(i), "01-12-2026", party.name, suppliers[i % 2],
                "Cotton shirting", "/demo/$id.json", "Demo_$i.pdf", i)
        })
        if (withBills) {
            (1..12).forEach { i ->
                orders.attachBill(listOf("demo-$i"), "DEMO-$i", BillDetails(day.minusDays(i.toLong()), 6_000.0 + 500 * i))
            }
        }
        val deps = PaymentDeps(orders, payments, catalog) { error("Editing not used in this test") }
        return ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
            activity.setContent {
                OTAApplicationTheme {
                    var selected by remember { mutableStateOf<PartyBook.Tab?>(null) }
                    var orderOpen by remember { mutableStateOf(false) }
                    Surface(Modifier.statusBarsPadding()) {
                        if (orderOpen) {
                            Button(onClick = { orderOpen = false }) { Text("Return to party") }
                        } else {
                            PartyDetailScreen(party, deps, catalog, 0, onBack = {}, onEdit = {}, onOpenOrder = { orderOpen = true },
                                selectedTab = selected, onTabChange = { selected = it })
                        }
                    }
                }
            }
        }
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node != null) {
            yield(node)
            for (i in 0 until node.childCount) yieldAll(nodes(node.getChild(i)))
        }
    }

    private fun find(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var seen = emptyList<String>()
        while (SystemClock.uptimeMillis() < deadline) {
            val visible = nodes(instrumentation.uiAutomation.rootInActiveWindow).filter { it.isVisibleToUser }.toList()
            visible.firstOrNull { it.text?.toString() == text }?.let { return it }
            seen = visible.mapNotNull { it.text?.toString() }
            SystemClock.sleep(100)
        }
        error("Could not find '$text'. Visible text: $seen")
    }

    private fun input(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input $command")).use { it.readBytes() }
    }

    private fun tap(text: String) {
        val bounds = Rect().also { find(text).getBoundsInScreen(it) }
        input("tap ${bounds.centerX()} ${bounds.centerY()}")
    }

    @Test fun tabsSwitchByTapAndSwipeAndSurviveReturningFromAnOrder() {
        showParty().use {
            find("Bill DEMO-1")
            tap("Orders 14")
            val order = "Order ${OrderNumber.display("120261201014")}"
            find(order)
            InstrumentationRegistry.getArguments().getString("partyScreenshot")?.let { name ->
                val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                instrumentation.targetContext.openFileOutput("$name.png", 0).use {
                    check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            tap(order)
            tap("Return to party")
            find(order)
            tap("Bills 12")
            val bill = Rect().also { find("Bill DEMO-1").getBoundsInScreen(it) }
            val screen = Rect().also { instrumentation.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
            val y = bill.centerY()
            input("swipe ${screen.width() * 4 / 5} $y ${screen.width() / 5} $y 300")
            find("No payment advices with this party")
        }
    }

    @Test fun defaultsToOrdersWhenThereAreNoOpenBills() {
        showParty(withBills = false).use {
            find("Order ${OrderNumber.display("120261201014")}")
            tap("Bills 0")
            find("No bills with this party")
        }
    }
}
