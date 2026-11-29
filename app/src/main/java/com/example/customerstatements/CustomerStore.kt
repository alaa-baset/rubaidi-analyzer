package com.example.customerstatements

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/** Persistent local store. Customers and their movements are kept independently from the schedule. */
class CustomerStore(context: Context) : SQLiteOpenHelper(context, "rubaidi_customers.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE customers(code TEXT PRIMARY KEY, name TEXT NOT NULL, payload TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE scheduled(code TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE imports(id INTEGER PRIMARY KEY AUTOINCREMENT, imported_at INTEGER NOT NULL, source TEXT NOT NULL, added INTEGER NOT NULL, changed INTEGER NOT NULL, unchanged INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { }

    fun getCustomers(): List<CustomerDetailedRecord> {
        val result = mutableListOf<CustomerDetailedRecord>()
        readableDatabase.rawQuery("SELECT payload FROM customers ORDER BY name", null).use { c ->
            while (c.moveToNext()) decode(c.getString(0))?.let(result::add)
        }
        return result
    }

    fun getScheduledCodes(): Set<String> {
        val result = linkedSetOf<String>()
        readableDatabase.rawQuery("SELECT code FROM scheduled", null).use { c -> while (c.moveToNext()) result.add(c.getString(0)) }
        return result
    }

    fun setScheduled(codes: Collection<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("scheduled", null, null)
            codes.filter { it.isNotBlank() }.distinct().forEach { code ->
                db.insertWithOnConflict("scheduled", null, ContentValues().apply { put("code", code) }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    data class ImportResult(val customers: List<CustomerDetailedRecord>, val added: Int, val changed: Int, val unchanged: Int)

    /** Match by account code. A repeated movement is not appended twice. */
    fun mergeImport(incoming: List<CustomerDetailedRecord>, source: String): ImportResult {
        val db = writableDatabase
        val existing = getCustomers().associateBy { it.customerCode }.toMutableMap()
        var added = 0; var changed = 0; var unchanged = 0
        db.beginTransaction()
        try {
            incoming.filter { it.customerCode.isNotBlank() }.forEach { fresh ->
                val old = existing[fresh.customerCode]
                val merged = if (old == null) {
                    added++; fresh
                } else {
                    val known = old.entries.map { movementKey(it) }.toHashSet()
                    val newEntries = fresh.entries.filter { movementKey(it) !in known }
                    val combined = (old.entries + newEntries).distinctBy { movementKey(it) }
                    val latestInvoice = combined.lastOrNull { entry ->
                        val type = entry.docType.replace('أ', 'ا').replace('إ', 'ا').replace('ة', 'ه')
                        val desc = entry.description.replace('أ', 'ا').replace('إ', 'ا').replace('ة', 'ه')
                        entry.debit > 0.0 && type.contains("فاتوره المبيعات اجل") &&
                            !type.contains("مردود") && !desc.contains("مردود")
                    }
                    val latestPayment = combined.lastOrNull { entry ->
                        val desc = entry.description.replace('أ', 'ا').replace('إ', 'ا').replace('ة', 'ه')
                        entry.credit > 0.0 && (desc.contains("بسند تحصيل نقدي") || desc.contains("بسند قبض نقدي") ||
                            entry.docType.replace('أ', 'ا').replace('إ', 'ا').replace('ة', 'ه').contains("سند قبض نقدي"))
                    }
                    // The latest statement's balance wins; transaction summaries are
                    // recomputed from the merged history so older transactions are not lost.
                    val refreshed = fresh.copy(
                        entries = combined,
                        lastInvoiceAmount = latestInvoice?.debit ?: 0.0,
                        lastInvoiceDate = latestInvoice?.date.orEmpty(),
                        lastPaymentAmount = latestPayment?.credit ?: 0.0,
                        lastPaymentDate = latestPayment?.date.orEmpty()
                    )
                    val metadataChanged = old.customerName != refreshed.customerName ||
                        old.openingBalance != refreshed.openingBalance ||
                        old.closingBalance != refreshed.closingBalance ||
                        old.lastInvoiceAmount != refreshed.lastInvoiceAmount ||
                        old.lastInvoiceDate != refreshed.lastInvoiceDate ||
                        old.lastPaymentAmount != refreshed.lastPaymentAmount ||
                        old.lastPaymentDate != refreshed.lastPaymentDate
                    if (newEntries.isEmpty() && !metadataChanged) {
                        unchanged++; old
                    } else {
                        changed++
                        refreshed
                    }
                }
                if (old == null || merged !== old) {
                    val values = ContentValues().apply {
                        put("code", merged.customerCode); put("name", merged.customerName)
                        put("payload", encode(merged)); put("updated_at", System.currentTimeMillis())
                    }
                    db.insertWithOnConflict("customers", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                    existing[fresh.customerCode] = merged
                }
            }
            val log = ContentValues().apply {
                put("imported_at", System.currentTimeMillis()); put("source", source)
                put("added", added); put("changed", changed); put("unchanged", unchanged)
            }
            db.insert("imports", null, log)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return ImportResult(existing.values.sortedBy { it.customerName }, added, changed, unchanged)
    }

    fun getImportHistory(): List<String> {
        val rows = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT imported_at, source, added, changed, unchanged FROM imports ORDER BY id DESC LIMIT 30", null).use { c ->
            while (c.moveToNext()) rows.add("${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.getLong(0)))} | ${c.getString(1)} | جديد: ${c.getInt(2)} | محدث: ${c.getInt(3)} | دون تغيير: ${c.getInt(4)}")
        }
        return rows
    }

    // Running balance is intentionally excluded: it can change when a later statement
    // is reissued, while the underlying transaction identity remains the same.
    private fun movementKey(e: StatementEntry) = listOf(e.date, e.docType, e.description, e.debit.toString(), e.credit.toString()).joinToString("|")
    private fun encode(c: CustomerDetailedRecord): String {
        val o = JSONObject().put("code", c.customerCode).put("name", c.customerName)
            .put("opening", c.openingBalance).put("closing", c.closingBalance)
            .put("invoice", c.lastInvoiceAmount).put("invoiceDate", c.lastInvoiceDate)
            .put("payment", c.lastPaymentAmount).put("paymentDate", c.lastPaymentDate)
        val a = JSONArray(); c.entries.forEach { e -> a.put(JSONObject().put("date", e.date).put("type", e.docType).put("desc", e.description).put("debit", e.debit).put("credit", e.credit).put("balance", e.balance)) }
        return o.put("entries", a).toString()
    }
    private fun decode(raw: String): CustomerDetailedRecord? = try {
        val o = JSONObject(raw); val a = o.optJSONArray("entries") ?: JSONArray(); val entries = mutableListOf<StatementEntry>()
        for (i in 0 until a.length()) { val e = a.getJSONObject(i); entries.add(StatementEntry(e.optString("date"), e.optString("type"), e.optString("desc"), e.optDouble("debit"), e.optDouble("credit"), e.optDouble("balance"))) }
        CustomerDetailedRecord(o.optString("code"), o.optString("name"), o.optDouble("opening"), o.optDouble("closing"), o.optDouble("invoice"), o.optString("invoiceDate"), o.optDouble("payment"), o.optString("paymentDate"), entries)
    } catch (_: Exception) { null }
}
