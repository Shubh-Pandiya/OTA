package com.ota.desktop

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.cloud.EditGuard.Choice
import com.example.otaapplication.cloud.HealthKind
import com.example.otaapplication.cloud.PostgrestClient
import com.example.otaapplication.cloud.SessionStore
import com.example.otaapplication.cloud.SupabaseAuth
import com.example.otaapplication.cloud.SupabaseConfig
import com.example.otaapplication.data.OtaAccounts
import com.example.otaapplication.data.SyncIds
import com.ota.desktop.data.CatalogStore
import com.ota.desktop.data.Numbers
import com.ota.desktop.data.OrderStore
import com.ota.desktop.data.PaymentStore
import com.ota.desktop.db.Db
import com.ota.desktop.db.Kv
import com.ota.desktop.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Two laptops as testuser1 against a local Supabase stack with every migration applied (never the real
 * cloud). Skipped unless OTA_LOCAL_SUPABASE_URL, OTA_LOCAL_SUPABASE_KEY, OTA_LOCAL_PW and
 * OTA_LOCAL_DB (JDBC URL of that stack's database) are set.
 */
class LocalSupabaseConflictCheck {
    private val url = System.getenv("OTA_LOCAL_SUPABASE_URL")
    private val day = LocalDate.now()

    private inner class Device(val db: Db) {
        val kv = Kv(db)
        val config = SupabaseConfig(url!!, System.getenv("OTA_LOCAL_SUPABASE_KEY"))
        val auth = SupabaseAuth(config, SessionStore(kv))
        val orders = OrderStore(db)
        val engine = SyncEngine(db, kv, auth, PostgrestClient(config, auth), CatalogStore(db), orders, PaymentStore(db), Numbers(db, kv) { day })

        suspend fun signIn() {
            auth.signIn(OtaAccounts.TEST_EMAIL, System.getenv("OTA_LOCAL_PW"))
            engine.adoptDataMode(OtaAccounts.TEST_EMAIL)
        }

        /** Each laptop runs in its own process in real life; [SyncIds.testMode] is process-wide. */
        suspend fun sync() = engine.sync().also { assertNull(it.error, it.error) }
    }

    @AfterTest fun reset() { SyncIds.testMode = false }

    private fun cloud(sql: String): List<String> = DriverManager.getConnection(System.getenv("OTA_LOCAL_DB")).use { c ->
        c.createStatement().use { s -> s.executeQuery(sql).use { r -> buildList { while (r.next()) add(r.getString(1) ?: "null") } } }
    }

    private fun order(remarks: String) = OrderFormData(
        date = day.format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy")), buyer = "Live Check Buyer", supplier = "Live Check Mills",
        remarks = remarks, items = listOf(OrderItem("1", "Live check", "5", "60", "M"))
    )

    @Test
    fun healthCheckUsesRealTestTablesAndGuardedRepairs() = runBlocking {
        if (url == null) return@runBlocking
        val a = Device(TestDb.fresh())
        val b = Device(TestDb.other())
        a.signIn()
        b.signIn()
        val realBefore = cloud("select count(*) from public.orders").single()
        val id = a.orders.create(order("Health check"), a.engine.allocateOrderNo(day)!!).id
        a.sync()

        val download = b.engine.healthCheck()!!
        assertNull(download.error)
        assertEquals(HealthKind.DOWNLOADED, download.items.single { it.id == id }.kind)
        assertEquals("Health check", b.orders.get(id)!!.data.remarks)
        assertEquals(realBefore, cloud("select count(*) from public.orders").single())

        // Simulate a missing cloud copy on the disposable stack, without creating a tombstone.
        cloud("delete from public.test_orders where id = '$id' returning id")
        val upload = a.engine.healthCheck()!!
        assertNull(upload.error)
        assertEquals(HealthKind.UPLOADED, upload.items.single { it.id == id }.kind)
        assertEquals(listOf("Health check"), cloud("select remarks from public.test_orders where id = '$id'"))

        b.sync()
        b.orders.delete(id)
        b.sync()
        val deleted = a.engine.healthCheck()!!
        assertNull(deleted.error)
        assertEquals(HealthKind.DELETED_ELSEWHERE, deleted.items.single { it.id == id }.kind)
        assertEquals("Health check", a.orders.get(id)!!.data.remarks)
        assertEquals(emptyList(), cloud("select id from public.test_orders where id = '$id'"))
    }

    @Test
    fun twoLaptopsAgainstLocalSupabase() = runBlocking {
        if (url == null) return@runBlocking
        val a = Device(TestDb.fresh())
        val b = Device(TestDb.other())
        a.signIn(); b.signIn()
        val prodBefore = cloud("select count(*) from public.orders").single()

        // 1. Both edit the same order: B's edit is set aside, then B keeps its version.
        val id = a.orders.create(order(""), a.engine.allocateOrderNo(day)!!).id
        a.sync(); b.sync()
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "from A"))
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "from B"))
        a.sync()
        assertEquals(1, b.sync().conflicts)
        assertEquals(listOf("from A"), cloud("select remarks from public.test_orders where id = '$id'"))
        println("conflict: " + b.engine.conflicts().single().let { "${it.table} mine=${it.mine.size} theirs=${it.theirs.size} by=${it.theirsBy}" })
        b.engine.resolveConflict(id, Choice.KEEP_MINE)
        assertEquals(0, b.sync().conflicts)
        assertEquals(listOf("from B"), cloud("select remarks from public.test_orders where id = '$id'"))
        a.sync()
        assertEquals("from B", a.orders.get(id)!!.data.remarks)

        // 2. Deleted on A, edited on B: B is asked, keeps its version, the order comes back everywhere.
        a.orders.delete(id)
        b.orders.update(id, b.orders.get(id)!!.data.copy(remarks = "B after delete"))
        a.sync()
        assertEquals(emptyList(), cloud("select remarks from public.test_orders where id = '$id'"))
        assertEquals(1, b.sync().conflicts)
        b.engine.resolveConflict(id, Choice.KEEP_MINE)
        assertEquals(0, b.sync().conflicts)
        assertEquals(listOf("B after delete"), cloud("select remarks from public.test_orders where id = '$id'"))
        a.sync()
        assertEquals("B after delete", a.orders.get(id)!!.data.remarks)

        // 3. Edited on A, deleted on B: B confirms the delete.
        a.orders.update(id, a.orders.get(id)!!.data.copy(remarks = "A again"))
        b.orders.delete(id)
        a.sync()
        assertEquals(1, b.sync().conflicts)
        assertEquals(listOf("A again"), cloud("select remarks from public.test_orders where id = '$id'"))
        b.engine.resolveConflict(id, Choice.KEEP_MINE)
        assertEquals(0, b.sync().conflicts)
        assertEquals(emptyList(), cloud("select remarks from public.test_orders where id = '$id'"))
        a.sync()
        assertNull(a.orders.get(id))

        // 4. A row without a known revision (an app before this update) still syncs by edit time.
        val legacy = a.orders.create(order(""), a.engine.allocateOrderNo(day)!!).id
        a.sync(); b.sync()
        b.db.tx { c -> c.createStatement().use { it.execute("update orders set cloud_rev = -1") } }
        a.orders.update(legacy, a.orders.get(legacy)!!.data.copy(remarks = "A first"))
        a.sync()
        Thread.sleep(5)
        b.orders.update(legacy, b.orders.get(legacy)!!.data.copy(remarks = "B later, no revision"))
        assertEquals(0, b.sync().conflicts)
        assertEquals(listOf("B later, no revision"), cloud("select remarks from public.test_orders where id = '$legacy'"))
        val learned = b.db.read { c -> c.prepareStatement("select cloud_rev from orders where id = ?::uuid").use { st -> st.setString(1, legacy); st.executeQuery().use { it.next(); it.getLong(1).toString() } } }
        assertEquals(cloud("select rev from public.test_orders where id = '$legacy'"), listOf(learned), "the old-way upload's revision is learned back")

        // The test login never touched the real tables.
        assertEquals(prodBefore, cloud("select count(*) from public.orders").single())
        println("local Supabase two-laptop check passed")
    }
}
