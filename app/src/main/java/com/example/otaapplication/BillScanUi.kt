package com.example.otaapplication

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.example.otaapplication.ui.icons.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.otaapplication.cloud.CloudSync
import com.example.otaapplication.ui.actionFeedback
import com.example.otaapplication.ui.BillCamera
import com.example.otaapplication.ui.rememberCameraPermission
import com.example.otaapplication.data.Bill
import com.example.otaapplication.data.BillScanParser
import com.example.otaapplication.data.BillScanParser.Field
import com.example.otaapplication.data.CatalogRepository
import com.example.otaapplication.data.DiscountDraft
import com.example.otaapplication.data.GstSetting
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.ScanLearning
import com.example.otaapplication.data.ScanProfileStore
import com.example.otaapplication.data.SearchText
import com.example.otaapplication.ui.theme.BillPendingContainer
import com.example.otaapplication.ui.theme.OnBillPendingContainer
import com.example.otaapplication.ui.theme.OnScanCheckContainer
import com.example.otaapplication.ui.theme.ScanCheckContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** One bill photo as read: the text rows, what the parser made of them and the supplier it suggests. */
class BillScan(
    val rows: List<String>,
    val result: BillScanParser.Result,
    val supplierName: String?,
    /** The supplier was recognised from what this phone learned (not by its catalog name): worth a check. */
    val supplierFromLearning: Boolean,
    val learningAvailable: Boolean
)

/** What the user confirmed on the verify step; goes into the bill editor. */
class VerifiedScan(
    val billNo: String,
    val day: Long?,
    val supplier: String,
    val gstPercent: Double?,
    val amount: String,
    val items: List<OrderItem>,
    val discounts: List<DiscountDraft>
)

object BillScans {
    /** Reads the rows into a [BillScan], using the supplier's learned profile when one fits. Off the main thread. */
    fun interpret(context: Context, rows: List<String>, catalog: CatalogRepository?, today: LocalDate = LocalDate.now()): BillScan {
        val suppliers = catalog?.list(PartyType.SUPPLIER).orEmpty()
        var learningAvailable = true
        fun <T> readProfile(load: (ScanProfileStore) -> T): T? = try {
            load(ScanProfileStore.get(context))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BillScan", "Could not load scan learning (${e.javaClass.simpleName})")
            learningAvailable = false
            null
        }
        val candidates = BillScanParser.supplierCandidates(rows, suppliers.map { it.name })
        val byName = candidates.singleOrNull()
        val learnedId = if (candidates.isEmpty() && suppliers.isNotEmpty()) {
            readProfile { ScanLearning.supplier(rows, it.forSuppliers(suppliers.associate { it.id to it.name })) }
        } else null
        val supplier = byName?.let { n -> suppliers.singleOrNull { it.name == n } }
            ?: learnedId?.let { id -> suppliers.singleOrNull { it.id == id } }
        val profile = supplier?.let { entry -> readProfile { it.get(entry.id)?.profile } }?.takeUnless { it.isEmpty }
        return BillScan(rows, BillScanParser.parse(rows, today, profile), supplier?.name,
            supplierFromLearning = byName == null && supplier != null, learningAvailable = learningAvailable)
    }

    /**
     * After a scanned bill is saved: teaches the supplier's profile what was read wrong, from the
     * bill as saved. Shared with every device on the next sync. Off the main thread.
     */
    fun learn(context: Context, scan: BillScan, bill: Bill, supplierName: String, catalog: CatalogRepository?) {
        val key = SearchText.partyKey(supplierName)
        if (key.isBlank()) return
        val supplier = catalog?.list(PartyType.SUPPLIER)?.singleOrNull { SearchText.partyKey(it.name) == key } ?: return
        val confirmed = ScanLearning.Confirmed(bill.billNo, bill.billDate, bill.items, bill.gstPercent, bill.amount)
        ScanProfileStore.get(context).update(supplier.id) { ScanLearning.learn(it, supplier.id, scan.rows, scan.result, confirmed) }
        CloudSync.get(context).requestSync()
    }
}

/**
 * "Scan bill" for a new bill: a photo from the camera or gallery, read on the phone. The camera
 * photo is deleted as soon as it has been read; nothing of the picture is kept or uploaded.
 */
@Composable
fun ScanBillCard(catalog: CatalogRepository?, openCamera: Boolean = false, onScanned: (BillScan) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var cameraVisible by rememberSaveable { mutableStateOf(false) }

    fun read(uri: Uri?, photo: File?) {
        if (uri == null) { photo?.delete(); return }
        reading = true
        scope.launch {
            val outcome = try {
                BillScanner.read(context, uri)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { photo?.delete() }
            }
            val scan = (outcome as? BillScanner.Outcome.Read)?.let { read ->
                withContext(Dispatchers.IO) {
                    try {
                        BillScans.interpret(context, read.rows, catalog)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("BillScan", "Could not interpret scanned rows (${e.javaClass.simpleName})")
                        null
                    }
                }
            }
            reading = false
            when {
                outcome == BillScanner.Outcome.NoText -> Toast.makeText(context, "No text found. Try a sharper photo in good light.", Toast.LENGTH_LONG).show()
                outcome == BillScanner.Outcome.Failed -> Toast.makeText(context, "Could not scan that photo. Retake it or choose a different picture.", Toast.LENGTH_LONG).show()
                scan == null -> Toast.makeText(context, "Read the photo, but could not process the bill details. Enter them manually.", Toast.LENGTH_LONG).show()
                scan.result.isEmpty && scan.supplierName == null -> Toast.makeText(context, "Read text, but found no bill details. Try a clearer photo of the whole bill.", Toast.LENGTH_LONG).show()
                else -> { view.actionFeedback(); onScanned(scan) }
            }
        }
    }

    // Use the system picker so closing an embedded picker session cannot revoke the URI mid-read.
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { read(it, null) }
    val takePhoto = rememberCameraPermission { cameraVisible = true }
    if (cameraVisible) {
        BillCamera(onDismiss = { cameraVisible = false }) { file ->
            cameraVisible = false
            read(Uri.fromFile(file), file)
        }
    }
    // From the widget's "Scan bill": straight to the camera, once.
    var cameraOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openCamera) {
        if (openCamera && !cameraOpened) { cameraOpened = true; takePhoto() }
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DocumentScanner, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Scan the paper bill", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(
                        "Fills in what it can read; you check it before anything is filled. Read on this phone, the photo isn't kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
            }
            AnimatedContent(
                targetState = reading,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "scanReading"
            ) { busy ->
                if (busy) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Reading the bill…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = takePhoto,
                            enabled = !reading,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Camera")
                        }
                        OutlinedButton(
                            onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            enabled = !reading,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Gallery")
                        }
                    }
                }
            }
        }
    }
}

private enum class Mark { OK, MISSING, CHECK }

/**
 * The step between reading and filling the bill: every value as read, editable. Values that were
 * not read are amber and blank; values read from a weak clue are blue and must be confirmed (tap
 * "Looks right", or correct them) before the details go into the bill.
 */
@Composable
fun VerifyScanDialog(scan: BillScan, catalog: CatalogRepository?, onDismiss: () -> Unit, onUse: (VerifiedScan) -> Unit) {
    val r = scan.result
    var billNo by remember { mutableStateOf(r.billNo.orEmpty()) }
    var day by remember { mutableStateOf(r.date?.toEpochDay()) }
    var supplier by remember { mutableStateOf(scan.supplierName.orEmpty()) }
    var gst by remember { mutableStateOf(r.gstPercent?.let(PaymentMath::plain).orEmpty()) }
    var amount by remember { mutableStateOf(r.amount?.let(PaymentMath::plain).orEmpty()) }
    val items = remember { mutableStateListOf<OrderItem>().apply { addAll(r.items) } }

    val marks: Map<Field, Mark> = remember {
        fun mark(field: Field, read: Boolean) = field to when {
            !read -> Mark.MISSING
            field in r.unsure -> Mark.CHECK
            else -> Mark.OK
        }
        mapOf(
            mark(Field.BILL_NO, r.billNo != null),
            mark(Field.DATE, r.date != null),
            Field.SUPPLIER to when { scan.supplierName == null -> Mark.MISSING; scan.supplierFromLearning -> Mark.CHECK; else -> Mark.OK },
            mark(Field.GST, r.gstPercent != null),
            mark(Field.AMOUNT, r.amount != null),
            mark(Field.ITEMS, r.items.isNotEmpty())
        )
    }
    val confirmed = remember { mutableStateMapOf<Field, Boolean>() }
    val toCheck = marks.filter { it.value == Mark.CHECK && confirmed[it.key] != true }.keys
    val gstValid = gst.isBlank() || (PaymentMath.parse(gst)?.let { it in 0.0..100.0 } ?: false)
    val amountValid = amount.isBlank() || (PaymentMath.parse(amount) ?: -1.0) >= 0
    val itemsValid = items.all { amountValid(it.quantity) && amountValid(it.rate) }

    FormDialog(
        title = "Verify scanned details",
        icon = Icons.Default.DocumentScanner,
        onDismiss = onDismiss,
        confirmLabel = "Use",
        confirmEnabled = toCheck.isEmpty() && gstValid && amountValid && itemsValid,
        onConfirm = {
            onUse(
                VerifiedScan(
                    billNo = billNo.trim(), day = day, supplier = supplier.trim(),
                    gstPercent = PaymentMath.parse(gst), amount = amount.trim(),
                    items = items.filter { it.particulars.isNotBlank() || it.quantity.isNotBlank() || it.rate.isNotBlank() },
                    discounts = r.discounts
                )
            )
        }
    ) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            !scan.learningAvailable -> "Saved scan learning is unavailable. Check the details read from this photo."
                            r.learnedFrom == 1 -> "Learned from 1 bill of this supplier"
                            r.learnedFrom > 1 -> "Learned from ${r.learnedFrom} bills of this supplier"
                            else -> "Nothing learned for this supplier yet: your corrections teach the next scan"
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LegendChip("Not read", BillPendingContainer, OnBillPendingContainer)
                    LegendChip("Check this", ScanCheckContainer, OnScanCheckContainer)
                }
            }
        }

        FormSection(title = "Bill", icon = Icons.AutoMirrored.Filled.ReceiptLong) {
            ScanField(marks.getValue(Field.BILL_NO), confirmed[Field.BILL_NO] == true, { confirmed[Field.BILL_NO] = true }) {
                FormTextField(
                    value = billNo, onValueChange = { billNo = it; confirmed[Field.BILL_NO] = true },
                    label = "Bill / invoice number", icon = Icons.Default.Tag, singleLine = true
                )
            }
            ScanField(marks.getValue(Field.DATE), confirmed[Field.DATE] == true, { confirmed[Field.DATE] = true }) {
                DateField(label = "Bill date", day = day, onChange = { day = it; confirmed[Field.DATE] = true })
            }
            ScanField(marks.getValue(Field.SUPPLIER), confirmed[Field.SUPPLIER] == true, { confirmed[Field.SUPPLIER] = true }) {
                PartyField(
                    PartyType.SUPPLIER, supplier, { supplier = it; confirmed[Field.SUPPLIER] = true },
                    "Supplier", "Supplier name", catalog, nameOnly = true, imeAction = ImeAction.Next
                )
            }
            ScanField(marks.getValue(Field.GST), confirmed[Field.GST] == true, { confirmed[Field.GST] = true }) {
                FormTextField(
                    value = gst, onValueChange = { gst = it; confirmed[Field.GST] = true },
                    label = "GST %", icon = Icons.Default.Percent, singleLine = true, keyboardType = KeyboardType.Decimal,
                    isError = !gstValid,
                    supportingText = if (gst.isBlank()) "Blank keeps the agency's ${GstSetting.text(GstSetting.percent)}" else null
                )
            }
            ScanField(marks.getValue(Field.AMOUNT), confirmed[Field.AMOUNT] == true, { confirmed[Field.AMOUNT] = true }) {
                FormTextField(
                    value = amount, onValueChange = { amount = it; confirmed[Field.AMOUNT] = true },
                    label = "Bill amount (with GST)", icon = Icons.Default.CurrencyRupee, singleLine = true,
                    keyboardType = KeyboardType.Decimal, isError = !amountValid,
                    supportingText = if (amount.isBlank()) "Blank follows the items and GST" else null
                )
            }
        }

        FormSection(
            title = "Items",
            icon = Icons.Default.Inventory2,
            trailing = { if (items.isNotEmpty()) Text("${items.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        ) {
            ScanField(marks.getValue(Field.ITEMS), confirmed[Field.ITEMS] == true, { confirmed[Field.ITEMS] = true }) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (items.isEmpty()) {
                        Text("No item lines were read. Add them in the bill if you need them.", style = MaterialTheme.typography.bodySmall)
                    }
                    items.forEachIndexed { index, item ->
                        key(item.key) {
                            ScanItemRow(
                                index = index,
                                item = item,
                                onChange = { items[index] = it; confirmed[Field.ITEMS] = true },
                                onRemove = { items.removeAt(index); confirmed[Field.ITEMS] = true }
                            )
                        }
                    }
                }
            }
            if (r.discounts.isNotEmpty()) {
                Text(
                    "Discounts read: " + r.discounts.joinToString(", ") { d ->
                        listOfNotNull(d.kind.label, d.percent.takeIf { it.isNotBlank() }?.let { "$it%" }, d.amount.takeIf { it.isNotBlank() }?.let { "₹$it" }).joinToString(" ")
                    } + ". You can change them in the bill.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (toCheck.isNotEmpty()) {
            Text(
                "Confirm or correct the ${toCheck.size} blue ${if (toCheck.size == 1) "field" else "fields"} to continue.",
                style = MaterialTheme.typography.bodySmall,
                color = OnScanCheckContainer
            )
        }
    }
}

@Composable
private fun LegendChip(text: String, container: Color, content: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = content,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(container).padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

/** A field on the verify step, tinted by how it was read. */
@Composable
private fun ScanField(mark: Mark, confirmed: Boolean, onConfirm: () -> Unit, content: @Composable () -> Unit) {
    val target = when {
        mark == Mark.MISSING -> BillPendingContainer
        mark == Mark.CHECK && !confirmed -> ScanCheckContainer
        else -> Color.Transparent
    }
    val tint by animateColorAsState(target, tween(220), label = "scanFieldTint")
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(tint)
            .padding(if (mark == Mark.OK) 0.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        content()
        when {
            mark == Mark.MISSING -> Text("Not read: fill in, or leave blank", style = MaterialTheme.typography.labelSmall, color = OnBillPendingContainer)
            mark == Mark.CHECK -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (confirmed) "Checked" else "Read from a weak clue: check it",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (confirmed) MaterialTheme.colorScheme.onSurfaceVariant else OnScanCheckContainer,
                    modifier = Modifier.weight(1f)
                )
                if (!confirmed) {
                    FilledTonalButton(onClick = onConfirm, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 32.dp)) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Looks right", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScanItemRow(index: Int, item: OrderItem, onChange: (OrderItem) -> Unit, onRemove: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(22.dp))
            OutlinedTextField(
                value = item.particulars, onValueChange = { onChange(item.copy(particulars = it)) },
                label = { Text("Particulars") }, singleLine = true, shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onRemove) { Icon(Icons.Default.Close, contentDescription = "Remove line ${index + 1}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(16.dp))
            OutlinedTextField(
                value = item.quantity, onValueChange = { onChange(item.copy(quantity = it)) },
                label = { Text("Qty") }, singleLine = true, shape = MaterialTheme.shapes.small,
                isError = !amountValid(item.quantity),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
            UnitPicker(item.unit) { onChange(item.copy(unit = it)) }
            OutlinedTextField(
                value = item.rate, onValueChange = { onChange(item.copy(rate = it)) },
                label = { Text("Rate") }, singleLine = true, shape = MaterialTheme.shapes.small,
                isError = !amountValid(item.rate),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun UnitPicker(code: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(horizontal = 10.dp)) {
            Text(QtyUnit.ofCode(code)?.label ?: "Unit", style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            QtyUnit.entries.forEach { u -> DropdownMenuItem(text = { Text(u.label) }, onClick = { onPick(u.code); open = false }) }
        }
    }
}

/**
 * Settings block for bill scanning: how many suppliers' bills the scan has learned, and "Reset
 * learning", which clears it on every phone (the learning is shared through the cloud).
 */
@Composable
fun ScanLearningSection(cloud: CloudSync?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ScanProfileStore.get(context) }
    val changes by store.changes.collectAsState()
    var learned by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(changes) {
        learned = withContext(Dispatchers.IO) {
            store.all().filterNot { it.profile.isEmpty }.let { p -> p.size to p.sumOf { it.profile.bills } }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Scan learning", style = MaterialTheme.typography.bodyLarge)
                Text(
                    learned?.let { (suppliers, bills) ->
                        if (suppliers == 0) "Nothing learned yet"
                        else "Learned from $bills ${if (bills == 1) "bill" else "bills"} of $suppliers ${if (suppliers == 1) "supplier" else "suppliers"}"
                    } ?: "…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = { confirm = true }, enabled = (learned?.first ?: 0) > 0) { Text("Reset") }
        }
        Text(
            "Scanned bills teach the reader each supplier's layout from your corrections. The learning is shared with every staff phone; photos never leave the phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            icon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Reset scan learning?") },
            text = {
                Text("This clears what bill scanning has learned for every supplier, on every staff phone, not just this one. Bills already saved are not changed.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    scope.launch {
                        withContext(Dispatchers.IO) { cloud?.resetScanLearning() ?: store.resetAll() }
                        Toast.makeText(context, "Scan learning reset on every phone", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Reset for everyone", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}
