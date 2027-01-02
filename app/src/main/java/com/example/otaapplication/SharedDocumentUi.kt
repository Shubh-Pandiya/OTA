package com.example.otaapplication

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.otaapplication.data.DataSet
import com.example.otaapplication.data.OtaAccounts
import com.example.otaapplication.data.OrderSummary

@Composable
internal fun SharedDocumentHost(
    activity: MainActivity,
    document: SharedDocument,
    email: String,
    ready: Boolean,
    deps: PaymentDeps,
    onClose: () -> Unit
) {
    var result by remember(document, email) { mutableStateOf<SharedDocumentResult?>(null) }
    var order by remember(document, email) { mutableStateOf<OrderSummary?>(null) }
    var pages by remember(document, email) { mutableStateOf(emptyList<PaymentPage>()) }
    var version by remember(document, email) { mutableIntStateOf(0) }
    LaunchedEffect(document, email, ready) {
        if (!ready || result != null) return@LaunchedEffect
        val test = OtaAccounts.isTest(email)
        if (document.owner?.equals(email, ignoreCase = true) == false || DataSet.isTest(activity) != test) {
            result = SharedDocumentResult.Unavailable("This file was shared under a different OTA sign-in. Share it again to open it.")
            return@LaunchedEffect
        }
        document.owner = email
        val found = lookupSharedDocument(activity.applicationContext, document, deps, test)
        if (found is SharedDocumentResult.Orders) order = found.choices.singleOrNull()
        if (found is SharedDocumentResult.Payments && found.openDirectly) pages = listOf(found.choices.single().page)
        result = found
    }

    // Keep the existing screen and any open form composed behind the shared record.
    val selected = order
    if (selected != null) {
        SharedRecordWindow(onClose) {
            OrderHistoryScreen(
                activity = activity, orders = deps.orders, paymentDeps = deps,
                openOrder = selected, onOpenedOrderClosed = onClose, onOrderFocused = null
            )
        }
    } else if (pages.isNotEmpty()) {
        fun back() {
            if (pages.size == 1) onClose() else pages = pages.dropLast(1)
        }
        SharedRecordWindow(::back) {
            PaymentPages(pages, { if (it.isEmpty()) onClose() else pages = it }, deps, version, onChanged = { version++ })
        }
    } else if (ready || result != null) {
        when (val found = result) {
            null -> AlertDialog(
                onDismissRequest = onClose, title = { Text("Reading shared file") },
                text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
                confirmButton = { TextButton(onClick = onClose) { Text("Cancel") } }
            )
            is SharedDocumentResult.Unavailable -> AlertDialog(
                onDismissRequest = onClose, title = { Text("Shared file") },
                text = { Text(found.message) },
                confirmButton = { TextButton(onClick = onClose) { Text("Close") } }
            )
            is SharedDocumentResult.Orders -> SharedChoices("Choose an order", onClose) {
                found.choices.forEach { choice ->
                    SharedChoice("Order ${choice.offerNo}", "${choice.supplier} · ${choice.date}") { order = choice }
                }
            }
            is SharedDocumentResult.Payments -> {
                val scan = found.scan
                AlertDialog(
                    onDismissRequest = onClose,
                    title = { Text(if (found.choices.isEmpty()) "No matching bill" else "Choose a saved record") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            if (found.choices.isEmpty()) Text("Review the scanned details to add this bill.")
                            found.choices.forEach { choice ->
                                SharedChoice(choice.label, choice.detail) { pages = listOf(choice.page) }
                            }
                        }
                    },
                    confirmButton = {
                        if (scan != null) TextButton(onClick = { pages = listOf(PaymentPage.BillEdit(null, sharedScan = scan)) }) {
                            Text("Add as new bill")
                        }
                    },
                    dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
                )
            }
        }
    }
}

@Composable
private fun SharedRecordWindow(onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) { content() }
        }
    }
}

@Composable
private fun SharedChoices(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}

@Composable
private fun SharedChoice(title: String, detail: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { if (detail.isNotBlank()) Text(detail) },
        modifier = Modifier.clickable(onClick = onClick)
    )
}
