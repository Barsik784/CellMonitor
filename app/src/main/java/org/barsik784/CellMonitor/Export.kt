package org.barsik784.CellMonitor

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Что можно экспортировать. geo = у записей есть координаты. */
enum class ExportSet(val file: String, val group: String, val title: String, val geo: Boolean) {
    WIFI_MAP("wifi_points", "Wi-Fi", tr(R.string.exp_position), true),
    WIFI_LOG("wifi_log", "Wi-Fi", tr(R.string.exp_log), true),
    BLE_MAP("ble_points", "BLE", tr(R.string.exp_position), true),
    BLE_LOG("ble_log", "BLE", tr(R.string.exp_log), true),
    CELL_ALL("cells_all", "Cell", tr(R.string.exp_all), true),
    CELL_READY("cells_ready", "Cell", tr(R.string.exp_ready), true),
    CELL_DB("cells_csv", "Cell", tr(R.string.exp_csv), true),
    TRACKS("tracks", "", tr(R.string.exp_tracks), true),
    STATS("stats", "", tr(R.string.s_statistika_po_chasam), false)
}

enum class ExportFormat(val ext: String, val title: String, val geoOnly: Boolean) {
    CSV("csv", "CSV", false),
    JSON("json", "JSON", false),
    TXT("txt", "TXT", false),
    GEOJSON("geojson", "GeoJSON", true),
    KML("kml", "KML", true),
    GPX("gpx", "GPX", true)
}

object Export {
    /** Порядок значений в строке совпадает с cols. lat/lon лежат в колонках с этими именами. */
    private class Table(val cols: List<String>, val rows: List<List<Any?>>)

    private fun date(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(ms))

    private fun table(set: ExportSet): Table = when (set) {
        ExportSet.CELL_ALL -> allCells()
        ExportSet.CELL_READY -> Table(
            listOf("cell", "points", "lat", "lon", "range_m", "updated"),
            UnknownStore.snapshot().filter { it.ready }.map {
                listOf(it.key, it.bins, it.lat, it.lon, it.range, date(it.updated))
            }
        )
        ExportSet.CELL_DB -> Table(
            listOf("radio", "mcc", "net", "area", "cell", "lat", "lon", "range_m"),
            CellDb.get(Strings.ctx).all()
        )
        ExportSet.BLE_MAP -> points(BleStore.snapshot())
        ExportSet.WIFI_MAP -> points(WifiStore.snapshot())
        ExportSet.BLE_LOG -> log(BleLog.snapshot(BleStore, Int.MAX_VALUE))
        ExportSet.WIFI_LOG -> log(WifiLog.snapshot(WifiStore, Int.MAX_VALUE))
        ExportSet.TRACKS -> Table(
            listOf("name", "time", "lat", "lon", "accuracy_m"),
            TrackRec.all().map { (n, f) -> listOf(n, date(f.time), f.lat, f.lon, f.acc) }
        )
        ExportSet.STATS -> Table(
            listOf("hour", "new_cells", "new_wifi", "new_ble", "meters"),
            Stats.rows().map { (ms, v) -> listOf(date(ms), v[0], v[1], v[2], v[3]) }
        )
    }

    /** Все замеченные и выученные вышки; координаты из своих данных или из базы, если известны. */
    private fun allCells(): Table {
        val learned = UnknownStore.snapshot().associateBy { it.key }
        val seen = SeenStore.snapshot().associateBy { it.key }
        val db = CellDb.get(Strings.ctx)
        val rows = (seen.keys + learned.keys).map { key ->
            val l = learned[key]
            val p = key.split(',')
            val known = if (l != null || p.size != 5) null else {
                val mcc = p[1].toIntOrNull()
                val net = p[2].toIntOrNull()
                val area = p[3].toIntOrNull()
                val cell = p[4].toLongOrNull()
                if (mcc == null || net == null || area == null || cell == null) null
                else db.lookup(mcc, net, area, cell)
            }
            val status = when {
                l != null -> if (l.ready) "ready" else "learning"
                known != null -> "in_database"
                else -> "no_position"
            }
            listOf<Any?>(key, status, l?.lat ?: known?.lat, l?.lon ?: known?.lon)
        }
        return Table(listOf("cell", "status", "lat", "lon"), rows)
    }

    private fun points(list: List<LocalBle>) = Table(
        listOf("address", "name", "status", "passes", "lat", "lon", "updated"),
        list.map { listOf(it.addr, it.name, it.status, it.bins, it.lat, it.lon, date(it.updated)) }
    )

    private fun log(s: LogSnapshot) = Table(
        listOf("address", "name", "first_heard", "last_heard", "hits", "max_rssi", "status", "lat", "lon", "position_of"),
        s.rows.map {
            val of = if (it.lat == null) null else if (it.devicePos) "device" else "phone"
            listOf(it.addr, it.name, date(it.first), date(it.last), it.hits, it.maxRssi, it.status, it.lat, it.lon, of)
        }
    )

    /** Имя файла по выбору: один набор = один файл, несколько = ZIP-архив. */
    fun fileName(sets: List<ExportSet>, format: ExportFormat): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return if (sets.size == 1) "cellmonitor_${sets[0].file}_$day.${format.ext}"
        else "cellmonitor_${day}_${format.ext}.zip"
    }

    /** Пишет выбранные наборы в поток и возвращает число записей. */
    fun write(out: OutputStream, sets: List<ExportSet>, format: ExportFormat): Int {
        var total = 0
        fun bytes(set: ExportSet): ByteArray {
            var t = table(set)
            if (format.geoOnly) {     // в геоформаты идут только записи с координатами
                val la = t.cols.indexOf("lat")
                val lo = t.cols.indexOf("lon")
                t = Table(t.cols, t.rows.filter { it[la] != null && it[lo] != null })
            }
            total += t.rows.size
            return render(t, format).toByteArray(Charsets.UTF_8)
        }
        if (sets.size == 1) {
            out.write(bytes(sets[0]))
        } else {
            val zip = ZipOutputStream(out)
            for (set in sets) {
                zip.putNextEntry(ZipEntry("${set.file}.${format.ext}"))
                zip.write(bytes(set))
                zip.closeEntry()
            }
            zip.finish()
        }
        return total
    }

    private fun render(t: Table, format: ExportFormat): String = when (format) {
        ExportFormat.CSV -> csv(t)
        ExportFormat.JSON -> json(t)
        ExportFormat.TXT -> txt(t)
        ExportFormat.GEOJSON -> geoJson(t)
        ExportFormat.KML -> kml(t)
        ExportFormat.GPX -> gpx(t)
    }

    /** Название Wi-Fi задаёт кто угодно: не даём таблицам принять его за формулу. */
    private fun csvCell(v: Any?): String {
        var s = v?.toString() ?: ""
        if (v is String && s.isNotEmpty() && s[0] in "=+-@") s = "'$s"
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${s.replace("\"", "\"\"")}\"" else s
    }

    private fun csv(t: Table) = buildString {
        append(t.cols.joinToString(",")).append('\n')
        for (r in t.rows) append(r.joinToString(",") { csvCell(it) }).append('\n')
    }

    private fun obj(t: Table, r: List<Any?>) = JSONObject().apply {
        t.cols.forEachIndexed { i, c -> put(c, r[i] ?: JSONObject.NULL) }
    }

    private fun json(t: Table): String {
        val a = JSONArray()
        for (r in t.rows) a.put(obj(t, r))
        return a.toString(2)
    }

    private fun txt(t: Table) = buildString {
        for (r in t.rows) {
            t.cols.forEachIndexed { i, c ->
                val v = r[i]?.toString()?.replace('\n', ' ')?.replace('\r', ' ')
                if (!v.isNullOrEmpty()) append(c).append(": ").append(v).append('\n')
            }
            append('\n')
        }
    }

    private fun geoJson(t: Table): String {
        val la = t.cols.indexOf("lat")
        val lo = t.cols.indexOf("lon")
        val features = JSONArray()
        for (r in t.rows) {
            val geometry = JSONObject().put("type", "Point")
                .put("coordinates", JSONArray().put(r[lo]).put(r[la]))
            features.put(JSONObject().put("type", "Feature").put("geometry", geometry).put("properties", obj(t, r)))
        }
        return JSONObject().put("type", "FeatureCollection").put("features", features).toString(2)
    }

    private fun xml(s: String) = s
        .filter { it >= ' ' || it == '\n' || it == '\t' }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Подпись точки: название сети, если есть, иначе первая колонка (адрес или вышка). */
    private fun title(t: Table, r: List<Any?>): String {
        val n = t.cols.indexOf("name")
        return xml((if (n >= 0) r[n]?.toString() else null) ?: r[0].toString())
    }

    private fun details(t: Table, r: List<Any?>) =
        xml(t.cols.indices.filter { r[it] != null }.joinToString("\n") { "${t.cols[it]}: ${r[it]}" })

    private fun kml(t: Table) = buildString {
        val la = t.cols.indexOf("lat")
        val lo = t.cols.indexOf("lon")
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        for (r in t.rows) {
            append("<Placemark><name>").append(title(t, r)).append("</name><description>").append(details(t, r))
            append("</description><Point><coordinates>").append(r[lo]).append(',').append(r[la])
            append("</coordinates></Point></Placemark>\n")
        }
        append("</Document>\n</kml>\n")
    }

    private fun gpx(t: Table) = buildString {
        val la = t.cols.indexOf("lat")
        val lo = t.cols.indexOf("lon")
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"CellMonitor\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (r in t.rows) {
            append("<wpt lat=\"").append(r[la]).append("\" lon=\"").append(r[lo]).append("\"><name>")
            append(title(t, r)).append("</name><desc>").append(details(t, r)).append("</desc></wpt>\n")
        }
        append("</gpx>\n")
    }
}
