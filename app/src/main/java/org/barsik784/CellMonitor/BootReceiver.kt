package org.barsik784.CellMonitor

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** Автозапуск сканирования после включения телефона, если он разрешён в настройках. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (Prefs.get("autostart", "false") != "true") return
        // без «геолокации всегда» Android не даёт запустить такой сервис из фона
        val bg = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        if (bg != PackageManager.PERMISSION_GRANTED) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, ScanService::class.java))
        } catch (e: Exception) {
            AppState.message.value = "${e.message}"
        }
    }
}
