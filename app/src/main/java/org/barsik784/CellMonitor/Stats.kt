package org.barsik784.CellMonitor

import android.content.Context
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class StatsSeries(
    val labels: List<String>,
    val cell: List<Int>, val wifi: List<Int>, val ble: List<Int>,
    val km: List<Float>
)

/**
 * Статистика: сколько новых меток появилось и сколько пройдено. Выключена по умолчанию и пишется только
 * при включённом GPS. Хранится по часам в stats.csv (час, вышки, Wi-Fi, BLE, метры), открытым текстом.
 * Новая метка: впервые замеченная вышка с полным ID, впервые подтверждённая Wi-Fi или BLE точка.
 */
object Stats {
    private const val HOUR_MS = 3_600_000L
    private const val MAX_AGE_MS = 5L * 365L * 24L * HOUR_MS

    private val hours = HashMap<Long, LongArray>()   // номер часа -> [вышки, Wi-Fi, BLE, метры]
    private var dir: File? = null
    private var dirty = false
    private var lastFlush = 0L
    private var anchor: GpsFix? = null

    private fun enabled() = AppState.statsOn.value && AppState.gpsOn.value

    private fun bucket(ms: Long): LongArray = hours.getOrPut(ms / HOUR_MS) { LongArray(4) }

    @Synchronized
    fun init(ctx: Context) {
        dir = Prefs.dir(ctx)
        val f = File(dir, "stats.csv")
        if (!f.exists()) return
        val now = System.currentTimeMillis()
        try {
            f.forEachLine { line ->
                try {
                    val p = line.split(',')
                    if (p.size < 5) return@forEachLine
                    val h = p[0].toLong()
                    if (now - h * HOUR_MS > MAX_AGE_MS) return@forEachLine
                    hours[h] = longArrayOf(p[1].toLong(), p[2].toLong(), p[3].toLong(), p[4].toLong())
                } catch (e: Exception) { }
            }
        } catch (e: Exception) { }
    }

    @Synchronized
    fun addMarker(kind: String) {
        if (!enabled()) return
        val idx = when (kind) {
            "cell" -> 0
            "wifi" -> 1
            else -> 2
        }
        bucket(System.currentTimeMillis())[idx]++
        dirty = true
    }

    /**
     * Расстояние считается от последней «опорной» точки, пока смещение больше шума GPS (не меньше 10 м).
     * Так стоя на месте километры не набегают, а при медленной ходьбе не теряются.
     */
    @Synchronized
    fun onFix(f: GpsFix) {
        if (!enabled() || f.acc > 40f) return
        val a = anchor
        if (a == null) {
            anchor = f
            return
        }
        val dt = (f.time - a.time) / 1000.0
        if (dt <= 0.0 || dt > 300.0) {
            anchor = f
            return
        }
        val d = Estimator.distM(a.lat, a.lon, f.lat, f.lon)
        if (d < maxOf(10.0, f.acc.toDouble())) return
        anchor = f
        if (d / dt > 80.0) return          // скачок GPS, не движение
        bucket(f.time)[3] += Math.round(d)
        dirty = true
    }

    @Synchronized
    fun resetFix() {
        anchor = null
    }

    @Synchronized
    fun flushIfDue(now: Long, force: Boolean = false) {
        if (!dirty) return
        if (!force && now - lastFlush < 60_000L) return
        lastFlush = now
        dirty = false
        try {
            val sb = StringBuilder()
            for ((h, v) in hours) sb.append("$h,${v[0]},${v[1]},${v[2]},${v[3]}\n")
            val tmp = File(dir, "stats.csv.part")
            tmp.writeText(sb.toString())
            tmp.renameTo(File(dir, "stats.csv"))
        } catch (e: Exception) { }
    }

    /** Все часы статистики по порядку, для экспорта: (начало часа в мс, [вышки, Wi-Fi, BLE, метры]). */
    @Synchronized
    fun rows(): List<Pair<Long, LongArray>> =
        hours.entries.sortedBy { it.key }.map { it.key * HOUR_MS to it.value.copyOf() }

    private fun dayNumber(ms: Long): Long = Math.floorDiv(ms + TimeZone.getDefault().getOffset(ms), 86_400_000L)

    /** День: 24 часа, неделя: 7 дней, месяц: 30 дней, год: 12 месяцев. Последний столбец = текущий. */
    @Synchronized
    fun series(range: String): StatsSeries {
        val now = System.currentTimeMillis()
        val n = when (range) {
            "day" -> 24
            "week" -> 7
            "month" -> 30
            else -> 12
        }
        val cell = IntArray(n)
        val wifi = IntArray(n)
        val ble = IntArray(n)
        val meters = LongArray(n)
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        val curMonth = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
        val curDay = dayNumber(now)
        val curHour = now / HOUR_MS

        for ((h, v) in hours) {
            val ms = h * HOUR_MS
            val idx = when (range) {
                "day" -> n - 1 - (curHour - h).toInt()
                "week", "month" -> n - 1 - (curDay - dayNumber(ms)).toInt()
                else -> {
                    cal.timeInMillis = ms
                    n - 1 - (curMonth - (cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)))
                }
            }
            if (idx in 0 until n) {
                cell[idx] += v[0].toInt()
                wifi[idx] += v[1].toInt()
                ble[idx] += v[2].toInt()
                meters[idx] += v[3]
            }
        }

        val labels = ArrayList<String>()
        for (i in 0 until n) {
            when (range) {
                "day" -> {
                    cal.timeInMillis = (curHour - (n - 1 - i)) * HOUR_MS
                    labels.add(String.format(Locale.US, "%02d:00", cal.get(Calendar.HOUR_OF_DAY)))
                }
                "week", "month" -> {
                    cal.timeInMillis = now - (n - 1 - i) * 86_400_000L
                    labels.add(String.format(Locale.US, "%02d.%02d", cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1))
                }
                else -> {
                    cal.timeInMillis = now
                    cal.add(Calendar.MONTH, -(n - 1 - i))
                    labels.add(String.format(Locale.US, "%02d.%02d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR) % 100))
                }
            }
        }
        return StatsSeries(labels, cell.toList(), wifi.toList(), ble.toList(), meters.map { it / 1000f })
    }
}
