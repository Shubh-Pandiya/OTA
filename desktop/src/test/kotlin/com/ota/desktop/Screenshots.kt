package com.ota.desktop

import com.example.otaapplication.data.DuplicateCheck
import com.ota.desktop.accounts.AccountsExport
import com.ota.desktop.accounts.ExportRequest
import com.ota.desktop.accounts.ExportSheet
import com.ota.desktop.accounts.ReportFilter
import com.ota.desktop.ui.AccountsExportDialog
import com.ota.desktop.ui.ExportPreset
import com.ota.desktop.accounts.PartyKind
import com.ota.desktop.accounts.ReportKind
import com.ota.desktop.ui.AccTab
import com.ota.desktop.ui.ConflictsDialog
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import com.ota.desktop.ui.LockScreen
import java.time.LocalDate
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.example.otaapplication.cloud.CloudUsage
import com.example.otaapplication.cloud.HealthItem
import com.example.otaapplication.cloud.HealthKind
import com.example.otaapplication.cloud.HealthReport
import com.example.otaapplication.weather.Place
import com.example.otaapplication.weather.WeatherNow
import com.ota.desktop.data.BillFilter
import com.ota.desktop.data.AdviceFilter
import com.ota.desktop.db.Kv
import com.ota.desktop.ui.AppShell
import com.ota.desktop.ui.ClearTestDataDialog
import com.ota.desktop.ui.ConfirmDeleteDialog
import com.ota.desktop.ui.EVERYWHERE
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.data.PartyType
import com.ota.desktop.accounts.VType
import com.ota.desktop.ui.LocalApp
import com.ota.desktop.ui.Navigator
import com.ota.desktop.ui.OtaTheme
import com.ota.desktop.ui.Section
import com.ota.desktop.ui.SignInScreen
import com.ota.desktop.ui.Target
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.system.exitProcess

/**
 * Renders the real screens over the demo data set to PNGs (README / release screenshots).
 * Run with `./gradlew screenshots`; files go to build/screenshots.
 */
import com.ota.desktop.ui.UpdateDialog
import com.ota.desktop.ui.UpdatingScreen
import com.ota.desktop.update.AppVersion
import com.ota.desktop.update.Installer
import com.ota.desktop.update.Release
import com.ota.desktop.update.UpdateState
import com.ota.desktop.update.UpdateStep

fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "build/screenshots").apply { mkdirs() }
    val db = TestDb.fresh()
    val demo = DemoData(db).seed()
    val books = demo.seedAccounts()
    Kv(db).apply {
        this["staff.code"] = "1"
        this["staff.name"] = "Shubham"
        this["staff.admin"] = "true"
        this["auth.session"] = session("shubham@ota.com")
        this["sync.last"] = System.currentTimeMillis().minus(4 * 60_000).toString()
        this["maintenance.last"] = System.currentTimeMillis().minus(3 * 3_600_000).toString()
        this["maintenance.summary"] = "Archived 38 rows, purged 21 settled orders and 9 advices"
        this["health.report"] = HealthReport(System.currentTimeMillis() - 120_000, checked = 729, cleanedUp = 38, items = listOf(
            HealthItem(HealthKind.DIFFERENT, "orders", "demo-order", "26270012"),
            HealthItem(HealthKind.DOWNLOADED, "bills", "demo-bill", "DEMO-17")
        )).toJson()
        this["cloud.usage"] = CloudUsage(61L * 1_048_576, 500, 80, 12.2).toJson()
        // A fixed city with a fresh forecast, so Home renders the weather without the network.
        val surat = Place("Surat, Gujarat", 21.17, 72.83)
        this["weather.city"] = surat.toJson().toString()
        this["weather.now"] = WeatherNow(surat.name, 31.4, 1, true, 34.0, 22.0, surat.latitude, surat.longitude, System.currentTimeMillis() - 12 * 60_000).toJson().toString()
    }
    // This laptop's backup and lock settings for the shots (never the real data folder's).
    val shotHome = File(out.absoluteFile.parentFile, "screenshot-home").apply { deleteRecursively(); mkdirs() }
    val backupDir = File(shotHome, "Google Drive/My Drive/OTA Backups").apply { mkdirs() }
    com.ota.desktop.backup.LocalSettings.at(shotHome).update(
        "backup.folder" to backupDir.absolutePath,
        "backup.password" to "K7QM-3XPA-W9RT-HB4E-2NVD",
        "backup.last.at" to System.currentTimeMillis().minus(2 * 3_600_000).toString(),
        "backup.last.file" to File(backupDir, "OTA-Business-backup_2025-07-14_101502_OFFICE-PC_daily.zip").absolutePath
    )
    val app = AppContext(TestDb.server, db, shotHome)
    app.lock.setPin("2580")

    val bill = demo.payments.bills(BillFilter()).first { it.buyer != null }.bill
    val advice = demo.payments.search(AdviceFilter()).first()
    val order = demo.orders.list().first { it.billNos.isNotEmpty() }
    val handBill = demo.orders.billByNumber("RL/8812")!!
    val splitBill = demo.orders.billByNumber("RL/8815")!!
    val twoBillAdvice = demo.payments.search(AdviceFilter()).first { a -> demo.payments.advice(a.id)!!.lines.size >= 2 }
    val claimAdvice = demo.payments.search(AdviceFilter()).first { a -> demo.payments.advice(a.id)!!.lines.any { it.amounts.claim != null } }
    // One order saved while offline, waiting for its number.
    val pending = demo.orders.create(demo.orders.list().first().data.copy(remarks = "Saved offline"), "")

    // OTA_SHOT_DENSITY=2 renders like a Retina Mac; OTA_SHOTS=02-insights,… renders only those.
    val density = System.getenv("OTA_SHOT_DENSITY")?.toFloatOrNull() ?: 1.25f
    val only = System.getenv("OTA_SHOTS")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
    fun shot(name: String, nav: Navigator? = null, height: Int = 1000, ctx: AppContext = app, width: Int = 1600,
        initialSearch: String = "", content: (@Composable () -> Unit)? = null) {
        if (only.isNotEmpty() && name !in only) return
        val scale = density / 1.25f
        val scene = ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(density)) {
            OtaTheme {
                CompositionLocalProvider(LocalApp provides ctx) {
                    if (content != null) content() else AppShell(ctx, nav!!, initialSearch)
                }
            }
        }
        // Screens load on IO and animate in: keep rendering until things settle.
        var t = 0L
        repeat(40) { scene.render(t); Thread.sleep(60); t += 100_000_000L }
        val png = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
        File(out, "$name.png").writeBytes(png)
        scene.close()
        println("wrote $name.png")
    }

    fun at(section: Section, target: Target? = null) = Navigator().apply { go(section, target) }

    shot("01-sign-in") { SignInScreen(app) }
    // A 1366x768 laptop at 125% scaling, maximized under the Windows taskbar: about 1093x560 for the window's content.
    shot("50-small-window-home", at(Section.HOME), width = 1093, height = 560)
    shot("50b-small-window-sign-in", width = 1093, height = 560) { SignInScreen(app) }
    shot("50c-small-window-bills", at(Section.BILLS, Target.Bill(bill.id)), width = 1093, height = 560)
    shot("50d-small-window-advice-editor", at(Section.ADVICES, Target.NewAdvice(bill.id)), width = 1093, height = 560)
    shot("50e-small-window-accounts", at(Section.ACCOUNTS, Target.Accounts(AccTab.VOUCHERS)), width = 1093, height = 560)
    shot("50f-small-window-sync", at(Section.SYNC), width = 1093, height = 560)
    shot("50g-small-window-insights", at(Section.DASHBOARD), width = 1093, height = 560)
    shot("50h-small-window-order-editor", at(Section.ORDERS, Target.NewOrder), width = 1093, height = 560)
    shot("50i-small-window-ledgers", at(Section.ACCOUNTS, Target.Accounts(AccTab.LEDGERS)), width = 1093, height = 560)
    shot("50j-small-window-reports", at(Section.ACCOUNTS, Target.Accounts(AccTab.REPORTS, report = ReportKind.entries.first())), width = 1093, height = 560)
    shot("50k-small-window-catalog", at(Section.CATALOG), width = 1093, height = 560)
    shot("50l-small-window-bill-editor", width = 1093, height = 560) { com.ota.desktop.ui.AppShell(app, at(Section.BILLS)); com.ota.desktop.ui.BillEditorDialog(null, {}) {} }
    shot("00-home", at(Section.HOME))
    shot("02-insights", at(Section.DASHBOARD))
    shot("02b-insights-full", at(Section.DASHBOARD), height = 3000)
    shot("03-orders", at(Section.ORDERS, Target.Order(order.id)))
    shot("04-order-editor", at(Section.ORDERS, Target.NewOrder))
    shot("04b-order-pending-number", at(Section.ORDERS, Target.Order(pending.id)))
    shot("05-bills", at(Section.BILLS, Target.Bill(bill.id)))
    shot("05b-bill-entered-by-hand", at(Section.BILLS, Target.Bill(handBill.id)))
    shot("05c-add-bill", at(Section.BILLS, Target.NewBill))
    shot("05d-bill-in-two-advices", at(Section.BILLS, Target.Bill(splitBill.id)), height = 1250)
    // Discounts taken off the items before GST: a cash discount and an "other" one with its remark.
    val discounted = demo.orders.saveBill(null, "RL/8830", com.example.otaapplication.data.BillDetails(
        billDate = handBill.billDate, amount = 10_185.0, lrNo = "LR 5512", transport = "VRL Logistics", gstPercent = 5.0,
        items = listOf(com.example.otaapplication.OrderItem("1", "Terry-rayon suiting\nDesign 4521", "100", "100", "M")),
        buyer = handBill.buyer.orEmpty(), supplier = handBill.supplier.orEmpty(),
        discounts = listOf(
            com.example.otaapplication.data.BillDiscount(com.example.otaapplication.data.DiscountKind.CASH, 2.0, 200.0, ""),
            com.example.otaapplication.data.BillDiscount(com.example.otaapplication.data.DiscountKind.OTHER, null, 100.0, "Short length in 2 thans")
        )
    ), emptyList())
    shot("05e-bill-discounts", at(Section.BILLS, Target.Bill(discounted.id)), height = 1150)
    shot("05f-bill-discounts-entry", height = 1600) { com.ota.desktop.ui.BillEditorDialog(demo.orders.bill(discounted.id), {}, 1300.dp) {} }
    demo.orders.setBillRemark(discounted.id, "Supplier promised credit note for the short length.\nFollow up before next order.")
    shot("05g-bill-remark", at(Section.BILLS, Target.Bill(discounted.id)), height = 1300)
    shot("05h-bill-remark-entry", height = 1750) { com.ota.desktop.ui.BillEditorDialog(demo.orders.bill(discounted.id), {}, 1450.dp) {} }
    // An order's "Attach bill" opens the same full editor, with the order linked and its parties filled.
    val unbilled = demo.orders.list().first { it.billNos.isEmpty() }
    shot("05i-attach-bill-from-order", height = 1300) { com.ota.desktop.ui.BillEditorDialog(null, {}, 1000.dp, attachTo = unbilled) {} }
    // Same bill number and date from another supplier: a separate bill.
    val twin = demo.orders.saveBill(null, handBill.billNo, com.example.otaapplication.data.BillDetails(
        billDate = handBill.billDate, amount = 5_250.0, gstPercent = 5.0,
        items = listOf(com.example.otaapplication.OrderItem("1", "Linen shirting", "50", "100", "M")),
        buyer = handBill.buyer.orEmpty(), supplier = "Laxmi Fabrics\nSurat"
    ), emptyList())
    shot("05j-same-number-two-suppliers", at(Section.BILLS, Target.Bill(twin.id)))
    shot("06-payment-advices", at(Section.ADVICES, Target.Advice(advice.id)))
    shot("06b-advice-with-claim", at(Section.ADVICES, Target.Advice(claimAdvice.id)))
    shot("06c-advice-with-two-bills", at(Section.ADVICES, Target.Advice(twoBillAdvice.id)))
    shot("07-advice-editor", at(Section.ADVICES, Target.NewAdvice(bill.id)))
    // A new bill or advice that looks like one already saved: a warning, never a block.
    run {
        val savedBills = demo.payments.bills(BillFilter()).map { DuplicateCheck.SavedBill(it.bill.id, it.bill.billNo, it.supplier, it.bill.billDate, it.bill.amount) }
        val handItem = demo.payments.bills(BillFilter()).first { it.bill.id == handBill.id }
        val billMatches = DuplicateCheck.bills("RL/8899", handItem.supplier, handBill.billDate, handBill.amount, savedBills)
        shot("05k-duplicate-bill-warning") {
            AppShell(app, at(Section.BILLS, Target.Bill(handBill.id)))
            com.ota.desktop.ui.DuplicateWarningDialog("bill", billMatches, {}, {}, {})
        }
        val savedAdvices = demo.payments.search(AdviceFilter()).map { DuplicateCheck.SavedAdvice(it.id, it.adviceNo, it.payDate, it.buyer, it.supplier, it.mode, it.reference, it.paid) }
        val adviceMatches = DuplicateCheck.advices(advice.payDate!!, advice.buyer, advice.supplier, advice.mode, advice.reference, advice.paid, savedAdvices)
        shot("06d-duplicate-advice-warning") {
            AppShell(app, at(Section.ADVICES, Target.Advice(advice.id)))
            com.ota.desktop.ui.DuplicateWarningDialog("advice", adviceMatches, {}, {}, {})
        }
    }
    shot("08-buyers-suppliers", at(Section.CATALOG))
    val raymondParty = app.catalog.list(com.example.otaapplication.data.PartyType.SUPPLIER, "Raymond").first()
    val kapoor = app.catalog.list(com.example.otaapplication.data.PartyType.BUYER, "Kapoor").first()
    shot("08b-supplier-detail", at(Section.CATALOG).apply { viewParty(raymondParty) }, height = 1250)
    shot("08c-buyer-detail", at(Section.CATALOG).apply { viewParty(kapoor) }, height = 1250)
    // Particulars over several lines (design / colour numbers), in the editor, the detail and the PDF.
    val multi = demo.orders.list().first { it.billNos.isEmpty() }.let { row ->
        val items = row.data.items.mapIndexed { i, item ->
            if (i == 0) item.copy(particulars = "Terry-rayon suiting\nDesign 4521 - colours 3, 7, 12\nDesign 4528 - colour 5") else item
        } + com.example.otaapplication.OrderItem("${row.data.items.size + 1}", "Cotton shirting\nD.No 88 / shade 14", "120", "185", "M")
        val data = row.data.copy(items = items, remarks = "Particulars over several lines")
        demo.orders.update(row.id, data)
        demo.orders.list().first { it.id == row.id }
    }
    shot("04c-order-multiline-detail", at(Section.ORDERS, Target.Order(multi.id)))
    shot("04d-order-multiline-entry", height = 1100) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(24.dp)) { com.ota.desktop.ui.OrderEditor(multi) {} }
    }
    if (only.isEmpty() || "04e-order-multiline-pdf" in only) {
        val pdf = com.ota.desktop.pdf.OrderPdf.write(multi.data, File(out, "04e-order-multiline.pdf"))
        org.apache.pdfbox.Loader.loadPDF(pdf).use { doc ->
            javax.imageio.ImageIO.write(org.apache.pdfbox.rendering.PDFRenderer(doc).renderImageWithDPI(0, 110f), "png", File(out, "04e-order-multiline-pdf.png"))
        }
        println("wrote 04e-order-multiline-pdf.png")
    }
    shot("09-sync-cloud", at(Section.SYNC))
    shot("10-export", at(Section.EXPORT))

    // Edit conflicts: an order changed here and on a phone, and an advice edited here but deleted on the phone.
    run {
        val now = System.currentTimeMillis()
        val ordersTable = com.example.otaapplication.cloud.OrderTable.ORDERS
        fun orderJson(d: com.example.otaapplication.OrderFormData) = com.example.otaapplication.cloud.EditRecords.toJson(ordersTable, order.id, d)
        val first = order.data.items.first()
        val mine = order.data.copy(remarks = "Deliver by Friday", items = listOf(first.copy(rate = "135")) + order.data.items.drop(1))
        val theirs = order.data.copy(remarks = "Hold until payment", transportTo = "VRL Logistics")
        app.engine.records.saveConflict(com.example.otaapplication.cloud.EditConflict(
            "orders", order.id,
            mine = listOf(com.example.otaapplication.cloud.RecordRow("orders", order.id, orderJson(mine), 41, null, now - 25 * 60_000, true)),
            theirs = listOf(com.example.otaapplication.cloud.RecordRow("orders", order.id, orderJson(theirs), 44, "u", now - 9 * 60_000)),
            theirsBy = "Varun", detectedAt = now - 2 * 60_000
        ))
        val a = demo.payments.advice(advice.id)!!
        val adviceJson = org.json.JSONObject().put("id", a.id).put("advice_no", a.adviceNo).put("pay_date", a.payDate.toString())
            .put("buyer", a.buyer).put("supplier", a.supplier).put("mode", a.mode.name).put("reference", "UTR 4410 2291")
            .put("balance", org.json.JSONObject.NULL).put("balance_side", org.json.JSONObject.NULL).put("remarks", "Paid in full")
        app.engine.records.saveConflict(com.example.otaapplication.cloud.EditConflict(
            "payment_advices", a.id,
            mine = listOf(com.example.otaapplication.cloud.RecordRow("payment_advices", a.id, adviceJson, 17, null, now - 40 * 60_000, true)),
            theirs = listOf(com.example.otaapplication.cloud.RecordRow("payment_advices", a.id, null, 19, "u", now - 30 * 60_000)),
            theirsBy = "You, on another device", detectedAt = now - 60_000
        ))
        app.engine.refreshPending()
        shot("45-conflicts-home", at(Section.HOME))
        shot("46-conflicts-dialog", height = 1200) { AppShell(app, at(Section.HOME)); ConflictsDialog {} }
        shot("47-conflicts-sync", at(Section.SYNC))
        shot("48-conflicts-choices", height = 2100) {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background).padding(28.dp)) {
                com.example.otaapplication.ui.ConflictList(app.engine.conflicts(), "this laptop", { _, _ -> "" })
            }
        }
        app.db.tx { c -> c.createStatement().use { it.execute("delete from sync_conflicts") } }
        app.engine.refreshPending()
    }

    fun acc(tab: AccTab, accountId: String? = null, report: ReportKind? = null, voucherId: String? = null) =
        at(Section.ACCOUNTS, Target.Accounts(tab, accountId, report, voucherId))
    val vouchers = books.vouchers()
    val payment = vouchers.first { it.type == VType.PAYMENT && it.narration.startsWith("Electricity") }
    val commission = vouchers.first { it.type == VType.COMMISSION }
    val raymond = books.partyAccount(PartyKind.SUPPLIER, "Raymond Ltd")!!
    shot("20-accounts-vouchers", acc(AccTab.VOUCHERS))
    shot("20b-accounts-payment-voucher", acc(AccTab.VOUCHERS, voucherId = payment.id))
    shot("20d-accounts-commission-voucher", acc(AccTab.VOUCHERS, voucherId = commission.id))
    shot("21-accounts-supplier-ledger", acc(AccTab.LEDGERS, raymond.id))
    shot("21b-accounts-bank-ledger", acc(AccTab.LEDGERS, books.accountBySystemKey("bank")!!.id))
    shot("21c-accounts-ledger-picker", acc(AccTab.LEDGERS))
    // GST % on the demo bills typed without items (mostly 5%, some 12%, a few unrecorded) for the GST summary.
    app.db.tx { c ->
        c.createStatement().use {
            it.execute("update bills set gst_percent = case when right(bill_no, 1) in ('0', '5') then 12 when right(bill_no, 1) = '7' then null else 5 end where jsonb_array_length(items) = 0")
        }
    }
    shot("22z-report-gst-summary-expanded", height = 1500) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background).padding(28.dp)) {
            com.ota.desktop.ui.GstSummaryPanel({}, {}, com.ota.desktop.accounts.GstPeriod.of(com.ota.desktop.accounts.GstPeriod.Kind.MONTH, LocalDate.of(2026, 10, 1)), setOf(0, 2))
        }
    }
    ReportKind.entries.forEachIndexed { i, k ->
        shot("22${'a' + i}-report-${k.name.lowercase().replace('_', '-')}", acc(AccTab.REPORTS, report = k), height = 1150)
    }
    shot("23-accounts-parties-commission", acc(AccTab.PARTIES))
    shot("24-accounts-chart", acc(AccTab.CHART))
    shot("25-accounts-audit", acc(AccTab.AUDIT))
    shot("26-accounts-export-dialog", height = 2150) {
        AppShell(app, acc(AccTab.REPORTS, report = ReportKind.COMMISSION))
        AccountsExportDialog(ExportPreset(setOf(ExportSheet.LEDGERS, ExportSheet.TRADE_STATEMENTS, ExportSheet.COMMISSION, ExportSheet.TRADE_OUTSTANDING), setOf(raymond.id))) {}
    }
    shot("45-confirm-delete-voucher") {
        AppShell(app, acc(AccTab.VOUCHERS, voucherId = payment.id))
        ConfirmDeleteDialog("voucher ${payment.no}", "The voucher and all its lines are deleted completely and stop counting in every ledger and report. " +
            "The audit log keeps only one line: who deleted ${payment.no} and when.", {}) {}
    }
    app.accounts.deleteVoucher(payment.id)
    shot("46-audit-after-voucher-delete", acc(AccTab.AUDIT))
    File(out, "exports").mkdirs()
    val reports = ReportKind.entries.map { k -> if (k.asOf) app.accountReports.report(k, null, LocalDate.now()) else app.accountReports.report(k, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31)) }
    AccountsExport.xlsx(File(out, "exports/OTA accounts.xlsx"), reports)
    app.accountReports.gstSummary(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)).let {
        AccountsExport.pdf(File(out, "exports/GST summary October 2026.pdf"), listOf(it.table(), it.billsTable()))
    }
    reports.forEach { AccountsExport.pdf(File(out, "exports/${it.title.replace(Regex("[^A-Za-z0-9 &]"), "").trim()}.pdf"), it) }
    AccountsExport.pdf(File(out, "exports/Ledger Raymond Ltd.pdf"), app.accountReports.ledger(raymond.id, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31)))
    app.accountsExporter.export(
        ExportRequest(ExportSheet.entries.toSet(), LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31), ReportFilter(subtotals = true)),
        File(out, "exports/OTA accounts export (all sheets).xlsx")
    )

    val notes = """
        ## What's new
        - **Automatic updates**: the app tells you when a new version is out and installs it for you.
        - A backup of all your data is taken before every update (Sync & cloud → Updates).
        - Unsynced work is uploaded first, or kept safely on this laptop when you are offline.

        Coming from 1.2.1? Install this version once by hand; later versions update themselves.
    """.trimIndent()
    val release = Release(AppVersion.parse("1.3.0")!!, "desktop-v1.3.0", notes, "https://github.com/Shubh-Pandiya/OTA/releases/tag/desktop-v1.3.0",
        Installer("OTA-Business-1.3.0.msi", "https://example.invalid/OTA-Business-1.3.0.msi", 96_416_484, "0".repeat(64)), null)
    app.updates.preview(UpdateState.Available(release, canInstall = true))
    shot("11-update-available") { AppShell(app, at(Section.HOME)); UpdateDialog(app) {} }
    app.updates.preview(UpdateState.Working(release, UpdateStep.BACKING_UP))
    shot("11d-whats-new") {
        AppShell(app, at(Section.HOME))
        com.ota.desktop.ui.WhatsNewDialog(com.ota.desktop.update.WhatsNewNotes.bundled().take(1)) {}
    }
    shot("11b-updating") { UpdatingScreen(app.updates.state.value) {} }
    app.updates.preview(UpdateState.Idle)
    shot("11c-sync-updates-panel", at(Section.SYNC), height = 1350)
    shot("12-sync-backups-security", at(Section.SYNC), height = 1750)
    shot("13-lock-screen", height = 900) { LockScreen(app.lock, "shubham@ota.com") {} }
    val paused = com.ota.desktop.security.PinLock(com.ota.desktop.backup.LocalSettings.at(File(shotHome, "paused")).apply {
        update("lock.pin" to com.ota.desktop.security.PinHash.hash("2580"), "lock.wait.until" to (System.currentTimeMillis() + 4 * 60_000 + 30_000).toString())
    })
    shot("13b-lock-screen-paused", height = 900) { LockScreen(paused, "shubham@ota.com") {} }

    if (only.isEmpty() || "00b-global-search" in only) {
        val searchBuyer = "Kapoor Garment Studio"
        val searchSupplier = "Demo Textile Mill"
        val searchDay = LocalDate.of(2026, 12, 19)
        val searchItems = listOf(com.example.otaapplication.OrderItem("1", "Cotton herringbone", "25", "112", "M"))
        val searchOrder = demo.orders.create(com.example.otaapplication.OrderFormData(
            "19-12-2026", buyer = searchBuyer, supplier = searchSupplier, items = searchItems,
            transportTo = "Sample Roadways"
        ), "26279921")
        val searchBill = demo.orders.saveBill(null, "RL/8912", com.example.otaapplication.data.BillDetails(
            billDate = searchDay, amount = 2800.0, lrNo = "LR-716", transport = "Sample Roadways",
            buyer = searchBuyer, supplier = searchSupplier, items = searchItems
        ), listOf(searchOrder.id))
        demo.payments.save(com.example.otaapplication.data.AdviceDraft(
            payDate = searchDay, buyer = searchBuyer, supplier = searchSupplier,
            mode = com.example.otaapplication.data.PaymentMode.ONLINE, reference = "UTR-017771",
            balanceAmount = null, balanceSide = null, remarks = "",
            lines = listOf(searchBill.id to com.example.otaapplication.data.LineAmounts(paid = 1725.50))
        ), "26279948")
        shot("00b-global-search", at(Section.SEARCH), initialSearch = "Kapoor Studio")
    }

    // A staff laptop (not an admin): no Accounts, no clean-up or retention controls.
    Kv(db)["auth.session"] = session("staff@ota.com")
    val staffApp = AppContext(TestDb.server, db, shotHome)
    shot("30-non-admin-home", at(Section.HOME), ctx = staffApp)
    shot("31-non-admin-sync", at(Section.SYNC), ctx = staffApp, height = 1350)

    // The test account's laptop: test data only, with the clear button.
    val testDb = TestDb.fresh()
    DemoData(testDb).seed()
    Kv(testDb).apply {
        this["staff.code"] = "9"
        this["staff.name"] = "Test user"
        this["data.mode"] = "test"
        this["auth.session"] = session("testuser1@ota.com")
        this["sync.last"] = System.currentTimeMillis().minus(2 * 60_000).toString()
        this["cloud.usage"] = CloudUsage(61L * 1_048_576, 500, 80, 12.2).toJson()
    }
    val testApp = AppContext(TestDb.server, testDb, shotHome)
    shot("32-test-user-sync", at(Section.SYNC), ctx = testApp, height = 1350)
    shot("33-test-user-clear-confirm", ctx = testApp) { AppShell(testApp, at(Section.SYNC)); ClearTestDataDialog({}) {} }
    shot("34-test-user-home", at(Section.HOME), ctx = testApp)
    // Every delete asks first (hard deletes: nothing can be restored).
    shot("40-confirm-delete-order") {
        AppShell(app, at(Section.ORDERS, Target.Order(order.id)))
        ConfirmDeleteDialog("order ${OrderNumber.display(order.orderNo)}",
            "$EVERYWHERE Its bill links go with it; a bill that belongs only to this order and has no parties of its own is deleted too. Its number is never reused.", {}) {}
    }
    shot("41-confirm-delete-bill") {
        AppShell(app, at(Section.BILLS, Target.Bill(handBill.id)))
        ConfirmDeleteDialog("bill ${handBill.billNo}", EVERYWHERE, {}) {}
    }
    shot("42-confirm-delete-advice") {
        AppShell(app, at(Section.ADVICES, Target.Advice(advice.id)))
        ConfirmDeleteDialog("advice ${AdviceNumber.display(advice.adviceNo)}", "$EVERYWHERE Its payments come off the bills' balances. The number is never reused.", {}) {}
    }
    shot("43-confirm-remove-advice-line") {
        AppShell(app, at(Section.ADVICES, Target.Advice(twoBillAdvice.id)))
        ConfirmDeleteDialog("bill ${bill.billNo} from this advice", "The bill stays; its payment line on this advice is deleted when you save.", {}, confirm = "Remove") {}
    }
    val buyer = app.catalog.list(PartyType.BUYER).first()
    shot("44-confirm-delete-buyer") {
        AppShell(app, at(Section.CATALOG))
        ConfirmDeleteDialog("buyer ${buyer.name}", "$EVERYWHERE Orders and bills that mention it are not changed.", {}) {}
    }
    com.example.otaapplication.data.SyncIds.testMode = false
    app.close()
    exitProcess(0)
}

private fun session(email: String) = org.json.JSONObject().put("access", "a").put("refresh", "r")
    .put("expires", System.currentTimeMillis() + 3_600_000).put("user", "00000000-0000-0000-0000-000000000001").put("email", email).toString()
