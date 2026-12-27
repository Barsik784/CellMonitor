package org.barsik784.CellMonitor

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.mapsforge.core.model.LatLong

/** Переход на главный экран по нажатию на уведомление. */
object Nav {
    const val EXTRA = "openMain"
    val toMain = MutableStateFlow(0)
}

data class Edit(val lat: Double, val lon: Double, val note: String)

/** Ручные правки меток (edits.tsv). id: адрес BLE/Wi-Fi или mcc,net,area,cell вышки. */
object Edits {
    private val map = java.util.concurrent.ConcurrentHashMap<String, Edit>()
    private var file: File? = null

    @Volatile var version = 0
        private set

    fun init(ctx: Context) {
        val f = File(Prefs.dir(ctx), "edits.tsv")
        file = f
        if (!f.exists()) return
        try {
            f.forEachLine { line ->
                val p = line.split('\t')
                val lat = p.getOrNull(1)?.toDoubleOrNull()
                val lon = p.getOrNull(2)?.toDoubleOrNull()
                if (lat != null && lon != null) map[p[0]] = Edit(lat, lon, p.getOrNull(3) ?: "")
            }
        } catch (e: Exception) { }
    }

    fun get(id: String): Edit? = map[id]

    /** edit = null убирает правку. */
    @Synchronized
    fun set(id: String, edit: Edit?) {
        if (edit == null) map.remove(id) else map[id] = edit.copy(note = edit.note.replace('\t', ' ').replace('\n', ' '))
        try {
            file?.writeText(map.entries.joinToString("") { "${it.key}\t${it.value.lat}\t${it.value.lon}\t${it.value.note}\n" })
        } catch (e: Exception) { }
        BleStore.refresh(id)
        WifiStore.refresh(id)
        Tracker.reset()
        version++
    }
}

data class MarkItem(val id: String, val lat: Double, val lon: Double, val title: String, val info: String) {
    val label: String get() = Edits.get(id)?.note?.takeIf { it.isNotBlank() } ?: title
}

/** Все метки с известными адресом или номером (без базы OpenCellID). */
private fun knownItems(): List<MarkItem> {
    val towers = UnknownStore.snapshot().map {
        MarkItem(it.key.substringAfter(','), it.lat, it.lon, it.label, "range ${it.range} m, ${it.bins} pt")
    }
    val tracked = AppState.tracks.value.map {
        MarkItem(it.key.substringAfter(','), it.lat, it.lon, it.label, "${it.key}, range ${it.range} m, ${it.ageSec} s")
    }
    val points = (BleStore.snapshot().map { "BLE" to it } + WifiStore.snapshot().map { "Wi-Fi" to it }).map { (kind, p) ->
        MarkItem(p.addr, p.lat, p.lon, "$kind ${p.name ?: p.addr}", "${p.addr}\n${p.status}")
    }
    return tracked + towers + points
}

private fun itemsAt(ctx: Context, pos: LatLong): List<MarkItem> =
    (knownItems() + CellDb.get(ctx).near(pos.latitude, pos.longitude))
        .filter { Estimator.distM(it.lat, it.lon, pos.latitude, pos.longitude) <= 5.0 }
        .distinctBy { it.id }
        .take(4)

/** Подсказка над выбранной меткой: метаданные и карандаш. */
@Composable
fun MarkerBubble(controller: MapController, selected: LatLong?, onClose: () -> Unit) {
    if (selected == null) return
    val ctx = controller.view.context
    var items by remember(selected) { mutableStateOf<List<MarkItem>>(emptyList()) }
    var xy by remember { mutableStateOf(0 to 0) }
    var editing by remember(selected) { mutableStateOf<MarkItem?>(null) }

    LaunchedEffect(selected, Edits.version) {
        items = withContext(Dispatchers.IO) { itemsAt(ctx, selected) }
    }
    LaunchedEffect(selected) {
        while (true) {
            controller.view.mapViewProjection.toPixels(selected)?.let { xy = it.x.toInt() to it.y.toInt() }
            delay(50L)
        }
    }

    Card(
        Modifier.layout { measurable, c ->
            val p = measurable.measure(c.copy(minWidth = 0, minHeight = 0))
            layout(c.maxWidth, c.maxHeight) {
                p.place(
                    (xy.first - p.width / 2).coerceIn(0, maxOf(0, c.maxWidth - p.width)),
                    (xy.second - p.height - 40).coerceAtLeast(0)
                )
            }
        }.widthIn(max = 300.dp)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("%.5f, %.5f   ✕".format(selected.latitude, selected.longitude), Modifier.clickable(onClick = onClose))
            items.forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(item.label, style = MaterialTheme.typography.titleSmall)
                        Text(item.info, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { editing = item }) { Text("✏️") }
                }
            }
        }
    }

    editing?.let { item ->
        var lat by remember(item) { mutableStateOf(item.lat.toString()) }
        var lon by remember(item) { mutableStateOf(item.lon.toString()) }
        var note by remember(item) { mutableStateOf(Edits.get(item.id)?.note ?: "") }
        val la = lat.replace(',', '.').toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
        val lo = lon.replace(',', '.').toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(tr(R.string.edit_title)) },
            text = {
                Column {
                    OutlinedTextField(note, { note = it }, label = { Text(tr(R.string.edit_note)) })
                    OutlinedTextField(lat, { lat = it }, label = { Text(tr(R.string.edit_lat)) })
                    OutlinedTextField(lon, { lon = it }, label = { Text(tr(R.string.edit_lon)) })
                    AppState.gps.value?.let { g ->
                        TextButton(onClick = { lat = g.lat.toString(); lon = g.lon.toString() }) { Text(tr(R.string.edit_gps)) }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = la != null && lo != null, onClick = {
                    Edits.set(item.id, Edit(la!!, lo!!, note))
                    editing = null
                    onClose()
                }) { Text(tr(R.string.edit_save)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { Edits.set(item.id, null); editing = null; onClose() }) { Text(tr(R.string.edit_reset)) }
                    TextButton(onClick = { editing = null }) { Text(tr(R.string.edit_cancel)) }
                }
            }
        )
    }
}

/** Предупреждение, если GPS далеко от вычисленной позиции. */
fun spoofWarning(e: Estimate?, g: GpsFix?): String? {
    if (e == null || g == null) return null
    val d = Estimator.distM(e.lat, e.lon, g.lat, g.lon)
    val margin = when {
        e.src.endsWith("BLE") -> 30.0
        e.src.endsWith("Wi-Fi") -> 60.0
        else -> 500.0
    }
    return if (d <= e.radius + g.acc + margin) null else tr(R.string.s_gps_daleko_ot_vyshek, "${d.toInt()} m")
}

@Composable
fun SearchPanel(
    cells: Int, ble: Int, wifi: Int, warning: String?,
    modifier: Modifier, near: () -> LatLong,
    onStart: () -> Unit, onResults: (List<MarkItem>) -> Unit, onPick: (MarkItem?) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<MarkItem>>(emptyList()) }
    val ctx = LocalContext.current
    var picked by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    // выход из поиска: убираем и найденное, и выбранную метку
    fun close() {
        query = ""
        picked = false
        found = emptyList()
        focusManager.clearFocus()
        onPick(null)
    }
    BackHandler(enabled = query.isNotEmpty()) { close() }
    LaunchedEffect(found) { onResults(found) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        searching = false
        if (picked) return@LaunchedEffect      // в поле осталось имя выбранного объекта
        delay(350L)
        val q = query.trim()
        found = emptyList()
        if (q.isEmpty()) return@LaunchedEffect
        searching = true
        val center = near()
        withContext(Dispatchers.IO) {
            val n = MapSearch.norm(q)
            val own = knownItems()
                .filter { MapSearch.errors(n, MapSearch.norm("${it.label} ${it.title} ${it.id}")) <= MapSearch.allowed(n.length) }
                .distinctBy { it.id }.take(3)
            found = own
            try {
                MapSearch.search(ctx, q, center) { found = own + it }
            } catch (e: java.io.IOException) {
                AppState.message.value = "${e.message}"
            }
        }
        searching = false
    }
    Card(modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    if (query.isEmpty()) Text(tr(R.string.search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BasicTextField(
                        value = query, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) onStart() },
                        onValueChange = {
                            if (it.isEmpty()) close() else {
                                if (picked) onPick(null)
                                picked = false
                                query = it
                            }
                        }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (query.isNotEmpty()) Text("✕", Modifier.clickable { close() }.padding(6.dp))
                    listOf("Cells" to cells, "BLE" to ble, "Wi-Fi" to wifi).forEach { (name, n) ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (n < 0) "–" else "$n", fontSize = 13.sp, lineHeight = 15.sp)
                            Text(name, fontSize = 9.sp, lineHeight = 11.sp)
                        }
                    }
                }
            }
            // видно два результата, остальные прокручиваются
            val scroll = rememberScrollState()
            val bar = MaterialTheme.colorScheme.primary
            Column(
                Modifier.heightIn(max = 88.dp)
                    // полоса прокрутки: видно, что список листается
                    .drawWithContent {
                        drawContent()
                        if (scroll.maxValue in 1 until Int.MAX_VALUE) {
                            val total = size.height + scroll.maxValue
                            val thumb = maxOf(size.height * size.height / total, 20.dp.toPx())
                            val top = (size.height - thumb) * scroll.value / scroll.maxValue
                            val w = 4.dp.toPx()
                            drawRoundRect(bar.copy(alpha = 0.2f), Offset(size.width - w, 0f), Size(w, size.height), CornerRadius(w))
                            drawRoundRect(bar, Offset(size.width - w, top), Size(w, thumb), CornerRadius(w))
                        }
                    }
                    .verticalScroll(scroll)
                    .padding(end = 10.dp)
            ) {
            found.forEach { item ->
                Box(
                    Modifier.fillMaxWidth().height(44.dp).clickable {
                        picked = true
                        query = item.label
                        found = emptyList()
                        focusManager.clearFocus()
                        onPick(item)
                    },
                    contentAlignment = Alignment.CenterStart
                ) { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            }
            if (searching) Text(tr(R.string.search_busy), Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
            else if (!picked && query.trim().length >= 2 && found.isEmpty()) Text(tr(R.string.search_empty), Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
            warning?.let { Text(it, color = Color(0xFFC62828), style = MaterialTheme.typography.bodySmall) }
        }
    }
}
