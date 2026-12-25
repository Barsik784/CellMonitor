package org.barsik784.CellMonitor

import android.content.Context
import java.io.File
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.Properties

/**
 * Настройки в открытом виде: файл settings.properties в папке приложения
 * (/sdcard/Android/data/org.barsik784.CellMonitor/files/), читается обычным текстовым редактором.
 */
object Prefs {
    private var file: File? = null
    private val props = Properties()

    fun dir(ctx: Context): File = ctx.getExternalFilesDir(null) ?: ctx.filesDir

    fun init(ctx: Context) {
        val f = File(dir(ctx), "settings.properties")
        file = f
        if (f.exists()) {
            try { f.inputStream().use { props.load(it) } } catch (e: Exception) { }
        }
        AppState.searchOn.value = bool("searchOn", true)      // сотовые сети по умолчанию включены
        AppState.gpsOn.value = bool("gpsOn")
        AppState.correctOn.value = bool("correctOn")
        AppState.bleOn.value = bool("bleOn")
        AppState.cellMap.value = bool("cellMap", true)
        AppState.cellSize.value = props.getProperty("cellSize", "20").toIntOrNull() ?: 20
        AppState.cellShape.value = props.getProperty("cellShape", "circle")
        AppState.bleMap.value = bool("bleMap", true)
        AppState.bleSize.value = props.getProperty("bleSize", "14").toIntOrNull() ?: 14
        AppState.bleShape.value = props.getProperty("bleShape", "square")
        AppState.theme.value = props.getProperty("theme", "auto")
        AppState.mapStyle.value = props.getProperty("mapStyle", "auto")
        var col = MarkerColors()
        for (n in MarkerColors.NAMES) {
            props.getProperty("col_$n")?.toIntOrNull(16)?.let { col = col.withColor(n, it and 0xFFFFFF) }
        }
        AppState.colors.value = col
        AppState.bleMinPasses.value = (props.getProperty("bleMinPasses", "3").toIntOrNull() ?: 3).coerceIn(2, 10)
        AppState.wifiOn.value = bool("wifiOn")
        AppState.wifiMap.value = bool("wifiMap", true)
        AppState.wifiSize.value = props.getProperty("wifiSize", "14").toIntOrNull() ?: 14
        AppState.wifiShape.value = props.getProperty("wifiShape", "diamond")
        AppState.wifiMinPasses.value = (props.getProperty("wifiMinPasses", "3").toIntOrNull() ?: 3).coerceIn(2, 10)
        AppState.wifiRadius.value = bool("wifiRadius", true)
        AppState.bleRadius.value = bool("bleRadius", true)
        AppState.statsOn.value = bool("statsOn")
        AppState.mapReady.value = File(dir(ctx), "map.map").exists()
        AppState.localCount.value = countLocal(ctx)
    }

    fun get(key: String, def: String): String = props.getProperty(key, def)

    @Synchronized
    fun put(key: String, value: String) {
        props.setProperty(key, value)
        try { file?.outputStream()?.use { props.store(it, "CellMonitor settings") } } catch (e: Exception) { }
    }

    private fun bool(k: String, def: Boolean = false) = props.getProperty(k, def.toString()) == "true"

    fun setSearch(on: Boolean) {
        AppState.searchOn.value = on
        put("searchOn", on.toString())
        if (!on) setCorrect(false)
    }

    fun setGps(on: Boolean) {
        AppState.gpsOn.value = on
        put("gpsOn", on.toString())
        if (!on) setCorrect(false)
    }

    fun setCorrect(on: Boolean) {
        AppState.correctOn.value = on
        put("correctOn", on.toString())
    }

    fun setBle(on: Boolean) { AppState.bleOn.value = on; put("bleOn", on.toString()) }
    fun setCellMap(on: Boolean) { AppState.cellMap.value = on; put("cellMap", on.toString()) }
    fun setCellSize(n: Int) { AppState.cellSize.value = n; put("cellSize", n.toString()) }
    fun setCellShape(s: String) { AppState.cellShape.value = s; put("cellShape", s) }
    fun setBleMap(on: Boolean) { AppState.bleMap.value = on; put("bleMap", on.toString()) }
    fun setBleSize(n: Int) { AppState.bleSize.value = n; put("bleSize", n.toString()) }
    fun setBleShape(s: String) { AppState.bleShape.value = s; put("bleShape", s) }

    fun setTheme(s: String) { AppState.theme.value = s; put("theme", s) }

    fun setColor(name: String, rgb: Int) {
        val v = rgb and 0xFFFFFF
        AppState.colors.value = AppState.colors.value.withColor(name, v)
        put("col_$name", String.format(Locale.US, "%06X", v))
    }

    fun resetColors() {
        val d = MarkerColors()
        AppState.colors.value = d
        for (n in MarkerColors.NAMES) put("col_$n", String.format(Locale.US, "%06X", d.get(n)))
    }

    fun setBleMinPasses(n: Int) { AppState.bleMinPasses.value = n.coerceIn(2, 10); put("bleMinPasses", n.coerceIn(2, 10).toString()); AppState.scope.launch { BleStore.rebuild() } }

    fun setWifi(on: Boolean) { AppState.wifiOn.value = on; put("wifiOn", on.toString()) }
    fun setWifiMap(on: Boolean) { AppState.wifiMap.value = on; put("wifiMap", on.toString()) }
    fun setWifiSize(n: Int) { AppState.wifiSize.value = n; put("wifiSize", n.toString()) }
    fun setWifiShape(s: String) { AppState.wifiShape.value = s; put("wifiShape", s) }
    fun setWifiMinPasses(n: Int) { AppState.wifiMinPasses.value = n.coerceIn(2, 10); put("wifiMinPasses", n.coerceIn(2, 10).toString()); AppState.scope.launch { WifiStore.rebuild() } }

    fun setMapStyle(s: String) { AppState.mapStyle.value = s; put("mapStyle", s) }

    fun setWifiRadius(on: Boolean) { AppState.wifiRadius.value = on; put("wifiRadius", on.toString()) }
    fun setBleRadius(on: Boolean) { AppState.bleRadius.value = on; put("bleRadius", on.toString()) }

    fun setStatsOn(on: Boolean) { AppState.statsOn.value = on; put("statsOn", on.toString()) }

    private fun countLocal(ctx: Context): Int {
        val f = File(dir(ctx), "unknown_cells.csv")
        return if (f.exists()) try { f.useLines { it.count() } } catch (e: Exception) { 0 } else 0
    }
}
