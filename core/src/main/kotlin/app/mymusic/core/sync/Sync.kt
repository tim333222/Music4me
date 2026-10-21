package app.mymusic.core.sync

/**
 * One piece of app data in the home sync (a playlist, a corrected song, a rating …).
 * [data] is JSON; null means "deleted" (kept as a tombstone so the deletion reaches every device).
 */
data class SyncRecord(
    val collection: String,
    val id: String,
    val data: String?,
    /** When the change was made (milliseconds, from the device's clock). */
    val updatedAt: Long,
    /** Which device made it. */
    val deviceId: String,
    /** Position in the hub's change feed (assigned by the hub). */
    val seq: Long = 0,
)

data class SyncRequest(val deviceId: String, val since: Long, val changes: List<SyncRecord>)
data class SyncResponse(val seq: Long, val applied: Int, val changes: List<SyncRecord>, val more: Boolean)

object SyncRules {
    /** Data that only grows (history, ratings): every record is kept, nothing is overwritten. */
    val APPEND_ONLY = setOf("listening", "feedback")

    /**
     * Last change wins. Equal times are decided by the device ID, so every device and the hub reach the
     * same result without talking to each other.
     */
    fun wins(incoming: SyncRecord, existing: SyncRecord?): Boolean = when {
        existing == null -> true
        incoming.collection in APPEND_ONLY -> false // same id = same event: already there
        incoming.updatedAt != existing.updatedAt -> incoming.updatedAt > existing.updatedAt
        else -> incoming.deviceId > existing.deviceId
    }
}

/** Where the hub keeps records (SQLite on the NAS; in memory in tests). */
interface SyncStore {
    fun get(collection: String, id: String): SyncRecord?
    /** Stores the record and returns its new position in the change feed. */
    fun put(record: SyncRecord): Long
    fun since(seq: Long, limit: Int): List<SyncRecord>
    fun maxSeq(): Long
    /** Runs [block] atomically (one transaction). */
    fun <T> transaction(block: () -> T): T
}

/** The hub's whole sync logic: apply what a device sends, return what it hasn't seen yet. */
class SyncHub(
    private val store: SyncStore,
    private val pageSize: Int = 2000,
    /** Called for every change that was taken over (e.g. the hub deletes a file when a "file" record is deleted). */
    private val onApplied: (SyncRecord) -> Unit = {},
) {
    @Synchronized
    fun handle(req: SyncRequest): SyncResponse = store.transaction {
        var applied = 0
        for (c in req.changes) {
            if (c.collection.isBlank() || c.id.isBlank() || c.collection.length > 64 || c.id.length > 512) continue
            val r = c.copy(deviceId = req.deviceId, seq = 0)
            if (SyncRules.wins(r, store.get(r.collection, r.id))) { store.put(r); applied++; onApplied(r) }
        }
        val out = store.since(req.since, pageSize + 1)
        val page = out.take(pageSize)
        SyncResponse(seq = page.lastOrNull()?.seq ?: maxOf(req.since, store.maxSeq()), applied = applied, changes = page, more = out.size > pageSize)
    }
}

/** For tests and as a reference implementation. */
class InMemorySyncStore : SyncStore {
    private val records = LinkedHashMap<Pair<String, String>, SyncRecord>()
    private var seq = 0L
    override fun get(collection: String, id: String) = records[collection to id]
    override fun put(record: SyncRecord): Long { seq++; records[record.collection to record.id] = record.copy(seq = seq); return seq }
    override fun since(seq: Long, limit: Int) = records.values.filter { it.seq > seq }.sortedBy { it.seq }.take(limit)
    override fun maxSeq() = seq
    override fun <T> transaction(block: () -> T): T = block()
}
