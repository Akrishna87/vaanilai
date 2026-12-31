package io.github.akrishna87.weather.ui

import android.Manifest
import android.content.pm.PackageManager
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cyclone
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.akrishna87.weather.FINDING_YOU
import io.github.akrishna87.weather.MapCamera
import io.github.akrishna87.weather.WeatherViewModel
import io.github.akrishna87.weather.data.GeoBox
import io.github.akrishna87.weather.data.LatLon
import io.github.akrishna87.weather.data.MapLabel
import io.github.akrishna87.weather.data.Storm
import io.github.akrishna87.weather.data.TrackPoint
import io.github.akrishna87.weather.data.Units
import io.github.akrishna87.weather.data.WindField
import io.github.akrishna87.weather.data.WorldOutline
import io.github.akrishna87.weather.data.degToCompass
import io.github.akrishna87.weather.data.normLon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * The wind-flow map: thousands of particles drifting with the wind (coloured by speed) over a
 * plain world map, with named storms, their tracks and wind areas on top. Pinch to zoom, drag
 * to pan, tap a storm for details or anywhere else for the wind there. The slider steps through
 * the next 48 hours of forecast wind.
 */
@OptIn(FlowPreview::class)
@Composable
fun WindMapScreen(vm: WeatherViewModel) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val cam = vm.camera
    val wind by vm.wind.collectAsState()
    val stormsState by vm.storms.collectAsState()
    val place by vm.place.collectAsState()
    val units by vm.units.collectAsState()
    val focus by vm.focus.collectAsState()
    val myLocation by vm.myLocation.collectAsState()
    val mapLocating by vm.mapLocating.collectAsState()
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.goToMyLocation() else vm.mapLocationDenied()
    }
    val locateMe = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            vm.goToMyLocation()
        } else {
            askLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    // An error about finding you fades after a few seconds.
    LaunchedEffect(mapLocating) {
        if (mapLocating != null && mapLocating != FINDING_YOU) {
            kotlinx.coroutines.delay(5_000)
            vm.clearMapLocating()
        }
    }

    var size by remember { mutableStateOf(IntSize.Zero) }
    var world by remember { mutableStateOf<WorldOutline?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var probe by remember { mutableStateOf<Pair<LatLon, FloatArray?>?>(null) }
    // A storm's path being replayed: its key and the frame time the replay started.
    var replay by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val frame = remember { mutableLongStateOf(0L) }
    val particles = remember(density) { Particles(density) }
    val painter = remember(density) { MapPainter(density) }

    LaunchedEffect(Unit) {
        vm.refreshStormsIfNeeded()
        world = withContext(Dispatchers.IO) { WorldOutline.load(context) }
    }

    // First layout: centre on your place (or the tropics) at a regional zoom.
    LaunchedEffect(size) {
        if (size.width > 0 && cam.ppd == 0f) {
            val p = place
            cam.lon = p?.lon ?: 80.0
            cam.lat = p?.lat ?: 15.0
            cam.ppd = size.width / 40f
            cam.lat = clampLat(cam.lat, cam.ppd, size)
        }
    }

    // Fly to a storm or place when asked (once per request).
    LaunchedEffect(focus?.seq, size) {
        val f = focus ?: return@LaunchedEffect
        if (size.width == 0 || f.seq == cam.handledFocus) return@LaunchedEffect
        cam.handledFocus = f.seq
        cam.lon = f.lon
        cam.lat = f.lat
        cam.ppd = (size.width / f.spanDeg).toFloat()
        cam.lat = clampLat(f.lat, cam.ppd, size)
        selected = f.stormKey
        particles.clear()
    }

    // Load the wind for whatever is on screen once the map stops moving.
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(cam.lon, cam.lat, cam.ppd) to size }
            .distinctUntilChanged()
            .debounce(600)
            .collect { (c, s) ->
                if (s.width > 0 && c.third > 0f) vm.requestWind(viewBox(cam, s))
            }
    }

    // Animation loop: step the particles, then redraw.
    LaunchedEffect(Unit) {
        var last = 0L
        while (isActive) {
            androidx.compose.runtime.withFrameMillis { t ->
                val dt = if (last == 0L) 16f else (t - last).coerceIn(5, 50).toFloat()
                last = t
                val f = wind.field
                if (f != null && size.width > 0 && cam.ppd > 0f) {
                    particles.step(f, hourIndex(cam, f), cam.gusts, viewBox(cam, size), cam.ppd, size, dt / 16f)
                }
                frame.longValue = t
                replay?.let { (_, start) -> if (t - start > REPLAY_MS + 1_500) replay = null }
            }
        }
    }

    val field = wind.field
    val storms = if (cam.showStorms) stormsState.storms else emptyList()

    Box(Modifier.fillMaxSize().background(Color(0xFF07101C))) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { size = it }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        if (cam.ppd <= 0f) return@detectTransformGestures
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        // Keep the point under the fingers still while zooming.
                        val lonAt = cam.lon + (centroid.x - w / 2) / cam.ppd
                        val latAt = cam.lat - (centroid.y - h / 2) / cam.ppd
                        val newPpd = (cam.ppd * zoom).coerceIn(w / 360f, w / 3f)
                        cam.ppd = newPpd
                        cam.lon = lonAt - (centroid.x - w / 2) / newPpd - pan.x / newPpd
                        cam.lat = clampLat(latAt + (centroid.y - h / 2) / newPpd + pan.y / newPpd, newPpd, size)
                        if (abs(zoom - 1f) > 0.002f) particles.clear()
                    }
                }
                .pointerInput(storms) {
                    detectTapGestures { pos ->
                        val hit = painter.stormAt(pos, storms, cam, size)
                        if (hit != null) {
                            selected = hit.key
                            probe = null
                        } else {
                            selected = null
                            val ll = toLatLon(pos, cam, size)
                            val out = FloatArray(3)
                            val f = wind.field
                            probe = ll to (if (f != null && f.sample(hourIndex(cam, f), ll.lon, ll.lat, false, out)) out else null)
                        }
                    }
                },
        ) {
            frame.longValue // redraw every frame
            if (cam.ppd <= 0f) return@Canvas
            painter.drawBase(this, cam, world)
            if (field != null) painter.drawHeat(this, cam, field, hourIndex(cam, field), cam.gusts)
            painter.drawCoasts(this, cam, world)
            particles.draw(this, cam)
            painter.drawLabels(this, cam, world, place?.let { LatLon(it.lat, it.lon) }, place?.name)
            painter.drawStorms(this, cam, storms, selected, frame.longValue, replay)
            place?.let { painter.drawPlace(this, cam, LatLon(it.lat, it.lon), it.name) }
            myLocation?.let { painter.drawMe(this, cam, it) }
            probe?.let { painter.drawProbe(this, cam, it.first) }
        }

        // ---- Controls ----
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = RoundedCornerShape(50), color = GLASS) {
                    Row(Modifier.padding(3.dp)) {
                        MapChip("Wind", selected = !cam.gusts) { cam.gusts = false }
                        MapChip("Gusts", selected = cam.gusts) { cam.gusts = true }
                    }
                }
                Surface(shape = RoundedCornerShape(50), color = GLASS) {
                    Row(Modifier.padding(3.dp)) {
                        MapChip("Storms", selected = cam.showStorms, icon = Icons.Outlined.Cyclone) { cam.showStorms = !cam.showStorms }
                    }
                }
                Spacer(Modifier.weight(1f))
                MapButton(onClick = locateMe) { Icon(Icons.Outlined.MyLocation, "Go to my current location") }
                MapButton(onClick = {
                    if (size.width > 0) vm.requestWind(viewBox(cam, size), force = true)
                    vm.refreshStorms()
                }) { Icon(Icons.Outlined.Refresh, "Reload wind and storms") }
            }
            mapLocating?.let { msg ->
                MapPill {
                    if (msg == FINDING_YOU) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                        Text("  ")
                    }
                    Text(msg)
                }
            }
            if (wind.loading || stormsState.loading) {
                MapPill { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White); Text("  Loading ${if (wind.loading) "wind" else "storms"}…") }
            }
            wind.error?.let { MapPill { Text("Wind: $it") } }
            if (field == null && !wind.loading && wind.error == null) MapPill { Text("Waiting for wind data…") }
            probe?.let { (ll, w) ->
                MapPill {
                    Text(
                        "%.1f°%s %.1f°%s · ".format(abs(ll.lat), if (ll.lat >= 0) "N" else "S", abs(normLon(ll.lon)), if (normLon(ll.lon) >= 0) "E" else "W") +
                            if (w == null) "no wind data here" else {
                                val from = (Math.toDegrees(kotlin.math.atan2(-w[0].toDouble(), -w[1].toDouble())) + 360) % 360
                                "${units.wind(w[2].toDouble())} from the ${degToCompass(from)}"
                            },
                    )
                    IconButton(onClick = { probe = null }, modifier = Modifier.size(24.dp)) { Icon(Icons.Outlined.Close, "Close", Modifier.size(16.dp)) }
                }
            }
            if (cam.showStorms && !stormsState.loading && stormsState.storms.isEmpty()) {
                MapPill { Text(stormsState.error ?: stormsState.warning ?: "No named storms are active anywhere right now") }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp)) {
            val s = storms.firstOrNull { it.key == selected }
            if (s != null) {
                StormSheet(
                    s, units, place?.let { LatLon(it.lat, it.lon) },
                    replaying = replay?.first == s.key,
                    onPlay = {
                        // Frame the whole path, then replay it.
                        val pts = replayPath(s)
                        if (pts.size >= 2 && size.width > 0) {
                            val lons = pts.map { it.lon }
                            val lats = pts.map { it.lat }
                            val spanLon = (lons.max() - lons.min()) * 1.4 + 4
                            val spanLat = (lats.max() - lats.min()) * 1.4 + 4
                            cam.lon = (lons.max() + lons.min()) / 2
                            cam.ppd = minOf(size.width / spanLon, size.height * 0.55 / spanLat).toFloat()
                                .coerceIn(size.width / 360f, size.width / 3f)
                            cam.lat = clampLat((lats.max() + lats.min()) / 2 - 0.15 * size.height / cam.ppd, cam.ppd, size)
                            particles.clear()
                        }
                        replay = s.key to frame.longValue
                    },
                ) { selected = null }
            }
            if (field != null && field.times.size > 1) TimeSlider(cam, field)
            Legend(units, cam.gusts)
        }
    }
}

private val TIME = DateTimeFormatter.ofPattern("EEE HH:mm")

/** How long a storm's path replay takes. */
private const val REPLAY_MS = 7_000L

/**
 * The positions a replay moves through: the observed track, then the forecast. Longitudes run on
 * past ±180 where the path crosses the date line.
 */
private fun replayPath(s: Storm): List<TrackPoint> {
    val pts = s.track?.points.orEmpty()
    var lon = s.lon
    return (pts.filterNot { it.forecast } + pts.filter { it.forecast }).map { p ->
        lon += normLon(p.lon - lon)
        p.copy(lon = lon)
    }
}

@Composable
private fun TimeSlider(cam: MapCamera, field: WindField) {
    val now = field.nowIndex()
    val idx = hourIndex(cam, field)
    Surface(shape = RoundedCornerShape(20.dp), color = GLASS, contentColor = Color.White) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val t = Instant.ofEpochMilli(field.times[idx]).atZone(ZoneId.systemDefault())
                val rel = idx - now
                Text(
                    if (rel == 0) "Now · ${t.format(TIME)}" else "${if (rel > 0) "+" else ""}$rel h · ${t.format(TIME)}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (rel != 0) TextButton(onClick = { cam.hour = -1 }) { Text("Back to now", color = Color(0xFF7DD3FC)) }
            }
            Slider(
                value = idx.toFloat(),
                onValueChange = { cam.hour = it.roundToInt() },
                valueRange = 0f..(field.times.size - 1).toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color(0xFF7DD3FC),
                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                ),
                modifier = Modifier.height(32.dp).padding(end = 8.dp),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Legend(units: Units, gusts: Boolean) {
    Surface(shape = RoundedCornerShape(20.dp), color = GLASS, contentColor = Color.White) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Box(
                Modifier.fillMaxWidth().height(6.dp).background(
                    Brush.horizontalGradient(WIND_COLORS.map { Color(it) }),
                    RoundedCornerShape(4.dp),
                ),
            )
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf(0f, 20f, 45f, 90f, 160f).forEach {
                    Text(units.windNumber(it.toDouble()), style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(
                "${if (gusts) "Gusts" else "Wind at 10 m"} (${units.wind.label}) · tap the map for the wind at a spot",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun StormSheet(s: Storm, units: Units, you: LatLon?, replaying: Boolean, onPlay: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            StormHeader(s) { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } }
            StormMetrics(s, units, you, Modifier.padding(top = 12.dp))
            StormFacts(s, units)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                if (replayPath(s).size >= 2) {
                    FilledTonalButton(onClick = onPlay, enabled = !replaying) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (replaying) "Playing…" else "Play path")
                    }
                    Spacer(Modifier.width(8.dp))
                }
                s.link?.let { url ->
                    TextButton(onClick = { openLink(ctx, url) }) { Text("Advisory (${s.sources.joinToString(" + ")}) →") }
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

/** Dark frosted glass for the controls over the map, the same in light and dark themes. */
private val GLASS = Color(0xD90B1220)

@Composable
private fun MapChip(text: String, selected: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Color.White else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = if (selected) Color(0xFF0B1220) else Color.White
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = c)
            Spacer(Modifier.width(4.dp))
        }
        Text(text, color = c, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MapButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(50), color = GLASS, contentColor = Color.White) {
        IconButton(onClick = onClick) { content() }
    }
}

@Composable
private fun MapPill(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = GLASS,
        contentColor = Color.White,
        modifier = Modifier.padding(top = 8.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.labelMedium) { content() }
        }
    }
}

// ---- Geometry: a plain equirectangular projection. x grows east, y grows south. ----

private fun viewBox(cam: MapCamera, size: IntSize): GeoBox {
    val halfW = size.width / 2.0 / cam.ppd
    val halfH = size.height / 2.0 / cam.ppd
    return GeoBox(cam.lon - halfW, (cam.lat - halfH).coerceAtLeast(-85.0), cam.lon + halfW, (cam.lat + halfH).coerceAtMost(85.0))
}

/** Keeps the view between 85°S and 85°N, so there's no empty space past the poles. */
private fun clampLat(lat: Double, ppd: Float, size: IntSize): Double {
    val halfH = size.height / 2.0 / ppd
    return if (halfH >= 85) 0.0 else lat.coerceIn(-85 + halfH, 85 - halfH)
}

private fun toLatLon(p: Offset, cam: MapCamera, size: IntSize) =
    LatLon(cam.lat - (p.y - size.height / 2f) / cam.ppd, cam.lon + (p.x - size.width / 2f) / cam.ppd)

private fun hourIndex(cam: MapCamera, f: WindField): Int =
    if (cam.hour < 0 || cam.hour >= f.times.size) f.nowIndex() else cam.hour

/** The world copies (in multiples of 360°) that overlap the view, so the map wraps around the date line. */
private fun copies(view: GeoBox): IntRange =
    floor((view.west + 180) / 360).toInt()..floor((view.east + 180) / 360).toInt()

/**
 * The wind particles. Positions are kept in degrees so they stay put while the map pans; each
 * remembers its last few positions to draw a fading trail.
 */
private class Particles(private val density: Float) {
    private val max = 2600
    private val trail = 8
    private val lon = DoubleArray(max)
    private val lat = DoubleArray(max)
    private val age = IntArray(max)
    private val life = IntArray(max)
    private val speed = FloatArray(max)
    private val tLon = DoubleArray(max * trail)
    private val tLat = DoubleArray(max * trail)
    private val len = IntArray(max)
    private var count = 0
    private val rnd = Random(42)
    private val tmp = FloatArray(3)

    // Segments batched by colour band and trail age, so a frame is a few dozen drawLines calls.
    private val bands = WIND_STOPS.size
    private val ageBands = 3
    private val segs = Array(bands * ageBands) { FloatArray(max * 4 * ((trail + ageBands - 1) / ageBands)) }
    private val segN = IntArray(bands * ageBands)
    private val paints = Array(bands * ageBands) { k ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1.5f * density
            strokeCap = Paint.Cap.ROUND
            color = WIND_COLORS[k / ageBands]
            alpha = intArrayOf(255, 165, 70)[k % ageBands]
        }
    }

    fun clear() {
        for (i in 0 until max) { len[i] = 0; age[i] = life[i] }
    }

    fun step(f: WindField, hour: Int, gusts: Boolean, view: GeoBox, ppd: Float, size: IntSize, dt: Float) {
        count = ((size.width.toLong() * size.height) / (260 * density * density)).toInt().coerceIn(400, max)
        val k = 0.03f * density * dt / ppd // degrees moved per frame per km/h
        for (i in 0 until count) {
            if (age[i] >= life[i]) {
                lon[i] = view.west + rnd.nextDouble() * view.lonSpan
                lat[i] = view.south + rnd.nextDouble() * view.latSpan
                age[i] = 0
                life[i] = 50 + rnd.nextInt(90)
                len[i] = 0
            }
            if (!f.sample(hour, lon[i], lat[i], gusts, tmp)) {
                age[i] = life[i]
                continue
            }
            // Shift the trail back and push the current position.
            val base = i * trail
            System.arraycopy(tLon, base, tLon, base + 1, trail - 1)
            System.arraycopy(tLat, base, tLat, base + 1, trail - 1)
            tLon[base] = lon[i]
            tLat[base] = lat[i]
            if (len[i] < trail) len[i]++
            lon[i] += tmp[0] * k
            lat[i] += tmp[1] * k
            speed[i] = tmp[2]
            age[i]++
            if (lat[i] < view.south || lat[i] > view.north || lon[i] < view.west || lon[i] > view.east) age[i] = life[i]
        }
    }

    fun draw(scope: DrawScope, cam: MapCamera) {
        val w = scope.size.width / 2
        val h = scope.size.height / 2
        val ppd = cam.ppd
        segN.fill(0)
        for (i in 0 until count) {
            val n = len[i]
            if (n == 0) continue
            val band = bandOf(speed[i])
            var px = ((lon[i] - cam.lon) * ppd + w).toFloat()
            var py = ((cam.lat - lat[i]) * ppd + h).toFloat()
            val base = i * trail
            for (j in 0 until n) {
                val qx = ((tLon[base + j] - cam.lon) * ppd + w).toFloat()
                val qy = ((cam.lat - tLat[base + j]) * ppd + h).toFloat()
                val bucket = band * ageBands + (j * ageBands / trail)
                val arr = segs[bucket]
                val o = segN[bucket]
                if (o + 4 <= arr.size) {
                    arr[o] = px; arr[o + 1] = py; arr[o + 2] = qx; arr[o + 3] = qy
                    segN[bucket] = o + 4
                }
                px = qx; py = qy
            }
        }
        val c = scope.drawContext.canvas.nativeCanvas
        for (b in segs.indices) if (segN[b] > 0) c.drawLines(segs[b], 0, segN[b], paints[b])
    }

    private fun bandOf(kmh: Float): Int {
        for (i in WIND_STOPS.indices.reversed()) if (kmh >= WIND_STOPS[i]) return i
        return 0
    }
}

/** Draws everything on the map except the particles. */
private class MapPainter(private val density: Float) {
    private val ocean = Paint().apply { color = 0xFF07101C.toInt() }
    private val landFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF152335.toInt(); style = Paint.Style.FILL }
    private val coast = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC9FB3C8.toInt(); style = Paint.Style.STROKE }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x669FB3C8; style = Paint.Style.STROKE }
    private val heatPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 72 }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; color = 0xEEFFFFFF.toInt() }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x12FFFFFF }
    private val areaEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * density; color = 0x2EFFFFFF }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stormStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * density; strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = 13f * density; typeface = Typeface.DEFAULT_BOLD
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE5E7EB.toInt(); textSize = 11f * density }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC0B1220.toInt() }
    private val stateLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x80FCD34D.toInt(); style = Paint.Style.STROKE }
    private var stateDashPpd = 0f

    // Place names: countries in spaced capitals, Indian states in amber italics, cities with a dot.
    private val countryText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD0FFFFFF.toInt(); textSize = 11.5f * density; typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.14f; textAlign = Paint.Align.CENTER
    }
    private val stateText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEEFDE68A.toInt(); textSize = 10.5f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC); textAlign = Paint.Align.CENTER
    }
    private val cityText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt(); textSize = 11f * density }
    private val capitalText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = 11.5f * density; typeface = Typeface.DEFAULT_BOLD
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cityDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val cityRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * density
    }

    private class PlacedLabel(val label: MapLabel, val x: Float, val y: Float)
    private var placed: List<PlacedLabel> = emptyList()
    private val layoutKey = FloatArray(5) { Float.NaN }
    private val rect = RectF()
    private val path = android.graphics.Path()

    private var heat: Bitmap? = null
    private var heatKey: Triple<WindField, Int, Boolean>? = null

    fun drawBase(s: DrawScope, cam: MapCamera, world: WorldOutline?) {
        val c = s.drawContext.canvas.nativeCanvas
        c.drawRect(0f, 0f, s.size.width, s.size.height, ocean)
        world ?: return
        forEachCopy(s, cam) { c.drawPath(world.land, landFill) }
    }

    fun drawCoasts(s: DrawScope, cam: MapCamera, world: WorldOutline?) {
        world ?: return
        val c = s.drawContext.canvas.nativeCanvas
        coast.strokeWidth = 1f * density / cam.ppd
        border.strokeWidth = 0.8f * density / cam.ppd
        // India's state and union territory borders, once zoomed in to about country level.
        val showStates = cam.ppd / density >= 4f
        if (showStates && stateDashPpd != cam.ppd) {
            stateLine.strokeWidth = 0.9f * density / cam.ppd
            stateLine.pathEffect = DashPathEffect(floatArrayOf(4f * density / cam.ppd, 3f * density / cam.ppd), 0f)
            stateDashPpd = cam.ppd
        }
        forEachCopy(s, cam) {
            if (showStates) c.drawPath(world.states, stateLine)
            c.drawPath(world.land, coast)
            c.drawPath(world.borders, border)
        }
    }

    private fun paintFor(kind: MapLabel.Kind) = when (kind) {
        MapLabel.Kind.Country -> countryText
        MapLabel.Kind.State -> stateText
        MapLabel.Kind.Capital -> capitalText
        MapLabel.Kind.City -> cityText
    }

    private fun textOf(l: MapLabel) = if (l.kind == MapLabel.Kind.Country) l.name.uppercase() else l.name

    /**
     * Country, state and city names. More appear as you zoom in (each has its own zoom level, and
     * India's cities appear earlier than elsewhere); the most important are placed first and any
     * that would overlap one already placed are left out. Re-laid out only when the view moves.
     */
    fun drawLabels(s: DrawScope, cam: MapCamera, world: WorldOutline?, you: LatLon?, youName: String?) {
        val labels = world?.labels ?: return
        val w = s.size.width
        val h = s.size.height
        if (layoutKey[0] != cam.lon.toFloat() || layoutKey[1] != cam.lat.toFloat() || layoutKey[2] != cam.ppd ||
            layoutKey[3] != w || layoutKey[4] != h || layoutFor != you
        ) {
            layoutKey[0] = cam.lon.toFloat(); layoutKey[1] = cam.lat.toFloat(); layoutKey[2] = cam.ppd
            layoutKey[3] = w; layoutKey[4] = h
            layoutFor = you
            val zoom = cam.ppd / density
            placed = layoutLabels(s, cam, labels.sortedBy { priority(it, zoom) }, you, youName)
        }
        val c = s.drawContext.canvas.nativeCanvas
        for (p in placed) {
            val paint = paintFor(p.label.kind)
            when (p.label.kind) {
                MapLabel.Kind.Country, MapLabel.Kind.State -> haloText(c, textOf(p.label), p.x, p.y, paint)
                MapLabel.Kind.Capital, MapLabel.Kind.City -> {
                    if (p.label.kind == MapLabel.Kind.Capital) c.drawCircle(p.x, p.y, 3.5f * density, cityRing)
                    c.drawCircle(p.x, p.y, 2f * density, cityDot)
                    haloText(c, p.label.name, p.x + 6f * density, p.y + paint.textSize * 0.35f, paint)
                }
            }
        }
    }

    /**
     * Which names win when they'd overlap: capitals and the very biggest cities, then countries,
     * then states, then other cities, each by its zoom level. A country's own name steps back once
     * you're zoomed well in on it, so its states can be named.
     */
    private fun priority(l: MapLabel, zoom: Float): Float = when (l.kind) {
        MapLabel.Kind.Capital -> l.minZoom
        MapLabel.Kind.Country -> if (zoom > l.minZoom * 6) 50f + l.minZoom else l.minZoom
        MapLabel.Kind.State -> 3.5f + l.minZoom / 100f
        MapLabel.Kind.City -> if (l.minZoom <= 1.5f) l.minZoom else 3.6f + l.minZoom
    }

    private var layoutFor: LatLon? = null

    private fun layoutLabels(s: DrawScope, cam: MapCamera, labels: List<MapLabel>, you: LatLon?, youName: String?): List<PlacedLabel> {
        val zoom = cam.ppd / density
        val w = s.size.width
        val h = s.size.height
        val pad = 3f * density
        val taken = ArrayList<RectF>()
        val out = ArrayList<PlacedLabel>()
        // Your place's marker and name (drawn separately) come first; the city of the same name is left out.
        if (you != null && youName != null) {
            val px = x(cam, s, you.lon + Math.round((cam.lon - you.lon) / 360.0) * 360.0)
            val py = y(cam, s, you.lat)
            taken += RectF(px - 6f * density, py - 8f * density, px + 10f * density + small.measureText(youName), py + 8f * density)
        }
        for (l in labels) {
            if (l.minZoom > zoom) continue
            if (you != null && abs(l.lat - you.lat) < 0.25 && abs(l.lon - you.lon) < 0.25 &&
                (l.kind == MapLabel.Kind.City || l.kind == MapLabel.Kind.Capital)
            ) continue
            // The copy of the world nearest the middle of the view.
            val lon = l.lon + Math.round((cam.lon - l.lon) / 360.0) * 360.0
            val px = x(cam, s, lon)
            val py = y(cam, s, l.lat)
            if (px < -60f * density || px > w + 60f * density || py < 0f || py > h) continue
            val paint = paintFor(l.kind)
            if (l.width < 0f) l.width = paint.measureText(textOf(l))
            val th = paint.textSize
            val r = when (l.kind) {
                MapLabel.Kind.Country, MapLabel.Kind.State -> RectF(px - l.width / 2, py - th * 0.85f, px + l.width / 2, py + th * 0.25f)
                else -> RectF(px - 4f * density, py - th * 0.6f, px + 6f * density + l.width, py + th * 0.55f)
            }
            r.inset(-pad, -pad)
            if (taken.any { RectF.intersects(it, r) }) continue
            taken += r
            out += PlacedLabel(l, px, py)
            if (out.size >= 160) break
        }
        return out
    }

    /** Text with a dark outline, so it reads over the particles and the colour wash. */
    private fun haloText(c: android.graphics.Canvas, text: String, x: Float, y: Float, paint: Paint) {
        halo.set(paint)
        halo.style = Paint.Style.STROKE
        halo.strokeWidth = 3f * density
        halo.strokeJoin = Paint.Join.ROUND
        halo.color = 0xC0060B14.toInt()
        c.drawText(text, x, y, halo)
        c.drawText(text, x, y, paint)
    }

    /** Applies the degrees → pixels transform once for each world copy in view. */
    private inline fun forEachCopy(s: DrawScope, cam: MapCamera, block: () -> Unit) {
        val c = s.drawContext.canvas.nativeCanvas
        val view = viewOf(s, cam)
        for (k in copies(view)) {
            c.save()
            c.translate((s.size.width / 2 + (k * 360 - cam.lon) * cam.ppd).toFloat(), (s.size.height / 2 + cam.lat * cam.ppd).toFloat())
            c.scale(cam.ppd, cam.ppd)
            block()
            c.restore()
        }
    }

    private fun viewOf(s: DrawScope, cam: MapCamera): GeoBox {
        val hw = s.size.width / 2.0 / cam.ppd
        val hh = s.size.height / 2.0 / cam.ppd
        return GeoBox(cam.lon - hw, cam.lat - hh, cam.lon + hw, cam.lat + hh)
    }

    private fun x(cam: MapCamera, s: DrawScope, lon: Double) = ((lon - cam.lon) * cam.ppd + s.size.width / 2).toFloat()
    private fun y(cam: MapCamera, s: DrawScope, lat: Double) = ((cam.lat - lat) * cam.ppd + s.size.height / 2).toFloat()

    /** A soft colour wash of wind speed under the particles, so storms stand out at a glance. */
    fun drawHeat(s: DrawScope, cam: MapCamera, f: WindField, hour: Int, gusts: Boolean) {
        val key = Triple(f, hour, gusts)
        if (heatKey != key) {
            val values = if (gusts) f.gust[hour] else f.speed[hour]
            val px = IntArray(f.nx * f.ny) { k ->
                val i = k % f.nx
                val row = f.ny - 1 - k / f.nx // bitmap row 0 is the north edge
                val v = values[row * f.nx + i]
                if (v.isNaN()) 0 else windColor(v)
            }
            heat = Bitmap.createBitmap(px, f.nx, f.ny, Bitmap.Config.ARGB_8888)
            heatKey = key
        }
        val bmp = heat ?: return
        val c = s.drawContext.canvas.nativeCanvas
        // Grid points sit at pixel centres, so the picture reaches half a cell past the outer points.
        val hx = f.box.lonSpan / (f.nx - 1) / 2
        val hy = f.box.latSpan / (f.ny - 1) / 2
        val view = viewOf(s, cam)
        val shifts = if (f.box.lonSpan >= 359.9) copies(view).map { it * 360.0 } else listOf(nearestShift(f.box, view))
        for (shift in shifts) {
            rect.set(
                x(cam, s, f.box.west - hx + shift), y(cam, s, f.box.north + hy),
                x(cam, s, f.box.east + hx + shift), y(cam, s, f.box.south - hy),
            )
            c.drawBitmap(bmp, null, rect, heatPaint)
        }
    }

    /** The multiple of 360° that brings [box] closest to [view]. */
    private fun nearestShift(box: GeoBox, view: GeoBox): Double {
        val boxMid = (box.west + box.east) / 2
        val viewMid = (view.west + view.east) / 2
        return Math.round((viewMid - boxMid) / 360.0) * 360.0
    }

    fun drawStorms(s: DrawScope, cam: MapCamera, storms: List<Storm>, selected: String?, timeMs: Long, replay: Pair<String, Long>?) {
        val c = s.drawContext.canvas.nativeCanvas
        val spinMs = if (ValueAnimator.areAnimatorsEnabled()) timeMs else 0L // still, when the phone has animations off
        val view = viewOf(s, cam)
        for (storm in storms) {
            val track = storm.track
            for (k in copies(view)) {
                val shift = k * 360.0
                if (track != null) {
                    for (area in track.areas) {
                        polyPath(cam, s, area, shift, close = true)
                        c.drawPath(path, areaPaint)
                        c.drawPath(path, areaEdge)
                    }
                    trackPaint.color = stormColor(storm.category)
                    for (line in track.lines) {
                        polyPath(cam, s, line, shift, close = false)
                        c.drawPath(path, trackPaint)
                    }
                    for (p in track.points) {
                        val lon = unwrapNear(p.lon, storm.lon) + shift
                        dot.color = if (p.forecast) 0xAAFFFFFF.toInt() else stormColor(storm.category)
                        c.drawCircle(x(cam, s, lon), y(cam, s, p.lat), 2.5f * density, dot)
                    }
                }
                val replaying = replay?.first == storm.key
                if (replaying) {
                    drawReplay(c, cam, s, storm, shift, ((timeMs - replay!!.second).toFloat() / REPLAY_MS).coerceIn(0f, 1f), spinMs)
                } else {
                    val cx = x(cam, s, storm.lon + shift)
                    val cy = y(cam, s, storm.lat)
                    drawSwirl(c, cx, cy, swirlRadius(cam), storm, spinMs)
                    drawStormMarker(c, cx, cy, storm, storm.key == selected)
                }
            }
        }
    }

    /** How big a storm's cloud swirl is drawn: about 3.5° across its arms, within sensible limits. */
    private fun swirlRadius(cam: MapCamera) = (3.5f * cam.ppd).coerceIn(30f * density, 150f * density)

    private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /**
     * A spinning cyclone: cloud bands spiralling into a clear eye, turning anticlockwise north of
     * the equator and clockwise south of it (as real ones do), faster for stronger storms, with a
     * pulsing glow in the storm's strength colour.
     */
    private fun drawSwirl(c: android.graphics.Canvas, cx: Float, cy: Float, radius: Float, storm: Storm, timeMs: Long) {
        val color = stormColor(storm.category)
        val north = storm.lat >= 0
        val dir = if (north) -1.0 else 1.0 // screen y points down, so negative is anticlockwise
        val turnsPerSecond = 0.12 + 0.05 * ((storm.category ?: 0).coerceAtLeast(0))
        val angle0 = dir * (timeMs / 1000.0) * turnsPerSecond * 2 * Math.PI

        // Pulsing glow.
        val pulse = (0.5 + 0.5 * sin(timeMs / 600.0)).toFloat()
        haloPaint.color = color
        haloPaint.alpha = (40 + 40 * pulse).toInt()
        c.drawCircle(cx, cy, radius * (0.55f + 0.1f * pulse), haloPaint)

        // Four cloud bands, each a logarithmic spiral that fades and thins towards its outer end.
        val segments = 14
        for (arm in 0 until 4) {
            val start = angle0 + arm * Math.PI / 2
            var px = 0f
            var py = 0f
            for (k in 0..segments) {
                val f = k / segments.toFloat() // 0 at the eye wall, 1 at the outer end
                val r = radius * (0.16f + 0.84f * f * f)
                // Bands trail behind the spin: the further out, the further round.
                val a = start - dir * f * 2.6
                val qx = cx + (r * cos(a)).toFloat()
                val qy = cy + (r * sin(a)).toFloat()
                if (k > 0) {
                    armPaint.color = 0xFFFFFFFF.toInt()
                    armPaint.alpha = (210 * (1 - f) + 25).toInt()
                    armPaint.strokeWidth = radius * (0.16f * (1 - f) + 0.03f)
                    c.drawLine(px, py, qx, qy, armPaint)
                }
                px = qx; py = qy
            }
        }
        // The eye: a dark centre ringed in the storm's colour.
        dot.color = 0xCC0B1220.toInt()
        c.drawCircle(cx, cy, radius * 0.11f, dot)
    }

    /** A storm's path replayed: the track so far, and the storm moving along it with its date. */
    private fun drawReplay(c: android.graphics.Canvas, cam: MapCamera, s: DrawScope, storm: Storm, shift: Double, progress: Float, spinMs: Long) {
        val pts = replayPath(storm)
        if (pts.size < 2) return
        val pos = progress * (pts.size - 1)
        val i = pos.toInt().coerceAtMost(pts.size - 2)
        val t = pos - i
        val lon = pts[i].lon + (pts[i + 1].lon - pts[i].lon) * t + shift
        val lat = pts[i].lat + (pts[i + 1].lat - pts[i].lat) * t
        // The path travelled so far.
        path.reset()
        for (k in 0..i) {
            val px = x(cam, s, pts[k].lon + shift)
            val py = y(cam, s, pts[k].lat)
            if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val cx = x(cam, s, lon)
        val cy = y(cam, s, lat)
        path.lineTo(cx, cy)
        trackPaint.color = 0xFFFFFFFF.toInt()
        c.drawPath(path, trackPaint)
        // The storm, at its strength then: the swirl grows as it moves along.
        drawSwirl(c, cx, cy, swirlRadius(cam) * (0.6f + 0.4f * progress), storm, spinMs)
        drawStormMarker(c, cx, cy, storm, selected = true)
        // When it was there.
        val nearest = pts[if (t < 0.5f) i else i + 1]
        val whenText = (nearest.label?.let { feedTime(it) ?: it } ?: "") + if (nearest.forecast) " (forecast)" else ""
        if (whenText.isNotBlank()) {
            val tw = small.measureText(whenText)
            rect.set(cx - tw / 2 - 8 * density, cy + 18 * density, cx + tw / 2 + 8 * density, cy + 18 * density + small.textSize + 10 * density)
            c.drawRoundRect(rect, 8 * density, 8 * density, labelBg)
            small.textAlign = Paint.Align.CENTER
            c.drawText(whenText, cx, cy + 18 * density + small.textSize + 4 * density, small)
            small.textAlign = Paint.Align.LEFT
        }
    }

    /** Builds [path] from a lat/lon line, keeping it continuous across the date line. */
    private fun polyPath(cam: MapCamera, s: DrawScope, pts: List<LatLon>, shift: Double, close: Boolean) {
        path.reset()
        var prev = Double.NaN
        pts.forEachIndexed { i, p ->
            val lon = if (prev.isNaN()) p.lon else unwrapNear(p.lon, prev)
            prev = lon
            val px = x(cam, s, lon + shift)
            val py = y(cam, s, p.lat)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        if (close) path.close()
    }

    private fun unwrapNear(lon: Double, ref: Double): Double {
        var l = lon
        while (l - ref > 180) l -= 360
        while (ref - l > 180) l += 360
        return l
    }

    /** A storm's eye wall and its name label (the spinning bands come from [drawSwirl]). */
    private fun drawStormMarker(c: android.graphics.Canvas, cx: Float, cy: Float, storm: Storm, selected: Boolean) {
        val r = (if (selected) 14f else 11f) * density
        val color = stormColor(storm.category)
        stormStroke.color = color
        dot.color = color
        // The spinning cloud bands are drawn by drawSwirl; this is the eye wall in the storm's colour.
        c.drawCircle(cx, cy, r * 0.3f, dot)
        c.drawCircle(cx, cy, r * 0.65f, stormStroke)
        if (selected) {
            stormStroke.alpha = 120
            c.drawCircle(cx, cy, r * 2.2f, stormStroke)
            stormStroke.alpha = 255
        }
        // Name label, with the strength underneath.
        val name = storm.name.uppercase()
        val sub = storm.kind.substringAfter("· ", storm.kind)
        val tw = maxOf(label.measureText(name), small.measureText(sub))
        val lx = cx + r * 2f
        val ly = cy - r * 0.6f
        rect.set(lx - 6 * density, ly - label.textSize, lx + tw + 6 * density, ly + small.textSize + 6 * density)
        c.drawRoundRect(rect, 6 * density, 6 * density, labelBg)
        c.drawText(name, lx, ly, label)
        c.drawText(sub, lx, ly + small.textSize + 2 * density, small)
    }

    fun drawPlace(s: DrawScope, cam: MapCamera, at: LatLon, name: String) {
        val c = s.drawContext.canvas.nativeCanvas
        for (k in copies(viewOf(s, cam))) {
            val px = x(cam, s, at.lon + k * 360)
            val py = y(cam, s, at.lat)
            dot.color = 0xFFFFFFFF.toInt()
            c.drawCircle(px, py, 5f * density, dot)
            dot.color = 0xFF0EA5E9.toInt()
            c.drawCircle(px, py, 3.5f * density, dot)
            haloText(c, name, px + 8 * density, py + 4 * density, small)
        }
    }

    /** "You are here": a blue dot with a white ring and a soft halo, like other map apps. */
    fun drawMe(s: DrawScope, cam: MapCamera, at: LatLon) {
        val c = s.drawContext.canvas.nativeCanvas
        for (k in copies(viewOf(s, cam))) {
            val px = x(cam, s, at.lon + k * 360)
            val py = y(cam, s, at.lat)
            dot.color = 0x4D3B82F6
            c.drawCircle(px, py, 16f * density, dot)
            dot.color = 0xFFFFFFFF.toInt()
            c.drawCircle(px, py, 8f * density, dot)
            dot.color = 0xFF2563EB.toInt()
            c.drawCircle(px, py, 6f * density, dot)
        }
    }

    fun drawProbe(s: DrawScope, cam: MapCamera, at: LatLon) {
        val c = s.drawContext.canvas.nativeCanvas
        stormStroke.color = 0xFFFFFFFF.toInt()
        c.drawCircle(x(cam, s, at.lon), y(cam, s, at.lat), 7f * density, stormStroke)
    }

    /** The storm whose marker is under [p], if any. */
    fun stormAt(p: Offset, storms: List<Storm>, cam: MapCamera, size: IntSize): Storm? {
        if (cam.ppd <= 0f) return null
        val w = size.width / 2f
        val h = size.height / 2f
        val view = viewBox(cam, size)
        return storms.flatMap { st ->
            copies(view).map { k ->
                val sx = ((st.lon + k * 360 - cam.lon) * cam.ppd + w).toFloat()
                val sy = ((cam.lat - st.lat) * cam.ppd + h).toFloat()
                st to hypot(sx - p.x, sy - p.y)
            }
        }.filter { it.second < 36 * density }.minByOrNull { it.second }?.first
    }
}
