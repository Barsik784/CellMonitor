package org.barsik784.CellMonitor

import android.content.Context
import java.io.File
import java.text.Normalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile

/**
 * Поиск по объектам оффлайн-карты: улицы, здания, места, тэги. Индекс строится один раз на каждую карту
 * в фоне и сохраняется в search_index.tsv (первая строка: размер и дата карты).
 */
object MapSearch {
    private class Place(val name: String, val tag: String, val lat: Double, val lon: Double) {
        val key = norm("$name $tag")
    }

    /** -1: индекс не строится; 0..100: сколько готово. */
    val progress = MutableStateFlow(-1)

    @Volatile private var places: List<Place> = emptyList()
    private var loadedStamp = ""
    private var busy = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val TAG_KEYS = setOf("amenity", "shop", "tourism", "leisure", "historic", "railway", "place")

    /** Русские слова для частых тэгов. */
    private val RU = mapOf(
        "pharmacy" to "аптека", "fuel" to "заправка", "cafe" to "кафе", "restaurant" to "ресторан",
        "supermarket" to "супермаркет магазин", "school" to "школа", "hospital" to "больница",
        "bank" to "банк", "atm" to "банкомат", "parking" to "парковка", "hotel" to "отель гостиница",
        "post_office" to "почта", "police" to "полиция", "station" to "станция вокзал",
        "fast_food" to "фастфуд", "toilets" to "туалет", "museum" to "музей", "bus_stop" to "остановка"
    )

    private val MARKS = Regex("\\p{Mn}+")

    /** Без регистра и диакритики: «Brīvības» находится по «brivibas». */
    fun norm(s: String): String =
        MARKS.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "")

    /** Сколько букв можно перепутать, пропустить или добавить. */
    fun allowed(length: Int) = when {
        length <= 3 -> 0
        length <= 6 -> 1
        length <= 10 -> 2
        else -> 3
    }

    /** Наименьшее число правок, чтобы запрос q нашёлся где-то внутри text. */
    fun errors(q: String, text: String): Int {
        if (text.contains(q)) return 0
        val row = IntArray(q.length + 1) { it }
        var best = q.length
        for (c in text) {
            var diag = 0
            for (i in 1..q.length) {
                val up = row[i]
                row[i] = minOf(diag + if (q[i - 1] == c) 0 else 1, up + 1, row[i - 1] + 1)
                diag = up
            }
            best = minOf(best, row[q.length])
        }
        return best
    }

    fun search(query: String, near: LatLong, limit: Int = 8): List<MarkItem> {
        val q = norm(query.trim())
        if (q.length < 2) return emptyList()
        val max = allowed(q.length)
        return places.mapNotNull { p ->
            val e = errors(q, p.key)
            if (e > max) null else Triple(p, e, Estimator.distM(near.latitude, near.longitude, p.lat, p.lon))
        }
            .sortedWith(compareBy({ it.second }, { !it.first.key.startsWith(q) }, { it.third }))
            .take(limit)
            .map { (p, _, d) ->
                val far = if (d >= 1000) "${(d / 1000).toInt()} km" else "${d.toInt()} m"
                MarkItem("map:${p.lat},${p.lon}", p.lat, p.lon, "${p.name} · $far", p.tag)
            }
    }

    /** Готовит индекс для текущей карты: читает готовый или строит новый. */
    @Synchronized
    fun prepare(ctx: Context) {
        val map = MapStore.file(ctx)
        if (busy || !map.exists()) return
        val stamp = "${map.length()},${map.lastModified()}"
        if (stamp == loadedStamp) return
        busy = true
        val cache = File(Prefs.dir(ctx), "search_index.tsv")
        scope.launch {
            try {
                val lines = if (cache.exists()) cache.readLines() else emptyList()
                places = if (lines.firstOrNull() == stamp) {
                    lines.drop(1).mapNotNull { line ->
                        val p = line.split('\t')
                        if (p.size < 4) null else Place(p[0], p[1], p[2].toDouble(), p[3].toDouble())
                    }
                } else build(map).also { list ->
                    cache.writeText(stamp + "\n" + list.joinToString("") { "${it.name}\t${it.tag}\t${it.lat}\t${it.lon}\n" })
                }
                loadedStamp = stamp
            } catch (e: Exception) {
                AppState.message.value = "${e.message}"
            } finally {
                progress.value = -1
                busy = false
            }
        }
    }

    private fun build(file: File): List<Place> {
        val zoom: Byte = 14
        val map = MapFile(file)
        // один объект встречается во многих плитках: оставляем по одному на квадрат примерно 1 км
        val out = HashMap<String, Place>()

        fun add(tags: List<Tag>, pos: LatLong) {
            var name: String? = null
            var kind = ""
            for (t in tags) {
                if (t.key == "name") {
                    // в файле карты варианты на разных языках разделены \r и \b
                    name = t.value.split('\r').joinToString(" / ") { it.substringAfter('\b') }
                } else if (t.key in TAG_KEYS || (t.key == "highway" && t.value == "bus_stop")) {
                    kind = "${t.value} ${RU[t.value] ?: ""}".trim()
                }
            }
            val n = (name ?: kind).replace('\t', ' ').replace('\n', ' ')
            if (n.isBlank()) return
            val cell = "${Math.round(pos.latitude * 100)},${Math.round(pos.longitude * 60)}"
            // безымянные объекты (аптека без названия) не схлопываем по всему квадрату
            val key = if (name == null) "$n ${pos.latitude},${pos.longitude}" else "$n $kind $cell"
            out.getOrPut(key) { Place(n, kind, pos.latitude, pos.longitude) }
        }

        try {
            val box = map.boundingBox()
            val x0 = MercatorProjection.longitudeToTileX(box.minLongitude, zoom)
            val x1 = MercatorProjection.longitudeToTileX(box.maxLongitude, zoom)
            val y0 = MercatorProjection.latitudeToTileY(box.maxLatitude, zoom)
            val y1 = MercatorProjection.latitudeToTileY(box.minLatitude, zoom)
            for (x in x0..x1) {
                progress.value = (x - x0) * 100 / (x1 - x0 + 1)
                for (y in y0..y1) {
                    val data = map.readMapData(Tile(x, y, zoom, 256))
                    for (p in data.pointOfInterests) add(p.tags, p.position)
                    for (w in data.ways) {
                        val line = w.latLongs.firstOrNull() ?: continue
                        if (line.isNotEmpty()) add(w.tags, w.labelPosition ?: line[line.size / 2])
                    }
                }
            }
        } finally {
            map.close()
        }
        return out.values.toList()
    }
}
