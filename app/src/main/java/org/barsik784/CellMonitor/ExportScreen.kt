package org.barsik784.CellMonitor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ExportScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sets by remember { mutableStateOf(emptySet<ExportSet>()) }
    var format by remember { mutableStateOf(ExportFormat.CSV) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var warn by remember { mutableStateOf(false) }

    val rows by AppState.dbRows.collectAsState()
    // пункт про CSV показываем, только если база импортирована
    val visible = ExportSet.values().filter { it != ExportSet.CELL_DB || rows > 0L }

    // порядок как в списке; в геоформатах наборы без координат не участвуют
    val chosen = visible.filter { it in sets && (it.geo || !format.geoOnly) }

    val save = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null && chosen.isNotEmpty()) {
            val what = chosen
            val how = format
            busy = true
            status = tr(R.string.s_sohranyayu)
            scope.launch {
                status = withContext(Dispatchers.IO) {
                    try {
                        val out = ctx.contentResolver.openOutputStream(uri, "wt")
                            ?: throw IllegalStateException(tr(R.string.s_ne_udalos_otkryt_fayl))
                        val n = out.use { Export.write(it, what, how) }
                        tr(R.string.s_gotovo_zapisey_1_s, n)
                    } catch (e: Exception) {
                        tr(R.string.s_ne_udalos_sohranit_1, e.message)
                    }
                }
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(tr(R.string.s_eksport), style = MaterialTheme.typography.headlineSmall)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(tr(R.string.s_chto_eksportirovat), style = MaterialTheme.typography.titleMedium)
                var group = ""
                visible.forEach { s ->
                    if (s.group != group) {
                        group = s.group
                        if (group.isNotEmpty()) Text("$group:", style = MaterialTheme.typography.titleSmall)
                    }
                    val enabled = s.geo || !format.geoOnly
                    val toggle = { sets = if (s in sets) sets - s else sets + s }
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = toggle),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = enabled && s in sets, onCheckedChange = { toggle() }, enabled = enabled)
                        Text(if (enabled) s.title else tr(R.string.s_1_s_net_koordinat, s.title))
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(tr(R.string.s_format), style = MaterialTheme.typography.titleMedium)
                ExportFormat.values().forEach { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { format = f },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = f == format, onClick = { format = f })
                        Text(if (f.geoOnly) tr(R.string.s_1_s_dlya_kart, f.title) else f.title)
                    }
                }
            }
        }

        Button(
            onClick = { status = ""; warn = true },
            enabled = chosen.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text(tr(R.string.s_sohranit_v_fayl)) }
        if (status.isNotEmpty()) Text(status)
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
        Text(tr(R.string.export_note), style = MaterialTheme.typography.bodySmall)
    }

    if (warn) ExportWarning(
        onAccept = { warn = false; save.launch(Export.fileName(chosen, format)) },
        onCancel = { warn = false }
    )
}

/** Предупреждение перед экспортом: «Продолжить» доступно только после прокрутки текста до конца. */
@Composable
private fun ExportWarning(onAccept: () -> Unit, onCancel: () -> Unit) {
    val scroll = rememberScrollState()
    var read by remember { mutableStateOf(false) }
    // maxValue равен Int.MAX_VALUE, пока текст не измерен
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.maxValue != Int.MAX_VALUE && scroll.value >= scroll.maxValue - 8 }
            .collect { if (it) read = true }
    }
    // мигание около 1 раза в секунду: частые вспышки вредны для глаз
    val blink by rememberInfiniteTransition(label = "warn").animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
        label = "alpha"
    )
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

    Dialog(onDismissRequest = onCancel) {
        Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 6.dp) {
            Column(
                Modifier.heightIn(max = maxHeight).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Canvas(Modifier.size(64.dp).alpha(blink)) {
                    val w = size.width
                    val h = size.height
                    val triangle = Path().apply {
                        moveTo(w / 2, h * 0.04f)
                        lineTo(w * 0.98f, h * 0.92f)
                        lineTo(w * 0.02f, h * 0.92f)
                        close()
                    }
                    drawPath(triangle, Color(0xFFFFC107))
                    drawLine(Color.Black, Offset(w / 2, h * 0.34f), Offset(w / 2, h * 0.64f), w * 0.1f, StrokeCap.Round)
                    drawCircle(Color.Black, w * 0.06f, Offset(w / 2, h * 0.79f))
                }
                Text(
                    tr(R.string.warn_title),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Card(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Text(
                        tr(R.string.warn_law),
                        Modifier.verticalScroll(scroll).padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (!read) Text(tr(R.string.warn_scroll), style = MaterialTheme.typography.bodySmall)
                Button(onClick = onAccept, enabled = read, modifier = Modifier.fillMaxWidth()) {
                    Text(tr(R.string.warn_accept))
                }
                TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(tr(R.string.warn_cancel))
                }
            }
        }
    }
}
