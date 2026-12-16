package com.wbs.dic

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** 用户数据（生词本 / 学习历史）—— Room 需要 kapt，这里用官方同样支持的 SQLiteOpenHelper。 */
class UserDb private constructor(context: Context) :
    SQLiteOpenHelper(context, "user.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE words(
                word TEXT PRIMARY KEY,
                created INTEGER NOT NULL,
                note TEXT,
                star INTEGER DEFAULT 0
            )"""
        )
        db.execSQL(
            """CREATE TABLE history(
                word TEXT PRIMARY KEY,
                last_seen INTEGER NOT NULL
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {}

    // ---------- 生词本 ----------

    fun addWord(word: String) {
        val cv = ContentValues().apply {
            put("word", word); put("created", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("words", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun removeWord(word: String) {
        writableDatabase.delete("words", "word=?", arrayOf(word))
    }

    fun isSaved(word: String): Boolean {
        readableDatabase.rawQuery("SELECT 1 FROM words WHERE word=?", arrayOf(word)).use {
            return it.moveToFirst()
        }
    }

    fun savedWords(): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery("SELECT word FROM words ORDER BY created DESC LIMIT 2000", null).use {
            while (it.moveToNext()) out += it.getString(0)
        }
        return out
    }

    // ---------- 历史 ----------

    fun recordHistory(word: String) {
        val cv = ContentValues().apply {
            put("word", word); put("last_seen", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun history(limit: Int = 200): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery("SELECT word FROM history ORDER BY last_seen DESC LIMIT $limit", null).use {
            while (it.moveToNext()) out += it.getString(0)
        }
        return out
    }

    fun clearHistory() = writableDatabase.delete("history", null, null)

    companion object {
        @Volatile private var inst: UserDb? = null
        fun get(context: Context): UserDb =
            inst ?: synchronized(this) { inst ?: UserDb(context.applicationContext).also { inst = it } }
    }
}
