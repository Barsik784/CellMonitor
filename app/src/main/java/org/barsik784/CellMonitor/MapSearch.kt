package org.barsik784.CellMonitor

import android.content.Context
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile

/**
 * Поиск по объектам оффлайн-карты: улицы, здания, места, тэги. Как в Organic Maps, начинает рядом с тобой:
 * читает только ближние плитки карты и расширяет круг, если точных совпадений мало. Всю страну не трогает.
 */
object MapSearch {
    private class Place(val name: String, val tag: String, val lat: Double, val lon: Double) {
        val key = norm("$name $tag")
    }

    private const val ZOOM: Byte = 14
    private val RADII_KM = listOf(2.0, 6.0, 15.0)
    private const val MAX_CACHED = 1500

    /** Уже прочитанные плитки: повторный поиск рядом мгновенный. */
    private val tiles = java.util.concurrent.ConcurrentHashMap<Long, List<Place>>()
    @Volatile private var stamp = ""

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

    /** Ищет вокруг near; onPartial получает результаты после каждого расширения круга. */
    suspend fun search(ctx: Context, query: String, near: LatLong, onPartial: (List<MarkItem>) -> Unit) {
        val q = norm(query.trim())
        val file = MapStore.file(ctx)
        if (q.length < 2 || !file.exists()) return
        File(Prefs.dir(ctx), "search_index.tsv").delete()      // индекс всей страны больше не нужен
        val now = "${file.length()},${file.lastModified()}"
        if (now != stamp || tiles.size > MAX_CACHED) { tiles.clear(); stamp = now }
        val max = allowed(q.length)
        val found = HashMap<String, Triple<Place, Int, Double>>()
        val done = HashSet<Long>()
        val cx = MercatorProjection.longitudeToTileX(near.longitude, ZOOM)
        val cy = MercatorProjection.latitudeToTileY(near.latitude, ZOOM)
        val tileKm = 40075.0 * cos(Math.toRadians(near.latitude)) / (1 shl ZOOM.toInt())
        val map = MapFile(file)
        try {
            val box = map.boundingBox()
            val xs = MercatorProjection.longitudeToTileX(box.minLongitude, ZOOM)..MercatorProjection.longitudeToTileX(box.maxLongitude, ZOOM)
            val ys = MercatorProjection.latitudeToTileY(box.maxLatitude, ZOOM)..MercatorProjection.latitudeToTileY(box.minLatitude, ZOOM)
            for (km in RADII_KM) {
                val r = ceil(km / tileKm).toInt()
                // от центра наружу
                val ring = (-r..r).flatMap { dx -> (-r..r).map { dy -> dx to dy } }
                    .sortedBy { (dx, dy) -> dx * dx + dy * dy }
                for ((dx, dy) in ring) {
                    val x = cx + dx
                    val y = cy + dy
                    val id = x * 100_000L + y
                    if (x !in xs || y !in ys || !done.add(id)) continue
                    currentCoroutineContext().ensureActive()
                    val places = tiles[id] ?: read(map, Tile(x, y, ZOOM, 256)).also { tiles[id] = it }
                    for (p in places) {
                        val err = errors(q, p.key)
                        if (err > max) continue
                        val d = Estimator.distM(near.latitude, near.longitude, p.lat, p.lon)
                        // улица лежит в нескольких плитках: оставляем ближайший кусок
                        val same = "${p.name}|${p.tag}|${Math.round(p.lat * 100)},${Math.round(p.lon * 60)}"
                        val old = found[same]
                        if (old == null || d < old.third) found[same] = Triple(p, err, d)
                    }
                }
                onPartial(top(q, found.values))
                if (found.values.count { it.second == 0 } >= 3) break
            }
        } finally {
            map.close()
        }
    }

    private fun top(q: String, all: Collection<Triple<Place, Int, Double>>): List<MarkItem> =
        all.sortedWith(compareBy({ it.second }, { !it.first.key.startsWith(q) }, { it.third }))
            .take(30)
            .map { (p, _, d) ->
                val far = if (d >= 1000) String.format(Locale.US, "%.1f km", d / 1000) else "${d.toInt()} m"
                MarkItem("map:${p.lat},${p.lon}", p.lat, p.lon, "${p.name} · $far", p.tag)
            }

    private fun read(map: MapFile, tile: Tile): List<Place> {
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

        val data = map.readMapData(tile)
        for (p in data.pointOfInterests) add(p.tags, p.position)
        for (w in data.ways) {
            val line = w.latLongs.firstOrNull() ?: continue
            if (line.isNotEmpty()) add(w.tags, w.labelPosition ?: line[line.size / 2])
        }
        return out.values.toList()
    }
}
