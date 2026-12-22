package com.jarvis.jarvis_device

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.jarvis.jarvis_device.policy.ActivityLog
import com.jarvis.jarvis_device.policy.LogEntry
import com.jarvis.jarvis_device.policy.Origin
import com.jarvis.jarvis_device.policy.Outcome

/** The activity log, in the app's private storage and left out of backups. */
internal class DatabaseLog(context: Context) :
    SQLiteOpenHelper(context, "jarvis_activity.db", null, 1), ActivityLog {

    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE activity (id INTEGER PRIMARY KEY, time INTEGER NOT NULL, tool TEXT NOT NULL," +
            " summary TEXT NOT NULL, tier INTEGER, origin TEXT, confirmed INTEGER NOT NULL," +
            " outcome TEXT NOT NULL, code TEXT)",
    )

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun add(entry: LogEntry): Long {
        val values = ContentValues().apply {
            put("time", entry.time)
            put("tool", entry.tool)
            put("summary", entry.summary)
            put("tier", entry.tier)
            put("origin", entry.origin?.name)
            put("confirmed", entry.confirmed)
            put("outcome", entry.outcome.name)
            put("code", entry.code)
        }
        val id = writableDatabase.insertOrThrow("activity", null, values)
        if (id % 100 == 0L) {
            writableDatabase.delete("activity", "id <= ?", arrayOf("${id - MAX_ENTRIES}"))
        }
        return id
    }

    override fun finish(id: Long, outcome: Outcome, code: String?) {
        val values = ContentValues().apply {
            put("outcome", outcome.name)
            put("code", code)
        }
        writableDatabase.update("activity", values, "id = ?", arrayOf("$id"))
    }

    override fun markInterrupted() {
        writableDatabase.update(
            "activity", ContentValues().apply { put("outcome", Outcome.UNKNOWN.name) },
            "outcome = ?", arrayOf(Outcome.STARTED.name),
        )
    }

    fun latest(count: Int): List<LogEntry> = readableDatabase.rawQuery(
        "SELECT time, tool, summary, tier, origin, confirmed, outcome, code" +
            " FROM activity ORDER BY id DESC LIMIT ?",
        arrayOf("$count"),
    ).use { row ->
        buildList {
            while (row.moveToNext()) {
                add(
                    LogEntry(
                        time = row.getLong(0), tool = row.getString(1), summary = row.getString(2),
                        tier = if (row.isNull(3)) null else row.getInt(3),
                        origin = row.getString(4)?.let(Origin::valueOf),
                        confirmed = row.getInt(5) != 0,
                        outcome = Outcome.valueOf(row.getString(6)), code = row.getString(7),
                    ),
                )
            }
        }
    }

    fun clear() {
        writableDatabase.delete("activity", null, null)
    }

    private companion object {
        const val MAX_ENTRIES = 5000
    }
}
