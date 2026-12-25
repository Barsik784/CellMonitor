package org.barsik784.CellMonitor

import kotlin.math.abs

/** Последние GPS-точки (около 7 минут). Wi-Fi результаты приходят с задержкой, а положение нужно на момент скана. */
object GpsTrail {
    private val fixes = ArrayDeque<GpsFix>()

    @Synchronized
    fun add(f: GpsFix) {
        fixes.addLast(f)
        while (fixes.size > 200) fixes.removeFirst()
    }

    /** Ближайшая по времени точка, если она не дальше maxDiffMs от нужного момента. */
    @Synchronized
    fun at(timeMs: Long, maxDiffMs: Long = 15_000L): GpsFix? {
        val best = fixes.minByOrNull { abs(it.time - timeMs) } ?: return null
        return if (abs(best.time - timeMs) <= maxDiffMs) best else null
    }
}
