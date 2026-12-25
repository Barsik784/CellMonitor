package org.barsik784.CellMonitor

import android.content.Context
import java.io.File
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/**
 * Вышки, которых нет в базе: положение учится по GPS.
 *
 * Чтобы число проездов не перевешивало качество:
 *  - точки складываются в «ячейки» по 25 м; в каждой ячейке живёт ТОЛЬКО самая сильная точка;
 *    сто проездов по одной улице дают ту же одну ячейку, а не сто голосов;
 *  - положение = среднее по 12 самым сильным ячейкам с весом 10^(dBm разницы/10):
 *    на 6 дБ слабее значит вес 0.25, на 10 дБ слабее значит вес 0.1.
 *    Один проезд по соседней улице с более сильным сигналом перевесит старые слабые точки.
 *
 * Файлы (открытым текстом, рядом с settings.properties):
 *  - samples.csv: radio,mcc,net,area,cell,lat,lon,dbm,time_ms  (источник истины)
 *  - unknown_cells.csv: формат OpenCellID (radio,mcc,net,area,cell,unit,lon,lat,range,samples,...)
 * Записи старше 15 лет при загрузке отбрасываются.
 */
object UnknownStore {
    private const val BIN_M = 25.0
    private const val MAX_AGE_MS = 15L * 365L * 24L * 3600L * 1000L
    private const val MIN_BINS = 5
    private const val TOP_K = 12

    private class Sample(var lat: Double, var lon: Double, var dbm: Int, var time: Long)

    private class Tower(val radio: String, val mcc: Int, val mnc: Int, val area: Int, val cid: Long) {
        val bins = HashMap<Long, Sample>()
        var created = 0L
        var updated = 0L
    }

    private val towers = HashMap<String, Tower>()
    private var dir: File? = null

    fun key(o: Obs) = "${o.radio},${o.mcc},${o.mnc},${o.area},${o.cid}"

    private fun binId(lat: Double, lon: Double): Long {
        val ix = floor(lat * 110_540.0 / BIN_M).toLong()
        val iy = floor(lon * 111_320.0 * cos(Math.toRadians(lat)) / BIN_M).toLong()
        return ix * 10_000_000L + iy
    }

    @Synchronized
    fun init(ctx: Context) {
        dir = Prefs.dir(ctx)
        val f = File(dir, "samples.csv")
        if (f.exists()) {
            val now = System.currentTimeMillis()
            try {
                f.forEachLine { line ->
                    try {
                        val p = line.split(',')
                        if (p.size < 9) return@forEachLine
                        val time = p[8].toLong()
                        if (now - time > MAX_AGE_MS) return@forEachLine
                        add(p[0], p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toLong(),
                            p[5].toDouble(), p[6].toDouble(), p[7].toInt(), time)
                    } catch (e: Exception) { }
                }
            } catch (e: Exception) { }
        }
        AppState.localCount.value = towers.size
    }

    /** true, если ячейка новая или новая точка сильнее старой. */
    private fun add(
        radio: String, mcc: Int, mnc: Int, area: Int, cid: Long,
        lat: Double, lon: Double, dbm: Int, time: Long
    ): Boolean {
        val k = "$radio,$mcc,$mnc,$area,$cid"
        val t = towers.getOrPut(k) { Tower(radio, mcc, mnc, area, cid).also { it.created = time } }
        val id = binId(lat, lon)
        val s = t.bins[id]
        if (s == null) {
            t.bins[id] = Sample(lat, lon, dbm, time)
            t.updated = time
            return true
        }
        if (dbm > s.dbm) {
            s.lat = lat; s.lon = lon; s.dbm = dbm; s.time = time
            t.updated = time
            return true
        }
        return false
    }

    @Synchronized
    fun record(o: Obs, g: GpsFix, now: Long) {
        val dbm = o.dbm ?: return
        if (!o.complete) return
        if (add(o.radio, o.mcc!!, o.mnc!!, o.area!!, o.cid!!, g.lat, g.lon, dbm, now)) {
            try {
                File(dir, "samples.csv").appendText(
                    "${o.radio},${o.mcc},${o.mnc},${o.area},${o.cid},${g.lat},${g.lon},$dbm,$now\n"
                )
            } catch (e: Exception) { }
            saveCells()
            AppState.localCount.value = towers.size
        }
    }

    private fun calc(t: Tower): Known {
        val top = t.bins.values.sortedByDescending { it.dbm }.take(TOP_K)
        val best = top[0].dbm
        var sw = 0.0
        var la = 0.0
        var lo = 0.0
        for (s in top) {
            val w = 10.0.pow((s.dbm - best) / 10.0)
            sw += w
            la += w * s.lat
            lo += w * s.lon
        }
        val lat = la / sw
        val lon = lo / sw
        val r = top.maxOf { Estimator.distM(lat, lon, it.lat, it.lon) }
        val e = Edits.get("${t.mcc},${t.mnc},${t.area},${t.cid}")
        return Known(e?.lat ?: lat, e?.lon ?: lon, r.toInt().coerceIn(100, 3000))
    }

    private fun saveCells() {
        try {
            val sb = StringBuilder()
            for (t in towers.values) {
                val c = calc(t)
                val best = t.bins.values.maxOf { it.dbm }
                sb.append("${t.radio},${t.mcc},${t.mnc},${t.area},${t.cid},0,${c.lon},${c.lat},${c.range},")
                sb.append("${t.bins.size},1,${t.created / 1000},${t.updated / 1000},$best\n")
            }
            val tmp = File(dir, "unknown_cells.csv.part")
            tmp.writeText(sb.toString())
            tmp.renameTo(File(dir, "unknown_cells.csv"))
        } catch (e: Exception) { }
    }

    /** Положение, если накоплено достаточно ячеек; иначе null. */
    @Synchronized
    fun lookup(o: Obs): Known? {
        val t = towers[key(o)] ?: return null
        return if (t.bins.size >= MIN_BINS) calc(t) else null
    }

    @Synchronized
    fun info(o: Obs): String? {
        val t = towers[key(o)] ?: return null
        return if (t.bins.size >= MIN_BINS) tr(R.string.s_po_gps_zapisyam_1, t.bins.size)
        else tr(R.string.s_obuchaetsya_1_s_iz, t.bins.size, MIN_BINS)
    }

    /** Предварительное положение для вышки, которой ещё не хватает ячеек. */
    @Synchronized
    fun provisional(o: Obs): LearnPoint? {
        val t = towers[key(o)] ?: return null
        if (t.bins.size >= MIN_BINS) return null
        val c = calc(t)
        return LearnPoint(c.lat, c.lon, t.bins.size)
    }

    /** Все записанные вышки для просмотрщика истории. */
    @Synchronized
    fun snapshot(): List<LocalTower> = towers.values.map { t ->
        val c = calc(t)
        LocalTower(
            "${t.radio},${t.mcc},${t.mnc},${t.area},${t.cid}",
            "${t.radio} ${t.mcc}-${t.mnc}  ${t.area}/${t.cid}",
            t.bins.size, t.bins.size >= MIN_BINS, c.lat, c.lon, c.range, t.updated
        )
    }.sortedByDescending { it.updated }

    /** Выученные вышки (минимум MIN_BINS ячеек) в прямоугольнике, для карты. */
    @Synchronized
    fun markers(minLat: Double, maxLat: Double, minLon: Double, maxLon: Double): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        for (t in towers.values) {
            if (t.bins.size < MIN_BINS) continue
            val c = calc(t)
            if (c.lat in minLat..maxLat && c.lon in minLon..maxLon) out.add(c.lat to c.lon)
        }
        return out
    }

    @Synchronized
    fun count() = towers.size
}
