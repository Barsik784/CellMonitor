package org.barsik784.CellMonitor

import android.content.Context
import java.io.File

/** Строка журнала для экрана истории. devicePos = true, если координаты это положение метки, а не место, где её слышали. */
data class LogRow(
    val addr: String, val name: String?, val first: Long, val last: Long, val hits: Int, val maxRssi: Int,
    val status: String?, val lat: Double?, val lon: Double?, val devicePos: Boolean
)

data class LogSnapshot(val rows: List<LogRow>, val total: Int)

val BleLog = DeviceLog("ble_log.csv", false)
val WifiLog = DeviceLog("wifi_log.csv", true)

/**
 * Журнал всего, что услышал телефон, пока включено сканирование. Не зависит ни от GPS, ни от кнопки «Корр.»,
 * ни от проездов. По одной строке на устройство: когда впервые и в последний раз слышали, сколько раз,
 * какой сильнейший сигнал, где слышали в последний раз (если был GPS). Для Wi-Fi хранится и название сети,
 * для BLE имена не хранятся.
 * Файл: addr,first_ms,last_ms,hits,maxRssi,lat,lon,name открытым текстом. Хранится не больше 20000 записей:
 * самые старые удаляются первыми.
 */
class DeviceLog(private val fileName: String, private val storeNames: Boolean) {
    private class Entry(
        val addr: String, var name: String?, val first: Long, var last: Long,
        var hits: Int, var maxRssi: Int, var lat: Double?, var lon: Double?
    )

    private val map = HashMap<String, Entry>()
    private var dir: File? = null
    private var dirty = false
    private var lastFlush = 0L

    @Synchronized
    fun init(ctx: Context) {
        dir = Prefs.dir(ctx)
        val f = File(dir, fileName)
        if (!f.exists()) return
        val now = System.currentTimeMillis()
        try {
            f.forEachLine { line ->
                try {
                    val p = line.split(',')
                    if (p.size < 5) return@forEachLine
                    val last = p[2].toLong()
                    if (now - last > MAX_AGE_MS) return@forEachLine
                    map[p[0]] = Entry(
                        p[0], p.getOrNull(7)?.takeIf { it.isNotBlank() }, p[1].toLong(), last,
                        p[3].toInt(), p[4].toInt(), p.getOrNull(5)?.toDoubleOrNull(), p.getOrNull(6)?.toDoubleOrNull()
                    )
                } catch (e: Exception) { }
            }
        } catch (e: Exception) { }
    }

    /** Источник услышан. now = момент, когда его слышали. */
    @Synchronized
    fun hit(addr: String, name: String?, rssi: Int, g: GpsFix?, now: Long) {
        val e = map.getOrPut(addr) { Entry(addr, null, now, now, 0, -999, null, null) }
        e.last = now
        e.hits++
        if (rssi > e.maxRssi) e.maxRssi = rssi
        if (storeNames && name != null) e.name = name
        if (g != null && kotlin.math.abs(now - g.time) <= 15_000L) {
            e.lat = g.lat
            e.lon = g.lon
        }
        dirty = true
    }

    /** Записывает файл не чаще раза в минуту; force = записать сейчас. */
    @Synchronized
    fun flushIfDue(now: Long, force: Boolean = false) {
        if (!dirty) return
        if (!force && now - lastFlush < FLUSH_MS) return
        lastFlush = now
        dirty = false
        if (map.size > MAX_ENTRIES) {
            val drop = map.values.sortedBy { it.last }.take(map.size - MAX_ENTRIES).map { it.addr }
            drop.forEach { map.remove(it) }
        }
        try {
            val sb = StringBuilder()
            for (e in map.values) {
                val nm = if (storeNames) (e.name ?: "").replace(',', ' ').replace('\n', ' ').replace('\r', ' ') else ""
                sb.append("${e.addr},${e.first},${e.last},${e.hits},${e.maxRssi},${e.lat ?: ""},${e.lon ?: ""},$nm\n")
            }
            val tmp = File(dir, "$fileName.part")
            tmp.writeText(sb.toString())
            tmp.renameTo(File(dir, fileName))
        } catch (e: Exception) { }
    }

    /** Последние записи (по умолчанию 1000) вместе со статусом проверки на карте из PassStore. */
    @Synchronized
    fun snapshot(store: PassStore, limit: Int = 1000): LogSnapshot {
        val rows = map.values.sortedByDescending { it.last }.take(limit).map { e ->
            val pos = store.positionOf(e.addr)
            LogRow(
                e.addr, e.name, e.first, e.last, e.hits, e.maxRssi, store.info(e.addr),
                pos?.first ?: e.lat, pos?.second ?: e.lon, pos != null
            )
        }
        return LogSnapshot(rows, map.size)
    }

    @Synchronized
    fun clear() {
        map.clear()
        dirty = false
        try { File(dir, fileName).delete() } catch (e: Exception) { }
    }

    @Synchronized
    fun count() = map.size

    private companion object {
        const val MAX_ENTRIES = 20_000
        const val FLUSH_MS = 60_000L
        const val MAX_AGE_MS = 15L * 365L * 24L * 3600L * 1000L
    }
}
