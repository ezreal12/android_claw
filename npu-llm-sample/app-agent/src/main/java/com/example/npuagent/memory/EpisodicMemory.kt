package com.example.npuagent.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.npullmengine.AppLogger as Log

data class Episode(
    val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val type: String,       // "chat", "heartbeat", "tool_result", "action"
    val role: String,        // "user", "assistant", "system", "tool"
    val content: String,
    val summary: String? = null,
    val metadata: String? = null
)

class EpisodicDbHelper(context: Context) : SQLiteOpenHelper(context, "episodic.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        Log.d("EpisodicMemory", "Creating episodic database")
        db.execSQL("""
            CREATE TABLE episodes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp INTEGER NOT NULL,
                type TEXT NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                summary TEXT,
                metadata TEXT
            )
        """)
        db.execSQL("CREATE INDEX idx_episodes_time ON episodes(timestamp)")
        db.execSQL("CREATE INDEX idx_episodes_type ON episodes(type)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        db.execSQL("DROP TABLE IF EXISTS episodes")
        onCreate(db)
    }
}

class EpisodicMemory(context: Context) {
    private val dbHelper = EpisodicDbHelper(context)

    companion object {
        private const val TAG = "EpisodicMemory"
    }

    fun addEpisode(type: String, role: String, content: String, metadata: String? = null) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("timestamp", System.currentTimeMillis())
            put("type", type)
            put("role", role)
            put("content", content)
            put("metadata", metadata)
        }
        db.insert("episodes", null, values)
        Log.d(TAG, "Episode added: type=$type, role=$role")
    }

    fun getRecentEpisodes(limit: Int = 20): List<Episode> {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT * FROM episodes ORDER BY timestamp DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        return cursor.use { buildEpisodeList(it) }.reversed()
    }

    fun getEpisodesByType(type: String, limit: Int = 10): List<Episode> {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT * FROM episodes WHERE type = ? ORDER BY timestamp DESC LIMIT ?",
            arrayOf(type, limit.toString())
        )
        return cursor.use { buildEpisodeList(it) }.reversed()
    }

    fun searchByKeyword(keyword: String, limit: Int = 10): List<Episode> {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT * FROM episodes WHERE content LIKE ? ORDER BY timestamp DESC LIMIT ?",
            arrayOf("%$keyword%", limit.toString())
        )
        return cursor.use { buildEpisodeList(it) }
    }

    fun getRecentHeartbeatSummaries(limit: Int = 3): List<String> {
        return getEpisodesByType("heartbeat", limit).mapNotNull { it.summary ?: it.content }
    }

    fun pruneOldEpisodes(keepDays: Int = 30) {
        val cutoff = System.currentTimeMillis() - keepDays * 86400000L
        val db = dbHelper.writableDatabase
        db.delete("episodes", "timestamp < ?", arrayOf(cutoff.toString()))
        Log.i(TAG, "Pruned old episodes (keepDays=$keepDays)")
    }

    fun toRecentContextBlock(maxEntries: Int = 10): String = buildString {
        appendLine("## 최근 활동")
        val episodes = getRecentEpisodes(maxEntries)
        if (episodes.isEmpty()) {
            appendLine("최근 활동 없음")
        } else {
            episodes.forEach { e ->
                val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date(e.timestamp))
                appendLine("[$time][${e.type}][${e.role}] ${e.content.take(200)}")
            }
        }
    }

    private fun buildEpisodeList(cursor: android.database.Cursor): List<Episode> {
        val list = mutableListOf<Episode>()
        while (cursor.moveToNext()) {
            list.add(Episode(
                id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                timestamp = cursor.getLong(cursor.getColumnIndexOrThrow("timestamp")),
                type = cursor.getString(cursor.getColumnIndexOrThrow("type")),
                role = cursor.getString(cursor.getColumnIndexOrThrow("role")),
                content = cursor.getString(cursor.getColumnIndexOrThrow("content")),
                summary = cursor.getString(cursor.getColumnIndexOrThrow("summary")),
                metadata = cursor.getString(cursor.getColumnIndexOrThrow("metadata"))
            ))
        }
        return list
    }
}
