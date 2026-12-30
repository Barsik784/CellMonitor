package org.barsik784.CellMonitor

import android.Manifest
import android.bluetooth.le.ScanFilter
import android.os.PowerManager
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import java.util.concurrent.ConcurrentHashMap
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.telephony.CellInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class ScanService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false
    private var lm: LocationManager? = null
    private val noteCache = HashMap<String, String>()

    private class BleDev(val addr: String, var name: String?, var rssi: Int, var peak: Int, var last: Long) {
        var logged = 0L
    }
    private val bleSeen = ConcurrentHashMap<String, BleDev>()
    private var bleScanner: BluetoothLeScanner? = null
    private var lastBleTry = 0L
    private var bleStartedAt = 0L
    private var bleScreenOn = true
    private var lastBleResult = 0L
    private var wifiLastScan = 0L
    private val wifiSeenTs = HashMap<String, Long>()
    private val bleCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) { onBle(result) }
        override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { onBle(it) } }
        override fun onScanFailed(errorCode: Int) {
            AppState.message.value = tr(R.string.s_ble_oshibka_skanirovaniya_1, errorCode)
        }
    }
    private var lastRows = -1L

    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val fix = GpsFix(location.latitude, location.longitude, location.accuracy, location.time)
            AppState.gps.value = fix
            GpsTrail.add(fix)
            Stats.onFix(fix)
            TrackRec.add(fix)
            Reminder.check(this@ScanService, fix)
        }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)

        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted || (!AppState.searchOn.value && !AppState.gpsOn.value && !AppState.bleOn.value && !AppState.wifiOn.value)) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!started) {
            started = true
            TrackRec.restore()
            AppState.scanning.value = true

            // выключили обе кнопки: сервис останавливается сам
            scope.launch {
                combine(AppState.searchOn, AppState.gpsOn, AppState.bleOn, AppState.wifiOn) { a, b, c, d -> a || b || c || d }
                    .collect { if (!it) stopSelf() }
            }
            // GPS по кнопке
            scope.launch {
                AppState.gpsOn.collect { on -> if (on) registerGps() else unregisterGps() }
            }
            // итоговая позиция: Cell, затем уточнение через Wi-Fi, затем через BLE.
            // Чтобы круг не прыгал: более точный источник удерживается ещё 20 секунд после пропажи,
            // а при том же уровне точности позиция и радиус сглаживаются.
            scope.launch {
                var shown: Estimate? = null
                var fineAt = 0L
                var goodAt = 0L
                while (isActive) {
                    val raw = Estimator.fuse(
                        AppState.cellEstimate.value, AppState.wifiHeard.value, AppState.bleHeard.value
                    )
                    val now = System.currentTimeMillis()
                    val out: Estimate? = when {
                        raw == null -> if (shown != null && now - goodAt <= 20_000L) shown else null
                        shown == null -> raw
                        Estimator.rank(raw) < Estimator.rank(shown) && now - fineAt <= 20_000L &&
                            Estimator.distM(shown.lat, shown.lon, raw.lat, raw.lon) <= raw.radius -> shown
                        Estimator.rank(raw) == Estimator.rank(shown) &&
                            Estimator.distM(shown.lat, shown.lon, raw.lat, raw.lon) <= shown.radius + raw.radius ->
                            Estimate(
                                0.6 * shown.lat + 0.4 * raw.lat, 0.6 * shown.lon + 0.4 * raw.lon,
                                0.6 * shown.radius + 0.4 * raw.radius, raw.used, raw.src
                            )
                        else -> raw
                    }
                    if (raw != null) {
                        goodAt = now
                        if (Estimator.rank(raw) >= 2) fineAt = now
                    }
                    shown = out
                    AppState.estimate.value = out
                    Stats.flushIfDue(now)
                    delay(2000)
                }
            }
            // уведомление со статистикой
            scope.launch {
                val nmgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                while (isActive) {
                    delay(5000)
                    try { nmgr.notify(1, buildNotification()) } catch (e: Exception) { }
                }
            }
            // Wi-Fi по настройке
            scope.launch {
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
                while (isActive) {
                    if (AppState.wifiOn.value) {
                        wifiTick(wm)
                        delay(5000)
                    } else {
                        AppState.wifi.value = emptyList()
                        AppState.wifiHeard.value = emptyList()
                        WifiLog.flushIfDue(System.currentTimeMillis(), true)
                        delay(2000)
                    }
                }
            }
            // BLE по настройке
            scope.launch { AppState.bleOn.collect { on -> if (on) startBle() else stopBle() } }
            scope.launch {
                while (isActive) {
                    if (AppState.bleOn.value) {
                        val now = System.currentTimeMillis()
                        // Android переводит долгий скан в «оппортунистический» (результаты почти перестают
                        // приходить) и не отдаёт скан без фильтров при выключенном экране.
                        // Поэтому перезапускаем скан: раз в 10 минут, при смене состояния экрана
                        // и если 90 секунд не было ни одного результата.
                        val screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
                        val stale = bleScanner != null && (
                            now - bleStartedAt > 10 * 60_000L ||
                                screenOn != bleScreenOn ||
                                now - lastBleResult > 90_000L
                            )
                        if ((bleScanner == null || stale) && now - lastBleTry > 10_000L) {
                            lastBleTry = now
                            startBle()
                        }
                        bleSeen.values.removeAll { now - it.last > 15_000L }
                        val devs = bleSeen.values.sortedByDescending { it.rssi }
                        if (AppState.correctOn.value) {
                            val g = AppState.gps.value
                            if (g != null && now - g.time <= 10_000L && g.acc <= 30f) {
                                for (d in devs) BleStore.record(d.addr, d.peak, g, now)
                                BleStore.evaluate(now)
                            }
                        }
                        // журнал: всё, что услышали с прошлого такта, независимо от GPS и «Корр.»
                        val gNow = AppState.gps.value
                        for (d in devs) {
                            if (d.last > d.logged) {
                                BleLog.hit(d.addr, null, d.peak, gNow, d.last)
                                d.logged = d.last
                            }
                        }
                        BleLog.flushIfDue(now)
                        for (d in devs) d.peak = d.rssi
                        Anchors.check(BleStore, true, devs.map { it.addr }.toSet(), screenOn, now)
                        AppState.ble.value = devs.map { BleItem(it.addr, it.name, it.rssi, BleStore.info(it.addr)) }
                        AppState.bleHeard.value = devs.mapNotNull { d ->
                            BleStore.confirmedPos(d.addr)?.let { WPt(it.first, it.second, d.rssi) }
                        }
                    } else {
                        AppState.ble.value = emptyList()
                        AppState.bleHeard.value = emptyList()
                        BleLog.flushIfDue(System.currentTimeMillis(), true)
                    }
                    delay(3000)
                }
            }
            // поиск по вышкам по кнопке
            scope.launch {
                val db = CellDb.get(applicationContext)
                while (isActive) {
                    if (AppState.searchOn.value) {
                        val all = ArrayList<Obs>()
                        var rawTotal = 0
                        for ((sub, tm) in telephonyManagers()) {
                            val raw = fetch(tm)
                            rawTotal += raw.size
                            Log.d("CellMonitor", "sub=$sub count=${raw.size}")
                            raw.forEach { Log.d("CellMonitor", it.toString()) }
                            all += CellScanner.parse(raw, sub)
                        }
                        val rowsNow = AppState.dbRows.value
                        if (rowsNow != lastRows) { noteCache.clear(); lastRows = rowsNow }
                        val seen = all.map { o ->
                            val dbKnown = if (o.complete) db.lookup(o.mcc!!, o.mnc!!, o.area!!, o.cid!!) else null
                            val local = if (o.complete && dbKnown == null) UnknownStore.lookup(o) else null
                            val note = if (o.complete && dbKnown == null)
                                listOfNotNull(noteFor(db, o), UnknownStore.info(o)).joinToString("; ")
                            else null
                            Seen(o, dbKnown ?: local, note, fromLocal = dbKnown == null && local != null)
                        }.sortedWith(
                            compareByDescending<Seen> { it.obs.registered }
                                .thenByDescending { it.obs.dbm ?: -999 }
                        )
                        SeenStore.record(seen)
                        val now = System.currentTimeMillis()
                        val ttl = (Prefs.get("ttlSec", "180").toLongOrNull() ?: 180L) * 1000L
                        val maxN = Prefs.get("maxTowers", "5").toIntOrNull() ?: 5

                        // кнопка «Корр.»: учим положение вышек, которых нет в базе
                        if (AppState.correctOn.value) {
                            val g = AppState.gps.value
                            if (g != null && now - g.time <= 10_000L && g.acc <= 30f) {
                                for (s in seen) {
                                    if (s.obs.registered && s.obs.complete && (s.known == null || s.fromLocal)) {
                                        UnknownStore.record(s.obs, g, now)
                                    }
                                }
                            }
                        }
                        AppState.localCount.value = UnknownStore.count()
                        AppState.learning.value = seen.mapNotNull { s ->
                            if (s.obs.complete && s.known == null) UnknownStore.provisional(s.obs) else null
                        }

                        val tp = Tracker.update(seen, now, ttl, maxN)
                        AppState.totalVisible.value = rawTotal
                        AppState.seen.value = seen
                        AppState.tracks.value = tp
                        AppState.cellEstimate.value = Estimator.estimate(tp.map { Pt(it.lat, it.lon, it.range) })
                        delay(3000)
                    } else {
                        Tracker.reset()
                        AppState.learning.value = emptyList()
                        AppState.seen.value = emptyList()
                        AppState.tracks.value = emptyList()
                        AppState.totalVisible.value = 0
                        AppState.cellEstimate.value = null
                        delay(1000)
                    }
                }
            }
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun registerGps() {
        val m = getSystemService(LOCATION_SERVICE) as LocationManager
        lm = m
        try {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, locListener, Looper.getMainLooper())
        } catch (e: Exception) {
            Log.w("CellMonitor", "GPS: ${e.message}")
        }
    }

    /** Читает результаты Wi-Fi скана: пишет журнал, а при «Корр.» привязывает каждый к месту, где скан был сделан. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun wifiTick(wm: WifiManager) {
        val now = System.currentTimeMillis()
        try {
            if (now - wifiLastScan > 30_000L) {
                wifiLastScan = now
                wm.startScan()          // система ограничивает частоту, это только просьба
            }
            val results = wm.scanResults
            val boot = SystemClock.elapsedRealtime()
            val record = AppState.correctOn.value
            if (wifiSeenTs.size > 5000) wifiSeenTs.clear()
            val items = ArrayList<WifiItem>()
            val heard = ArrayList<WPt>()
            for (r in results) {
                val bssid = r.BSSID ?: continue
                val ageMs = boot - r.timestamp / 1000L
                if (ageMs > 60_000L) continue
                val ssid = r.SSID?.takeIf { it.isNotBlank() }
                val last = wifiSeenTs[bssid]
                if (last == null || r.timestamp > last) {
                    wifiSeenTs[bssid] = r.timestamp
                    val seenAt = now - ageMs
                    val fix = GpsTrail.at(seenAt)
                    WifiLog.hit(bssid, ssid, r.level, fix, seenAt)
                    if (record && fix != null && fix.acc <= 30f) WifiStore.record(bssid, r.level, fix, seenAt, ssid)
                }
                items.add(WifiItem(bssid, ssid, r.level, WifiStore.info(bssid)))
                if (ageMs <= 30_000L) WifiStore.confirmedPos(bssid)?.let { heard.add(WPt(it.first, it.second, r.level)) }
            }
            if (record) WifiStore.evaluate(now)
            val fresh = results.filter { boot - it.timestamp / 1000L <= 40_000L }.mapNotNull { it.BSSID }.toSet()
            Anchors.check(WifiStore, false, fresh, fresh.isNotEmpty(), now)
            WifiLog.flushIfDue(now)
            AppState.wifi.value = items.sortedByDescending { it.rssi }
            AppState.wifiHeard.value = heard
        } catch (e: SecurityException) {
            AppState.message.value = tr(R.string.s_wi_fi_net_razresheniya)
        } catch (e: Exception) {
            Log.w("CellMonitor", "Wi-Fi: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBle() {
        stopBle(false)
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            AppState.message.value = tr(R.string.s_ble_net_razresheniya_ustroystva)
            return
        }
        try {
            val bm = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
            val adapter = bm.adapter
            if (adapter == null) {
                AppState.message.value = tr(R.string.s_ble_na_telefone_net)
                return
            }
            if (!adapter.isEnabled) {
                AppState.message.value = tr(R.string.s_ble_bluetooth_vyklyuchen_vklyuchi)
                return
            }
            val sc = adapter.bluetoothLeScanner
            if (sc == null) {
                AppState.message.value = tr(R.string.s_ble_skaner_nedostupen)
                return
            }
            val screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
            // при выключенном экране Android отдаёт результаты только с фильтрами: берём основных производителей
            val filters = if (screenOn) null else screenOffFilters()
            sc.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), bleCb)
            bleScanner = sc
            bleStartedAt = System.currentTimeMillis()
            lastBleResult = bleStartedAt
            bleScreenOn = screenOn
            if (AppState.message.value.startsWith("BLE")) AppState.message.value = ""
        } catch (e: Exception) {
            Log.w("CellMonitor", "BLE: ${e.message}")
            AppState.message.value = "BLE: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBle(clear: Boolean = true) {
        try { bleScanner?.stopScan(bleCb) } catch (e: Exception) { }
        bleScanner = null
        if (clear) bleSeen.clear()
    }

    /** Фильтры по ID производителя без условий на данные: пропускают любые пакеты этого производителя. */
    private fun screenOffFilters(): List<ScanFilter> {
        val ids = intArrayOf(
            0x004C, 0x0006, 0x0075, 0x00E0, 0x038F, 0x027D, 0x0087,
            0x009E, 0x012D, 0x0059, 0x000F, 0x000D, 0x0157
        )
        return ids.map { ScanFilter.Builder().setManufacturerData(it, ByteArray(0), ByteArray(0)).build() }
    }

    private fun onBle(r: ScanResult) {
        val addr = r.device.address ?: return
        val name = r.scanRecord?.deviceName
        val now = System.currentTimeMillis()
        lastBleResult = now
        val d = bleSeen[addr]
        if (d == null) {
            bleSeen[addr] = BleDev(addr, name, r.rssi, r.rssi, now)
        } else {
            d.rssi = r.rssi
            d.peak = maxOf(d.peak, r.rssi)
            if (name != null) d.name = name
            d.last = now
        }
    }

    private fun noteFor(db: CellDb, o: Obs): String {
        val key = "${o.radio},${o.mcc},${o.mnc},${o.area},${o.cid}"
        return noteCache.getOrPut(key) {
            db.diag(o.mcc!!, o.mnc!!, o.area!!, o.radio) +
                if (o.radio == "NR") tr(R.string.s_5g_nr_v_opencellid) else ""
        }
    }

    private fun unregisterGps() {
        lm?.removeUpdates(locListener)
        AppState.gps.value = null
        Stats.resetFix()
    }

    @SuppressLint("MissingPermission")
    private fun telephonyManagers(): List<Pair<Int, TelephonyManager>> {
        val base = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
        val sm = getSystemService(TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val subs = try { sm.activeSubscriptionInfoList } catch (e: SecurityException) { null }
        if (subs.isNullOrEmpty()) return listOf(-1 to base)
        return subs.map { it.subscriptionId to base.createForSubscriptionId(it.subscriptionId) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetch(tm: TelephonyManager): List<CellInfo> {
        val fresh: List<CellInfo> = withTimeoutOrNull(5000) {
            suspendCancellableCoroutine<List<CellInfo>> { cont ->
                tm.requestCellInfoUpdate(
                    mainExecutor,
                    object : TelephonyManager.CellInfoCallback() {
                        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                            if (cont.isActive) cont.resume(cellInfo)
                        }

                        override fun onError(errorCode: Int, detail: Throwable?) {
                            if (cont.isActive) cont.resume(emptyList())
                        }
                    }
                )
            }
        } ?: emptyList()
        val cached: List<CellInfo> = try { tm.allCellInfo ?: emptyList() } catch (e: SecurityException) { emptyList() }
        return if (fresh.size >= cached.size) fresh else cached
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("scan", tr(R.string.s_skanirovanie_vyshek), NotificationManager.IMPORTANCE_LOW)
        )
        val seen = AppState.seen.value
        val withId = seen.count { it.obs.complete }
        val unknown = seen.count { it.obs.complete && (it.known == null || it.fromLocal) }
        val cellOn = AppState.searchOn.value
        val wOn = AppState.wifiOn.value
        val bOn = AppState.bleOn.value
        val w = AppState.wifi.value.size
        val b = AppState.ble.value.size
        val short = tr(R.string.s_vyshki_1_s_wi, if (cellOn) seen.size.toString() else tr(R.string.s_vykl), if (wOn) w.toString() else tr(R.string.s_vykl), if (bOn) b.toString() else tr(R.string.s_vykl))
        val big = StringBuilder()
        big.append(
            if (cellOn) tr(R.string.s_vyshki_1_s_ryadom, seen.size, withId, unknown, AppState.localCount.value)
            else tr(R.string.s_vyshki_vykl)
        )
        big.append(
            if (wOn) tr(R.string.s_wi_fi_1_s, w, WifiStore.count(), WifiLog.count())
            else tr(R.string.s_wi_fi_vykl)
        )
        big.append(
            if (bOn) tr(R.string.s_ble_1_s_ryadom, b, BleStore.count(), BleLog.count())
            else tr(R.string.s_ble_vykl)
        )
        AppState.estimate.value?.let { big.append(tr(R.string.s_pozitsiya_1_s_2_2, it.src, it.radius.toInt())) }
        return Notification.Builder(this, "scan")
            .setContentTitle("CellMonitor")
            .setContentIntent(
                android.app.PendingIntent.getActivity(
                    this, 0,
                    android.content.Intent(this, MainActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra(Nav.EXTRA, true),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .setContentText(short)
            .setStyle(Notification.BigTextStyle().bigText(big.toString()))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        unregisterGps()
        stopBle()
        BleLog.flushIfDue(System.currentTimeMillis(), true)
        WifiLog.flushIfDue(System.currentTimeMillis(), true)
        Stats.flushIfDue(System.currentTimeMillis(), true)
        scope.cancel()
        started = false
        AppState.scanning.value = false
        super.onDestroy()
    }
}
