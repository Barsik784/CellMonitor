package org.barsik784.CellMonitor

import android.content.Context
import java.io.File

/**
 * Проверка якорей (подтверждённых BLE и Wi-Fi меток). Три исхода:
 *  - активен;
 *  - спит: ты был вплотную к нему в MISS_DAYS разных дней и не услышал. Не на карте, просыпается, когда услышан;
 *  - сбит: услышан там, где он стоять не может (GPS далеко или вышки не сходятся). Удаляется и зарабатывается заново.
 * Метки с ручной правкой не сбиваются. Файл anchors.tsv: адрес, спит, дни промахов, вышки рядом с якорем.
 */
object Anchors {
    private class State {
        var asleep = false
        val days = LinkedHashSet<Long>()
        val towers = LinkedHashSet<String>()
        var lastHeard = 0L
        var lastTick = 0L
        var missMs = 0L
    }

    private const val MISS_MS = 120_000L
    private const val MISS_DAYS = 3
    private const val MAX_TOWERS = 16

    private val map = HashMap<String, State>()
    private var file: File? = null
    private var dirty = false
    private var savedAt = 0L

    @Volatile var version = 0
        private set

    @Synchronized
    fun init(ctx: Context) {
        val f = File(Prefs.dir(ctx), "anchors.tsv")
        file = f
        if (!f.exists()) return
        try {
            f.forEachLine { line ->
                val p = line.split('\t')
                if (p.size < 4) return@forEachLine
                val s = State()
                s.asleep = p[1] == "1"
                p[2].split(';').mapNotNullTo(s.days) { it.toLongOrNull() }
                p[3].split(';').filterTo(s.towers) { it.isNotEmpty() }
                map[p[0]] = s
            }
        } catch (e: Exception) { }
    }

    @Synchronized
    fun asleep(addr: String): Boolean = map[addr]?.asleep == true

    /**
     * Вызывается на каждом такте скана. heard = что слышно сейчас; canMiss = сканер действительно слышит всё
     * (только тогда «не услышал» что-то значит).
     */
    fun check(store: PassStore, ble: Boolean, heard: Set<String>, canMiss: Boolean, now: Long) {
        val g = AppState.gps.value?.takeIf { now - it.time <= 10_000L }
        val towers = AppState.tracks.value
        val visible = towers.map { it.key.substringAfter(',') }.toSet()
        val near = if (ble) 100.0 else 200.0          // GPS подтверждает: это то самое место
        val far = if (ble) 250.0 else 400.0           // дальше этого источник не услышать
        val close = if (ble) 10.0 else 40.0           // вплотную: не услышать уже подозрительно
        val changed = ArrayList<String>()
        val knocked = ArrayList<String>()

        for ((addr, lat, lon) in store.anchors()) {
            synchronized(this) {
                val s = map.getOrPut(addr) { State() }
                val d = g?.let { Estimator.distM(lat, lon, it.lat, it.lon) }
                val tick = if (s.lastTick == 0L) 0L else (now - s.lastTick).coerceIn(0L, 10_000L)
                s.lastTick = now
                if (addr in heard) {
                    s.lastHeard = now
                    val isNear = g != null && d != null && g.acc <= 30f && d <= near
                    val isFar = g != null && d != null && g.acc <= 50f && d - g.acc > far
                    // все видимые вышки физически далеко от якоря, и ни одна не знакома
                    val towerConflict = !isNear && towers.isNotEmpty() && visible.none { it in s.towers } &&
                        towers.all { Estimator.distM(lat, lon, it.lat, it.lon) > maxOf(it.range, 1500) + 500 }
                    if ((isFar || towerConflict) && Edits.get(addr) == null) {
                        knocked.add(addr)
                        map.remove(addr)
                        dirty = true
                    } else {
                        if (s.asleep) {
                            s.asleep = false
                            changed.add(addr)
                            dirty = true
                        }
                        if (s.days.isNotEmpty() || s.missMs > 0) {
                            s.days.clear()
                            s.missMs = 0
                            dirty = true
                        }
                        if (isNear) {
                            for (t in visible) if (s.towers.size < MAX_TOWERS && s.towers.add(t)) dirty = true
                        }
                    }
                } else if (canMiss && !s.asleep && g != null && d != null && g.acc <= close && d <= close &&
                    now - s.lastHeard > MISS_MS
                ) {
                    s.missMs += tick
                    if (s.missMs >= MISS_MS && s.days.add(now / 86_400_000L)) {
                        dirty = true
                        if (s.days.size >= MISS_DAYS) {
                            s.asleep = true
                            changed.add(addr)
                        }
                    }
                }
            }
        }

        // хранилище меняем вне своего замка, чтобы два замка не ждали друг друга
        knocked.forEach { store.forget(it) }
        changed.forEach { store.refresh(it) }
        if (knocked.isNotEmpty() || changed.isNotEmpty()) version++
        save(now, knocked.isNotEmpty() || changed.isNotEmpty())
    }

    @Synchronized
    private fun save(now: Long, force: Boolean) {
        if (!dirty || (!force && now - savedAt < 60_000L)) return
        dirty = false
        savedAt = now
        try {
            val text = map.entries.filter { it.value.asleep || it.value.days.isNotEmpty() || it.value.towers.isNotEmpty() }
                .joinToString("") { (addr, s) ->
                    "$addr\t${if (s.asleep) 1 else 0}\t${s.days.joinToString(";")}\t${s.towers.joinToString(";")}\n"
                }
            file?.writeText(text)
        } catch (e: Exception) { }
    }
}
