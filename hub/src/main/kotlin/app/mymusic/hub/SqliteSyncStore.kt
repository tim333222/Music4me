package app.mymusic.hub

import app.mymusic.core.sync.SyncRecord
import app.mymusic.core.sync.SyncStore
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** All synced records in one SQLite file on the NAS (/data/hub.db). */
class SqliteSyncStore(file: File) : SyncStore, AutoCloseable {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").apply {
        createStatement().use { s ->
            s.execute("PRAGMA journal_mode=WAL")
            s.execute(
                "CREATE TABLE IF NOT EXISTS records (collection TEXT NOT NULL, id TEXT NOT NULL, data TEXT, " +
                    "updatedAt INTEGER NOT NULL, deviceId TEXT NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY (collection, id))"
            )
            s.execute("CREATE INDEX IF NOT EXISTS records_seq ON records(seq)")
        }
    }
    private var seq: Long = conn.createStatement().use { s -> s.executeQuery("SELECT COALESCE(MAX(seq), 0) FROM records").use { it.next(); it.getLong(1) } }

    @Synchronized
    override fun get(collection: String, id: String): SyncRecord? =
        conn.prepareStatement("SELECT data, updatedAt, deviceId, seq FROM records WHERE collection = ? AND id = ?").use { p ->
            p.setString(1, collection); p.setString(2, id)
            p.executeQuery().use { r -> if (r.next()) SyncRecord(collection, id, r.getString(1), r.getLong(2), r.getString(3), r.getLong(4)) else null }
        }

    @Synchronized
    override fun put(record: SyncRecord): Long {
        seq++
        conn.prepareStatement("INSERT OR REPLACE INTO records (collection, id, data, updatedAt, deviceId, seq) VALUES (?, ?, ?, ?, ?, ?)").use { p ->
            p.setString(1, record.collection); p.setString(2, record.id); p.setString(3, record.data)
            p.setLong(4, record.updatedAt); p.setString(5, record.deviceId); p.setLong(6, seq)
            p.executeUpdate()
        }
        return seq
    }

    @Synchronized
    override fun since(seq: Long, limit: Int): List<SyncRecord> =
        conn.prepareStatement("SELECT collection, id, data, updatedAt, deviceId, seq FROM records WHERE seq > ? ORDER BY seq LIMIT ?").use { p ->
            p.setLong(1, seq); p.setInt(2, limit)
            p.executeQuery().use { r ->
                buildList { while (r.next()) add(SyncRecord(r.getString(1), r.getString(2), r.getString(3), r.getLong(4), r.getString(5), r.getLong(6))) }
            }
        }

    @Synchronized
    override fun maxSeq(): Long = seq

    @Synchronized
    override fun <T> transaction(block: () -> T): T {
        val before = seq
        conn.autoCommit = false
        try {
            val result = block()
            conn.commit()
            return result
        } catch (e: Throwable) {
            conn.rollback(); seq = before
            throw e
        } finally {
            conn.autoCommit = true
        }
    }

    /** All records of one collection (e.g. the library's "track" records). */
    @Synchronized
    fun inCollection(collection: String): List<SyncRecord> =
        conn.prepareStatement("SELECT id, data, updatedAt, deviceId, seq FROM records WHERE collection = ?").use { p ->
            p.setString(1, collection)
            p.executeQuery().use { r -> buildList { while (r.next()) add(SyncRecord(collection, r.getString(1), r.getString(2), r.getLong(3), r.getString(4), r.getLong(5))) } }
        }

    /** How many devices have synced so far (for the status page). */
    @Synchronized
    fun deviceCount(): Int = conn.createStatement().use { s -> s.executeQuery("SELECT COUNT(DISTINCT deviceId) FROM records").use { it.next(); it.getInt(1) } }

    override fun close() = conn.close()
}
