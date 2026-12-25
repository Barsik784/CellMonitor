package org.barsik784.CellMonitor

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Карта лежит в одном файле map.map (формат Mapsforge) в папке приложения. */
object MapStore {

    fun file(ctx: Context) = File(Prefs.dir(ctx), "map.map")

    fun download(ctx: Context, url: String) {
        val app = ctx.applicationContext
        AppState.scope.launch {
            val dest = file(app)
            val tmp = File(dest.parentFile, "map.map.part")
            try {
                AppState.mapStatus.value = tr(R.string.s_podklyuchenie)
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                conn.inputStream.use { inp -> tmp.outputStream().use { out -> copy(inp, out, total) } }
                finish(dest, tmp)
            } catch (e: Exception) {
                tmp.delete()
                AppState.mapStatus.value = tr(R.string.s_oshibka_1_s, e.message)
            }
        }
    }

    fun copyFrom(ctx: Context, uri: Uri) {
        val app = ctx.applicationContext
        AppState.scope.launch {
            val dest = file(app)
            val tmp = File(dest.parentFile, "map.map.part")
            try {
                AppState.mapStatus.value = tr(R.string.s_kopirovanie)
                val inp = app.contentResolver.openInputStream(uri)
                    ?: throw IOException(tr(R.string.s_ne_udalos_otkryt_fayl))
                inp.use { i -> tmp.outputStream().use { out -> copy(i, out, -1L) } }
                finish(dest, tmp)
            } catch (e: Exception) {
                tmp.delete()
                AppState.mapStatus.value = tr(R.string.s_oshibka_1_s, e.message)
            }
        }
    }

    private fun copy(inp: InputStream, out: OutputStream, total: Long) {
        val buf = ByteArray(64 * 1024)
        var done = 0L
        var last = 0L
        while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
            if (done - last > 1_000_000L) {
                last = done
                AppState.mapStatus.value =
                    if (total > 0) tr(R.string.s_zagruzheno_1_s_iz, done / 1_000_000, total / 1_000_000)
                    else tr(R.string.s_zagruzheno_1_s_mb, done / 1_000_000)
            }
        }
    }

    private fun finish(dest: File, tmp: File) {
        dest.delete()
        if (!tmp.renameTo(dest)) throw IOException(tr(R.string.s_ne_udalos_sohranit_fayl))
        AppState.mapReady.value = true
        AppState.mapVersion.value += 1
        AppState.mapStatus.value = tr(R.string.s_karta_gotova)
    }
}
