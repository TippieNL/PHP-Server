package nl.tippie.phpserver.core.database

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class HistoryEntry(val sql: String, val database: String?, val time: Long, val ok: Boolean)

/** Last [max] SQL editor queries, stored with password literals redacted. */
class SqlHistory(private val file: File, private val max: Int = 50) {

    @Synchronized
    fun load(): List<HistoryEntry> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            HistoryEntry(o.getString("sql"), o.optString("db").ifEmpty { null }, o.getLong("time"), o.getBoolean("ok"))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun add(sql: String, database: String?, ok: Boolean): List<HistoryEntry> {
        val clean = SqlScript.redactSecrets(sql.trim())
        val entries = (listOf(HistoryEntry(clean, database, System.currentTimeMillis(), ok)) +
            load().filterNot { it.sql == clean && it.database == database }).take(max)
        val arr = JSONArray()
        entries.forEach {
            arr.put(JSONObject().put("sql", it.sql).put("db", it.database ?: "").put("time", it.time).put("ok", it.ok))
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
        return entries
    }

    @Synchronized
    fun clear() { file.delete() }
}
