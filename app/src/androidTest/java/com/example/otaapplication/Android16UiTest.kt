package com.example.otaapplication

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.data.BillDetails
import com.example.otaapplication.data.OrderRepository
import com.example.otaapplication.data.OtaDatabase
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.ui.AdaptiveListDetail
import com.example.otaapplication.ui.BillCamera
import com.example.otaapplication.ui.rememberLocalPhotoPicker
import com.example.otaapplication.ui.theme.OTAApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class Android16UiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val screenshots get() = InstrumentationRegistry.getArguments().getString("android16Screenshots") == "true"

    @Test
    fun compactSelectionReplacesTheList() {
        ui.setContent {
            OTAApplicationTheme {
                var selected by remember { mutableStateOf<String?>(null) }
                Box(Modifier.requiredWidth(360.dp)) {
                    AdaptiveListDetail(selected, { it }, "Choose a record", "test") { item ->
                        if (item == null) Button(onClick = { selected = "Record detail" }) { Text("Open record") }
                        else Text(item)
                    }
                }
            }
        }
        ui.onNodeWithText("Open record").performClick()
        ui.onNodeWithText("Record detail").assertIsDisplayed()
        ui.onNodeWithText("Open record").assertDoesNotExist()
    }

    @Test
    fun wideBillSelectionKeepsTheListVisible() {
        assumeTrue(context.resources.configuration.screenWidthDp >= 680)
        OtaDatabase(context, name = null).use { db ->
            val orders = OrderRepository(db)
            orders.saveBill(null, "DEMO-116", BillDetails(billDate = LocalDate.now(), amount = 2800.0,
                buyer = "Demo buyer", supplier = "Demo supplier"), emptyList())
            val deps = PaymentDeps(orders, PaymentRepository(db), null) { error("Not saving an advice") }
            ui.setContent {
                OTAApplicationTheme {
                    PaymentAdviceScreen(deps, 0, PaymentTab.BILLS)
                }
            }
            waitForText("Bill DEMO-116")
            val billRow = ui.onNode(hasText("Bill DEMO-116") and hasClickAction())
            billRow.performClick()
            waitForText("New payment advice")
            screenshot("wide-bills")
            ui.onNodeWithText("New payment advice").assertIsDisplayed()
            billRow.assertIsDisplayed()
        }
    }

    @Test
    fun billCameraCapturesAFileInsideTheApp() {
        assumeTrue(context.packageManager.hasSystemFeature("android.hardware.camera"))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val photo = AtomicReference<File>()
        try {
            ui.setContent { OTAApplicationTheme { BillCamera(onDismiss = {}) { photo.set(it) } } }
            ui.waitUntil(20_000) {
                ui.onAllNodesWithText("Take photo").fetchSemanticsNodes().any {
                    androidx.compose.ui.semantics.SemanticsProperties.Disabled !in it.config
                }
            }
            screenshot("bill-camera")
            ui.onNodeWithText("Take photo").performClick()
            ui.waitUntil(20_000) { photo.get() != null }
            assertTrue(photo.get().length() > 0)
        } finally {
            photo.get()?.delete()
        }
    }

    @Test
    fun supportedDeviceOpensPhotoPickerInsideTheApp() {
        assumeTrue(SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 15)
        val sample = if (screenshots) seedDemoPhoto() else null
        try {
            ui.setContent {
                OTAApplicationTheme {
                    Box(Modifier.fillMaxSize()) {
                        val pick = rememberLocalPhotoPicker { }
                        Button(onClick = pick) { Text("Gallery") }
                    }
                }
            }
            ui.onNodeWithText("Gallery").performClick()
            waitForText("Choose a photo")
            ui.onNodeWithText("Use photo").assertIsDisplayed()
            if (screenshots) {
                Thread.sleep(1200)
                screenshot("embedded-photo-picker")
            }
            ui.onNodeWithText("Cancel").performClick()
            ui.onNodeWithText("Gallery").assertIsDisplayed()
        } finally {
            sample?.let { context.contentResolver.delete(it, null, null) }
        }
    }

    private fun waitForText(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun screenshot(name: String) {
        if (!screenshots) return
        context.openFileOutput("$name.png", 0).use { output ->
            check(checkNotNull(instrumentation.uiAutomation.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }

    private fun seedDemoPhoto(): Uri {
        val uri = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Demo invoice.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        }))
        val bitmap = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 34f; color = Color.BLACK }
            Canvas(bitmap).apply { drawColor(Color.WHITE); drawText("DEMO INVOICE", 36f, 85f, paint); drawText("DEMO-116", 36f, 145f, paint) }
            checkNotNull(context.contentResolver.openOutputStream(uri)).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            return uri
        } finally {
            bitmap.recycle()
        }
    }
}
