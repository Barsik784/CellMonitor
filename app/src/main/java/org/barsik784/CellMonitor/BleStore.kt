package org.barsik784.CellMonitor

import android.content.Context
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow

private const val MAX_AGE_MS = 15L * 365L * 24L * 3600L * 1000L
private const val CANDIDATE_TTL_MS = 30L * 24L * 3600L * 1000L
private const val PASS_GAP_MS = 5L * 60_000L
private const val MAX_PEAKS = 50

/** Хранилища неподвижных радиоточек. BLE и Wi-Fi используют один алгоритм, различаются пороги. */
val BleStore = PassStore("ble_passes.csv", 40.0, 500.0, 150.0, { AppState.bleMinPasses.value }, false, "ble")
val WifiStore = PassStore("wifi_passes.csv", 60.0, 800.0, 200.0, { AppState.wifiMinPasses.value }, true, "wifi")

/**
 * Точка считается неподвижной, когда ты несколько раз проехал или прошёл мимо.
 *
 * Проезд = непрерывный отрезок, пока источник слышно (паузы до 5 минут не разрывают его).
 * Для каждого проезда запоминается ПИК: где сигнал был сильнее всего.
 *  - проезд считается, только если ты сдвинулся не меньше minExtentM;
 *  - если источник слышно дольше maxExtentM пути, он едет с тобой: проезд не считается и не хранится;
 *  - пики группируются по месту (clusterM). Подтверждённое место = самая СВЕЖАЯ группа, где не меньше
 *    N проездов. Если устройство переехало (зона A, затем зона B), после N проездов в B место обновляется,
 *    а старые пики из A удаляются.
 *
 * Подтверждённые устройства компилируются в индекс меток (GroupIndex): устройства в пределах 3 м
 * показываются одной меткой. Новое подтверждение или переезд обновляет только свою ячейку индекса.
 * Файл: по строке на проезд, addr,lat,lon,rssi,time_ms[,имя сети (только Wi-Fi)], открытым текстом.
 */
class PassStore(
    private val fileName: String,
    private val minExtentM: Double,
    private val maxExtentM: Double,
    private val clusterM: Double,
    private val minPasses: () -> Int,
    private val storeNames: Boolean,
    private val kind: String
) {
    private class Peak(val lat: Double, val lon: Double, val rssi: Int, val time: Long)
    private class Cluster(
        val lat: Double, val lon: Double, val count: Int, val newest: Long, val members: List<Peak>
    )

    private class Dev {
        val peaks = ArrayList<Peak>()
        var cl: List<Cluster> = emptyList()
        var dirty = true
        var name: String? = null

        // текущий проезд
        var active = false
        var moving = false
        var curLast = 0L
        var peakRssi = -999
        var peakLat = 0.0
        var peakLon = 0.0
        var peakTime = 0L
        var minLat = 90.0
        var maxLat = -90.0
        var minLon = 180.0
        var maxLon = -180.0

        fun start() {
            active = true
            moving = false
            peakRssi = -999
            minLat = 90.0
            maxLat = -90.0
            minLon = 180.0
            maxLon = -180.0
        }

        fun touch(lat: Double, lon: Double) {
            if (lat < minLat) minLat = lat
            if (lat > maxLat) maxLat = lat
            if (lon < minLon) minLon = lon
            if (lon > maxLon) maxLon = lon
        }

        fun extentM(): Double {
            if (maxLat < minLat) return 0.0
            val midLat = (minLat + maxLat) / 2
            return hypot(
                (maxLat - minLat) * 110_540.0,
                (maxLon - minLon) * 111_320.0 * cos(Math.toRadians(midLat))
            )
        }
    }

    private val devs = HashMap<String, Dev>()
    private val index = GroupIndex()
    private var dir: File? = null
    @Volatile private var ver = 0
    private var anchorCache: List<Triple<String, Double, Double>> = emptyList()
    private var anchorVer = -1
    private var fileDirty = false

    // ───────── кластеры пиков

    private fun makeCluster(mem: List<Peak>): Cluster {
        val best = mem.maxOf { it.rssi }
        var sw = 0.0
        var la = 0.0
        var lo = 0.0
        for (p in mem) {
            val w = 10.0.pow((p.rssi - best) / 10.0)
            sw += w
            la += w * p.lat
            lo += w * p.lon
        }
        return Cluster(la / sw, lo / sw, mem.size, mem.maxOf { it.time }, mem)
    }

    /** Группы пиков от самой свежей к самой старой. */
    private fun computeClusters(peaks: List<Peak>): List<Cluster> {
        val left = peaks.sortedByDescending { it.time }.toMutableList()
        val out = ArrayList<Cluster>()
        while (left.isNotEmpty()) {
            val seed = left[0]
            val mem = left.filter { Estimator.distM(seed.lat, seed.lon, it.lat, it.lon) <= clusterM }
            left.removeAll(mem)
            out.add(makeCluster(mem))
        }
        return out
    }

    private fun clusters(d: Dev): List<Cluster> {
        if (d.dirty) {
            d.cl = computeClusters(d.peaks)
            d.dirty = false
        }
        return d.cl
    }

    /** Подтверждённое место: самая свежая группа с достаточным числом проездов. */
    private fun active(d: Dev): Cluster? {
        val n = minPasses()
        return clusters(d).firstOrNull { it.count >= n }
    }

    private fun confirmed(d: Dev) = active(d) != null

    /** Всё, что старше подтверждённого места, устарело: устройство переехало. */
    private fun pruneStale(d: Dev) {
        val cl = clusters(d)
        val n = minPasses()
        val idx = cl.indexOfFirst { it.count >= n }
        if (idx < 0 || idx + 1 >= cl.size) return
        val keep = HashSet<Peak>()
        for (i in 0..idx) keep.addAll(cl[i].members)
        d.peaks.retainAll(keep)
        d.dirty = true
        fileDirty = true
    }

    private fun reindex(addr: String, d: Dev) {
        val c = active(d)
        if (c != null && !Anchors.asleep(addr)) index.put(addr, Edits.get(addr)?.lat ?: c.lat, Edits.get(addr)?.lon ?: c.lon) else index.remove(addr)
        ver++
    }

    // ───────── загрузка и запись

    @Synchronized
    fun init(ctx: Context) {
        dir = Prefs.dir(ctx)
        val f = File(dir, fileName)
        val now = System.currentTimeMillis()
        var changed = false
        if (f.exists()) {
            try {
                f.forEachLine { line ->
                    try {
                        val p = line.split(',')
                        if (p.size < 5) return@forEachLine
                        val time = p[4].toLong()
                        if (now - time > MAX_AGE_MS) {
                            changed = true
                            return@forEachLine
                        }
                        val d = devs.getOrPut(p[0]) { Dev() }
                        d.peaks.add(Peak(p[1].toDouble(), p[2].toDouble(), p[3].toInt(), time))
                        if (storeNames && p.size >= 6 && p[5].isNotBlank()) d.name = p[5]
                    } catch (e: Exception) { }
                }
            } catch (e: Exception) { }
        }

        val iter = devs.entries.iterator()
        while (iter.hasNext()) {
            val d = iter.next().value
            d.dirty = true
            if (!confirmed(d)) {
                val before = d.peaks.size
                d.peaks.removeAll { now - it.time > CANDIDATE_TTL_MS }
                if (d.peaks.size != before) {
                    changed = true
                    d.dirty = true
                }
                if (d.peaks.isEmpty()) iter.remove()
            } else {
                pruneStale(d)
            }
        }
        if (changed || fileDirty) {
            fileDirty = false
            rewriteFile()
        }
        for ((addr, d) in devs) {
            val c = active(d)
            if (c != null && !Anchors.asleep(addr)) index.put(addr, Edits.get(addr)?.lat ?: c.lat, Edits.get(addr)?.lon ?: c.lon)
        }
        ver++
    }

    private fun lineOf(addr: String, lat: Double, lon: Double, rssi: Int, time: Long, name: String?): String {
        val base = "$addr,$lat,$lon,$rssi,$time"
        if (!storeNames) return "$base\n"
        val nm = (name ?: "").replace(',', ' ').replace('\n', ' ').replace('\r', ' ')
        return "$base,$nm\n"
    }

    private fun rewriteFile() {
        try {
            val sb = StringBuilder()
            for ((addr, d) in devs) {
                for (p in d.peaks) sb.append(lineOf(addr, p.lat, p.lon, p.rssi, p.time, d.name))
            }
            val tmp = File(dir, "$fileName.part")
            tmp.writeText(sb.toString())
            tmp.renameTo(File(dir, fileName))
        } catch (e: Exception) { }
    }

    /** Пересобирает индекс после смены порога проездов. */
    @Synchronized
    fun rebuild() {
        for ((addr, d) in devs) {
            val c = active(d)
            if (c != null && !Anchors.asleep(addr)) index.put(addr, Edits.get(addr)?.lat ?: c.lat, Edits.get(addr)?.lon ?: c.lon) else index.remove(addr)
        }
        ver++
    }

    // ───────── запись проездов

    /** Вызывать, когда источник слышно (rssi = лучший за интервал). now = момент, когда его слышали. */
    @Synchronized
    fun record(addr: String, rssi: Int, g: GpsFix, now: Long, name: String? = null) {
        val d = devs.getOrPut(addr) { Dev() }
        if (d.active && now - d.curLast > PASS_GAP_MS) finishPass(addr, d)
        if (!d.active) d.start()
        d.curLast = now
        d.touch(g.lat, g.lon)
        if (storeNames && name != null) d.name = name
        if (rssi > d.peakRssi) {
            d.peakRssi = rssi
            d.peakLat = g.lat
            d.peakLon = g.lon
            d.peakTime = now
        }
        if (d.extentM() > maxExtentM) d.moving = true
    }

    private fun finishPass(addr: String, d: Dev) {
        if (!d.moving && d.extentM() >= minExtentM && d.peakRssi > -999) {
            d.peaks.add(Peak(d.peakLat, d.peakLon, d.peakRssi, d.peakTime))
            while (d.peaks.size > MAX_PEAKS) d.peaks.removeAt(0)
            d.dirty = true
            try {
                File(dir, fileName).appendText(lineOf(addr, d.peakLat, d.peakLon, d.peakRssi, d.peakTime, d.name))
            } catch (e: Exception) { }
            val was = index.contains(addr)
            pruneStale(d)
            reindex(addr, d)
            if (!was && index.contains(addr)) Stats.addMarker(kind)
        }
        d.active = false
    }

    @Synchronized
    fun evaluate(now: Long) {
        val iter = devs.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            val d = e.value
            if (d.active && now - d.curLast > PASS_GAP_MS) finishPass(e.key, d)
            if (!d.active && d.peaks.isEmpty()) {
                index.remove(e.key)
                iter.remove()
            }
        }
        if (fileDirty) {
            fileDirty = false
            rewriteFile()
        }
    }

    // ───────── чтение

    private fun movedNote(act: Cluster, newest: Cluster?, need: Int): String =
        if (newest != null && newest !== act && newest.newest > act.newest) {
            tr(R.string.s_novoe_mesto_1_s, newest.count, need)
        } else ""

    @Synchronized
    fun info(addr: String): String? {
        val d = devs[addr] ?: return null
        val act = active(d)
        val newest = clusters(d).firstOrNull()
        val need = minPasses()
        return when {
            d.active && d.moving -> tr(R.string.s_edet_s_toboy_ne)
            act != null -> tr(R.string.s_na_karte_1_s, act.count) + movedNote(act, newest, need)
            d.active && d.extentM() < minExtentM -> tr(R.string.s_nuzhno_dvigatsya_stoya_na)
            else -> tr(R.string.s_proveryayu_1_s_iz, newest?.count ?: 0, need) + if (d.active) tr(R.string.s_idet_proezd) else ""
        }
    }

    /** Подтверждённое положение (для расчёта твоей позиции). */
    @Synchronized
    fun confirmedPos(addr: String): Pair<Double, Double>? {
        val d = devs[addr] ?: return null
        if (Anchors.asleep(addr)) return null
        val c = active(d) ?: return null
        val e = Edits.get(addr)
        return (e?.lat ?: c.lat) to (e?.lon ?: c.lon)
    }

    /** Все подтверждённые метки, включая спящие: адрес и положение. */
    @Synchronized
    fun anchors(): List<Triple<String, Double, Double>> {
        // перебираем все устройства только после изменений, а не на каждом такте скана
        if (anchorVer != ver) {
            anchorCache = devs.entries.mapNotNull { (addr, d) ->
                active(d)?.let { Triple(addr, Edits.get(addr)?.lat ?: it.lat, Edits.get(addr)?.lon ?: it.lon) }
            }
            anchorVer = ver
        }
        return anchorCache
    }

    /** Якорь сбит: забываем его проезды, дальше он должен заслужить место заново. */
    @Synchronized
    fun forget(addr: String) {
        if (devs.remove(addr) == null) return
        index.remove(addr)
        ver++
        rewriteFile()
    }

    /** Положение для журнала: подтверждённое, а если его нет, то по самому свежему месту. */
    @Synchronized
    fun positionOf(addr: String): Pair<Double, Double>? {
        val d = devs[addr] ?: return null
        val c = active(d) ?: clusters(d).firstOrNull() ?: return null
        val e = Edits.get(addr)
        return (e?.lat ?: c.lat) to (e?.lon ?: c.lon)
    }

    /** Применить ручную правку к метке на карте. */
    @Synchronized
    fun refresh(addr: String) {
        devs[addr]?.let { reindex(addr, it) }
    }

    /** Метки для видимой области карты: сгруппированные, не больше limit. */
    @Synchronized
    fun markers(minLat: Double, maxLat: Double, minLon: Double, maxLon: Double, limit: Int): List<BlePoint> =
        index.query(minLat, maxLat, minLon, maxLon, limit).map { BlePoint(it.lat, it.lon, it.members.size) }

    /** Без замка: поток интерфейса не должен ждать, пока перебираются тысячи устройств. */
    fun version() = ver

    @Synchronized
    fun snapshot(): List<LocalBle> = devs.entries.mapNotNull { e ->
        val d = e.value
        val act = active(d)
        val newest = clusters(d).firstOrNull()
        val need = minPasses()
        when {
            act != null -> LocalBle(
                e.key, act.count, tr(R.string.s_na_karte_1_s, act.count) + movedNote(act, newest, need),
                act.lat, act.lon, act.newest, d.name
            )
            newest != null -> LocalBle(
                e.key, newest.count,
                tr(R.string.s_proveryayu_1_s_iz, newest.count, need) + if (d.active) tr(R.string.s_idet_proezd) else "",
                newest.lat, newest.lon, newest.newest, d.name
            )
            d.active && !d.moving && d.peakRssi > -999 && d.extentM() >= minExtentM ->
                LocalBle(e.key, 0, tr(R.string.s_idet_pervyy_proezd), d.peakLat, d.peakLon, d.curLast, d.name)
            else -> null
        }
    }.map { b -> Edits.get(b.addr)?.let { b.copy(lat = it.lat, lon = it.lon) } ?: b }.sortedWith(
        compareByDescending<LocalBle> { confirmedPos(it.addr) != null }.thenByDescending { it.updated }
    )

    /** Число устройств с подтверждённым положением. */
    @Synchronized
    fun count() = index.size()
}
