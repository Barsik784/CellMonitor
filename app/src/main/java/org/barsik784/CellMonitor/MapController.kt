package org.barsik784.CellMonitor

import org.mapsforge.core.graphics.Filter
import org.mapsforge.map.layer.cache.FileSystemTileCache
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.cache.TwoLevelTileCache
import android.content.Context
import android.graphics.Bitmap as ABitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint as APaint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.BitmapDrawable
import org.mapsforge.core.graphics.Bitmap as MBitmap
import org.mapsforge.core.graphics.Style
import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.LatLong
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.Layer
import org.mapsforge.map.layer.cache.TileCache
import org.mapsforge.map.layer.overlay.Circle
import org.mapsforge.map.layer.overlay.Marker
import org.mapsforge.map.layer.renderer.TileRendererLayer
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.InternalRenderTheme
import java.io.File

/**
 * Слои карты по группам, снизу вверх: подложка, статические метки (вышки из базы, Wi-Fi, BLE),
 * цепочка вышек, живые метки (GPS, позиция по источникам, выбранная точка).
 * Каждая группа пересобирается только когда изменилось её содержимое (по подписи), при этом новые
 * слои добавляются раньше, чем удаляются старые: пустого кадра, то есть мерцания, нет.
 * Живые метки двигаются на месте, без пересоздания.
 */
class MapController(private val ctx: Context) {

    val view = MapView(ctx)
    private var tileCache: TileCache? = null
    private var baseLayer: TileRendererLayer? = null
    private var centered = false

    private val density = ctx.resources.displayMetrics.density

    private var styleKey = ""
    private var levelBitmaps: List<MBitmap> = emptyList()   // 0 зелёный (сейчас) … 3 красный (старая)
    private lateinit var bmLearn: MBitmap
    private lateinit var bmBle: MBitmap
    private lateinit var bmWifi: MBitmap
    private lateinit var bmCellAll: MBitmap
    private lateinit var bmGps: MBitmap
    private lateinit var bmEst: MBitmap
    private lateinit var bmFocus: MBitmap

    private val staticLayers = ArrayList<Layer>()
    private val cellLayers = ArrayList<Layer>()
    private var staticSig = ""
    private var cellSig = ""

    private var gpsMarker: Marker? = null
    private var estMarker: Marker? = null
    private var estCircle: Circle? = null
    private var focusMarker: Marker? = null
    private var liveStyle = ""

    private class Args(
        val tracks: List<TrackPoint>, val learning: List<LearnPoint>, val est: Estimate?,
        val gps: GpsFix?, val opts: MapOptions, val focus: Pair<Double, Double>?
    )

    private var last: Args? = null

    /** Нажатие на карту: координаты ближайшей метки или null, если рядом меток нет. */
    var onPick: ((LatLong?) -> Unit)? = null

    private var area: BoundingBox? = null
    private var areaZoom = -1
    /** Следить за своей позицией. Выключают: сдвиг или щипок карты, поиск, выбор метки. */
    var follow = true

    private val searchLayers = ArrayList<Layer>()

    /** Все результаты поиска разом; пустой список убирает их с карты. */
    fun showSearch(points: List<Pair<Double, Double>>, color: Int) {
        val layers = view.layerManager.layers
        for (l in searchLayers) layers.remove(l)
        searchLayers.clear()
        if (points.isNotEmpty()) {
            val bmp = special(color, MarkKind.SEARCH)
            for (p in points) searchLayers.add(Marker(LatLong(p.first, p.second), bmp, 0, 0))
            for (l in searchLayers) layers.add(l)
        }
        view.layerManager.redrawLayers()
    }

    var onTapPoint: ((LatLong) -> Unit)? = null
    private val pickLayers = ArrayList<Layer>()
    private var trackLine: Layer? = null

    /** Экран напоминания: только пользователь, выбранная точка и радиус. */
    fun showPick(user: LatLong?, userColor: Int, target: LatLong?, radius: Int) {
        val layers = view.layerManager.layers
        for (l in pickLayers) layers.remove(l)
        pickLayers.clear()
        if (target != null) {
            if (radius > 0) pickLayers.add(circle(target, radius.toFloat(), 0xE53935, 40, 200))
            pickLayers.add(Marker(target, special(0xE53935, MarkKind.SEARCH), 0, 0))
        }
        if (user != null) pickLayers.add(Marker(user, special(userColor, MarkKind.GPS), 0, 0))
        for (l in pickLayers) layers.add(l)
        view.layerManager.redrawLayers()
    }

    /** Линия записываемого трека. */
    fun showTrack(points: List<Pair<Double, Double>>) {
        trackLine?.let { view.layerManager.layers.remove(it) }
        trackLine = null
        if (points.size > 1) {
            val paint = AndroidGraphicFactory.INSTANCE.createPaint()
            paint.color = 0xFFE53935.toInt()
            paint.strokeWidth = 4f * density.toFloat()
            paint.setStyle(org.mapsforge.core.graphics.Style.STROKE)
            val line = org.mapsforge.map.layer.overlay.Polyline(paint, AndroidGraphicFactory.INSTANCE)
            line.latLongs.addAll(points.map { LatLong(it.first, it.second) })
            view.layerManager.layers.add(line)
            trackLine = line
        }
        view.layerManager.redrawLayers()
    }

    private val tapLayer = object : Layer() {
        override fun draw(boundingBox: BoundingBox?, zoomLevel: Byte, canvas: org.mapsforge.core.graphics.Canvas?, topLeftPoint: org.mapsforge.core.model.Point?) {}

        override fun onTap(tapLatLong: LatLong?, layerXY: org.mapsforge.core.model.Point?, tapXY: org.mapsforge.core.model.Point?): Boolean {
            val projection = view.mapViewProjection
            val tap = projection.toPixels(tapLatLong ?: return false) ?: return false
            var best: LatLong? = null
            var bestD = 28.0 * density
            for (layer in view.layerManager.layers) {
                if (layer !is Marker || layer in searchLayers || layer === gpsMarker || layer === estMarker || layer === focusMarker) continue
                val d = projection.toPixels(layer.latLong)?.distance(tap) ?: continue
                if (d < bestD) { bestD = d; best = layer.latLong }
            }
            view.post {
                onTapPoint?.invoke(tapLatLong!!)
                onPick?.invoke(best)
            }
            return true
        }
    }

    init {
        val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        // false: жест дальше обрабатывает сама карта
        view.setOnTouchListener { _, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                downX = e.x
                downY = e.y
            } else if (e.pointerCount > 1 || (e.actionMasked == android.view.MotionEvent.ACTION_MOVE &&
                    kotlin.math.hypot(e.x - downX, e.y - downY) > slop)
            ) {
                follow = false
            }
            false
        }
        org.mapsforge.core.util.Parameters.NUMBER_OF_THREADS =
            (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 4)
        view.isClickable = true
        view.mapScaleBar.isVisible = true
        view.setBuiltInZoomControls(true)
        view.setZoomLevelMin(4.toByte())
        view.setZoomLevelMax(18.toByte())
        view.setCenter(LatLong(56.9496, 24.1052))
        view.setZoomLevel(10.toByte())
        view.layerManager.layers.add(tapLayer)
    }

    /** Метка заданного цвета, размера (px) и формы: circle, square, diamond, ring. */
    private fun marker(color: Int, size: Int, shape: String): MBitmap {
        val s = size.coerceAtLeast(8)
        val bmp = ABitmap.createBitmap(s, s, ABitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = APaint(APaint.ANTI_ALIAS_FLAG)
        val half = s / 2f

        fun shapeAt(inset: Float) {
            when (shape) {
                "square" -> c.drawRect(inset, inset, s - inset, s - inset, p)
                "diamond" -> {
                    val path = Path()
                    path.moveTo(half, inset)
                    path.lineTo(s - inset, half)
                    path.lineTo(half, s - inset)
                    path.lineTo(inset, half)
                    path.close()
                    c.drawPath(path, p)
                }
                "triangle" -> {
                    val path = Path()
                    path.moveTo(half, inset)
                    path.lineTo(s - inset, s - inset)
                    path.lineTo(inset, s - inset)
                    path.close()
                    c.drawPath(path, p)
                }
                "star" -> {
                    val path = Path()
                    for (i in 0 until 10) {
                        val r = (if (i % 2 == 0) half else half * 0.48f) - inset * 0.6f
                        val a = Math.PI * i / 5 - Math.PI / 2
                        val x = half + r * kotlin.math.cos(a).toFloat()
                        val y = half + r * kotlin.math.sin(a).toFloat()
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    c.drawPath(path, p)
                }
                else -> c.drawCircle(half, half, half - inset, p)
            }
        }

        if (shape == "snowflake") {
            p.strokeCap = APaint.Cap.ROUND
            // сначала белая обводка, поверх неё цвет
            for ((paint, width) in listOf(Color.WHITE to s * 0.22f, color to s * 0.11f)) {
                p.color = paint
                p.strokeWidth = width
                for (i in 0 until 6) {
                    c.save()
                    c.rotate(i * 60f, half, half)
                    c.drawLine(half, half, half, s * 0.1f, p)
                    c.drawLine(half, s * 0.28f, half - s * 0.12f, s * 0.16f, p)
                    c.drawLine(half, s * 0.28f, half + s * 0.12f, s * 0.16f, p)
                    c.restore()
                }
            }
            return AndroidGraphicFactory.convertToBitmap(BitmapDrawable(ctx.resources, bmp))
        }

        p.color = Color.WHITE
        shapeAt(0f)
        p.color = color
        shapeAt(if (darkMap) maxOf(3f, s * 0.17f) else maxOf(2f, s * 0.12f))   // на тёмной обводка толще
        if (shape == "ring") {
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            c.drawCircle(half, half, half * 0.35f, p)
        }
        return AndroidGraphicFactory.convertToBitmap(BitmapDrawable(ctx.resources, bmp))
    }

    private fun special(color: Int, kind: MarkKind): MBitmap =
        marker(rgb(color), (MarkStyles.size(kind) * density).toInt(), MarkStyles.shape(kind))

    private var darkMap = false

    private fun rgb(v: Int) = (0xFF shl 24) or ((if (darkMap) vivid(v) else v) and 0xFFFFFF)

    /** Цвет поярче для тёмной карты: фиолетовый становится ярко-розовым, серый просто светлее. */
    private fun vivid(v: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV((0xFF shl 24) or (v and 0xFFFFFF), hsv)
        if (hsv[1] < 0.25f) {
            hsv[2] = maxOf(hsv[2], 0.85f)
        } else {
            if (hsv[0] in 255f..300f) hsv[0] = 315f
            hsv[1] = maxOf(hsv[1], 0.75f)
            hsv[2] = 1f
        }
        return Color.HSVToColor(hsv) and 0xFFFFFF
    }

    private fun ensureStyle(o: MapOptions) {
        val c = o.colors
        val key = "${o.cellSize}/${o.cellShape}/${o.bleSize}/${o.bleShape}/${o.wifiSize}/${o.wifiShape}/$c/${MarkStyles.signature()}/$darkMap"
        if (key == styleKey) return
        styleKey = key
        val cs = (o.cellSize * density).toInt()
        levelBitmaps = listOf(
            marker(rgb(c.cell0), (cs * 1.2f).toInt(), o.cellShape),
            marker(rgb(c.cell1), cs, o.cellShape),
            marker(rgb(c.cell2), cs, o.cellShape),
            marker(rgb(c.cell3), cs, o.cellShape)
        )
        bmLearn = marker(rgb(c.learn), (cs * 1.5f).toInt(), o.cellShape)
        bmCellAll = marker(rgb(c.cellAll), (cs * 0.7f).toInt(), o.cellShape)
        bmBle = marker(rgb(c.ble), (o.bleSize * density).toInt(), o.bleShape)
        bmWifi = marker(rgb(c.wifi), (o.wifiSize * density).toInt(), o.wifiShape)
        bmGps = special(c.gps, MarkKind.GPS)
        bmEst = special(c.est, MarkKind.EST)
        bmFocus = special(c.focus, MarkKind.SELECTED)
    }

    fun loadMap(file: File, dark: Boolean = false) {
        if (!file.exists()) return
        darkMap = dark
        try {
            baseLayer?.let { view.layerManager.layers.remove(it) }
            tileCache?.destroy()
            // в памяти только то, что нужно экрану, на диске до TILE_FILES плиток разных масштабов
            val tileSize = view.model.displayModel.tileSize
            val dir = File(
                ctx.externalCacheDir ?: ctx.cacheDir,
                "tiles${if (dark) "-dark" else ""}-${file.length()}-${file.lastModified()}"
            )
            dir.mkdirs()
            val cache = TwoLevelTileCache(
                InMemoryTileCache(
                    AndroidUtil.getMinimumCacheSize(ctx, tileSize, view.model.frameBufferModel.overdrawFactor, 1f)
                ),
                FileSystemTileCache(TILE_FILES, dir, AndroidGraphicFactory.INSTANCE, true)
            )
            tileCache = cache
            val layer = TileRendererLayer(
                cache, MapFile(file), view.model.mapViewPosition, AndroidGraphicFactory.INSTANCE
            )
            // отдельного тёмного стиля в Mapsforge 0.21 нет: инвертируем плитки в оттенках серого.
            // Метки фильтр не затрагивает, их цвета остаются прежними.
            view.model.displayModel.setFilter(if (dark) Filter.GRAYSCALE_INVERT else Filter.NONE)
            layer.setXmlRenderTheme(InternalRenderTheme.DEFAULT)
            view.layerManager.layers.add(0, layer)
            baseLayer = layer
            view.layerManager.redrawLayers()
        } catch (e: Exception) {
            AppState.message.value = tr(R.string.s_ne_udalos_otkryt_kartu, e.message)
        }
    }

    // ───────── отрисовка

    fun render(
        tracks: List<TrackPoint>, learning: List<LearnPoint>, est: Estimate?, gps: GpsFix?,
        opts: MapOptions, focus: Pair<Double, Double>? = null
    ) {
        val a = Args(tracks, learning, est, gps, opts, focus)
        last = a
        draw(a)
    }

    /** Вызывать по таймеру: подхватывает сдвиг и масштаб карты и новые метки. Если ничего не изменилось, ничего не делает. */
    fun refreshIfMoved() {
        val a = last ?: return
        draw(a)
    }

    private fun circle(pos: LatLong, radiusM: Float, rgbc: Int, fillA: Int, strokeA: Int): Circle {
        val c = if (darkMap) vivid(rgbc) else rgbc
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val fill = AndroidGraphicFactory.INSTANCE.createPaint()
        fill.setColor(Color.argb(if (darkMap) fillA + 25 else fillA, r, g, b))
        fill.setStyle(Style.FILL)
        val stroke = AndroidGraphicFactory.INSTANCE.createPaint()
        stroke.setColor(Color.argb(if (darkMap) 255 else strokeA, r, g, b))
        stroke.setStyle(Style.STROKE)
        stroke.setStrokeWidth(if (darkMap) 2f * density else 2f)
        return Circle(pos, radiusM, fill, stroke)
    }

    private fun addGroups(
        out: ArrayList<Layer>, groups: List<BlePoint>, bmp: MBitmap, radiusM: Double, rgbc: Int, circles: Boolean
    ) {
        if (circles) {
            for (g in groups) out.add(circle(LatLong(g.lat, g.lon), radiusM.toFloat(), rgbc, 35, 150))
        }
        for (g in groups) out.add(Marker(LatLong(g.lat, g.lon), bmp, 0, 0))
    }

    /** Статические метки: вышки из базы и выученные, Wi-Fi, BLE. Только видимая область и только крупный масштаб. */
    private fun buildStatic(out: ArrayList<Layer>, bb: BoundingBox?, zoom: Int, opts: MapOptions) {
        if (bb == null) return
        if (opts.cellMap && zoom >= CELL_MIN_ZOOM) {
            val db = CellDb.get(ctx).towersIn(
                bb.minLatitude, bb.maxLatitude, bb.minLongitude, bb.maxLongitude, CELL_LIMIT
            )
            for (p in db) out.add(Marker(LatLong(p.first, p.second), bmCellAll, 0, 0))
            val local = UnknownStore.markers(bb.minLatitude, bb.maxLatitude, bb.minLongitude, bb.maxLongitude)
            for (p in local) out.add(Marker(LatLong(p.first, p.second), bmCellAll, 0, 0))
        }
        if (zoom >= MARKER_MIN_ZOOM) {
            if (opts.bleMap) {
                val g = BleStore.markers(bb.minLatitude, bb.maxLatitude, bb.minLongitude, bb.maxLongitude, MARKER_LIMIT)
                addGroups(
                    out, g, bmBle, Estimator.BLE_R, opts.colors.ble,
                    opts.bleRadius && zoom >= CIRCLE_MIN_ZOOM && g.size <= CIRCLE_LIMIT
                )
            }
            if (opts.wifiMap) {
                val g = WifiStore.markers(bb.minLatitude, bb.maxLatitude, bb.minLongitude, bb.maxLongitude, MARKER_LIMIT)
                addGroups(
                    out, g, bmWifi, Estimator.WIFI_R, opts.colors.wifi,
                    opts.wifiRadius && zoom >= CIRCLE_MIN_ZOOM && g.size <= CIRCLE_LIMIT
                )
            }
        }
    }

    /** Сначала добавляем новые слои на своё место, потом удаляем старые: между ними нет пустого кадра. */
    private fun replaceGroup(old: ArrayList<Layer>, fresh: List<Layer>, start: Int) {
        val layers = view.layerManager.layers
        var pos = start
        for (l in fresh) {
            layers.add(pos, l, false)     // перерисовка одна, в конце draw()
            pos++
        }
        for (l in old) layers.remove(l, false)
        old.clear()
        old.addAll(fresh)
    }

    private fun draw(a: Args) {
        ensureStyle(a.opts)
        val opts = a.opts
        var changed = false
        val offset = if (baseLayer != null) 1 else 0

        val screen: BoundingBox? = try { view.boundingBox } catch (e: Exception) { null }
        val zoom = view.model.mapViewPosition.zoomLevel.toInt()
        val old = area
        if (screen != null && (old == null || zoom != areaZoom ||
                screen.minLatitude < old.minLatitude || screen.maxLatitude > old.maxLatitude ||
                screen.minLongitude < old.minLongitude || screen.maxLongitude > old.maxLongitude)
        ) {
            val dLat = (screen.maxLatitude - screen.minLatitude) * 0.25
            val dLon = (screen.maxLongitude - screen.minLongitude) * 0.25
            area = BoundingBox(
                (screen.minLatitude - dLat).coerceAtLeast(-85.0), (screen.minLongitude - dLon).coerceAtLeast(-180.0),
                (screen.maxLatitude + dLat).coerceAtMost(85.0), (screen.maxLongitude + dLon).coerceAtMost(180.0)
            )
            areaZoom = zoom
        }
        val bb = area

        // 1. статические метки
        val bbKey = if (bb == null) "" else "${bb.minLatitude},${bb.maxLatitude},${bb.minLongitude},${bb.maxLongitude}"
        val sSig = "${Edits.version}|${Anchors.version}|$bbKey|$zoom|${BleStore.version()},${WifiStore.version()},${AppState.dbRows.value}," +
            "${UnknownStore.count()}|${opts.cellMap}${opts.bleMap}${opts.wifiMap}${opts.bleRadius}${opts.wifiRadius}|$styleKey"
        if (sSig != staticSig) {
            staticSig = sSig
            val fresh = ArrayList<Layer>()
            buildStatic(fresh, bb, zoom, opts)
            replaceGroup(staticLayers, fresh, offset)
            changed = true
        }

        // 2. цепочка вышек и «учащиеся» вышки
        val cSig = buildString {
            for (t in a.tracks) append(t.key).append(':').append(t.level).append(';')
            for (l in a.learning) append(l.lat).append(',').append(l.lon).append(';')
            append('|').append(opts.cellMap).append('|').append(styleKey)
        }
        if (cSig != cellSig) {
            cellSig = cSig
            val fresh = ArrayList<Layer>()
            if (opts.cellMap) {
                for (l in a.learning) fresh.add(Marker(LatLong(l.lat, l.lon), bmLearn, 0, 0))
                for (t in a.tracks.asReversed()) {
                    fresh.add(Marker(LatLong(t.lat, t.lon), levelBitmaps[t.level.coerceIn(0, 3)], 0, 0))
                }
            }
            replaceGroup(cellLayers, fresh, offset + staticLayers.size)
            changed = true
        }

        // 3. живые метки: двигаем на месте
        if (updateLive(a)) changed = true

        // карта следует за GPS, а без него за вычисленной позицией, пока пользователь не вмешался
        val mine = when {
            a.gps != null -> LatLong(a.gps.lat, a.gps.lon)
            a.est != null -> LatLong(a.est.lat, a.est.lon)
            else -> null
        }
        val target = mine ?: when {
            centered -> null
            a.tracks.isNotEmpty() -> LatLong(a.tracks[0].lat, a.tracks[0].lon)
            a.learning.isNotEmpty() -> LatLong(a.learning[0].lat, a.learning[0].lon)
            else -> null
        }
        if (follow && target != null) {
            val now = view.model.mapViewPosition.center
            if (!centered) view.setZoomLevel(14.toByte())
            if (!centered || now.latitude != target.latitude || now.longitude != target.longitude) {
                view.setCenter(target)
                changed = true
            }
            centered = true
        }
        if (changed) view.layerManager.redrawLayers()
    }

    private fun updateLive(a: Args): Boolean {
        var changed = false
        val layers = view.layerManager.layers

        if (liveStyle != styleKey) {      // стиль или цвета изменились: пересоздаём
            gpsMarker?.let { layers.remove(it) }
            estMarker?.let { layers.remove(it) }
            estCircle?.let { layers.remove(it) }
            focusMarker?.let { layers.remove(it) }
            gpsMarker = null
            estMarker = null
            estCircle = null
            focusMarker = null
            liveStyle = styleKey
            changed = true
        }

        val est = a.est
        if (est != null) {
            val pos = LatLong(est.lat, est.lon)
            val c = estCircle
            if (c == null) {
                val ring = circle(pos, est.radius.toFloat(), a.opts.colors.est, 60, 200)
                val m = Marker(pos, bmEst, 0, 0)
                layers.add(ring)
                layers.add(m)
                estCircle = ring
                estMarker = m
                gpsMarker?.let { layers.remove(it); layers.add(it) }   // GPS остаётся сверху
                changed = true
            } else {
                val old = c.position
                val r = est.radius.toFloat()
                if (old.latitude != pos.latitude || old.longitude != pos.longitude || c.radius != r) {
                    c.setLatLong(pos)
                    c.radius = r
                    estMarker?.latLong = pos
                    changed = true
                }
            }
        } else if (estCircle != null) {
            estCircle?.let { layers.remove(it) }
            estMarker?.let { layers.remove(it) }
            estCircle = null
            estMarker = null
            changed = true
        }

        val focus = a.focus
        if (focus != null) {
            val pos = LatLong(focus.first, focus.second)
            val m = focusMarker
            if (m == null) {
                val nm = Marker(pos, bmFocus, 0, 0)
                layers.add(nm)
                focusMarker = nm
                changed = true
            } else if (m.latLong.latitude != pos.latitude || m.latLong.longitude != pos.longitude) {
                m.latLong = pos
                changed = true
            }
        } else if (focusMarker != null) {
            focusMarker?.let { layers.remove(it) }
            focusMarker = null
            changed = true
        }

        val gps = a.gps
        if (gps != null) {
            val pos = LatLong(gps.lat, gps.lon)
            val m = gpsMarker
            if (m == null) {
                val nm = Marker(pos, bmGps, 0, 0)
                layers.add(nm)
                gpsMarker = nm
                changed = true
            } else if (m.latLong.latitude != pos.latitude || m.latLong.longitude != pos.longitude) {
                m.latLong = pos
                changed = true
            }
        } else if (gpsMarker != null) {
            gpsMarker?.let { layers.remove(it) }
            gpsMarker = null
            changed = true
        }
        return changed
    }

    /** Центрирует карту на точке (из истории) и отключает автоцентрирование. */
    fun focusOn(lat: Double, lon: Double) {
        follow = false
        view.setCenter(LatLong(lat, lon))
        view.setZoomLevel(17.toByte())
        centered = true
    }

    fun destroy() {
        try {
            view.destroyAll()
            tileCache?.destroy()
            AndroidGraphicFactory.clearResourceMemoryCache()
        } catch (e: Exception) { }
    }

    private companion object {
        const val CELL_MIN_ZOOM = 13     // вышки из базы рисуются с этого масштаба
        const val CELL_LIMIT = 2000
        const val TILE_FILES = 1500
        const val MARKER_MIN_ZOOM = 15   // Wi-Fi/BLE метки рисуются с этого масштаба
        const val CIRCLE_MIN_ZOOM = 16   // радиусы рисуются с этого масштаба
        const val MARKER_LIMIT = 600
        const val CIRCLE_LIMIT = 300
    }
}
