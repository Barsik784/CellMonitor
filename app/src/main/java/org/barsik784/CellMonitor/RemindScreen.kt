package org.barsik784.CellMonitor

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.mapsforge.core.model.LatLong
import java.util.Locale

@Composable
fun RemindScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val controller = remember { MapController(ctx) }
    DisposableEffect(Unit) { onDispose { controller.destroy() } }
    val gps by AppState.gps.collectAsState()
    val theme by AppState.theme.collectAsState()
    val dark = theme == "dark" || theme == "amoled" || (theme != "light" && isSystemInDarkTheme())
    val saved = remember { Reminder.get() }
    val opts = rememberMapOptions()
    val estimate by AppState.estimate.collectAsState()
    // пока GPS не поймал спутники, берём последнее известное место или позицию по вышкам
    val lastKnown = remember { lastKnownPosition(ctx) }
    val me = gps?.let { it.lat to it.lon } ?: estimate?.let { it.lat to it.lon } ?: lastKnown
    fun text(lat: Double, lon: Double) = String.format(Locale.US, "%.6f, %.6f", lat, lon)
    var coords by remember { mutableStateOf(saved?.let { text(it.lat, it.lon) } ?: "") }
    var radius by remember { mutableStateOf((saved?.radius ?: 100).toString()) }

    val numbers = coords.split(',', ' ', ';').filter { it.isNotBlank() }.mapNotNull { it.toDoubleOrNull() }
    val point = if (numbers.size == 2 && numbers[0] in -90.0..90.0 && numbers[1] in -180.0..180.0)
        numbers[0] to numbers[1] else null
    val r = radius.toIntOrNull()?.takeIf { it in 20..50000 }

    LaunchedEffect(Unit) {
        controller.loadMap(MapStore.file(ctx), dark)
        controller.onTapPoint = { coords = text(it.latitude, it.longitude) }
        controller.follow = true
        if (saved != null) controller.focusOn(saved.lat, saved.lon)
    }
    // центрируем один раз, и только если пользователь ещё не сдвинул карту сам
    LaunchedEffect(me) {
        if (me != null && controller.follow) controller.focusOn(me.first, me.second)
    }
    LaunchedEffect(point, r, me, dark) {
        controller.showPick(
            me?.let { LatLong(it.first, it.second) }, opts.colors.gps,
            point?.let { LatLong(it.first, it.second) }, r ?: 0
        )
    }

    // карта занимает весь экран, кроме компактной панели снизу
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.systemBarsPadding().imePadding()) {
            AndroidView(factory = { controller.view }, modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds())
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    tr(if (me == null) R.string.remind_no_position else R.string.remind_hint),
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        coords, { coords = it }, Modifier.weight(2f), singleLine = true,
                        label = { Text(tr(R.string.remind_coords)) }, isError = coords.isNotEmpty() && point == null
                    )
                    OutlinedTextField(
                        radius, { radius = it }, Modifier.weight(1f), singleLine = true,
                        label = { Text(tr(R.string.remind_radius)) }, isError = r == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onBack) { Text(tr(R.string.s_nazad)) }
                    if (saved != null) OutlinedButton(onClick = { Reminder.set(null); onBack() }) {
                        Text(tr(R.string.remind_delete))
                    }
                    Button(
                        onClick = {
                            Reminder.set(Place(point!!.first, point.second, r!!))
                            onBack()
                        },
                        enabled = point != null && r != null, modifier = Modifier.weight(1f)
                    ) { Text(tr(R.string.remind_save)) }
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
private fun lastKnownPosition(ctx: Context): Pair<Double, Double>? = try {
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }
        .maxByOrNull { it.time }?.let { it.latitude to it.longitude }
} catch (e: SecurityException) {
    null
}
