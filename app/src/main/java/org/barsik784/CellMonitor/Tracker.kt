package org.barsik784.CellMonitor

/**
 * Цепочка вышек (с известными координатами), которые телефон видел с полным ID.
 * Каждая помнит время последнего появления. Из оценки позиции выбывают:
 *  - вышки, не появлявшиеся дольше ttl (по умолчанию 3 минуты);
 *  - самые старые, если вышек больше maxN (по умолчанию 5), чтобы при движении старое не сбивало.
 * Цвет: сейчас = 0 (зелёный), предыдущая = 1 (жёлтый), потом 2 (оранжевый), дальше 3 (красный).
 */
object Tracker {
    private const val CURRENT_MS = 5_000L

    private class T(
        val key: String, val label: String,
        val lat: Double, val lon: Double, val range: Int, var last: Long
    )

    private val tracks = LinkedHashMap<String, T>()

    @Synchronized
    fun reset() = tracks.clear()

    @Synchronized
    fun update(seen: List<Seen>, now: Long, ttlMs: Long, maxN: Int): List<TrackPoint> {
        for (s in seen) {
            val k = s.known ?: continue
            val o = s.obs
            val key = "${o.radio},${o.mcc},${o.mnc},${o.area},${o.cid}"
            val t = tracks[key]
            if (t == null) tracks[key] = T(key, "${o.radio} ${o.cid}", k.lat, k.lon, k.range, now)
            else t.last = now
        }
        tracks.values.removeAll { now - it.last > ttlMs }

        val sorted = tracks.values.sortedByDescending { it.last }
        if (sorted.size > maxN) sorted.drop(maxN).forEach { tracks.remove(it.key) }

        var rank = 0
        return sorted.take(maxN).map { t ->
            val age = now - t.last
            val level = if (age <= CURRENT_MS) 0 else { rank++; minOf(rank, 3) }
            TrackPoint(t.key, t.label, t.lat, t.lon, t.range, level, (age / 1000).toInt())
        }
    }
}
