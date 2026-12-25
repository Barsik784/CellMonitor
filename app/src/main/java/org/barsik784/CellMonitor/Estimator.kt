package org.barsik784.CellMonitor

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Pt(val lat: Double, val lon: Double, val range: Int)

/**
 * Позиция по вышкам, к которым телефон подключался за последние N секунд.
 *  - 1 вышка: позиция = вышка, радиус = её range из базы (300..10000 м).
 *  - 2+ вышки: позиция = середина (среднее координат).
 *    X = расстояние от середины до самой дальней вышки (минимум 300 м);
 *    область возможного положения = пересечение кругов радиуса X вокруг всех вышек,
 *    radius = самая дальняя точка этой области от середины.
 */
object Estimator {

    fun estimate(pts: List<Pt>): Estimate? {
        if (pts.isEmpty()) return null
        if (pts.size == 1) {
            val p = pts[0]
            return Estimate(p.lat, p.lon, p.range.coerceIn(300, 10_000).toDouble(), 1)
        }

        val lat0 = pts.map { it.lat }.average()
        val lon0 = pts.map { it.lon }.average()
        val mx = 111_320.0 * cos(lat0 * PI / 180.0)
        val my = 110_540.0
        val xs = pts.map { (it.lon - lon0) * mx }
        val ys = pts.map { (it.lat - lat0) * my }

        val cx = xs.average()
        val cy = ys.average()
        val x = max(300.0, pts.indices.maxOf { hypot(xs[it] - cx, ys[it] - cy) })

        val n = 50
        val step = 2 * x / n
        var rmax = step
        for (ix in 0..n) {
            val px = cx - x + ix * step
            for (iy in 0..n) {
                val py = cy - x + iy * step
                var ok = true
                for (i in pts.indices) {
                    if (hypot(px - xs[i], py - ys[i]) > x) { ok = false; break }
                }
                if (ok) rmax = max(rmax, hypot(px - cx, py - cy))
            }
        }
        return Estimate(lat0 + cy / my, lon0 + cx / mx, rmax, pts.size)
    }

    const val WIFI_R = 40.0   // радиус слышимости Wi-Fi точки, м
    const val BLE_R = 10.0    // радиус слышимости BLE метки, м

    /**
     * Уточнение позиции по известным источникам одного типа. Ты находишься не дальше r от каждого из них.
     * Если уже есть грубая оценка (anchor), берутся только источники, которые ей не противоречат.
     * Самый сильный сигнал задаёт центр, к нему добавляются остальные в пределах 2r; позиция = середина
     * пересечения кругов радиуса r, радиус = самая дальняя точка пересечения. Пусто, если подходящих нет.
     */
    fun refine(points: List<WPt>, r: Double, anchor: Estimate?, src: String): Estimate? {
        if (points.isEmpty()) return null
        var pts = points
        if (anchor != null) {
            pts = pts.filter { distM(anchor.lat, anchor.lon, it.lat, it.lon) <= anchor.radius + r }
            if (pts.isEmpty()) return null
        }
        val sorted = pts.sortedByDescending { it.rssi }
        val seed = sorted[0]
        val group = sorted.filter { distM(seed.lat, seed.lon, it.lat, it.lon) <= 2 * r }
        if (group.size == 1) return Estimate(seed.lat, seed.lon, r, 1, src)

        val mx = 111_320.0 * cos(seed.lat * PI / 180.0)
        val my = 110_540.0
        val xs = group.map { (it.lon - seed.lon) * mx }
        val ys = group.map { (it.lat - seed.lat) * my }
        val n = 40
        val step = 2 * r / n
        val feasible = ArrayList<DoubleArray>()
        var sx = 0.0
        var sy = 0.0
        for (ix in 0..n) {
            val px = -r + ix * step
            for (iy in 0..n) {
                val py = -r + iy * step
                var ok = true
                for (i in group.indices) {
                    if (hypot(px - xs[i], py - ys[i]) > r) { ok = false; break }
                }
                if (ok) {
                    feasible.add(doubleArrayOf(px, py))
                    sx += px
                    sy += py
                }
            }
        }
        if (feasible.isEmpty()) return Estimate(seed.lat, seed.lon, r, 1, src)
        val cx = sx / feasible.size
        val cy = sy / feasible.size
        var rad = step
        for (f in feasible) rad = max(rad, hypot(f[0] - cx, f[1] - cy))
        return Estimate(seed.lat + cy / my, seed.lon + cx / mx, rad, group.size, src)
    }

    /** Чем точнее источник, тем выше ранг: Cell = 1, Wi-Fi = 2, BLE = 3. */
    fun rank(e: Estimate): Int = when {
        e.src.contains("BLE") -> 3
        e.src.contains("Wi-Fi") -> 2
        else -> 1
    }

    private fun join(a: String, b: String) = if (a.isEmpty()) b else "$a+$b"

    /** Cell задаёт грубую область, Wi-Fi уточняет, BLE уточняет ещё точнее. Хватает любого одного источника. */
    fun fuse(cell: Estimate?, wifi: List<WPt>, ble: List<WPt>): Estimate? {
        var cur: Estimate? = cell?.copy(src = "Cell")
        var src = if (cell != null) "Cell" else ""
        refine(wifi, WIFI_R, cur, join(src, "Wi-Fi"))?.let { cur = it; src = it.src }
        refine(ble, BLE_R, cur, join(src, "BLE"))?.let { cur = it; src = it.src }
        return cur
    }

    /** Расстояние между точками в метрах. */
    fun distM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_008.8
        val p1 = lat1 * PI / 180.0
        val p2 = lat2 * PI / 180.0
        val dp = p2 - p1
        val dl = (lon2 - lon1) * PI / 180.0
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
