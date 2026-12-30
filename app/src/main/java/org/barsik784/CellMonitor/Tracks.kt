package org.barsik784.CellMonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun meters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Float {
    val r = FloatArray(1)
    Location.distanceBetween(aLat, aLon, bLat, bLon, r)
    return r[0]
}

/** Запись треков: по файлу на трек, строка «время,lat,lon,точность». */
object TrackRec {
    val on = MutableStateFlow(false)
    val path = MutableStateFlow(emptyList<Pair<Double, Double>>())
    private var file: File? = null

    private fun dir() = File(Prefs.dir(Strings.ctx), "tracks").apply { mkdirs() }

    /** После перезапуска приложения запись продолжается в тот же файл. */
    @Synchronized
    fun restore() {
        val name = Prefs.get("track", "")
        if (name.isEmpty() || file != null) return
        file = File(dir(), name)
        path.value = read(File(dir(), name)).map { it.lat to it.lon }
        on.value = true
    }

    @Synchronized
    fun start() {
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"
        Prefs.put("track", name)
        file = File(dir(), name)
        path.value = emptyList()
        on.value = true
    }

    @Synchronized
    fun stop() {
        Prefs.put("track", "")
        file = null
        path.value = emptyList()
        on.value = false
    }

    @Synchronized
    fun add(f: GpsFix) {
        val out = file ?: return
        if (f.acc > 50f) return
        val last = path.value.lastOrNull()
        if (last != null && meters(last.first, last.second, f.lat, f.lon) < 5f) return
        out.appendText("${f.time},${f.lat},${f.lon},${f.acc}\n")
        path.value = path.value + (f.lat to f.lon)
    }

    private fun read(f: File): List<GpsFix> = if (!f.exists()) emptyList() else f.readLines().mapNotNull {
        val p = it.split(',')
        if (p.size != 4) null else {
            val t = p[0].toLongOrNull()
            val la = p[1].toDoubleOrNull()
            val lo = p[2].toDoubleOrNull()
            val acc = p[3].toFloatOrNull()
            if (t == null || la == null || lo == null || acc == null) null else GpsFix(la, lo, acc, t)
        }
    }

    fun all(): List<Pair<String, GpsFix>> = (dir().listFiles() ?: emptyArray<File>())
        .sortedBy { it.name }
        .flatMap { f -> read(f).map { f.nameWithoutExtension to it } }
}

data class Place(val lat: Double, val lon: Double, val radius: Int)

/** Одно напоминание по позиции: срабатывает один раз и удаляется. */
object Reminder {
    fun get(): Place? {
        val p = Prefs.get("remind", "").split(';')
        if (p.size != 3) return null
        return Place(p[0].toDoubleOrNull() ?: return null, p[1].toDoubleOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
    }

    fun set(p: Place?) = Prefs.put("remind", if (p == null) "" else "${p.lat};${p.lon};${p.radius}")

    fun check(ctx: Context, f: GpsFix) {
        val p = get() ?: return
        if (f.acc > maxOf(50, p.radius) || meters(p.lat, p.lon, f.lat, f.lon) > p.radius) return
        set(null)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("remind", tr(R.string.remind), NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(
            2, Notification.Builder(ctx, "remind")
                .setContentTitle(tr(R.string.remind_near))
                .setContentText("${p.lat}, ${p.lon}")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}
