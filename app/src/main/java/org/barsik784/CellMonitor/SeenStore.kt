package org.barsik784.CellMonitor

import android.content.Context
import java.io.File

/**
 * Все вышки, когда-либо замеченные телефоном (для счётчиков «за всё время»).
 * Хранится открытым текстом: seen_cells.txt, по строке на вышку.
 * Формат: C|U|P,<ключ>   C = с ID и есть в базе, U = с ID, но нет в базе, P = сосед без Cell ID.
 */
object SeenStore {
    private val keys = HashMap<String, Char>()
    private var file: File? = null

    @Synchronized
    fun init(ctx: Context) {
        val f = File(Prefs.dir(ctx), "seen_cells.txt")
        file = f
        if (f.exists()) {
            try {
                f.forEachLine { line ->
                    if (line.length > 2 && line[1] == ',') keys[line.substring(2)] = line[0]
                }
            } catch (e: Exception) { }
        }
        publish()
    }

    @Synchronized
    fun record(seen: List<Seen>) {
        var changed = false
        for (s in seen) {
            val o = s.obs
            val key: String
            val type: Char
            if (o.complete) {
                key = "${o.radio},${o.mcc},${o.mnc},${o.area},${o.cid}"
                type = if (s.known != null && !s.fromLocal) 'C' else 'U'
            } else {
                key = "${o.radio},${o.mcc ?: "?"},${o.mnc ?: "?"},${o.pci ?: "?"},${o.arfcn ?: "?"}"
                type = 'P'
            }
            if (!keys.containsKey(key)) {
                keys[key] = type
                try { file?.appendText("$type,$key\n") } catch (e: Exception) { }
                if (type != 'P') Stats.addMarker("cell")
                changed = true
            }
        }
        if (changed) publish()
    }

    /** Журнал замеченных вышек: сначала неизвестные, потом из базы, потом соседи без ID. */
    @Synchronized
    fun snapshot(): List<SeenEntry> =
        keys.entries.map { SeenEntry(it.value, it.key) }
            .sortedWith(compareBy<SeenEntry>({ "UCP".indexOf(it.type) }, { it.key }))

    private fun publish() {
        AppState.allTotal.value = keys.size
        AppState.allWithId.value = keys.values.count { it == 'C' || it == 'U' }
        AppState.allUnknown.value = keys.values.count { it == 'U' }
    }
}
