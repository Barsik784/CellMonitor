package org.barsik784.CellMonitor

import android.Manifest
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.Locale
import org.mapsforge.core.model.LatLong

private val PERMS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.READ_PHONE_STATE,
    Manifest.permission.POST_NOTIFICATIONS
)

private val BLE_PERMS = arrayOf(
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT,
    Manifest.permission.ACCESS_FINE_LOCATION
)

// вместо названий сами символы; \uFE0E не даёт системе заменить их цветными эмодзи
private val SHAPES = listOf(
    "circle" to "●", "square" to "■", "diamond" to "◆", "ring" to "◎",
    "triangle" to "▲", "star" to "★\uFE0E", "snowflake" to "❄\uFE0E"
)

private val COUNTRIES = listOf(
    tr(R.string.s_latviya) to "europe/latvia",
    tr(R.string.s_litva) to "europe/lithuania",
    tr(R.string.s_estoniya) to "europe/estonia",
    tr(R.string.s_polsha) to "europe/poland",
    tr(R.string.s_finlyandiya) to "europe/finland",
    tr(R.string.s_shvetsiya) to "europe/sweden",
    tr(R.string.s_norvegiya) to "europe/norway",
    tr(R.string.s_germaniya) to "europe/germany",
    tr(R.string.s_ukraina) to "europe/ukraine",
    tr(R.string.s_chehiya) to "europe/czech-republic",
    tr(R.string.s_frantsiya) to "europe/france",
    tr(R.string.s_italiya) to "europe/italy"
)

private fun mapUrl(path: String) = "https://download.mapsforge.org/maps/v5/$path.map"

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(Nav.EXTRA, false)) Nav.toMain.value++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(applicationContext)
        // после перезапуска приложения восстанавливаем то, что было включено
        if ((AppState.searchOn.value || AppState.gpsOn.value) && hasLocation(this)) startScan(this)
        setContent { AppTheme { Root() } }
    }
}

private fun hasLocation(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

private fun startScan(ctx: Context) =
    ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java))

private enum class Res { OK, NEED_PERM, NEED_SETUP, BLOCKED }

/** Проверяет требования и включает нужные кнопки. Если чего-то не хватает, говорит, чего именно. */
private fun enable(ctx: Context, search: Boolean, gps: Boolean, correct: Boolean): Res {
    if (!hasLocation(ctx)) return Res.NEED_PERM
    if (gps) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            AppState.message.value = tr(R.string.s_vklyuchi_geolokatsiyu_v_nastroykah)
            ctx.startActivity(
                Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return Res.BLOCKED
        }
    }
    if (search) Prefs.setSearch(true)
    if (gps) Prefs.setGps(true)
    if (correct) Prefs.setCorrect(true)
    startScan(ctx)
    AppState.message.value = ""
    return Res.OK
}

private fun f5(x: Double) = String.format(Locale.US, "%.5f", x)
private fun fDist(m: Double) =
    if (m >= 1000) String.format(Locale.US, tr(R.string.s_1f_km), m / 1000) else tr(R.string.s_1_s_m, m.toInt())

@Composable
fun Root() {
    val setupDone = Prefs.get("setupDone", "false") == "true"
    var screen by remember { mutableStateOf(if (setupDone) "main" else "setup") }
    val toMain by Nav.toMain.collectAsState()
    LaunchedEffect(toMain) { if (toMain > 0 && setupDone) screen = "main" }
    BackHandler(enabled = screen != "main" && (screen != "setup" || setupDone)) {
        screen = when (screen) {
            "settings", "stats", "history", "export", "about" -> "menu"
            else -> "main"
        }
    }

    when (screen) {
        "main" -> MainScreen(onSetup = { screen = "setup" }, onSettings = { screen = "menu" })
        "menu" -> MenuScreen(
            onBack = { screen = "main" },
            onSettings = { screen = "settings" },
            onStats = { screen = "stats" },
            onHistory = { screen = "history" },
            onExport = { screen = "export" },
            onAbout = { screen = "about" }
        )
        "settings" -> SettingsScreen(onBack = { screen = "menu" }, onSetup = { screen = "setup" })
        "history" -> HistoryScreen(onBack = { screen = "menu" }, onShowOnMap = { screen = "main" })
        "stats" -> StatsScreen(onBack = { screen = "menu" })
        "export" -> ExportScreen(onBack = { screen = "menu" })
        "about" -> AboutScreen(onBack = { screen = "menu" })
        else -> SetupScreen(onDone = { Prefs.put("setupDone", "true"); screen = "main" })
    }
}

// ───────────────────────── экран настройки ─────────────────────────

@Composable
fun SetupScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val rows by AppState.dbRows.collectAsState()
    val csvStatus by AppState.importStatus.collectAsState()
    val mapReady by AppState.mapReady.collectAsState()
    val mapStatus by AppState.mapStatus.collectAsState()

    var country by remember { mutableStateOf(Prefs.get("country", tr(R.string.s_latviya))) }
    var url by remember { mutableStateOf(Prefs.get("mapUrl", mapUrl("europe/latvia"))) }
    var menu by remember { mutableStateOf(false) }

    val pickCsv = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppState.importCsv(ctx, uri)
    }
    val pickMap = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) MapStore.copyFrom(ctx, uri)
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(tr(R.string.s_nastroyka), style = MaterialTheme.typography.headlineSmall)

        Text(tr(R.string.s_1_karta_offlayn_openstreetmap), style = MaterialTheme.typography.titleMedium)
        Box {
            OutlinedButton(onClick = { menu = true }) { Text(tr(R.string.s_strana_1_s, country)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                COUNTRIES.forEach { (name, path) ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = { country = name; url = mapUrl(path); menu = false }
                    )
                }
            }
        }
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(tr(R.string.s_url_fayla_map)) },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                Prefs.put("country", country)
                Prefs.put("mapUrl", url)
                MapStore.download(ctx, url)
            }) { Text(tr(R.string.s_skachat_kartu)) }
            OutlinedButton(onClick = { pickMap.launch(arrayOf("*/*")) }) { Text(tr(R.string.s_vybrat_map)) }
        }
        Text(
            when {
                mapStatus.isNotEmpty() -> mapStatus
                mapReady -> tr(R.string.s_karta_ustanovlena)
                else -> tr(R.string.s_karty_poka_net)
            }
        )

        Text(tr(R.string.s_2_baza_vyshek_cells), style = MaterialTheme.typography.titleMedium)
        Text(tr(R.string.csv_optional))
        Text(tr(R.string.s_api_klyuch_ne_nuzhen))
        Button(onClick = { pickCsv.launch(arrayOf("*/*")) }) { Text(tr(R.string.s_vybrat_csv)) }
        Text(if (csvStatus.isNotEmpty()) csvStatus else tr(R.string.s_v_baze_zapisey_1, rows))

        Button(onClick = onDone, enabled = mapReady, modifier = Modifier.fillMaxWidth()) {
            Text(if (mapReady) tr(R.string.s_k_karte) else tr(R.string.s_snachala_nuzhna_karta))
        }
    }
}

// ───────────────────────── главный экран ─────────────────────────

@Composable
fun MainScreen(onSetup: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val seen by AppState.seen.collectAsState()
    val total by AppState.totalVisible.collectAsState()
    val tracks by AppState.tracks.collectAsState()
    val learning by AppState.learning.collectAsState()
    val blePoints by AppState.blePoints.collectAsState()
    val ble by AppState.ble.collectAsState()
    val bleOn by AppState.bleOn.collectAsState()
    val wifi by AppState.wifi.collectAsState()
    val wifiPoints by AppState.wifiPoints.collectAsState()
    val wifiOn by AppState.wifiOn.collectAsState()
    val opts = rememberMapOptions()
    val allTotal by AppState.allTotal.collectAsState()
    val allWithId by AppState.allWithId.collectAsState()
    val allUnknown by AppState.allUnknown.collectAsState()
    val rows by AppState.dbRows.collectAsState()
    val local by AppState.localCount.collectAsState()
    val est by AppState.estimate.collectAsState()
    val gps by AppState.gps.collectAsState()
    val searchOn by AppState.searchOn.collectAsState()
    val gpsOn by AppState.gpsOn.collectAsState()
    val correctOn by AppState.correctOn.collectAsState()
    val msg by AppState.message.collectAsState()
    val mapVer by AppState.mapVersion.collectAsState()

    val controller = remember { MapController(ctx) }
    DisposableEffect(Unit) { onDispose { controller.destroy() } }
    val appTheme by AppState.theme.collectAsState()
    val mapStyle by AppState.mapStyle.collectAsState()
    val sysDark = isSystemInDarkTheme()
    val mapDark = when (mapStyle) {
        "dark" -> true
        "light" -> false
        else -> when (appTheme) {
            "dark", "amoled" -> true
            "light" -> false
            else -> sysDark
        }
    }
    LaunchedEffect(mapVer, mapDark) { controller.loadMap(MapStore.file(ctx), mapDark) }

    // метки Wi-Fi/BLE берутся из индекса по видимой области: перерисовываем при сдвиге карты и новых метках
    LaunchedEffect(Unit) {
        while (true) {
            delay(700L)
            controller.refreshIfMoved()
        }
    }

    val focus by AppState.focus.collectAsState()
    var focusMark by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    LaunchedEffect(focus) {
        val f = focus
        if (f != null) {
            focusMark = f
            controller.focusOn(f.first, f.second)
            AppState.focus.value = null
        }
    }
    LaunchedEffect(focusMark) {
        if (focusMark != null) {
            delay(60_000L)
            focusMark = null
        }
    }

    var selected by remember { mutableStateOf<LatLong?>(null) }
    DisposableEffect(controller) {
        controller.onPick = { selected = it }
        onDispose { controller.onPick = null }
    }

    var searchMark by remember { mutableStateOf<Pair<Double, Double>?>(null) }

    var showMenu by remember { mutableStateOf(false) }
    var openCells by remember { mutableStateOf(false) }
    var openWifi by remember { mutableStateOf(false) }
    var openBle by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Triple<Boolean, Boolean, Boolean>?>(null) }

    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val p = pending
        pending = null
        if (p != null) {
            if (hasLocation(ctx)) enable(ctx, p.first, p.second, p.third)
            else AppState.message.value = tr(R.string.s_bez_razresheniya_na_geolokatsiyu)
        }
    }

    fun request(search: Boolean, gpsWanted: Boolean, correct: Boolean) {
        when (enable(ctx, search, gpsWanted, correct)) {
            Res.NEED_PERM -> { pending = Triple(search, gpsWanted, correct); askPerms.launch(PERMS) }
            Res.NEED_SETUP -> onSetup()
            else -> {}
        }
    }

    // сотовые сети включены по умолчанию: при первом запуске просим разрешения
    LaunchedEffect(Unit) {
        if (AppState.searchOn.value && !hasLocation(ctx)) {
            pending = Triple(true, false, false)
            askPerms.launch(PERMS)
        }
    }

    val perm = hasLocation(ctx)

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { controller.view },
            modifier = Modifier.fillMaxSize(),
            update = { controller.render(tracks, learning, est, gps, opts, selected?.let { it.latitude to it.longitude } ?: searchMark ?: focusMark) }
        )

        MarkerBubble(controller, selected) { selected = null }

        // верхняя панель: поиск и счётчики
        SearchPanel(
            cells = seen.size, ble = if (bleOn) ble.size else -1, wifi = if (wifiOn) wifi.size else -1,
            warning = spoofWarning(est, gps), message = msg,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(8.dp),
            near = { gps?.let { LatLong(it.lat, it.lon) } ?: controller.view.model.mapViewPosition.center },
            onResults = { list -> controller.showSearch(list.map { it.lat to it.lon }, opts.colors.focus) }
        ) { item ->
            selected = null
            searchMark = null
            if (item != null) {
                controller.focusOn(item.lat, item.lon)
                if (item.id.startsWith("map:")) searchMark = item.lat to item.lon
                else selected = LatLong(item.lat, item.lon)
            }
        }

        // нижняя часть: меню (список найденного) и 4 кнопки поверх карты
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (showMenu) {
                Card(
                    Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
                    )
                ) {
                    Column {
                        LazyColumn(
                            Modifier.weight(1f, fill = false).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat(tr(R.string.s_vsego), total.toString(), allTotal.toString())
                    Stat(tr(R.string.s_s_id), seen.count { it.obs.complete }.toString(), allWithId.toString())
                    Stat(
                        tr(R.string.s_bez_id), seen.count { !it.obs.complete }.toString(),
                        (allTotal - allWithId).coerceAtLeast(0).toString()
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat(
                        tr(R.string.s_neizv),
                        seen.count { it.obs.complete && (it.known == null || it.fromLocal) }.toString(),
                        allUnknown.toString()
                    )
                    Stat(tr(R.string.s_v_baze), rows.toString())
                    Stat(tr(R.string.s_zapis), local.toString())
                }
                Text(
                    est?.let { tr(R.string.s_pozitsiya_1_s_2, it.src, f5(it.lat), f5(it.lon), fDist(it.radius)) }
                        ?: if (searchOn || wifiOn || bleOn) tr(R.string.s_pozitsii_poka_net_ryadom)
                        else tr(R.string.s_poisk_vyklyuchen),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    gps?.let { tr(R.string.s_gps_1_s_2, f5(it.lat), f5(it.lon), it.acc.toInt()) }
                        ?: if (gpsOn) tr(R.string.s_gps_zhdem_fiks) else tr(R.string.s_gps_vyklyuchen),
                    style = MaterialTheme.typography.bodySmall
                )
                val e = est
                val g = gps
                if (e != null && g != null) {
                    val d = Estimator.distM(e.lat, e.lon, g.lat, g.lon)
                    val margin = when {
                        e.src.endsWith("BLE") -> 30.0
                        e.src.endsWith("Wi-Fi") -> 60.0
                        else -> 500.0
                    }
                    val limit = e.radius + g.acc + margin
                    Text(
                        if (d <= limit) tr(R.string.s_gps_i_vyshki_sovpadayut, fDist(d))
                        else tr(R.string.s_gps_daleko_ot_vyshek, fDist(d)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (d <= limit) Color(0xFF2E7D32) else Color(0xFFC62828)
                    )
                }
                if (correctOn) Text(
                    tr(R.string.s_korrektirovka_pishu_tochki_pri),
                    style = MaterialTheme.typography.bodySmall
                )
                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = Color(0xFFC62828))
                                }
                            }
                            item { SectionHeader(tr(R.string.s_vyshki), seen.size, openCells) { openCells = !openCells } }
                            if (openCells) {
                                if (seen.isEmpty()) {
                                    item { Text(tr(R.string.s_poka_nichego_ne_naydeno), style = MaterialTheme.typography.bodySmall) }
                                }
                                items(seen) { CellRow(it) }
                            }
                            item { SectionHeader("Wi-Fi", if (wifiOn) wifi.size else -1, openWifi) { openWifi = !openWifi } }
                            if (openWifi && wifiOn) {
                                items(wifi) { WifiRow(it) }
                            }
                            item { SectionHeader("BLE", if (bleOn) ble.size else -1, openBle) { openBle = !openBle } }
                            if (openBle && bleOn) {
                                items(ble) { BleRow(it) }
                            }
                        }
                        HorizontalDivider()
                        Button(
                            onClick = { showMenu = false; onSettings() },
                            modifier = Modifier.fillMaxWidth().padding(8.dp)
                        ) { Text(tr(R.string.s_nastroyki)) }
                    }
                }
            }
            Text(
                "© OpenStreetMap contributors",
                fontSize = 10.sp,
                color = Color.DarkGray,
                modifier = Modifier
                    .align(Alignment.End)
                    .background(Color.White.copy(alpha = 0.7f))
                    .padding(horizontal = 4.dp)
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
            ) {
                IconButtonBox("cell", tr(R.string.s_vyshka), searchOn, !perm, Modifier) {
                    if (searchOn) Prefs.setSearch(false) else request(true, false, false)
                }
                IconButtonBox("gps", "GPS", gpsOn, !perm, Modifier) {
                    if (gpsOn) Prefs.setGps(false) else request(false, true, false)
                }
                IconButtonBox("edit", tr(R.string.s_korrektirovka), correctOn, !(searchOn && gpsOn), Modifier) {
                    if (correctOn) Prefs.setCorrect(false) else request(true, true, true)
                }
                IconButtonBox("menu", tr(R.string.s_menyu), showMenu, false, Modifier) { showMenu = !showMenu }
            }
        }
    }
}

@Composable
private fun rememberMapOptions(): MapOptions {
    val cm by AppState.cellMap.collectAsState()
    val cs by AppState.cellSize.collectAsState()
    val csh by AppState.cellShape.collectAsState()
    val bm by AppState.bleMap.collectAsState()
    val bs by AppState.bleSize.collectAsState()
    val bsh by AppState.bleShape.collectAsState()
    val wm by AppState.wifiMap.collectAsState()
    val ws by AppState.wifiSize.collectAsState()
    val wsh by AppState.wifiShape.collectAsState()
    val wr by AppState.wifiRadius.collectAsState()
    val br by AppState.bleRadius.collectAsState()
    val col by AppState.colors.collectAsState()
    return MapOptions(cm, cs, csh, bm, bs, bsh, wm, ws, wsh, wr, br, col)
}

@Composable
private fun ToggleButton(
    label: String, on: Boolean, locked: Boolean, modifier: Modifier, onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.alpha(if (locked) 0.45f else 1f),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (on) Color(0xFF2E7D32) else Color(0xFF616161)
        )
    ) { Text(label, maxLines = 1) }
}

@Composable
private fun CellRow(s: Seen) {
    val o = s.obs
    val sim = if (o.sub >= 0) "SIM${o.sub} " else ""
    val net = "${o.mcc ?: "?"}-${o.mnc ?: "?"}"
    val ids = if (o.complete) "${o.area}/${o.cid}" else tr(R.string.s_bez_cell_id)
    val dbm = o.dbm?.let { "$it dBm" } ?: "? dBm"
    val radioInfo = listOfNotNull(
        o.pci?.let { "PCI $it" },
        o.arfcn?.let { "ARFCN $it" }
    ).joinToString(", ")
    Column {
        Text((if (o.registered) "● " else "") + "$sim${o.radio} $net  $ids  $dbm")
        Text(
            when {
                s.known != null -> tr(R.string.s_1_s_2_s, f5(s.known.lat), f5(s.known.lon), s.known.range)
                o.complete -> tr(R.string.s_net_v_baze)
                else -> tr(R.string.s_sosed_bez_cell_id) +
                    (if (radioInfo.isNotEmpty()) " ($radioInfo)" else "") + tr(R.string.s_po_baze_ne_nayti)
            },
            style = MaterialTheme.typography.bodySmall
        )
        if (s.note != null) {
            Text(s.note, style = MaterialTheme.typography.bodySmall, color = Color(0xFF8D6E63))
        }
    }
}

@Composable
private fun Stat(label: String, value: String, all: String? = null) {
    val cur = MaterialTheme.colorScheme.onSurface
    Column {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = cur)) { append(value) }
                if (all != null) withStyle(SpanStyle(color = Color(0xFFB0B0B0))) { append(" / $all") }
            },
            style = MaterialTheme.typography.titleMedium
        )
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun BleRow(b: BleItem) {
    Column {
        Text("${b.name ?: tr(R.string.s_bez_imeni)}  ${b.addr}  ${b.rssi} dBm")
        Text(b.info ?: tr(R.string.s_polozhenie_ne_zapisano), style = MaterialTheme.typography.bodySmall)
    }
}

// ───────────────────────── настройки ─────────────────────────

@Composable
fun SettingsScreen(onBack: () -> Unit, onSetup: () -> Unit) {
    val ctx = LocalContext.current
    val searchOn by AppState.searchOn.collectAsState()
    val bleOn by AppState.bleOn.collectAsState()
    val cellMap by AppState.cellMap.collectAsState()
    val cellSize by AppState.cellSize.collectAsState()
    val cellShape by AppState.cellShape.collectAsState()
    val bleMap by AppState.bleMap.collectAsState()
    val bleSize by AppState.bleSize.collectAsState()
    val bleShape by AppState.bleShape.collectAsState()
    val theme by AppState.theme.collectAsState()
    val mapStyleSetting by AppState.mapStyle.collectAsState()
    val mapThemeInfo by AppState.mapThemeInfo.collectAsState()
    val colors by AppState.colors.collectAsState()
    val minPasses by AppState.bleMinPasses.collectAsState()
    val wifiOn by AppState.wifiOn.collectAsState()
    val wifiMap by AppState.wifiMap.collectAsState()
    val wifiSize by AppState.wifiSize.collectAsState()
    val wifiShape by AppState.wifiShape.collectAsState()
    val wifiMinPasses by AppState.wifiMinPasses.collectAsState()
    val wifiRadius by AppState.wifiRadius.collectAsState()
    val bleRadius by AppState.bleRadius.collectAsState()
    val msg by AppState.message.collectAsState()

    var pendingCell by remember { mutableStateOf(false) }
    val askCell = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (pendingCell) {
            pendingCell = false
            if (hasLocation(ctx)) enable(ctx, true, false, false)
        }
    }
    // если Bluetooth выключен, просим систему включить его
    val askEnableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    fun enableBtIfOff() {
        try {
            val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (ad != null && !ad.isEnabled) askEnableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (e: Exception) { }
    }
    val askBle = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = hasLocation(ctx) &&
            (Build.VERSION.SDK_INT < 31 ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED)
        if (ok) { Prefs.setBle(true); startScan(ctx); enableBtIfOff() }
        else AppState.message.value = tr(R.string.s_dlya_ble_nuzhno_razreshenie)
    }

    // геолокация «всегда»: без неё в фоне Android может не отдавать позицию
    var bgTick by remember { mutableStateOf(0) }
    val askBg = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { bgTick++ }
    val bgGranted = bgTick.let {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    val askWifi = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasLocation(ctx)) { Prefs.setWifi(true); startScan(ctx) }
        else AppState.message.value = tr(R.string.s_dlya_wi_fi_nuzhno)
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(tr(R.string.s_nastroyki), style = MaterialTheme.typography.headlineSmall)

        Button(onClick = onSetup, modifier = Modifier.fillMaxWidth()) {
            Text(tr(R.string.s_nachalnaya_nastroyka_karta_i))
        }

        BackgroundSection(
            granted = bgGranted,
            onRequest = {
                if (!hasLocation(ctx)) {
                    AppState.message.value = tr(R.string.s_snachala_day_dostup_k)
                } else {
                    askBg.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
            },
            onBattery = {
                try {
                    ctx.startActivity(
                        Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                    AppState.message.value = tr(R.string.s_ne_udalos_otkryt_nastroyki)
                }
            }
        )

        ThemeSection(theme) { Prefs.setTheme(it) }

        MapStyleSection(mapStyleSetting, mapThemeInfo) { Prefs.setMapStyle(it) }

        NetSection(
            title = tr(R.string.s_sotovye_seti),
            scanLabel = tr(R.string.s_poisk_po_vyshkam),
            scanOn = searchOn,
            onScan = { on ->
                if (!on) Prefs.setSearch(false)
                else if (enable(ctx, true, false, false) == Res.NEED_PERM) {
                    pendingCell = true
                    askCell.launch(PERMS)
                }
            },
            showMap = cellMap, onShowMap = { Prefs.setCellMap(it) },
            size = cellSize, onSize = { Prefs.setCellSize(it) },
            shape = cellShape, onShape = { Prefs.setCellShape(it) },
            extra = tr(R.string.s_serye_metki_vyshki_kotorye)
        )

        NetSection(
            title = "BLE",
            scanLabel = tr(R.string.s_skanirovat_ble),
            scanOn = bleOn,
            onScan = { on ->
                val hasBle = Build.VERSION.SDK_INT < 31 ||
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
                if (!on) Prefs.setBle(false)
                else if (hasBle && hasLocation(ctx)) { Prefs.setBle(true); startScan(ctx); enableBtIfOff() }
                else askBle.launch(BLE_PERMS)
            },
            showMap = bleMap, onShowMap = { Prefs.setBleMap(it) },
            size = bleSize, onSize = { Prefs.setBleSize(it) },
            shape = bleShape, onShape = { Prefs.setBleShape(it) },
            extra = tr(R.string.s_polozhenie_uchitsya_po_gps),
            content = {
                PassesSlider(minPasses) { Prefs.setBleMinPasses(it) }
                SwitchRow(tr(R.string.s_risovat_radius_10_m), bleRadius) { Prefs.setBleRadius(it) }
            }
        )

        NetSection(
            title = "Wi-Fi",
            scanLabel = tr(R.string.s_skanirovat_wi_fi),
            scanOn = wifiOn,
            onScan = { on ->
                if (!on) Prefs.setWifi(false)
                else if (hasLocation(ctx)) { Prefs.setWifi(true); startScan(ctx) }
                else askWifi.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
            },
            showMap = wifiMap, onShowMap = { Prefs.setWifiMap(it) },
            size = wifiSize, onSize = { Prefs.setWifiSize(it) },
            shape = wifiShape, onShape = { Prefs.setWifiShape(it) },
            extra = tr(R.string.s_polozhenie_tochek_uchitsya_po),
            content = {
                PassesSlider(wifiMinPasses) { Prefs.setWifiMinPasses(it) }
                SwitchRow(tr(R.string.s_risovat_radius_40_m), wifiRadius) { Prefs.setWifiRadius(it) }
            }
        )

        ColorSection(colors)

        MarkStyleSection()

        if (msg.isNotEmpty()) Text(msg, color = Color(0xFFC62828))
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
    }
}

@Composable
private fun NetSection(
    title: String,
    scanLabel: String,
    scanOn: Boolean,
    onScan: (Boolean) -> Unit,
    showMap: Boolean,
    onShowMap: (Boolean) -> Unit,
    size: Int,
    onSize: (Int) -> Unit,
    shape: String,
    onShape: (String) -> Unit,
    extra: String,
    content: @Composable () -> Unit = {}
) {
    // группа свёрнута, пока не нажмёшь на заголовок
    var expanded by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (!expanded) {
                        Text(
                            (if (scanOn) tr(R.string.s_vklyucheno) else tr(R.string.s_vyklyucheno)) + ", " +
                                (if (showMap) tr(R.string.s_na_karte) else tr(R.string.s_ne_na_karte)),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Text(if (expanded) "▲" else "▼")
            }
            if (expanded) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(scanLabel, Modifier.weight(1f))
                    Switch(checked = scanOn, onCheckedChange = onScan)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(R.string.s_pokazyvat_na_karte), Modifier.weight(1f))
                    Switch(checked = showMap, onCheckedChange = onShowMap)
                }
                var v by remember(size) { mutableStateOf(size.toFloat()) }
                Text(tr(R.string.s_razmer_metok_1_s, v.toInt()))
                Slider(
                    value = v,
                    onValueChange = { v = it },
                    onValueChangeFinished = { onSize(v.toInt()) },
                    valueRange = 10f..40f,
                    steps = 5
                )
                Text(tr(R.string.s_stil_metok))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SHAPES.forEach { (id, label) ->
                        if (id == shape) {
                            Button(
                                onClick = { onShape(id) }, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(0.dp)
                            ) { Text(label, maxLines = 1, fontSize = 18.sp) }
                        } else {
                            OutlinedButton(
                                onClick = { onShape(id) }, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(0.dp)
                            ) { Text(label, maxLines = 1, fontSize = 18.sp) }
                        }
                    }
                }
                Text(extra, style = MaterialTheme.typography.bodySmall)
                content()
            }
        }
    }
}

// ───────────────────────── кнопки-иконки ─────────────────────────

/** Скруглённая кнопка с иконкой. Зелёная = включена, бледная = не выполнены условия (нажатие их запросит). */
@Composable
private fun IconButtonBox(
    kind: String, label: String, on: Boolean, locked: Boolean, modifier: Modifier, onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .size(50.dp)
            .alpha(if (locked) 0.5f else 1f)
            .shadow(3.dp, shape)
            .clip(shape)
            .background(if (on) Color(0xFF2E7D32) else Color(0xE6303030))
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        AppIcon(kind, Color.White, Modifier.size(26.dp))
    }
}

/** Иконки нарисованы кодом, без библиотеки иконок: cell (уровень сети), gps (спутник), edit (карандаш пишет), menu. */
@Composable
private fun AppIcon(kind: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        when (kind) {
            "cell" -> {
                val heights = floatArrayOf(0.25f, 0.42f, 0.59f, 0.76f)
                for (i in heights.indices) {
                    val x = (0.115f + i * 0.21f) * s
                    val h = heights[i] * s
                    drawRoundRect(color, Offset(x, 0.88f * s - h), Size(0.14f * s, h), CornerRadius(0.035f * s))
                }
            }
            "gps" -> {
                val w = 0.035f * s
                rotate(-45f, Offset(s / 2, s / 2)) {
                    drawRoundRect(color, Offset(0.40f * s, 0.36f * s), Size(0.20f * s, 0.28f * s), CornerRadius(0.03f * s))
                    drawRect(color, Offset(0.06f * s, 0.41f * s), Size(0.28f * s, 0.18f * s))
                    drawRect(color, Offset(0.66f * s, 0.41f * s), Size(0.28f * s, 0.18f * s))
                    drawLine(color, Offset(0.34f * s, 0.5f * s), Offset(0.40f * s, 0.5f * s), strokeWidth = w)
                    drawLine(color, Offset(0.60f * s, 0.5f * s), Offset(0.66f * s, 0.5f * s), strokeWidth = w)
                }
                for (r in floatArrayOf(0.30f, 0.40f)) {
                    drawArc(
                        color = color, startAngle = 5f, sweepAngle = 80f, useCenter = false,
                        topLeft = Offset(s / 2 - r * s, s / 2 - r * s),
                        size = Size(2 * r * s, 2 * r * s),
                        style = Stroke(width = 0.045f * s, cap = StrokeCap.Round)
                    )
                }
            }
            "edit" -> {
                val tip = Path().apply {
                    moveTo(0.14f * s, 0.82f * s)
                    lineTo(0.333f * s, 0.733f * s)
                    lineTo(0.227f * s, 0.627f * s)
                    close()
                }
                drawPath(tip, color)
                drawLine(color, Offset(0.28f * s, 0.68f * s), Offset(0.76f * s, 0.20f * s), strokeWidth = 0.15f * s)
                drawLine(color, Offset(0.79f * s, 0.17f * s), Offset(0.85f * s, 0.11f * s), strokeWidth = 0.15f * s)
                val wave = Path().apply {
                    moveTo(0.30f * s, 0.90f * s)
                    cubicTo(0.40f * s, 0.82f * s, 0.48f * s, 0.98f * s, 0.58f * s, 0.90f * s)
                    cubicTo(0.68f * s, 0.82f * s, 0.76f * s, 0.98f * s, 0.88f * s, 0.90f * s)
                }
                drawPath(wave, color, style = Stroke(width = 0.05f * s, cap = StrokeCap.Round))
            }
            else -> {
                for (y in floatArrayOf(0.28f, 0.50f, 0.72f)) {
                    drawLine(
                        color, Offset(0.18f * s, y * s), Offset(0.82f * s, y * s),
                        strokeWidth = 0.09f * s, cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

// ───────────────────────── меню ─────────────────────────

@Composable
fun MenuScreen(
    onBack: () -> Unit, onSettings: () -> Unit, onStats: () -> Unit, onHistory: () -> Unit,
    onExport: () -> Unit, onAbout: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(tr(R.string.s_menyu), style = MaterialTheme.typography.headlineSmall)
        MenuItem(tr(R.string.s_osnovnye_nastroyki), tr(R.string.s_sotovye_seti_ble_vid), onSettings)
        MenuItem(tr(R.string.s_statistika), tr(R.string.s_novye_metki_i_proydennoe), onStats)
        MenuItem(tr(R.string.s_istoriya_i_lokalnaya_baza), tr(R.string.s_zapisannye_vyshki_ble_ustroystva), onHistory)
        MenuItem(tr(R.string.s_eksport), tr(R.string.s_sohranit_dannye_v_fayl), onExport)
        MenuItem(tr(R.string.s_o_prilozhenii), tr(R.string.s_opisanie_versiya_avtory_litsenzii), onAbout)
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
    }
}

@Composable
private fun MenuItem(title: String, subtitle: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ───────────────────────── статистика ─────────────────────────

@Composable
fun StatsScreen(onBack: () -> Unit) {
    val statsOn by AppState.statsOn.collectAsState()
    val colors by AppState.colors.collectAsState()
    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(tr(R.string.s_statistika), style = MaterialTheme.typography.headlineSmall)
        StatsSection(statsOn, colors)
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
    }
}

// ───────────────────────── история и локальная база ─────────────────────────

private fun fDate(ms: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
fun HistoryScreen(onBack: () -> Unit, onShowOnMap: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    var towers by remember { mutableStateOf<List<LocalTower>?>(null) }
    var ble by remember { mutableStateOf<LogSnapshot?>(null) }
    var wifi by remember { mutableStateOf<LogSnapshot?>(null) }
    var seen by remember { mutableStateOf<List<SeenEntry>?>(null) }
    var confirmClear by remember { mutableStateOf(-1) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        while (true) {
            towers = withContext(Dispatchers.IO) { UnknownStore.snapshot() }
            seen = withContext(Dispatchers.IO) { SeenStore.snapshot() }
            ble = withContext(Dispatchers.IO) { BleLog.snapshot(BleStore) }
            wifi = withContext(Dispatchers.IO) { WifiLog.snapshot(WifiStore) }
            delay(5000L)
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(tr(R.string.s_istoriya_i_lokalnaya_baza), style = MaterialTheme.typography.headlineSmall)

        val labels = listOf(
            tr(R.string.s_vyshki_1_s, towers?.size ?: "…"),
            "BLE (${ble?.total ?: "…"})",
            "Wi-Fi (${wifi?.total ?: "…"})",
            tr(R.string.s_vse_vyshki_1_s, seen?.size ?: "…")
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            labels.forEachIndexed { i, label ->
                if (i == tab) {
                    Button(
                        onClick = { tab = i }, modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) { Text(label, maxLines = 1, fontSize = 11.sp) }
                } else {
                    OutlinedButton(
                        onClick = { tab = i }, modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) { Text(label, maxLines = 1, fontSize = 11.sp) }
                }
            }
        }

        if (tab == 1 || tab == 2) {
            OutlinedButton(onClick = { confirmClear = tab }) { Text(tr(R.string.s_ochistit_zhurnal)) }
        }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tab) {
                0 -> {
                    val l = towers
                    if (l == null) item { Text(tr(R.string.s_zagruzka)) }
                    else if (l.isEmpty()) item { Text(tr(R.string.s_poka_net_zapisannyh_vyshek)) }
                    else items(l) { t ->
                        Card(Modifier.fillMaxWidth().clickable { AppState.focus.value = t.lat to t.lon; onShowOnMap() }) {
                            Column(Modifier.padding(10.dp)) {
                                Text(t.label)
                                Text(
                                    tr(R.string.s_1_s_tochek_2, t.bins, if (t.ready) tr(R.string.s_gotova) else tr(R.string.s_obuchaetsya), t.range),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    tr(R.string.s_1_s_2_s_2, f5(t.lat), f5(t.lon), fDate(t.updated)),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
                1 -> {
                    val l = ble
                    if (l == null) item { Text(tr(R.string.s_zagruzka)) }
                    else if (l.rows.isEmpty()) item {
                        Text(tr(R.string.s_zhurnal_pust_on_popolnyaetsya))
                    } else {
                        if (l.total > l.rows.size) {
                            item { Text(tr(R.string.s_pokazany_poslednie_1_s, l.rows.size, l.total), style = MaterialTheme.typography.bodySmall) }
                        }
                        items(l.rows) { r ->
                            LogRowCard(r, "") { lat, lon -> AppState.focus.value = lat to lon; onShowOnMap() }
                        }
                    }
                }
                2 -> {
                    val l = wifi
                    if (l == null) item { Text(tr(R.string.s_zagruzka)) }
                    else if (l.rows.isEmpty()) item {
                        Text(tr(R.string.s_zhurnal_pust_on_popolnyaetsya_2))
                    } else {
                        if (l.total > l.rows.size) {
                            item { Text(tr(R.string.s_pokazany_poslednie_1_s, l.rows.size, l.total), style = MaterialTheme.typography.bodySmall) }
                        }
                        items(l.rows) { r ->
                            LogRowCard(r, tr(R.string.s_skrytaya_set)) { lat, lon -> AppState.focus.value = lat to lon; onShowOnMap() }
                        }
                    }
                }
                else -> {
                    val l = seen
                    if (l == null) item { Text(tr(R.string.s_zagruzka)) }
                    else if (l.isEmpty()) item { Text(tr(R.string.s_zhurnal_poka_pust)) }
                    else items(l) { e ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp)) {
                                Text(e.key)
                                Text(
                                    when (e.type) {
                                        'C' -> tr(R.string.s_est_v_baze)
                                        'U' -> tr(R.string.s_net_v_baze)
                                        else -> tr(R.string.s_sosed_bez_cell_id_2)
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        }

        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
    }

    if (confirmClear == 1 || confirmClear == 2) {
        val isBle = confirmClear == 1
        AlertDialog(
            onDismissRequest = { confirmClear = -1 },
            title = { Text(if (isBle) tr(R.string.s_ochistit_zhurnal_ble) else tr(R.string.s_ochistit_zhurnal_wi_fi)) },
            text = { Text(tr(R.string.s_vse_zapisi_zhurnala_budut)) },
            confirmButton = {
                TextButton(onClick = {
                    if (isBle) BleLog.clear() else WifiLog.clear()
                    confirmClear = -1
                    reload++
                }) { Text(tr(R.string.s_ochistit)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = -1 }) { Text(tr(R.string.s_otmena)) } }
        )
    }
}

@Composable
private fun LogRowCard(r: LogRow, nullName: String, onShow: (Double, Double) -> Unit) {
    val lat = r.lat
    val lon = r.lon
    val title = (r.name ?: nullName).let { if (it.isEmpty()) r.addr else "$it  ${r.addr}" }
    Card(
        Modifier.fillMaxWidth().then(
            if (lat != null && lon != null) Modifier.clickable { onShow(lat, lon) } else Modifier
        )
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(title)
            Text(tr(R.string.s_slyshno_1_s_raz, r.hits, r.maxRssi), style = MaterialTheme.typography.bodySmall)
            Text(
                tr(R.string.s_pervyy_raz_1_s, fDate(r.first), fDate(r.last)),
                style = MaterialTheme.typography.bodySmall
            )
            if (r.status != null) Text(r.status, style = MaterialTheme.typography.bodySmall)
            if (lat != null && lon != null) {
                Text(
                    tr(R.string.s_1_s_2_s_3, if (r.devicePos) tr(R.string.s_polozhenie_metki) else tr(R.string.s_slyshal_zdes), f5(lat), f5(lon)),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

// ───────────────────────── о приложении ─────────────────────────

private val ABOUT_DATE get() = tr(R.string.release_date)

@Composable
private fun AboutSection(title: String, lines: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val version = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }
    // имя автора можно задать в settings.properties: authorName=...
    val author = Prefs.get("authorName", "Barsik784")

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(tr(R.string.s_o_prilozhenii), style = MaterialTheme.typography.headlineSmall)
        Text("CellMonitor", style = MaterialTheme.typography.titleLarge)
        Text(tr(R.string.s_versiya_1_s_2, version, ABOUT_DATE))

        AboutSection(
            tr(R.string.s_opisanie),
            listOf(
                tr(R.string.s_cellmonitor_prilozhenie_dlya_opredeleniy),
                tr(R.string.s_koordinaty_vyshek_berutsya_iz),
                tr(R.string.s_karty_rabotayut_offlayn_dopolnitelno)
            )
        )

        AboutSection(
            tr(R.string.s_ideya_proekta),
            listOf(
                tr(R.string.s_cellmonitor_sozdavalsya_kak_besplatnaya)
            )
        )

        AboutSection(
            tr(R.string.s_avtory),
            listOf(
                tr(R.string.s_1_s_ideya_postanovka, author),
                tr(R.string.s_claude_ii_assistent_anthropic)
            )
        )

        AboutSection(
            tr(R.string.s_dannye_i_litsenzii),
            listOf(
                tr(R.string.s_karty_openstreetmap_contributors_dannye),
                tr(R.string.s_mapsforge_biblioteka_offlayn_kart),
                tr(R.string.s_opencellid_baza_vyshek_litsenziya),
                tr(R.string.s_jetpack_compose_androidx_kotlin)
            )
        )

        AboutSection(
            tr(R.string.s_litsenziya_prilozheniya),
            listOf(
                tr(R.string.s_cellmonitor_rasprostranyaetsya_po_litsen),
                "Vectors and icons by SVG Repo (www.svgrepo.com)",
                MIT_TEXT
            )
        )

        AboutSection(
            tr(R.string.s_vazhno),
            listOf(
                tr(R.string.s_prilozhenie_daet_priblizitelnuyu_otsenku),
                tr(R.string.s_dannye_vyshki_gps_tochki),
                tr(R.string.s_bluetooth_adresa_chuzhih_ustroystv),
                tr(R.string.s_eto_spravochnaya_informatsiya_a)
            )
        )

        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
    }
}

// ───────────────────────── тема ─────────────────────────

private val THEMES = listOf("auto" to tr(R.string.s_avto), "light" to tr(R.string.s_svetlaya), "dark" to tr(R.string.s_temnaya), "amoled" to "AMOLED")

/** Тема: Авто (как в системе), Светлая, Тёмная, AMOLED (чисто чёрный фон). Карта остаётся светлой. */
@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val mode by AppState.theme.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val dark = when (mode) {
        "light" -> false
        "dark", "amoled" -> true
        else -> systemDark
    }
    val scheme = when {
        !dark -> lightColorScheme()
        mode == "amoled" -> darkColorScheme(
            background = Color.Black,
            surface = Color.Black,
            surfaceVariant = Color(0xFF121212),
            surfaceContainerHighest = Color(0xFF1C1C1C)
        )
        else -> darkColorScheme()
    }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? ComponentActivity)?.window
        if (window != null) {
            val c = WindowCompat.getInsetsController(window, view)
            c.isAppearanceLightStatusBars = !dark
            c.isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            content()
        }
    }
}

/** Выбор темы одной строкой, не сворачивается. */
@Composable
private fun ThemeSection(current: String, onPick: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr(R.string.s_tema), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                THEMES.forEach { (id, label) ->
                    if (id == current) {
                        Button(
                            onClick = { onPick(id) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 2.dp)
                        ) { Text(label, maxLines = 1, fontSize = 13.sp) }
                    } else {
                        OutlinedButton(
                            onClick = { onPick(id) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 2.dp)
                        ) { Text(label, maxLines = 1, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
}

// ───────────────────────── лицензия и цвета ─────────────────────────

private val MIT_TEXT = """
MIT License

Copyright (c) 2026 Barsik784

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
""".trimIndent()

private val COLOR_ITEMS = listOf(
    "cell0" to tr(R.string.s_vyshka_podklyuchena_seychas),
    "cell1" to tr(R.string.s_vyshka_predyduschaya),
    "cell2" to tr(R.string.s_vyshka_starshe),
    "cell3" to tr(R.string.s_vyshka_samaya_staraya),
    "cellAll" to tr(R.string.s_vyshka_iz_bazy_fon),
    "learn" to tr(R.string.s_vyshka_uchitsya),
    "ble" to tr(R.string.s_ble_ustroystvo),
    "wifi" to tr(R.string.s_wi_fi_tochka),
    "gps" to tr(R.string.s_moya_pozitsiya_gps),
    "est" to tr(R.string.s_pozitsiya_po_vyshkam),
    "focus" to tr(R.string.s_vybrannaya_tochka_iz_istorii)
)

private val PALETTE = listOf(
    0xE53935, 0xE91E63, 0x8E24AA, 0x5E35B1, 0x3949AB, 0x1E88E5,
    0x039BE5, 0x00ACC1, 0x00897B, 0x43A047, 0x7CB342, 0xC0CA33,
    0xFDD835, 0xFFB300, 0xFB8C00, 0xF4511E, 0x757575, 0x000000
)

private fun composeColor(rgb: Int) = Color((0xFF shl 24) or (rgb and 0xFFFFFF))

/** Группа «Цвета меток»: свёрнута, по нажатию на цвет открывается выбор. */
@Composable
private fun ColorSection(colors: MarkerColors) {
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(tr(R.string.s_tsveta_metok), style = MaterialTheme.typography.titleMedium)
                    if (!expanded) {
                        Text(tr(R.string.s_vyshki_ble_moya_pozitsiya), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(if (expanded) "▲" else "▼")
            }
            if (expanded) {
                COLOR_ITEMS.forEach { (id, label) ->
                    ColorRow(label, colors.get(id)) { editing = id }
                }
                OutlinedButton(onClick = { Prefs.resetColors() }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr(R.string.s_sbrosit_tsveta))
                }
            }
        }
    }
    val id = editing
    if (id != null) {
        ColorDialog(
            title = COLOR_ITEMS.firstOrNull { it.first == id }?.second ?: tr(R.string.s_tsvet),
            current = colors.get(id),
            onPick = { Prefs.setColor(id, it); editing = null },
            onDismiss = { editing = null }
        )
    }
}

@Composable
private fun ColorRow(label: String, rgb: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(composeColor(rgb)).border(1.dp, Color.Gray, CircleShape)
        )
        Text(label, Modifier.weight(1f).padding(start = 12.dp))
        Text(String.format(Locale.US, "#%06X", rgb and 0xFFFFFF), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ColorDialog(title: String, current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    var hex by remember { mutableStateOf(String.format(Locale.US, "#%06X", current and 0xFFFFFF)) }
    val parsed = hex.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PALETTE.chunked(6).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { c ->
                            Box(
                                Modifier.size(34.dp).clip(CircleShape).background(composeColor(c))
                                    .border(1.dp, Color.Gray, CircleShape).clickable { onPick(c) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = hex,
                    onValueChange = { hex = it.take(7).uppercase() },
                    label = { Text(tr(R.string.s_hex_naprimer_1e88e5)) },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let(onPick) }, enabled = parsed != null) { Text(tr(R.string.s_primenit)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.s_otmena)) } }
    )
}

@Composable
private fun PassesSlider(value: Int, onCommit: (Int) -> Unit) {
    var v by remember(value) { mutableStateOf(value.toFloat()) }
    Text(tr(R.string.s_proezdov_mimo_dlya_podtverzhdeniya, v.toInt()))
    Slider(
        value = v,
        onValueChange = { v = it },
        onValueChangeFinished = { onCommit(v.toInt()) },
        valueRange = 2f..10f,
        steps = 7
    )
}

@Composable
private fun WifiRow(w: WifiItem) {
    Column {
        Text("${w.ssid ?: tr(R.string.s_skrytaya_set)}  ${w.bssid}  ${w.rssi} dBm")
        Text(w.info ?: tr(R.string.s_polozhenie_ne_zapisano), style = MaterialTheme.typography.bodySmall)
    }
}

// ───────────────────────── тема карты ─────────────────────────

private val MAP_STYLES = listOf("auto" to tr(R.string.s_kak_tema), "light" to tr(R.string.s_svetlaya), "dark" to tr(R.string.s_temnaya))

/** Отдельный выбор стиля карты. «Тёмная» использует встроенный тёмный стиль Mapsforge. */
@Composable
private fun MapStyleSection(current: String, info: String, onPick: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr(R.string.s_tema_karty), style = MaterialTheme.typography.titleMedium)
            if (info.isNotEmpty()) Text(tr(R.string.s_seychas_1_s, info), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MAP_STYLES.forEach { (id, label) ->
                    if (id == current) {
                        Button(
                            onClick = { onPick(id) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 2.dp)
                        ) { Text(label, maxLines = 1, fontSize = 13.sp) }
                    } else {
                        OutlinedButton(
                            onClick = { onPick(id) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 2.dp)
                        ) { Text(label, maxLines = 1, fontSize = 13.sp) }
                    }
                }
            }
            Text(
                tr(R.string.s_kak_tema_beret_svetluyu),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/** Заголовок раздела в меню: название, число устройств, стрелка. count < 0 значит «выключено». */
@Composable
private fun SectionHeader(name: String, count: Int, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (count < 0) tr(R.string.s_1_s_vykl, name) else "$name: $count",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall
        )
        if (count >= 0) Text(if (open) "▲" else "▼")
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ───────────────────────── работа в фоне ─────────────────────────

@Composable
private fun BackgroundSection(granted: Boolean, onRequest: () -> Unit, onBattery: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr(R.string.s_rabota_v_fone), style = MaterialTheme.typography.titleMedium)
            Text(
                if (granted) tr(R.string.s_geolokatsiya_razreshit_vsegda_vydana)
                else tr(R.string.s_geolokatsiya_seychas_tolko_pri),
                style = MaterialTheme.typography.bodySmall
            )
            if (!granted) {
                Button(onClick = onRequest, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_razreshit_vsegda)) }
                Text(
                    tr(R.string.s_android_otkroet_stranitsu_razresheniy),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            OutlinedButton(onClick = onBattery, modifier = Modifier.fillMaxWidth()) {
                Text(tr(R.string.s_nastroyki_batarei_ne_ogranichivat))
            }
        }
    }
}

// ───────────────────────── статистика ─────────────────────────

private val STAT_RANGES = listOf("day" to tr(R.string.s_den), "week" to tr(R.string.s_nedelya), "month" to tr(R.string.s_mesyats), "year" to tr(R.string.s_god))

@Composable
private fun StatsSection(statsOn: Boolean, colors: MarkerColors) {
    var range by remember { mutableStateOf("week") }
    var data by remember { mutableStateOf<StatsSeries?>(null) }

    LaunchedEffect(range) {
        while (true) {
            data = withContext(Dispatchers.IO) { Stats.series(range) }
            delay(5000L)
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            run {
                SwitchRow(tr(R.string.s_vesti_statistiku_pishetsya_poka), statsOn) { Prefs.setStatsOn(it) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    STAT_RANGES.forEach { (id, label) ->
                        if (id == range) {
                            Button(
                                onClick = { range = id }, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 2.dp)
                            ) { Text(label, maxLines = 1, fontSize = 13.sp) }
                        } else {
                            OutlinedButton(
                                onClick = { range = id }, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 2.dp)
                            ) { Text(label, maxLines = 1, fontSize = 13.sp) }
                        }
                    }
                }
                val d = data
                if (d == null) {
                    Text(tr(R.string.s_zagruzka))
                } else {
                    BarChart(
                        tr(R.string.s_novye_metki),
                        d.labels,
                        listOf(d.cell.map { it.toFloat() }, d.wifi.map { it.toFloat() }, d.ble.map { it.toFloat() }),
                        listOf(composeColor(colors.cell0), composeColor(colors.wifi), composeColor(colors.ble)),
                        listOf(tr(R.string.s_vyshki), "Wi-Fi", "BLE")
                    ) { it.toInt().toString() }
                    BarChart(
                        tr(R.string.s_proydennoe_rasstoyanie_km),
                        d.labels,
                        listOf(d.km),
                        listOf(MaterialTheme.colorScheme.primary),
                        emptyList()
                    ) { String.format(Locale.US, "%.1f", it) }
                    Text(
                        tr(R.string.s_za_period_1_s, d.cell.sum() + d.wifi.sum() + d.ble.sum(), String.format(Locale.US, "%.1f", d.km.sum())),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    tr(R.string.s_den_pokazan_po_chasam),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

/** Столбчатая диаграмма (при нескольких рядах столбцы составные). Подписи по краям и посередине. */
@Composable
private fun BarChart(
    title: String,
    labels: List<String>,
    series: List<List<Float>>,
    colors: List<Color>,
    legend: List<String>,
    fmt: (Float) -> String
) {
    val n = labels.size
    val totals = (0 until n).map { i -> series.sumOf { it[i].toDouble() }.toFloat() }
    val maxV = (totals.maxOrNull() ?: 0f).coerceAtLeast(1f)
    val axis = MaterialTheme.colorScheme.outline
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(tr(R.string.s_maksimum_za_stolbets_1, fmt(maxV)), style = MaterialTheme.typography.bodySmall)
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val w = size.width
            val h = size.height
            drawLine(axis, Offset(0f, h), Offset(w, h), strokeWidth = 2f)
            val slot = w / n
            val bw = slot * 0.7f
            for (i in 0 until n) {
                var y = h
                for (s in series.indices) {
                    val v = series[s][i]
                    if (v <= 0f) continue
                    val bh = v / maxV * (h - 4f)
                    drawRect(colors[s], Offset(i * slot + (slot - bw) / 2, y - bh), Size(bw, bh))
                    y -= bh
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(labels.first(), style = MaterialTheme.typography.labelSmall)
            Text(labels[n / 2], style = MaterialTheme.typography.labelSmall)
            Text(labels.last(), style = MaterialTheme.typography.labelSmall)
        }
        if (legend.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                legend.forEachIndexed { i, name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(colors[i]))
                        Text(" $name", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

// ───────────────────────── стиль особых меток ─────────────────────────

@Composable
private fun MarkStyleSection() {
    var expanded by remember { mutableStateOf(false) }
    val titles = listOf(
        MarkKind.GPS to tr(R.string.style_gps), MarkKind.EST to tr(R.string.style_est),
        MarkKind.SEARCH to tr(R.string.style_search), MarkKind.SELECTED to tr(R.string.style_selected)
    )
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
                Text(tr(R.string.style_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(if (expanded) "▲" else "▼")
            }
            if (expanded) titles.forEach { (kind, title) ->
                var shape by remember { mutableStateOf(MarkStyles.shape(kind)) }
                var size by remember { mutableStateOf(MarkStyles.size(kind).toFloat()) }
                Text(title, style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SHAPES.forEach { (id, label) ->
                        val pick = { shape = id; MarkStyles.setShape(kind, id) }
                        if (id == shape) {
                            Button(onClick = pick, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                                Text(label, fontSize = 18.sp)
                            }
                        } else {
                            OutlinedButton(onClick = pick, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                                Text(label, fontSize = 18.sp)
                            }
                        }
                    }
                }
                Text(tr(R.string.s_razmer_metok_1_s, size.toInt()))
                Slider(
                    value = size,
                    onValueChange = { size = it },
                    onValueChangeFinished = { MarkStyles.setSize(kind, size.toInt()) },
                    valueRange = 12f..48f
                )
            }
        }
    }
}
