package com.ilan.carlauncher

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt

// ======================= internet radio =======================

/**
 * A station; urls[0] is used first, the others are fallbacks if it fails.
 * icon: a picture (a file chosen by the user, or a web address from the station directory);
 * without one, a round badge with [label] on [color] is drawn.
 */
data class RadioStation(val name: String, val urls: List<String>, val icon: String = "", val color: Int = 0, val label: String = "")

object Radio {
    /** Default stations (stream addresses checked in the Radio Browser directory, Dec 2026). */
    val defaults = listOf(
        RadioStation("גלי צה״ל", listOf(
            "https://glzwizzlv.bynetcdn.com/glz_mp3?awCollectionId=misc&awEpisodeId=glz",
            "https://glzicylv01.bynetcdn.com/glz_mp3",
            "http://glzwizzlv.bynetcdn.com/glz_mp3"), color = 0xFF1E3A8A.toInt(), label = "גלצ"),
        RadioStation("כאן רשת ב׳", listOf(
            "https://playerservices.streamtheworld.com/api/livestream-redirect/KAN_BET.mp3",
            "https://28563.live.streamtheworld.com/KAN_BET.mp3",
            "https://r.il.cdn-redge.media/livehls/oil/kancdn-live/live/radio/kan_reshet_bet/live.livx/playlist.m3u8?renditions"),
            color = 0xFF0284C7.toInt(), label = "ב׳"),
        RadioStation("רדיו צפון 104.5", listOf("https://radio.streamgates.net/stream/1045fm"), color = 0xFF15803D.toInt(), label = "104.5"),
        RadioStation("רדיו חיפה 107.5", listOf("https://1075.livecdn.biz/radiohaifa"), color = 0xFFDC2626.toInt(), label = "107.5"),
        RadioStation("גלגלצ", listOf(
            "https://glzwizzlv.bynetcdn.com/glglz_mp3?awCollectionId=misc&awEpisodeId=glglz",
            "https://glzicylv01.bynetcdn.com/glglz_mp3",
            "https://api.bynetcdn.com/Redirector/glz/glglz/ICE-LIVE"), color = 0xFF4C1D95.toInt(), label = "גלגלצ"),
    )

    var stations by mutableStateOf(defaults)
    var currentIndex by mutableStateOf(-1)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var nowTitle by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)

    /** which url of each station is in use (index into urls) */
    internal val urlTry = mutableMapOf<Int, Int>()
    private var future: ListenableFuture<MediaController>? = null

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("radio", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        val raw = sp(ctx).getString("stations", null) ?: return
        stations = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val u = o.getJSONArray("urls")
                val name = o.getString("name")
                val def = defaults.firstOrNull { it.name == name }
                RadioStation(name, (0 until u.length()).map { u.getString(it) }, o.optString("icon"),
                    o.optInt("color", def?.color ?: 0), o.optString("label").ifBlank { def?.label ?: "" })
            }
        }.getOrDefault(defaults)
    }

    fun save(ctx: Context, l: List<RadioStation>) {
        stations = l
        val a = JSONArray()
        l.forEach { s -> a.put(JSONObject().put("name", s.name).put("urls", JSONArray(s.urls))
            .put("icon", s.icon).put("color", s.color).put("label", s.label)) }
        sp(ctx).edit().putString("stations", a.toString()).apply()
    }

    internal fun item(index: Int, s: RadioStation, url: String): MediaItem =
        MediaItem.Builder().setMediaId("$index").setUri(url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(s.name).setArtist("רדיו").setStation(s.name).build())
            .build()

    private fun withController(ctx: Context, block: (MediaController) -> Unit) {
        val app = ctx.applicationContext
        val f = future ?: MediaController.Builder(app, SessionToken(app, ComponentName(app, RadioService::class.java)))
            .buildAsync().also { future = it }
        f.addListener({ runCatching { block(f.get()) }.onFailure { future = null; error = "לא ניתן להפעיל את הרדיו" } },
            ContextCompat.getMainExecutor(app))
    }

    /** Plays a station. All stations are loaded as a playlist, so "next / previous" (also from the car) switches station. */
    fun play(ctx: Context, index: Int) {
        if (index !in stations.indices) return
        error = null; nowTitle = null; urlTry.clear()
        sp(ctx).edit().putInt("last", index).apply()
        withController(ctx) { c ->
            c.setMediaItems(stations.mapIndexed { i, s -> item(i, s, s.urls.first()) }, index, C.TIME_UNSET)
            c.prepare(); c.play()
        }
    }

    fun pause(ctx: Context) { if (future != null) withController(ctx) { c -> c.pause() } }

    /** Last station played (to resume when switching back to the radio) */
    fun lastIndex(ctx: Context) = sp(ctx).getInt("last", 0).coerceIn(0, (stations.size - 1).coerceAtLeast(0))

    fun toggle(ctx: Context) = withController(ctx) { c -> if (c.isPlaying) c.pause() else { if (c.playbackState == Player.STATE_IDLE) c.prepare(); c.play() } }

    fun stop(ctx: Context) {
        val f = future ?: return
        withController(ctx) { c -> c.stop(); c.clearMediaItems() }
        playing = false; currentIndex = -1; nowTitle = null
        runCatching { f.get().release() }; future = null
    }

    // ---- station search (Radio Browser, a free open directory of internet radio) ----
    data class Found(val name: String, val url: String, val info: String, val favicon: String = "")

    fun search(q: String, done: (List<Found>?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val res = listOf("de1", "nl1", "at1").firstNotNullOfOrNull { host ->
                runCatching {
                    val u = URL("https://$host.api.radio-browser.info/json/stations/search?name=" +
                        URLEncoder.encode(q, "UTF-8") + "&limit=40&hidebroken=true&order=votes&reverse=true")
                    val c = u.openConnection() as HttpURLConnection
                    c.setRequestProperty("User-Agent", "CarLauncher/1.0")
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    val a = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
                    (0 until a.length()).map { i ->
                        val o = a.getJSONObject(i)
                        val br = o.optInt("bitrate")
                        Found(o.optString("name").trim(), o.optString("url_resolved").ifBlank { o.optString("url") },
                            listOf(o.optString("countrycode"), o.optString("codec"), if (br > 0) "$br kbps" else "")
                                .filter { it.isNotBlank() }.joinToString(" · "),
                            o.optString("favicon").takeIf { it.startsWith("http") && !it.endsWith(".svg") && !it.endsWith(".ico") } ?: "")
                    }.filter { it.url.isNotBlank() && it.name.isNotBlank() }
                }.getOrNull()
            }
            main.post { done(res) }
        }.start()
    }
}

/** Background player: a media session, so the music card, the car's buttons and the notification all control it. */
class RadioService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { Radio.playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { Radio.buffering = state == Player.STATE_BUFFERING }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                Radio.currentIndex = mediaItem?.mediaId?.toIntOrNull() ?: -1
                Radio.nowTitle = null; Radio.error = null
            }
            override fun onMediaMetadataChanged(m: MediaMetadata) {
                // stream "now playing" (ICY) title, when the station sends one
                val t = m.title?.toString()
                val st = Radio.stations.getOrNull(Radio.currentIndex)?.name
                Radio.nowTitle = if (t != null && t != st) t else null
            }
            override fun onPlayerError(e: PlaybackException) {
                // try the station's next address, then give up with a message
                val idx = player.currentMediaItemIndex
                val s = Radio.stations.getOrNull(idx) ?: return
                val next = (Radio.urlTry[idx] ?: 0) + 1
                if (next < s.urls.size) {
                    Radio.urlTry[idx] = next
                    player.replaceMediaItem(idx, Radio.item(idx, s, s.urls[next]))
                    player.prepare(); player.play()
                } else Radio.error = "${s.name} לא זמינה כרגע"
            }
        })
        val open = PendingIntent.getActivity(this, 51, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        Radio.playing = false
        super.onDestroy()
    }
}

// ---------------- UI ----------------

@Composable
fun RadioCard(act: MainActivity) {
    var edit by remember { mutableStateOf(false) }
    val cur = Radio.currentIndex
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("📻", fontSize = 22.sp); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("רדיו", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                RadioStatus()
            }
            if (cur >= 0) RoundBtn(40.dp, CardBg2, { Radio.stop(act) }) {
                Box(Modifier.size(14.dp).clip(RoundedCornerShape(2.dp)).background(TextMain))
            }
            IconButton(onClick = { edit = true }) { Icon(Icons.Filled.Edit, "עריכת תחנות", tint = Accent) }
        }
        Radio.error?.let { Text(it, color = Red, fontSize = 13.sp) }
        Spacer(Modifier.height(10.dp))
        StationsRow(act)
    }
    if (edit) RadioEditDialog(act) { edit = false }
}

@Composable
private fun RadioEditDialog(act: MainActivity, close: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val stepPx = with(LocalDensity.current) { (54.dp + 6.dp).toPx() }
    val haptic = LocalHapticFeedback.current
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text("תחנות רדיו", color = TextMain) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState(), enabled = dragIndex < 0)) {
                if (Radio.stations.size > 1) Text("לשינוי הסדר: לחיצה ארוכה וגרירה · להחלפת תמונה: הקש על הסמל", color = TextDim, fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Radio.stations.forEachIndexed { i, s ->
                      key(s.name + s.urls.firstOrNull()) {
                        val idx by rememberUpdatedState(i)
                        val dragging = i == dragIndex
                        Row(Modifier.fillMaxWidth().height(54.dp)
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer { if (dragging) { translationY = dragOffset; scaleX = 1.03f; scaleY = 1.03f } }
                            .clip(RoundedCornerShape(16.dp)).background(if (dragging) Accent.copy(alpha = .2f) else CardBg2)
                            .pointerInput(Unit) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { dragIndex = idx; dragOffset = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragOffset += amount.y
                                        val steps = (dragOffset / stepPx).roundToInt()
                                        if (steps != 0 && dragIndex >= 0) {
                                            val target = (dragIndex + steps).coerceIn(0, Radio.stations.lastIndex)
                                            if (target != dragIndex) {
                                                val l = Radio.stations.toMutableList(); l.add(target, l.removeAt(dragIndex))
                                                Radio.stations = l
                                                dragOffset -= (target - dragIndex) * stepPx
                                                dragIndex = target
                                            }
                                        }
                                    },
                                    onDragEnd = { dragIndex = -1; dragOffset = 0f; Radio.save(act, Radio.stations) },
                                    onDragCancel = { dragIndex = -1; dragOffset = 0f; Radio.save(act, Radio.stations) },
                                )
                            }
                            .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.clickable { act.pickStationIcon(i) }) { StationIcon(s, 40.dp) }
                            Spacer(Modifier.width(8.dp))
                            Text(s.name, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                if (Radio.currentIndex >= 0) Radio.stop(act)
                                Radio.save(act, Radio.stations.filterIndexed { j, _ -> j != i })
                            }) { Icon(Icons.Filled.Close, "הסר", tint = Red) }
                        }
                      }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("＋ הוסף תחנה", fontSize = 15.sp) }
                TextButton(onClick = { Radio.save(act, Radio.defaults) }) { Text("החזר את תחנות ברירת המחדל", color = TextDim, fontSize = 13.sp) }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("סיום", fontSize = 16.sp) } },
    )
    if (adding) RadioAddDialog(act) { adding = false }
}

@Composable
private fun RadioAddDialog(act: MainActivity, close: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Radio.Found>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var mName by remember { mutableStateOf("") }
    var mUrl by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text("הוספת תחנה", color = TextMain) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!manual) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(q, { q = it }, label = { Text("שם התחנה (למשל 103, Eco 99)") }, singleLine = true,
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(6.dp))
                        Button(enabled = q.isNotBlank() && !busy, onClick = {
                            busy = true; failed = false
                            Radio.search(q.trim()) { r -> busy = false; results = r; failed = r == null }
                        }) { Text("חפש") }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (failed) Text("החיפוש נכשל – בדוק את החיבור לאינטרנט", color = Red, fontSize = 13.sp)
                    results?.let { r ->
                        if (r.isEmpty()) Text("לא נמצאו תחנות", color = TextDim)
                        r.forEach { f ->
                            val have = Radio.stations.any { it.urls.contains(f.url) }
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBg2)
                                .clickable(enabled = !have) { Radio.save(act, Radio.stations + RadioStation(f.name, listOf(f.url), f.favicon)) }
                                .padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, color = TextMain, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (f.info.isNotBlank()) Text(f.info, color = TextDim, fontSize = 12.sp)
                                }
                                Text(if (have) "✓ נוספה" else "＋", color = if (have) Green else Accent, fontSize = 16.sp)
                            }
                        }
                    }
                    TextButton(onClick = { manual = true }) { Text("הוספה לפי כתובת שידור", fontSize = 13.sp) }
                } else {
                    OutlinedTextField(mName, { mName = it }, label = { Text("שם התחנה") }, singleLine = true)
                    OutlinedTextField(mUrl, { mUrl = it }, label = { Text("כתובת השידור (http…)") }, singleLine = true)
                    Button(enabled = mName.isNotBlank() && mUrl.trim().startsWith("http"), onClick = {
                        Radio.save(act, Radio.stations + RadioStation(mName.trim(), listOf(mUrl.trim()))); close()
                    }) { Text("הוסף") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("סגור", fontSize = 16.sp) } },
    )
}

// ---- station icons ----

private val iconCache = mutableMapOf<String, android.graphics.Bitmap?>()

/** Loads a station picture (file path or https address) off the main thread, cached. */
@Composable
fun stationBitmap(icon: String): android.graphics.Bitmap? {
    if (icon.isBlank()) return null
    val state = produceState(initialValue = iconCache[icon], icon) {
        if (iconCache.containsKey(icon)) { value = iconCache[icon]; return@produceState }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                if (icon.startsWith("http")) {
                    val c = URL(icon).openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", "CarLauncher/1.0")
                    c.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
                } else android.graphics.BitmapFactory.decodeFile(icon)
            }.getOrNull()
        }
        iconCache[icon] = value
    }
    return state.value
}

fun clearStationIcon(icon: String) { iconCache.remove(icon) }

/** Round station badge, the same shape and size as the favourite contacts. */
@Composable
fun StationIcon(s: RadioStation, size: androidx.compose.ui.unit.Dp, on: Boolean = false) {
    val bmp = stationBitmap(s.icon)
    val ring = if (on) Modifier.border(3.dp, Accent, CircleShape) else Modifier
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (bmp != null) {
            androidx.compose.foundation.Image(bmp.asImageBitmap(), s.name,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape).background(Color.White).then(ring))
        } else {
            val c = if (s.color != 0) Color(s.color) else avatarColors[(s.name.hashCode() and 0x7fffffff) % avatarColors.size]
            val label = s.label.ifBlank { s.name.trim().take(2) }
            Box(Modifier.fillMaxSize().clip(CircleShape).background(c).then(ring), contentAlignment = Alignment.Center) {
                Text(label, color = if (s.label == "גלצ" || s.label == "גלגלצ") Color(0xFFFACC15) else Color.White,
                    fontWeight = FontWeight.Black, maxLines = 1,
                    fontSize = (size.value * (if (label.length <= 2) .38f else if (label.length <= 4) .27f else .22f)).sp)
            }
        }
        if (on) Box(Modifier.align(Alignment.BottomStart).size(size * .36f).clip(CircleShape).background(Accent),
            contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                MediaGlyph(if (Radio.playing) MIcon.Pause else MIcon.Play, Color(0xFF0B0F14), size * .24f)
            }
        }
    }
}

/** Stations as round icons in a scrolling row (like favourites). Tap = play / pause. */
@Composable
fun StationsRow(act: MainActivity, compact: Boolean = false) {
    val cur = Radio.currentIndex
    if (compact) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Radio.stations.forEachIndexed { i, s ->
                val on = i == cur
                Box(Modifier.clip(CircleShape).clickable { if (on) Radio.toggle(act) else Radio.play(act, i) }) { StationIcon(s, 46.dp, on) }
            }
        }
        return
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Radio.stations.forEachIndexed { i, s ->
            val on = i == cur
            Column(Modifier.width(72.dp).clip(RoundedCornerShape(12.dp))
                .clickable { if (on) Radio.toggle(act) else Radio.play(act, i) },
                horizontalAlignment = Alignment.CenterHorizontally) {
                StationIcon(s, 60.dp, on)
                Text(s.name, color = if (on) Accent else TextMain, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** One status line: what the radio plays now. */
@Composable
fun RadioStatus() {
    val st = Radio.stations.getOrNull(Radio.currentIndex) ?: return
    Text((if (Radio.buffering) "מתחבר… " else if (Radio.playing) "מנגן: " else "מושהה: ") + st.name +
        (Radio.nowTitle?.let { " · $it" } ?: ""),
        color = if (Radio.playing) Accent else TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * Position a picture inside the round icon: drag to move, pinch or use the slider to zoom.
 * The circle shows exactly what the icon will look like.
 */
@Composable
fun IconCropDialog(act: MainActivity, bmp: android.graphics.Bitmap) {
    val img = remember(bmp) { bmp.asImageBitmap() }
    val viewDp = 240.dp
    val v = with(LocalDensity.current) { viewDp.toPx() }
    val w = bmp.width.toFloat(); val h = bmp.height.toFloat()
    val base = v / minOf(w, h)                       // zoom 1 = the picture just covers the circle
    val fit = minOf(w, h) / maxOf(w, h)              // zoom where the whole picture fits inside the circle
    val minZoom = fit * 0.3f
    var zoom by remember(bmp) { mutableFloatStateOf(fit) }
    var off by remember(bmp) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    fun clamp(o: androidx.compose.ui.geometry.Offset, z: Float): androidx.compose.ui.geometry.Offset {
        val k = base * z
        // bigger than the circle: may not show empty edges; smaller: may move anywhere inside it
        val mx = kotlin.math.abs(w * k - v) / 2; val my = kotlin.math.abs(h * k - v) / 2
        return androidx.compose.ui.geometry.Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    AlertDialog(
        onDismissRequest = { act.cropBitmap = null },
        containerColor = CardBg,
        title = { Text("מיקום התמונה בעיגול", color = TextMain) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text("גרור כדי להזיז · צבוט או השתמש במחוון כדי להגדיל או להקטין", color = TextDim, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    androidx.compose.foundation.Canvas(Modifier.size(viewDp).clip(CircleShape).background(Color.White)
                        .border(3.dp, Accent, CircleShape)
                        .pointerInput(bmp) {
                            detectTransformGestures { _, pan, gZoom, _ ->
                                zoom = (zoom * gZoom).coerceIn(minZoom, 6f)
                                off = clamp(off + pan, zoom)
                            }
                        }) {
                        val k = base * zoom
                        val dw = w * k; val dh = h * k
                        drawImage(img,
                            dstOffset = androidx.compose.ui.unit.IntOffset((v / 2 + off.x - dw / 2).roundToInt(), (v / 2 + off.y - dh / 2).roundToInt()),
                            dstSize = androidx.compose.ui.unit.IntSize(dw.roundToInt(), dh.roundToInt()),
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("−", color = TextDim, fontSize = 20.sp)
                    Slider(zoom, { zoom = it; off = clamp(off, it) }, valueRange = minZoom..6f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    Text("+", color = TextDim, fontSize = 20.sp)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                // where the picture sits inside the circle, as fractions of the circle (0..1, may go beyond)
                val k = base * zoom
                val dw = w * k; val dh = h * k
                act.saveStationIcon(bmp, (v / 2 + off.x - dw / 2) / v, (v / 2 + off.y - dh / 2) / v, dw / v, dh / v)
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = { act.cropBitmap = null }) { Text("ביטול") } },
    )
}
