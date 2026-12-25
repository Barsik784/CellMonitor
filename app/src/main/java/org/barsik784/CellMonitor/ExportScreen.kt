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

        Text(
            tr(R.string.s_neskolko_naborov_sohranyayutsya_odnim),
            style = MaterialTheme.typography.bodySmall
        )
        Button(
            onClick = { status = ""; save.launch(Export.fileName(chosen, format)) },
            enabled = chosen.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text(tr(R.string.s_sohranit_v_fayl)) }
        if (status.isNotEmpty()) Text(status)
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.s_nazad)) }
    }
}
