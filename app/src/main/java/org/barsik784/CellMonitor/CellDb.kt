package org.barsik784.CellMonitor

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.InputStream

/**
 * База вышек из CSV OpenCellID.
 * Формат строки: radio,mcc,net,area,cell,unit,lon,lat,range,samples,changeable,created,updated,averageSignal
 */
class CellDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "cells.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE cells(
                mcc INTEGER, net INTEGER, area INTEGER, cell INTEGER,
                radio TEXT, lon REAL, lat REAL, range INTEGER, samples INTEGER,
                PRIMARY KEY(mcc, net, area, cell)
            ) WITHOUT ROWID"""
        )
        db.execSQL(INDEX_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) db.execSQL(INDEX_SQL)      // индекс по координатам для выборки вышек на карте
    }

    /** Вышки из базы в прямоугольнике (для карты). Совпадающие координаты схлопываются. */
    fun towersIn(
        minLat: Double, maxLat: Double, minLon: Double, maxLon: Double, limit: Int
    ): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        val seen = HashSet<Long>()
        // когда вышек слишком много, берём по одной с каждой клетки экрана: покрыт весь вид, а не первые N строк
        val stepLat = ((maxLat - minLat) / 60).coerceAtLeast(0.0001)
        val stepLon = ((maxLon - minLon) / 60).coerceAtLeast(0.0001)
        readableDatabase.rawQuery(
            "SELECT lat, lon, mcc, net, area, cell FROM cells WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? " +
                "GROUP BY CAST((lat - ($minLat)) / $stepLat AS INTEGER), CAST((lon - ($minLon)) / $stepLon AS INTEGER) " +
                "LIMIT $limit",
            arrayOf(minLat.toString(), maxLat.toString(), minLon.toString(), maxLon.toString())
        ).use {
            while (it.moveToNext() && out.size < limit) {
                val e = Edits.get("${it.getInt(2)},${it.getInt(3)},${it.getInt(4)},${it.getLong(5)}")
                val la = e?.lat ?: it.getDouble(0)
                val lo = e?.lon ?: it.getDouble(1)
                val k = Math.round(la * 10_000) * 10_000_000L + Math.round(lo * 10_000)
                if (seen.add(k)) out.add(la to lo)
            }
        }
        return out
    }

    /** Вышки из базы рядом с точкой (для подсказки над меткой). */
    fun near(lat: Double, lon: Double): List<MarkItem> {
        val out = ArrayList<MarkItem>()
        readableDatabase.rawQuery(
            "SELECT radio, mcc, net, area, cell, range, lat, lon FROM cells " +
                "WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? LIMIT 4",
            arrayOf("${lat - 0.0001}", "${lat + 0.0001}", "${lon - 0.0001}", "${lon + 0.0001}")
        ).use {
            while (it.moveToNext()) {
                val id = "${it.getInt(1)},${it.getInt(2)},${it.getInt(3)},${it.getLong(4)}"
                val e = Edits.get(id)
                out.add(
                    MarkItem(
                        id, e?.lat ?: it.getDouble(6), e?.lon ?: it.getDouble(7),
                        "${it.getString(0)} $id", "range ${it.getInt(5)} m"
                    )
                )
            }
        }
        return out
    }

    /** Вся импортированная база, для экспорта. */
    fun all(): List<List<Any?>> {
        val out = ArrayList<List<Any?>>()
        readableDatabase.rawQuery("SELECT radio, mcc, net, area, cell, lat, lon, range FROM cells", null).use {
            while (it.moveToNext()) {
                out.add(
                    listOf(
                        it.getString(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getLong(4),
                        it.getDouble(5), it.getDouble(6), it.getInt(7)
                    )
                )
            }
        }
        return out
    }

    fun count(): Long =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM cells", null).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

    fun lookup(mcc: Int, net: Int, area: Int, cell: Long): Known? =
        readableDatabase.rawQuery(
            "SELECT lat, lon, range FROM cells WHERE mcc=? AND net=? AND area=? AND cell=?",
            arrayOf(mcc.toString(), net.toString(), area.toString(), cell.toString())
        ).use {
            if (it.moveToFirst()) {
                val e = Edits.get("$mcc,$net,$area,$cell")
                Known(e?.lat ?: it.getDouble(0), e?.lon ?: it.getDouble(1), it.getInt(2))
            } else null
        }

    /** Почему вышки нет в базе: сколько записей есть для этого оператора, типа сети и области. */
    fun diag(mcc: Int, net: Int, area: Int, radio: String): String {
        val d = readableDatabase
        fun cnt(sql: String, vararg a: String): Long =
            d.rawQuery(sql, arrayOf(*a)).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        val all = cnt("SELECT COUNT(*) FROM cells WHERE mcc=? AND net=?", mcc.toString(), net.toString())
        val sameRadio = cnt(
            "SELECT COUNT(*) FROM cells WHERE mcc=? AND net=? AND radio=?",
            mcc.toString(), net.toString(), radio
        )
        val sameArea = cnt(
            "SELECT COUNT(*) FROM cells WHERE mcc=? AND net=? AND area=?",
            mcc.toString(), net.toString(), area.toString()
        )
        return tr(R.string.s_v_baze_dlya_1, mcc, net, all, radio, sameRadio, sameArea)
    }

    /** Потоковый импорт одной транзакцией. Заменяет всю таблицу. */
    fun importCsv(input: InputStream, onProgress: (Long) -> Unit): Long {
        val db = writableDatabase
        var n = 0L
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM cells")
            val st = db.compileStatement("INSERT OR REPLACE INTO cells VALUES(?,?,?,?,?,?,?,?,?)")
            input.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val p = line.split(',')
                    if (p.size < 9) continue
                    val mcc = p[1].toLongOrNull() ?: continue   // пропускает заголовок
                    val net = p[2].toLongOrNull() ?: continue
                    val area = p[3].toLongOrNull() ?: continue
                    val cell = p[4].toLongOrNull() ?: continue
                    val lon = p[6].toDoubleOrNull() ?: continue
                    val lat = p[7].toDoubleOrNull() ?: continue
                    val range = p[8].toLongOrNull() ?: 0L
                    val samples = p.getOrNull(9)?.toLongOrNull() ?: 0L
                    st.clearBindings()
                    st.bindLong(1, mcc)
                    st.bindLong(2, net)
                    st.bindLong(3, area)
                    st.bindLong(4, cell)
                    st.bindString(5, p[0])
                    st.bindDouble(6, lon)
                    st.bindDouble(7, lat)
                    st.bindLong(8, range)
                    st.bindLong(9, samples)
                    st.executeInsert()
                    n++
                    if (n % 50_000L == 0L) onProgress(n)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return n
    }

    companion object {
        private const val INDEX_SQL = "CREATE INDEX IF NOT EXISTS idx_pos ON cells(lat, lon)"

        @Volatile private var inst: CellDb? = null
        fun get(ctx: Context): CellDb =
            inst ?: synchronized(this) {
                inst ?: CellDb(ctx.applicationContext).also { inst = it }
            }
    }
}
