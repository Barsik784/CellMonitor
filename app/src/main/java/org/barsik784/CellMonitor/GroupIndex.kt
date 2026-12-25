package org.barsik784.CellMonitor

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/** Одна сгруппированная метка: устройства, лежащие в пределах mergeM друг от друга, рисуются одной точкой. */
class MarkerGroup(var lat: Double, var lon: Double) {
    val members = HashMap<String, DoubleArray>()   // адрес -> [lat, lon]
}

/**
 * Индекс скомпилированных меток. Плитки по 250 м: добавление, перенос и удаление одного устройства
 * затрагивают только соседние плитки (обновление локальное, а не по всей базе), выборка для карты
 * читает только плитки в видимой области.
 */
class GroupIndex(private val tileM: Double = 250.0, private val mergeM: Double = 3.0) {
    private val tiles = HashMap<Long, ArrayList<MarkerGroup>>()
    private val byAddr = HashMap<String, MarkerGroup>()

    private fun ix(lat: Double) = floor(lat * 110_540.0 / tileM).toLong()
    private fun iy(lat: Double, lon: Double) = floor(lon * 111_320.0 * cos(Math.toRadians(lat)) / tileM).toLong()
    private fun key(x: Long, y: Long) = x * 1_000_000L + y

    private fun distM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * 110_540.0
        val dx = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
        return hypot(dx, dy)
    }

    private fun attach(g: MarkerGroup) {
        tiles.getOrPut(key(ix(g.lat), iy(g.lat, g.lon))) { ArrayList() }.add(g)
    }

    private fun detach(g: MarkerGroup) {
        val k = key(ix(g.lat), iy(g.lat, g.lon))
        val l = tiles[k]
        if (l != null) {
            l.remove(g)
            if (l.isEmpty()) tiles.remove(k)
        }
    }

    private fun recenter(g: MarkerGroup) {
        var la = 0.0
        var lo = 0.0
        for (m in g.members.values) {
            la += m[0]
            lo += m[1]
        }
        g.lat = la / g.members.size
        g.lon = lo / g.members.size
    }

    fun put(addr: String, lat: Double, lon: Double) {
        remove(addr)
        val kx = ix(lat)
        val ky = iy(lat, lon)
        var best: MarkerGroup? = null
        var bestD = mergeM
        for (dx in -1..1) {
            for (dy in -1..1) {
                val l = tiles[key(kx + dx, ky + dy)] ?: continue
                for (g in l) {
                    val d = distM(g.lat, g.lon, lat, lon)
                    if (d <= bestD) {
                        bestD = d
                        best = g
                    }
                }
            }
        }
        val g = best
        if (g == null) {
            val ng = MarkerGroup(lat, lon)
            ng.members[addr] = doubleArrayOf(lat, lon)
            byAddr[addr] = ng
            attach(ng)
        } else {
            detach(g)
            g.members[addr] = doubleArrayOf(lat, lon)
            recenter(g)
            byAddr[addr] = g
            attach(g)
        }
    }

    fun remove(addr: String) {
        val g = byAddr.remove(addr) ?: return
        detach(g)
        g.members.remove(addr)
        if (g.members.isNotEmpty()) {
            recenter(g)
            attach(g)
        }
    }

    /** Группы в прямоугольнике. Если область слишком велика (отдалённый масштаб), возвращает пусто. */
    fun query(minLat: Double, maxLat: Double, minLon: Double, maxLon: Double, limit: Int): List<MarkerGroup> {
        val out = ArrayList<MarkerGroup>()
        val midLat = (minLat + maxLat) / 2
        val x0 = ix(minLat) - 1
        val x1 = ix(maxLat) + 1
        val y0 = iy(midLat, minLon) - 1
        val y1 = iy(midLat, maxLon) + 1
        if ((x1 - x0 + 1) * (y1 - y0 + 1) > 4000L) return out
        for (x in x0..x1) {
            for (y in y0..y1) {
                val l = tiles[key(x, y)] ?: continue
                for (g in l) {
                    if (g.lat in minLat..maxLat && g.lon in minLon..maxLon) {
                        out.add(g)
                        if (out.size >= limit) return out
                    }
                }
            }
        }
        return out
    }

    fun contains(addr: String) = byAddr.containsKey(addr)

    fun size() = byAddr.size
}
