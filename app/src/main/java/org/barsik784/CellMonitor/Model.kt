package org.barsik784.CellMonitor

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Одна запись от телефона. Поля, которые система не отдала, равны null. */
data class Obs(
    val radio: String,       // GSM / UMTS / LTE / NR
    val mcc: Int?,
    val mnc: Int?,
    val area: Int?,          // LAC (2G/3G) или TAC (LTE/NR)
    val cid: Long?,          // Cell ID (LTE: ECI)
    val pci: Int?,           // PCI (LTE/NR) или PSC (3G)
    val arfcn: Int?,         // частотный канал
    val dbm: Int?,
    val registered: Boolean, // телефон подключён именно к ней
    val sub: Int             // id SIM-карты, -1 если неизвестен
) {
    val complete: Boolean
        get() = mcc != null && mnc != null && area != null && cid != null
}

data class Known(val lat: Double, val lon: Double, val range: Int)
/** known: координаты (из базы или из локальных GPS-записей). fromLocal = true, если вышки нет в базе, а координаты выучены по GPS. */
data class Seen(val obs: Obs, val known: Known?, val note: String? = null, val fromLocal: Boolean = false)

/** Вышка, участвующая в оценке позиции. level: 0 зелёный (сейчас), 1 жёлтый, 2 оранжевый, 3 красный. */
data class TrackPoint(
    val key: String, val label: String,
    val lat: Double, val lon: Double, val range: Int,
    val level: Int, val ageSec: Int
)
data class GpsFix(val lat: Double, val lon: Double, val acc: Float, val time: Long)
/** src: какие источники использованы, например Cell, Cell+Wi-Fi, Wi-Fi+BLE. */
data class Estimate(val lat: Double, val lon: Double, val radius: Double, val used: Int, val src: String = "Cell")

/** Известный (подтверждённый) источник, который слышно сейчас, с уровнем сигнала. */
data class WPt(val lat: Double, val lon: Double, val rssi: Int)

/** Вышка, которой пока не хватает точек для устойчивой позиции (рисуется серым). */
data class LearnPoint(val lat: Double, val lon: Double, val bins: Int)

data class BleItem(val addr: String, val name: String?, val rssi: Int, val info: String?)
data class BlePoint(val lat: Double, val lon: Double, val bins: Int)

/** Что и как рисовать на карте. shape: circle, square, diamond, ring. */
data class MapOptions(
    val cellMap: Boolean, val cellSize: Int, val cellShape: String,
    val bleMap: Boolean, val bleSize: Int, val bleShape: String,
    val wifiMap: Boolean, val wifiSize: Int, val wifiShape: String,
    val wifiRadius: Boolean, val bleRadius: Boolean,
    val colors: MarkerColors
)

/** Записанная локально вышка (UnknownStore). */
data class LocalTower(
    val key: String, val label: String, val bins: Int, val ready: Boolean,
    val lat: Double, val lon: Double, val range: Int, val updated: Long
)

/** Записанное BLE-устройство (BleStore). */
data class LocalBle(
    val addr: String, val bins: Int, val status: String,
    val lat: Double, val lon: Double, val updated: Long,
    val name: String? = null
)

/** Запись журнала замеченных вышек: type C = в базе, U = нет в базе, P = сосед без Cell ID. */
data class SeenEntry(val type: Char, val key: String)

/** Цвета меток как RGB (0xRRGGBB). Значения по умолчанию совпадают с прежними. */
data class MarkerColors(
    val cell0: Int = 0x2EA043,   // вышка: подключена сейчас
    val cell1: Int = 0xF0C814,   // предыдущая
    val cell2: Int = 0xF08214,   // старше
    val cell3: Int = 0xD22828,   // самая старая
    val learn: Int = 0x828282,   // вышка учится
    val ble: Int = 0x0096AA,     // BLE-устройство
    val gps: Int = 0x1E64DC,     // моя позиция (GPS)
    val est: Int = 0x8C3CC8,     // позиция по вышкам
    val focus: Int = 0xE63C96,   // выбранная точка из истории
    val wifi: Int = 0x6D4C41,    // Wi-Fi точка
    val cellAll: Int = 0x607D8B  // вышка из базы (фон)
) {
    fun get(name: String): Int = when (name) {
        "cell0" -> cell0
        "cell1" -> cell1
        "cell2" -> cell2
        "cell3" -> cell3
        "learn" -> learn
        "ble" -> ble
        "gps" -> gps
        "est" -> est
        "wifi" -> wifi
        "cellAll" -> cellAll
        else -> focus
    }

    fun withColor(name: String, v: Int): MarkerColors = when (name) {
        "cell0" -> copy(cell0 = v)
        "cell1" -> copy(cell1 = v)
        "cell2" -> copy(cell2 = v)
        "cell3" -> copy(cell3 = v)
        "learn" -> copy(learn = v)
        "ble" -> copy(ble = v)
        "gps" -> copy(gps = v)
        "est" -> copy(est = v)
        "wifi" -> copy(wifi = v)
        "cellAll" -> copy(cellAll = v)
        else -> copy(focus = v)
    }

    companion object {
        val NAMES = listOf("cell0", "cell1", "cell2", "cell3", "learn", "ble", "gps", "est", "focus", "wifi", "cellAll")
    }
}

data class WifiItem(val bssid: String, val ssid: String?, val rssi: Int, val info: String?)

object AppState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // данные сканирования
    val seen = MutableStateFlow<List<Seen>>(emptyList())
    val totalVisible = MutableStateFlow(0)
    val estimate = MutableStateFlow<Estimate?>(null)       // итоговая позиция: Cell, затем Wi-Fi, затем BLE
    val cellEstimate = MutableStateFlow<Estimate?>(null)   // только по вышкам
    val wifiHeard = MutableStateFlow<List<WPt>>(emptyList())
    val bleHeard = MutableStateFlow<List<WPt>>(emptyList())
    val wifiRadius = MutableStateFlow(true)                // рисовать радиус 40 м вокруг Wi-Fi меток
    val bleRadius = MutableStateFlow(true)                 // рисовать радиус 10 м вокруг BLE меток
    val tracks = MutableStateFlow<List<TrackPoint>>(emptyList())
    val learning = MutableStateFlow<List<LearnPoint>>(emptyList())

    // счётчики «за всё время» (хранятся в seen_cells.txt)
    val allTotal = MutableStateFlow(0)
    val allWithId = MutableStateFlow(0)
    val allUnknown = MutableStateFlow(0)
    val gps = MutableStateFlow<GpsFix?>(null)
    val scanning = MutableStateFlow(false)

    // кнопки (сохраняются в файл через Prefs)
    val searchOn = MutableStateFlow(false)
    val gpsOn = MutableStateFlow(false)
    val correctOn = MutableStateFlow(false)

    // BLE
    val ble = MutableStateFlow<List<BleItem>>(emptyList())
    val blePoints = MutableStateFlow<List<BlePoint>>(emptyList())
    val bleOn = MutableStateFlow(false)

    // вид меток (сохраняется в settings.properties)
    val cellMap = MutableStateFlow(true)
    val cellSize = MutableStateFlow(20)
    val cellShape = MutableStateFlow("circle")
    val bleMap = MutableStateFlow(true)
    val bleSize = MutableStateFlow(14)
    val bleShape = MutableStateFlow("square")

    // Wi-Fi
    val wifi = MutableStateFlow<List<WifiItem>>(emptyList())
    val wifiPoints = MutableStateFlow<List<BlePoint>>(emptyList())
    val wifiOn = MutableStateFlow(false)
    val wifiMap = MutableStateFlow(true)
    val wifiSize = MutableStateFlow(14)
    val wifiShape = MutableStateFlow("diamond")
    val wifiMinPasses = MutableStateFlow(3)
    val statsOn = MutableStateFlow(false)    // статистика: выключена по умолчанию, пишется при включённом GPS

    // тема: auto, light, dark, amoled
    val theme = MutableStateFlow("auto")
    val mapStyle = MutableStateFlow("auto")   // тема карты: auto (как тема приложения), light, dark
    val mapThemeInfo = MutableStateFlow("")   // какой стиль карты реально применён
    val colors = MutableStateFlow(MarkerColors())
    val bleMinPasses = MutableStateFlow(3)   // проездов мимо BLE-метки для подтверждения

    // база и карта
    val dbRows = MutableStateFlow(0L)
    val importStatus = MutableStateFlow("")
    val mapReady = MutableStateFlow(false)
    val mapStatus = MutableStateFlow("")
    val mapVersion = MutableStateFlow(0)

    val localCount = MutableStateFlow(0)   // записанные локально неизвестные вышки (этап 3)
    val message = MutableStateFlow("")
    val focus = MutableStateFlow<Pair<Double, Double>?>(null)   // показать точку на карте (из истории)

    fun init(ctx: Context) {
        scope.launch { dbRows.value = CellDb.get(ctx).count() }
    }

    fun importCsv(ctx: Context, uri: Uri) {
        val app = ctx.applicationContext
        scope.launch {
            try {
                importStatus.value = tr(R.string.s_import_nachalo)
                val db = CellDb.get(app)
                val stream = app.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException(tr(R.string.s_ne_udalos_otkryt_fayl_2))
                val n = stream.use { s ->
                    db.importCsv(s) { importStatus.value = tr(R.string.s_import_1_s_strok, it) }
                }
                dbRows.value = db.count()
                importStatus.value = tr(R.string.s_gotovo_importirovano_1_s, n)
            } catch (e: Exception) {
                importStatus.value = tr(R.string.s_oshibka_importa_1_s, e.message)
            }
        }
    }
}
