package com.ilan.carlauncher

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- palette (Android Auto-like dark) ----------
// Read from Look (Compose state) so changes in the design editor apply instantly
val Bg: Color get() = Look.palette.bg
val CardBg: Color get() = Look.palette.card
val CardBg2: Color get() = Look.palette.card2
val RailBg: Color get() = Look.palette.rail
val TextMain: Color get() = Look.palette.text
val TextDim: Color get() = Look.palette.dim
val Accent: Color get() = Look.accent
val Green = Color(0xFF25D366)
val Orange = Color(0xFFFBBF24)
val Red = Color(0xFFF87171)

@Composable
fun CarApp(act: MainActivity) {
    var screen by remember { mutableStateOf("home") }
    LaunchedEffect(act.settingsTopic) { if (act.settingsTopic != null) screen = "settings" }
    LaunchedEffect(act.pendingScreen) { act.pendingScreen?.let { screen = it; act.pendingScreen = null } }
    LaunchedEffect(Unit) { while (true) { Look.isDay = Look.computeDay(); delay(60_000) } }
    val scheme = if (Look.palette.light) lightColorScheme(primary = Accent, background = Bg, surface = CardBg)
        else darkColorScheme(primary = Accent, background = Bg, surface = CardBg)
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            BoxWithConstraints(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
                val landscape = maxWidth > maxHeight
                val narrow = maxWidth < 340.dp
                val content: @Composable (Modifier) -> Unit = { m ->
                    Box(m) {
                        when (screen) {
                            "home" -> Dashboard(act, landscape, openCar = { screen = "car" }) { screen = "settings" }
                            "layout" -> LayoutEditor(act, landscape) { screen = "settings" }
                            "car" -> CarScreen(act) { screen = "home" }
                            else -> SettingsScreen(act, openLayout = { screen = "layout" }, openCar = { screen = "car" }) { screen = "home" }
                        }
                    }
                }
                if (act.multiWindow) {
                    // Split screen next to the map: one compact column + slim bottom bar, in both orientations
                    Column(Modifier.fillMaxSize()) {
                        // keep normal text size; shrink only if the window is really narrow
                        val d = LocalDensity.current
                        val f = if (narrow) .85f else 1f
                        CompositionLocalProvider(LocalDensity provides Density(d.density * f, d.fontScale)) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (screen) {
                                    "home" -> Dashboard(act, false, openCar = { screen = "car" }) { screen = "settings" }
                                    "layout" -> LayoutEditor(act, false) { screen = "settings" }
                                    "car" -> CarScreen(act) { screen = "home" }
                                    else -> SettingsScreen(act, openLayout = { screen = "layout" }, openCar = { screen = "car" }) { screen = "home" }
                                }
                            }
                        }
                        NavBar(act, vertical = false, screen, compact = true) { screen = it }
                    }
                } else if (landscape) {
                    // RTL row: first child is on the right. Default rail on the left (driver side in Israel)
                    Row(Modifier.fillMaxSize()) {
                        if (!Look.railLeft) NavBar(act, vertical = true, screen) { screen = it }
                        content(Modifier.weight(1f).fillMaxHeight())
                        if (Look.railLeft) NavBar(act, vertical = true, screen) { screen = it }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        content(Modifier.weight(1f).fillMaxWidth())
                        NavBar(act, vertical = false, screen) { screen = it }
                    }
                }
            }
            ReplyDialog(act)
            act.cropBitmap?.let { IconCropDialog(act, it) }
            act.leaveDraft?.let { LeavePlannerDialog(act, it) }
            // while reading aloud: a tap anywhere on the screen stops it
            if (Speaker.speaking) Box(Modifier.fillMaxSize()
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { Speaker.stop() },
                contentAlignment = Alignment.TopCenter) {
                Row(Modifier.padding(top = 70.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xE6111827))
                    .padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🔊", fontSize = 20.sp); Spacer(Modifier.width(8.dp))
                    Text("מקריא… הקש במסך כדי להפסיק", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Bottom bar (portrait) or side bar (landscape): the same 4 large, labelled buttons. */
@Composable
fun NavBar(act: MainActivity, vertical: Boolean, screen: String, compact: Boolean = false, go: (String) -> Unit) {
    var showApps by remember { mutableStateOf(false) }
    if (showApps) FavAppsDialog(act) { showApps = false }
    data class B(val label: String, val icon: ImageVector, val tint: Color, val selected: Boolean, val onClick: () -> Unit)
    val items = listOf(
        B("בית", Icons.Filled.Home, Accent, screen == "home") { go("home") },
        B("טלפון", Icons.Filled.Call, Color(0xFF22C55E), false) { act.openDialer() },
        B("הגדרות", Icons.Filled.Settings, TextDim, screen == "settings" || screen == "layout") { go("settings") },
        B("יישומים", AppsIcon, Accent, false) { showApps = true },
        B("שערים", Icons.Filled.Lock, Color(0xFFF59E0B), false) { act.openPalGate() },
    )
    val tile: @Composable (B, Modifier) -> Unit = { b, m ->
        Column(m.clip(RoundedCornerShape(20.dp))
            .background(if (b.selected) Accent.copy(alpha = .22f) else CardBg)
            .clickable { b.onClick() },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            // split screen: icons only, to leave more room for the content
            Icon(b.icon, b.label, tint = b.tint, modifier = Modifier.size(if (compact) 26.dp else 34.dp))
            if (!compact) {
                Spacer(Modifier.height(4.dp))
                Text(b.label, color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
    if (vertical) {
        Column(Modifier.fillMaxHeight().width(104.dp).background(RailBg).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEach { tile(it, Modifier.weight(1f).fillMaxWidth()) }
        }
    } else {
        Row(Modifier.fillMaxWidth().background(RailBg).padding(horizontal = if (compact) 5.dp else 8.dp, vertical = if (compact) 4.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
            items.forEach { tile(it, Modifier.weight(1f).height(if (compact) 44.dp else 84.dp)) }
        }
    }
}

// ---------- dashboard ----------

@Composable
fun Dashboard(act: MainActivity, landscape: Boolean, openCar: () -> Unit = {}, openSettings: () -> Unit) {
    val ctx = LocalContext.current
    val tick = act.refreshTick
    var agenda by remember { mutableStateOf<List<AgendaItem>>(emptyList()) }
    LaunchedEffect(tick) {
        while (true) { agenda = loadAgenda(ctx); delay(60_000) }
    }
    val needsSetup = remember(tick) { act.prefs.cars.isEmpty() || !NotifListener.isEnabled(ctx) }

    val block: @Composable (Section) -> Unit = { sec ->
        Scaled(if (landscape) sec.sizeL else sec.size) {
            when (sec.id) {
                "clock" -> ClockHeader(act)
                "nav" -> NavCard(act, openSettings)
                "favorites" -> FavoritesCard(act)
                "toReturn" -> ReturnCallsCard(act)
                "media" -> MediaCard(act)
                "radio" -> RadioCard(act)
                "whatsapp" -> WhatsAppCard(act)
                "gmail" -> GmailCard(act)
                "messages" -> MessagesCard(act)
                "agenda" -> AgendaCard(act, agenda)
                "car" -> CarSummaryCard(act, openCar)
                "parking" -> ParkingCard(act)
                "leave" -> LeaveCard(act)
            }
        }
    }
    val visible = Look.sections.filter { it.visible && !(it.id == "radio" && act.radioMode == "combined") }

    if (landscape) {
        // Clock + music share a top strip; everything else becomes equal tiles that fill the rest of the screen
        val top = visible.filter { it.id == "clock" || it.id == "media" }
        val board = visible.filterNot { it.id == "clock" || it.id == "media" }
        val perRow = Look.perRow.coerceIn(1, 4)
        val rows = packRows(board, perRow)
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (needsSetup) SetupBanner(openSettings)
            WeatherBanner()
            if (top.isNotEmpty()) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                top.forEach { sec ->
                    Box(Modifier.weight(if (sec.id == "media") 1.4f else 1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) { block(sec) }
                }
            }
            if (rows.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                // rows share the height equally; if that makes tiles too short, keep a minimum and scroll
                val gap = 10.dp
                val fit = (maxHeight - gap * (rows.size - 1)) / rows.size
                val tileH = if (fit < 130.dp) 130.dp else fit
                val scroll = fit < 130.dp
                Column(Modifier.fillMaxSize().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    rows.forEach { row ->
                        Row(Modifier.fillMaxWidth().height(tileH), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            row.forEach { (sec, span) ->
                                // a tile: content scrolls inside it
                                Box(Modifier.weight(span.toFloat()).fillMaxHeight()
                                    .clip(RoundedCornerShape(24.dp)).background(CardBg)
                                    .verticalScroll(rememberScrollState())) { block(sec) }
                            }
                        }
                    }
                }
            }
            if (visible.isEmpty()) Text("כל החלקים מוסתרים — אפשר להחזיר אותם בהגדרות › עיצוב", color = TextDim)
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (needsSetup) SetupBanner(openSettings)
            WeatherBanner()
            visible.forEach { block(it) }
            if (visible.isEmpty()) Text("כל החלקים מוסתרים — אפשר להחזיר אותם בהגדרות › עיצוב", color = TextDim)
        }
    }
}

/** Packs blocks (in order) into rows of `perRow` cells; a "large" (landscape) block spans 2 cells. Rows that are not full stretch. */
fun packRows(list: List<Section>, perRow: Int): List<List<Pair<Section, Int>>> {
    val rows = mutableListOf<MutableList<Pair<Section, Int>>>()
    var used = perRow
    list.forEach { sec ->
        val span = if (sec.sizeL == 2) minOf(2, perRow) else 1
        if (used + span > perRow) { rows += mutableListOf<Pair<Section, Int>>(); used = 0 }
        rows.last() += sec to span; used += span
    }
    return rows
}

/** Scales a whole block (text, icons, spacing) — small / normal / large. */
@Composable
fun Scaled(size: Int, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val f = when (size) { 0 -> 0.82f; 2 -> 1.22f; else -> 1f }
    CompositionLocalProvider(LocalDensity provides Density(d.density * f, d.fontScale)) { content() }
}

@Composable
fun CarCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        if (title != null) Text(title, color = TextDim, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 8.dp))
        content()
    }
}

@Composable
fun SetupBanner(open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(0xFF3A2A0A)).clickable { open() }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Warning, null, tint = Orange)
        Spacer(Modifier.width(10.dp))
        Text("השלם הגדרה: בחר את הרכב ואשר גישה להתראות", color = TextMain, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Icon(Icons.Filled.KeyboardArrowLeft, null, tint = TextDim)
    }
}

@Composable
fun ClockHeader(act: MainActivity) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val he = Locale("he", "IL")
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val family = clockFontFamily()
        val tColor = if (Look.timeColor == 0) TextMain else Color(Look.timeColor)
        val dColor = if (Look.dateColor == 0) TextMain else Color(Look.dateColor)
        val dDim = if (Look.dateColor == 0) TextDim else Color(Look.dateColor).copy(alpha = .8f)
        Text(SimpleDateFormat("HH:mm", he).format(Date(now)), color = tColor, fontSize = (52 * Look.timeScale).sp,
            fontWeight = if (Look.timeBold) FontWeight.Bold else FontWeight.Light, fontFamily = family, maxLines = 1)
        Spacer(Modifier.width(14.dp))
        Column {
            val w = if (Look.dateBold) FontWeight.Bold else FontWeight.Normal
            Text(SimpleDateFormat("EEEE", he).format(Date(now)), color = dColor, fontSize = (18 * Look.dateScale).sp,
                fontWeight = w, fontFamily = family, maxLines = 1)
            Text(SimpleDateFormat("d בMMMM", he).format(Date(now)), color = dDim, fontSize = (15 * Look.dateScale).sp,
                fontWeight = w, fontFamily = family, maxLines = 1)
        }
        Spacer(Modifier.weight(1f))
        // the car that is connected right now (null = not connected), re-checked every 10 seconds
        var car by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(act.refreshTick) { while (true) { car = carConnected(act); delay(10_000) } }
        // Exit button
        Box(Modifier.size(48.dp).clip(CircleShape).clickable { act.exitApp() }, contentAlignment = Alignment.Center) {
            PowerButtonGlyph(48.dp)
        }
        Spacer(Modifier.width(8.dp))
        // Bluetooth button: the car connected right now, or "לא מחובר"; opens the phone's Bluetooth settings
        val on = car != null
        Row(Modifier.widthIn(max = 170.dp).clip(RoundedCornerShape(22.dp)).background(CardBg2)
            .clickable { act.openBluetoothSettings() }.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BluetoothGlyph(if (on) Accent else TextDim.copy(alpha = .6f), 20.dp)
            Spacer(Modifier.width(6.dp))
            Text(car ?: "לא מחובר", color = if (on) TextMain else TextDim, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The Bluetooth rune, drawn (not in the core icon set). */
@Composable
fun BluetoothGlyph(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        fun p(x: Float, y: Float) = Offset(w * x / 24f, h * y / 24f)
        val path = Path().apply {
            moveTo(p(6.5f, 7f).x, p(6.5f, 7f).y); lineTo(p(17f, 16.5f).x, p(17f, 16.5f).y)
            lineTo(p(12f, 21.5f).x, p(12f, 21.5f).y); lineTo(p(12f, 2.5f).x, p(12f, 2.5f).y)
            lineTo(p(17f, 7.5f).x, p(17f, 7.5f).y); lineTo(p(6.5f, 17f).x, p(6.5f, 17f).y)
        }
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.1f,
            cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    }
}

// ---------- media ----------

enum class MIcon { Prev, Play, Pause, Next }

@Composable
fun MediaGlyph(kind: MIcon, color: Color, size: Dp) {
    // Drawn in LTR coordinates; media arrows are never mirrored
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        fun tri(x0: Float, x1: Float) = Path().apply { moveTo(x0, h * .2f); lineTo(x1, h * .5f); lineTo(x0, h * .8f); close() }
        when (kind) {
            MIcon.Play -> drawPath(tri(w * .3f, w * .8f), color)
            MIcon.Pause -> {
                drawRect(color, Offset(w * .28f, h * .22f), Size(w * .15f, h * .56f))
                drawRect(color, Offset(w * .57f, h * .22f), Size(w * .15f, h * .56f))
            }
            MIcon.Next -> { drawPath(tri(w * .22f, w * .66f), color); drawRect(color, Offset(w * .68f, h * .2f), Size(w * .1f, h * .6f)) }
            MIcon.Prev -> {
                drawPath(Path().apply { moveTo(w * .78f, h * .2f); lineTo(w * .34f, h * .5f); lineTo(w * .78f, h * .8f); close() }, color)
                drawRect(color, Offset(w * .22f, h * .2f), Size(w * .1f, h * .6f))
            }
        }
    }
}

@Composable
fun RoundBtn(size: Dp, bg: Color, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).background(bg).clickable { onClick() }, contentAlignment = Alignment.Center) { content() }
}

/** Music block. In "combined" radio mode it switches between Spotify, Pocket Casts and the radio stations. */
@Composable
fun MediaCard(act: MainActivity) {
    if (act.radioMode != "combined") { MediaRow(act); return }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CardBg).padding(bottom = 10.dp)) {
        // small source pills
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (MUSIC_APPS.map { (k, v) -> k to v.first } + ("radio" to "📻 רדיו")).forEach { (k, label) ->
                val sel = act.musicSource == k
                Box(Modifier.height(30.dp).clip(RoundedCornerShape(15.dp))
                    .background(if (sel) Accent.copy(alpha = .25f) else CardBg2).clickable {
                    act.musicSource = k; act.prefs.musicSource = k
                    if (k == "radio") {
                        // back to the radio: resume the last station (other players stop on their own – audio focus)
                        if (!Radio.playing) Radio.play(act, if (Radio.currentIndex >= 0) Radio.currentIndex else Radio.lastIndex(act))
                    } else {
                        // switch to Spotify / Pocket Casts: stop the radio and continue playing there
                        act.prefs.musicCard = k; NotifListener.preferredPkg = musicPkg(k)
                        if (Radio.playing) Radio.pause(act)
                        NotifListener.startPackage(act, musicPkg(k))   // stays here, does not open the app
                    }
                }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = if (sel) TextMain else TextDim, fontSize = 13.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        MediaRow(act)
        // stations: small logos only (the one playing is ringed; its name is in the player row)
        if (act.musicSource == "radio") Box(Modifier.padding(horizontal = 12.dp)) { StationsRow(act, compact = true) }
    }
}

@Composable
fun MediaRow(act: MainActivity) {
    val media by NotifListener.media.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val enabled = remember(act.refreshTick) { NotifListener.isEnabled(ctx) }
    val m = media
    // Compact single row: art · title/artist · controls
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CardBg)
        .clickable { act.openApp(m?.pkg ?: musicPkg(act.prefs.musicCard)) }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val radioSt = if (m?.pkg == act.packageName) Radio.stations.getOrNull(Radio.currentIndex) else null
        if (radioSt != null) StationIcon(radioSt, 52.dp)
        else Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(CardBg2), contentAlignment = Alignment.Center) {
            val art = m?.art
            if (art != null) Image(art.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text("♪", color = Accent, fontSize = 26.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(if (m != null && m.title.isNotBlank()) m.title else if (enabled) "אין מוזיקה פעילה" else "נדרשת גישה להתראות",
                color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (radioSt != null) (if (Radio.buffering) "מתחבר…" else Radio.nowTitle ?: "רדיו")
                else m?.artist?.takeIf { it.isNotBlank() } ?: if (m == null) "הקש לפתיחת " + musicLabel(act.prefs.musicCard) else "",
                color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RoundBtn(42.dp, CardBg2, { NotifListener.prev() }) { MediaGlyph(MIcon.Prev, TextMain, 22.dp) }
                RoundBtn(52.dp, Accent, {
                    val combined = act.radioMode == "combined"
                    val wanted = if (act.musicSource == "radio") null else musicPkg(act.musicSource)
                    when {
                        m?.playing == true -> NotifListener.pause()
                        // combined block: ▶ starts the chosen source, even if another player is the one on screen
                        combined && act.musicSource == "radio" && m?.pkg != act.packageName ->
                            Radio.play(act, if (Radio.currentIndex >= 0) Radio.currentIndex else Radio.lastIndex(act))
                        combined && wanted != null && m?.pkg != wanted -> NotifListener.startPackage(act, wanted)
                        m == null -> { if (!enabled) act.openNotificationAccess() else NotifListener.startPackage(act, musicPkg(act.prefs.musicCard)) }
                        else -> NotifListener.play()
                    }
                }) { MediaGlyph(if (m?.playing == true) MIcon.Pause else MIcon.Play, Color(0xFF0B0F14), 28.dp) }
                RoundBtn(42.dp, CardBg2, { NotifListener.next() }) { MediaGlyph(MIcon.Next, TextMain, 22.dp) }
            }
        }
    }
}

// ---------- navigation ----------

@Composable
fun BigTile(label: String, sub: String, color: Color, modifier: Modifier, icon: ImageVector, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(CardBg2).clickable { onClick() }.padding(12.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(30.dp))
        Spacer(Modifier.height(6.dp))
        Text(label, color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun NavCard(act: MainActivity, openSettings: () -> Unit) {
    val p = act.prefs
    val home = remember(act.refreshTick) { p.homeAddress }
    val work = remember(act.refreshTick) { p.workAddress }
    var showPlaces by remember { mutableStateOf(false) }
    CarCard(title = "ניווט") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigTile("הביתה", home.ifBlank { "הגדר כתובת" }, Accent, Modifier.weight(1f), Icons.Filled.Home) {
                if (home.isBlank()) openSettings() else act.navigateTo(home, p.navApp)
            }
            BigTile("לעבודה", work.ifBlank { "הגדר כתובת" }, Orange, Modifier.weight(1f), Icons.Filled.Build) {
                if (work.isBlank()) openSettings() else act.navigateTo(work, p.navApp)
            }
            BigTile("מועדפים", "מקומות שמורים", Color(0xFFFBBF24), Modifier.weight(1f), Icons.Filled.Star) { showPlaces = true }
            BigTile(if (p.navApp == "waze") "Waze" else "מפות", "חיפוש יעד", Color(0xFF33CCFF), Modifier.weight(1f), Icons.Filled.LocationOn) {
                act.openNav(p.navApp)
            }
        }
    }
    if (showPlaces) FavoritePlacesDialog(act) { showPlaces = false }
}

/** Saved places (from "הרכב שלי" → מקומות קבועים): tap to navigate, long-press + drag to reorder. */
@Composable
fun FavoritePlacesDialog(act: MainActivity, close: () -> Unit) {
    val ctx = LocalContext.current
    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val stepPx = with(LocalDensity.current) { (58.dp + 6.dp).toPx() }
    val haptic = LocalHapticFeedback.current
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text("⭐ ניווט למקום שמור", color = TextMain) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState(), enabled = dragIndex < 0)) {
                if (CarStore.places.isEmpty()) Text("עוד אין מקומות שמורים. מוסיפים אותם ב\"הרכב שלי\" ← יומן נסיעות ← מקומות קבועים.",
                    color = TextDim, fontSize = 15.sp)
                else if (CarStore.places.size > 1) Text("לשינוי הסדר: לחיצה ארוכה וגרירה", color = TextDim, fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CarStore.places.forEachIndexed { i, pl ->
                      key(pl.name + pl.lat + pl.lon) {
                        val idx by rememberUpdatedState(i)
                        val dragging = i == dragIndex
                        Row(Modifier.fillMaxWidth().height(58.dp)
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
                                            val target = (dragIndex + steps).coerceIn(0, CarStore.places.lastIndex)
                                            if (target != dragIndex) {
                                                val l = CarStore.places.toMutableList(); l.add(target, l.removeAt(dragIndex))
                                                CarStore.places = l
                                                dragOffset -= (target - dragIndex) * stepPx
                                                dragIndex = target
                                            }
                                        }
                                    },
                                    onDragEnd = { dragIndex = -1; dragOffset = 0f; CarStore.savePlaces(ctx, CarStore.places) },
                                    onDragCancel = { dragIndex = -1; dragOffset = 0f; CarStore.savePlaces(ctx, CarStore.places) },
                                )
                            }
                            .clickable { if (dragIndex < 0) { close(); act.navigateToPoint(pl.lat, pl.lon, act.prefs.navApp) } }
                            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (pl.work) "💼" else "📍", fontSize = 20.sp)
                            Spacer(Modifier.width(10.dp))
                            Text(pl.name, color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Icon(Icons.Filled.KeyboardArrowLeft, null, tint = TextDim)
                        }
                      }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("סגור", fontSize = 16.sp) } },
    )
}

// ---------- favourites ----------

val avatarColors = listOf(Color(0xFF60A5FA), Color(0xFFF472B6), Color(0xFF34D399), Color(0xFFFBBF24), Color(0xFFA78BFA), Color(0xFFF87171))

@Composable
fun Avatar(name: String, size: Dp, photo: android.graphics.Bitmap? = null) {
    if (photo != null) {
        Image(photo.asImageBitmap(), name, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape))
        return
    }
    val c = avatarColors[(name.hashCode() and 0x7fffffff) % avatarColors.size]
    Box(Modifier.size(size).clip(CircleShape).background(c.copy(alpha = .25f)).border(2.dp, c, CircleShape),
        contentAlignment = Alignment.Center) {
        Text(name.trim().take(1), color = c, fontSize = (size.value * .42f).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun FavoritesCard(act: MainActivity) {
    CarCard(title = "מועדפים") {
        val noPhotos = remember(act.refreshTick) { act.favorites.isNotEmpty() && !act.hasPerm(android.Manifest.permission.READ_CONTACTS) }
        if (noPhotos) Text("📷 הקש כאן כדי להציג תמונות של אנשי הקשר", color = Accent, fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 8.dp).clickable { act.requestContactsPerm() })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            // long-press + drag to reorder
            var dragIndex by remember { mutableIntStateOf(-1) }
            var dragOffset by remember { mutableFloatStateOf(0f) }
            var lastDragEnd by remember { mutableLongStateOf(0L) }
            val stepPx = with(LocalDensity.current) { (72.dp + 14.dp).toPx() }
            val dir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
            val haptic = LocalHapticFeedback.current
            act.favorites.forEachIndexed { i, f ->
              key(f.number) {
                val idx by rememberUpdatedState(i)
                val dragging = i == dragIndex
                Column(Modifier.width(72.dp)
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer {
                        if (dragging) { translationX = dragOffset; scaleX = 1.12f; scaleY = 1.12f; alpha = .9f }
                    }
                    .pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                dragIndex = idx; dragOffset = 0f
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.x
                                val steps = (dragOffset * dir / stepPx).roundToInt()
                                if (steps != 0 && dragIndex >= 0) {
                                    val target = (dragIndex + steps).coerceIn(0, act.favorites.lastIndex)
                                    if (target != dragIndex) {
                                        act.moveFavorite(dragIndex, target)
                                        dragOffset -= (target - dragIndex) * stepPx * dir
                                        dragIndex = target
                                    }
                                }
                            },
                            onDragEnd = { dragIndex = -1; dragOffset = 0f; lastDragEnd = System.currentTimeMillis(); act.saveFavorites() },
                            onDragCancel = { dragIndex = -1; dragOffset = 0f; lastDragEnd = System.currentTimeMillis(); act.saveFavorites() },
                        )
                    }
                    .clickable { if (dragIndex < 0 && System.currentTimeMillis() - lastDragEnd > 400) act.call(f.number) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    val ph = remember(f.number, act.refreshTick) { contactPhoto(act, f.number) }
                    Avatar(f.name, 60.dp, ph)
                    Text(f.name, color = TextMain, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp))
                }
              }
            }
            Column(Modifier.width(72.dp).clickable { act.addFavorite() }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(60.dp).clip(CircleShape).background(CardBg2), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Add, null, tint = TextDim, modifier = Modifier.size(30.dp))
                }
                Text("הוסף", color = TextDim, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

// ---------- calls to return (from "אנשי הקשר שלי") ----------

@Composable
fun ReturnCallsCard(act: MainActivity) {
    var list by remember { mutableStateOf<List<ContactsLink.Pend>?>(emptyList()) }
    LaunchedEffect(act.refreshTick) {
        while (true) { list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ContactsLink.pending(act) }; delay(60_000) }
    }
    CarCard(title = "שיחות להחזיר") {
        val l = list
        when {
            l == null -> Text("צריך את \"אנשי הקשר שלי\" בגרסה העדכנית", color = TextDim, fontSize = 14.sp)
            l.isEmpty() -> Text("אין שיחות שמחכות 🎉", color = TextDim, fontSize = 15.sp)
            else -> l.take(4).forEach { p ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { act.call(p.number) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val ph = remember(p.number, act.refreshTick) { contactPhoto(act, p.number) }
                    Avatar(p.name.ifBlank { "#" }, 46.dp, ph)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name.ifBlank { p.number }, color = TextMain, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text((if (p.count > 1) "${p.count} שיחות · " else "") + timeAgo(p.at), color = Red, fontSize = 13.sp)
                    }
                    Box(Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF1FA463)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Call, "חייג", tint = Color.White)
                    }
                }
            }
        }
    }
}

// ---------- messages ----------

fun timeAgo(t: Long): String {
    val m = ((System.currentTimeMillis() - t) / 60000).toInt()
    return when {
        m < 1 -> "עכשיו"
        m < 60 -> "לפני $m ד׳"
        else -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
    }
}

@Composable
fun MessagesCard(act: MainActivity) {
    val all by NotifListener.messages.collectAsStateWithLifecycle()
    val list = all.filterNot { it.isWhatsApp || it.isMail }
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(Orange), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Email, null, tint = Color.White, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text("הודעות SMS", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (list.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(Orange).padding(horizontal = 8.dp, vertical = 1.dp)) {
                    Text("${list.size}", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.weight(1f))
            if (list.size > 1) TextButton(onClick = { list.forEach { Speaker.say(act, it.spoken()) } }) {
                Text("🔊 הקרא הכל", color = Orange, fontSize = 14.sp)
            }
            TextButton(onClick = {
                act.openApp("com.ilan.messages") || act.openApp("com.samsung.android.messaging") || act.openApp("com.google.android.apps.messaging")
            }) { Text("פתח", color = Orange, fontSize = 14.sp) }
        }
        Spacer(Modifier.height(6.dp))
        if (list.isEmpty()) {
            Text(if (NotifListener.isEnabled(ctx)) "אין הודעות חדשות" else "אשר גישה להתראות כדי לראות הודעות",
                color = TextDim, fontSize = 15.sp)
        }
        list.take(5).forEachIndexed { i, m ->
            if (i > 0) HorizontalDivider(color = CardBg2, modifier = Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                var expanded by remember(m.key) { mutableStateOf(false) }
                var cut by remember(m.key) { mutableStateOf(false) }
                Column(Modifier.weight(1f).clickable { if (!expanded && cut) expanded = true else act.openMessage(m) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val wa = m.pkg.startsWith("com.whatsapp")
                        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(if (wa) Green.copy(alpha = .2f) else Orange.copy(alpha = .2f))
                            .padding(horizontal = 6.dp, vertical = 1.dp)) {
                            Text(if (wa) "WhatsApp" else "SMS", color = if (wa) Green else Orange, fontSize = 11.sp)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(m.sender, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Text(timeAgo(m.time), color = TextDim, fontSize = 12.sp)
                    }
                    Text(m.text, color = if (expanded) TextMain else TextDim, fontSize = 15.sp,
                        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (it.hasVisualOverflow) cut = true })
                    if (!expanded && cut) Text("הקש להצגת ההודעה המלאה", color = Orange, fontSize = 12.sp)
                    if (expanded) Text("הקש שוב לפתיחה באפליקציית ההודעות", color = Orange, fontSize = 12.sp)
                }
                Spacer(Modifier.width(6.dp))
                RoundBtn(44.dp, CardBg2, { Speaker.say(act, m.spoken()) }) { Text("🔊", fontSize = 18.sp) }
                if (m.reply != null) {
                    Spacer(Modifier.width(6.dp))
                    RoundBtn(44.dp, CardBg2, { act.startReply(m) }) { Text("🎤", fontSize = 18.sp) }
                }
                Spacer(Modifier.width(6.dp))
                RoundBtn(36.dp, Color.Transparent, { NotifListener.dismiss(m.key) }) {
                    Icon(Icons.Filled.Close, null, tint = TextDim, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

val WaGreen = Color(0xFF25D366)

@Composable
fun WhatsAppCard(act: MainActivity) {
    val all by NotifListener.messages.collectAsStateWithLifecycle()
    val list = all.filter { it.isWhatsApp }
    val ctx = LocalContext.current
    val total = list.sumOf { maxOf(1, it.lines.size) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(WaGreen), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Call, null, tint = Color.White, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text("וואטסאפ", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (total > 0) {
                Spacer(Modifier.width(8.dp))
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(WaGreen).padding(horizontal = 8.dp, vertical = 1.dp)) {
                    Text("$total", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.weight(1f))
            if (list.size > 1) TextButton(onClick = { list.forEach { Speaker.say(act, it.spoken()) } }) {
                Text("🔊 הקרא הכל", color = WaGreen, fontSize = 14.sp)
            }
            TextButton(onClick = { act.openApp("com.whatsapp") || act.openApp("com.whatsapp.w4b") }) {
                Text("פתח", color = WaGreen, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        if (list.isEmpty()) {
            Text(if (NotifListener.isEnabled(ctx)) "אין הודעות וואטסאפ חדשות" else "אשר \"גישה להתראות\" בהגדרות כדי לראות הודעות וואטסאפ",
                color = TextDim, fontSize = 15.sp, modifier = Modifier.clickable(enabled = !NotifListener.isEnabled(ctx)) { act.openNotificationAccess() })
        }
        list.take(6).forEachIndexed { i, m ->
            if (i > 0) HorizontalDivider(color = CardBg2, modifier = Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.Top) {
                Avatar(m.chat, 46.dp)
                Spacer(Modifier.width(10.dp))
                // 1st tap on a cut message shows it in full, next tap opens WhatsApp
                var expanded by remember(m.key) { mutableStateOf(false) }
                var cut by remember(m.key) { mutableStateOf(false) }
                Column(Modifier.weight(1f).clickable {
                    if (!expanded && (cut || m.lines.size > 3)) expanded = true else act.openMessage(m)
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (m.isGroup) Text("👥 ", fontSize = 13.sp)
                        Text(m.chat, color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Text(timeAgo(m.time), color = WaGreen, fontSize = 12.sp)
                        if (m.lines.size > 1) {
                            Spacer(Modifier.width(6.dp))
                            Box(Modifier.clip(CircleShape).background(WaGreen).padding(horizontal = 6.dp)) {
                                Text("${m.lines.size}", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    val all = if (m.lines.isEmpty()) listOf(m.text) else m.lines
                    val shown = if (expanded) all else all.takeLast(3)
                    shown.forEach { line ->
                        Text(line, color = if (expanded) TextMain else TextDim, fontSize = 15.sp,
                            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                            onTextLayout = { if (it.hasVisualOverflow) cut = true })
                    }
                    if (!expanded && (cut || m.lines.size > 3)) Text("הקש להצגת ההודעה המלאה", color = WaGreen, fontSize = 12.sp)
                    if (expanded) Text("הקש שוב לפתיחה בוואטסאפ", color = WaGreen, fontSize = 12.sp)
                }
                Spacer(Modifier.width(6.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RoundBtn(44.dp, CardBg2, { Speaker.say(act, m.spoken()) }) { Text("🔊", fontSize = 18.sp) }
                        if (m.reply != null) RoundBtn(44.dp, WaGreen.copy(alpha = .25f), { act.startReply(m) }) { Text("🎤", fontSize = 18.sp) }
                    }
                    RoundBtn(30.dp, Color.Transparent, { NotifListener.dismiss(m.key) }) {
                        Icon(Icons.Filled.Close, null, tint = TextDim, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

val GmailRed = Color(0xFFEA4335)

@Composable
fun GmailCard(act: MainActivity) {
    val all by NotifListener.messages.collectAsStateWithLifecycle()
    val list = all.filter { it.isMail }
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(GmailRed), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Email, null, tint = Color.White, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text("מיילים חדשים", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (list.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(GmailRed).padding(horizontal = 8.dp, vertical = 1.dp)) {
                    Text("${list.size}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.weight(1f))
            if (list.size > 1) TextButton(onClick = { list.forEach { Speaker.say(act, it.spoken()) } }) {
                Text("🔊 הקרא הכל", color = GmailRed, fontSize = 14.sp)
            }
            TextButton(onClick = { act.openApp("com.google.android.gm") }) { Text("פתח", color = GmailRed, fontSize = 14.sp) }
        }
        Spacer(Modifier.height(6.dp))
        if (list.isEmpty()) Text(if (NotifListener.isEnabled(ctx)) "אין מיילים חדשים" else "אשר \"גישה להתראות\" בהגדרות כדי לראות מיילים",
            color = TextDim, fontSize = 15.sp)
        list.take(5).forEachIndexed { i, m ->
            if (i > 0) HorizontalDivider(color = CardBg2, modifier = Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.Top) {
                Avatar(m.chat, 42.dp)
                Spacer(Modifier.width(10.dp))
                var expanded by remember(m.key) { mutableStateOf(false) }
                var cut by remember(m.key) { mutableStateOf(false) }
                Column(Modifier.weight(1f).clickable { if (!expanded && cut) expanded = true else act.openMessage(m) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.chat, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Text(timeAgo(m.time), color = TextDim, fontSize = 12.sp)
                    }
                    val mx = if (expanded) Int.MAX_VALUE else 1
                    if (m.text.isNotBlank()) Text(m.text, color = TextMain, fontSize = 14.sp, maxLines = mx, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (it.hasVisualOverflow) cut = true })
                    m.lines.firstOrNull()?.let {
                        Text(it, color = if (expanded) TextMain else TextDim, fontSize = 13.sp, maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis, onTextLayout = { r -> if (r.hasVisualOverflow) cut = true })
                    }
                    if (!expanded && cut) Text("הקש להצגת המייל המלא", color = GmailRed, fontSize = 12.sp)
                    if (expanded) Text("הקש שוב לפתיחה בג'ימייל", color = GmailRed, fontSize = 12.sp)
                }
                Spacer(Modifier.width(6.dp))
                RoundBtn(42.dp, CardBg2, { Speaker.say(act, m.spoken()) }) { Text("🔊", fontSize = 17.sp) }
                RoundBtn(30.dp, Color.Transparent, { NotifListener.dismiss(m.key) }) {
                    Icon(Icons.Filled.Close, null, tint = TextDim, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
fun ReplyDialog(act: MainActivity) {
    val m = act.replyTarget ?: return
    val t = act.replyText ?: return
    AlertDialog(
        onDismissRequest = { act.cancelReply() },
        containerColor = CardBg,
        title = { Text("תשובה ל${m.chat}", color = TextMain) },
        text = { Text(t, color = TextMain, fontSize = 22.sp) },
        confirmButton = {
            Button(onClick = { act.confirmReply() }, colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                Text("שלח", color = Color.Black, fontSize = 18.sp)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { act.startReply(m) }) { Text("הקלט שוב", fontSize = 16.sp) }
                TextButton(onClick = { act.cancelReply() }) { Text("ביטול", fontSize = 16.sp, color = TextDim) }
            }
        },
    )
}

// ---------- agenda ----------

@Composable
fun AgendaCard(act: MainActivity, items: List<AgendaItem>) {
    val ctx = LocalContext.current
    val hasPerm = remember(act.refreshTick) { ctx.hasPerm(android.Manifest.permission.READ_CALENDAR) }
    var showAll by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("סדר יום", color = TextDim, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (hasPerm) TextButton(onClick = { showAll = true }) { Text("📅 כל סדר היום", color = Accent, fontSize = 14.sp) }
        }
        if (!hasPerm) Text("אשר גישה ליומן בהגדרות", color = TextDim, fontSize = 15.sp, modifier = Modifier.clickable { act.requestRuntimePerms() })
        else if (items.isEmpty()) Text("אין עוד אירועים היום 🎉", color = TextDim, fontSize = 15.sp)
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val now = System.currentTimeMillis()
        items.forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                val live = e.begin <= now
                Box(Modifier.width(4.dp).height(38.dp).clip(RoundedCornerShape(2.dp)).background(if (live) Green else Accent))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f).clickable { showAll = true }) {
                    Text(e.title, color = TextMain, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text((if (live) "עכשיו · עד " + fmt.format(Date(e.end)) else fmt.format(Date(e.begin)) + "–" + fmt.format(Date(e.end))) +
                        (if (e.location.isNotBlank()) " · ${e.location}" else ""),
                        color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (e.location.isNotBlank()) {
                    RoundBtn(42.dp, CardBg2, { act.navigateTo(e.location, act.prefs.navApp) }) {
                        Icon(Icons.Filled.LocationOn, null, tint = Color(0xFF33CCFF), modifier = Modifier.size(22.dp))
                    }
                }
            }
        }
    }
    if (showAll) AgendaDialog(act) { showAll = false }
}

// ---------- settings ----------

@SuppressLint("MissingPermission")
@Composable
fun SettingsScreen(act: MainActivity, openLayout: () -> Unit, openCar: () -> Unit = {}, back: () -> Unit) {
    val ctx = LocalContext.current
    val p = act.prefs
    val tick = act.refreshTick
    var cars by remember { mutableStateOf(p.cars) }
    var home by remember { mutableStateOf(p.homeAddress) }
    var work by remember { mutableStateOf(p.workAddress) }
    var nav by remember { mutableStateOf(p.navApp) }
    var autoLaunch by remember { mutableStateOf(p.autoLaunch) }
    var closeDisc by remember { mutableStateOf(p.closeOnDisconnect) }
    var readAloud by remember { mutableStateOf(p.readAloud) }
    var screenOn by remember { mutableStateOf(p.keepScreenOn) }

    val btOk = remember(tick) { Build.VERSION.SDK_INT < 31 || ctx.hasPerm(android.Manifest.permission.BLUETOOTH_CONNECT) }
    val bonded: List<Pair<String, String>> = remember(tick) {
        if (!btOk) emptyList<Pair<String, String>>() else runCatching {
            ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.map { (it.name ?: it.address) to it.address }
                ?.sortedBy { it.first }
        }.getOrNull() ?: emptyList()
    }

    // settings are grouped into topics: a list of topics, and each opens its own page
    var cat by rememberSaveable { mutableStateOf<String?>(act.settingsTopic) }
    LaunchedEffect(act.settingsTopic) { act.settingsTopic?.let { cat = it; act.settingsTopic = null } }
    androidx.activity.compose.BackHandler(enabled = cat != null) { cat = null }
    val permsOk = remember(tick) {
        NotifListener.isEnabled(ctx) && Settings.canDrawOverlays(ctx) && ctx.hasPerm(android.Manifest.permission.READ_CALENDAR) &&
            ctx.hasPerm(android.Manifest.permission.CALL_PHONE) && btOk && ctx.hasPerm(android.Manifest.permission.READ_CONTACTS)
    }
    data class Topic(val key: String, val icon: String, val title: String, val sub: String)
    val topics = listOf(
        Topic("perm", "🔐", "הרשאות", if (permsOk) "הכול מאושר" else "חסרות הרשאות – הקש לאישור"),
        Topic("car", "🔵", "רכב ובלוטות'", "אילו מכשירים מפעילים את מצב נהיגה, פתיחה וסגירה אוטומטית"),
        Topic("nav", "🧭", "ניווט וכתובות", "בית, עבודה, וויז / גוגל מפות, מסך מפוצל"),
        Topic("leave", "⏰", "מתי לצאת", "נסיעות קבועות, נסיעות מהיומן, הערכת גוגל ווויז"),
        Topic("music", "🎵", "מוזיקה ורדיו", "אפליקציית מוזיקה, תחנות רדיו"),
        Topic("gates", "🚧", "שערים", "פלגייט ליד שערים, רשימת השערים"),
        Topic("fav", "⭐", "אנשי קשר מועדפים", "מי מופיע במועדפים ובאיזה סדר"),
        Topic("general", "🔔", "הקראה, מזג אוויר ומסך", "הקראת הודעות, התרעת מזג אוויר, מסך דולק"),
    )
    @Composable fun TopicRow(icon: String, title: String, sub: String, warn: Boolean = false, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).clickable(onClick = onClick).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(icon, fontSize = 26.sp); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(sub, color = if (warn) Red else TextDim, fontSize = 13.sp)
            }
            Icon(Icons.Filled.KeyboardArrowLeft, null, tint = TextDim)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (cat != null) cat = null else back() }) { Icon(Icons.Filled.ArrowBack, null, tint = TextMain) }
            val t = topics.firstOrNull { it.key == cat }
            Text(if (t != null) "${t.icon} ${t.title}" else "הגדרות", color = TextMain, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        }

        if (cat == null) {
            topics.forEach { t -> TopicRow(t.icon, t.title, t.sub, warn = t.key == "perm" && !permsOk) { cat = t.key } }
        }
        if (cat == null)

        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).clickable { openLayout() }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("🎨", fontSize = 26.sp); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("עיצוב ופריסת המסך", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("צבעים, סדר החלקים, גודל ומיקום", color = TextDim, fontSize = 13.sp)
            }
            Icon(Icons.Filled.KeyboardArrowLeft, null, tint = TextDim)
        }

        if (cat == null || cat == "car") Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).clickable { openCar() }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("🚗", fontSize = 26.sp); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("יומן נסיעות וניהול הרכב", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("ק״מ לעבודה, טסט, ביטוח, טיפולים ותדלוק", color = TextDim, fontSize = 13.sp)
            }
            Icon(Icons.Filled.KeyboardArrowLeft, null, tint = TextDim)
        }

        if (cat == "perm") CarCard(title = "הרשאות") {
            PermRow("גישה להתראות (הודעות + מוזיקה)", remember(tick) { NotifListener.isEnabled(ctx) }) { act.openNotificationAccess() }
            PermRow("פתיחה אוטומטית (הצגה מעל אפליקציות)", remember(tick) { Settings.canDrawOverlays(ctx) }) { act.openOverlaySetting() }
            PermRow("יומן, שיחות, בלוטות', התראות", remember(tick) {
                ctx.hasPerm(android.Manifest.permission.READ_CALENDAR) && ctx.hasPerm(android.Manifest.permission.CALL_PHONE) && btOk
            }) { act.requestRuntimePerms() }
            PermRow("אנשי קשר (תמונות במועדפים)", remember(tick) { ctx.hasPerm(android.Manifest.permission.READ_CONTACTS) }) {
                act.requestContactsPerm()
            }
        }

        if (cat == "car") CarCard(title = "מכשירי בלוטות' שמפעילים את מצב נהיגה") {
            if (!btOk) Text("אשר הרשאת בלוטות' כדי לבחור רכב", color = TextDim, modifier = Modifier.clickable { act.requestRuntimePerms() })
            else if (bonded.isEmpty()) Text("אין מכשירי בלוטות' מצומדים", color = TextDim)
            if (btOk && bonded.isNotEmpty()) Text("אפשר לסמן כמה מכשירים – מצב נהיגה ייפתח בחיבור לכל אחד מהם",
                color = TextDim, fontSize = 13.sp)
            bonded.forEach { (name, addr) ->
                val toggle = {
                    cars = if (addr in cars) cars - addr else cars + (addr to name)
                    p.cars = cars
                    if (addr in cars) p.carName = name
                }
                Row(Modifier.fillMaxWidth().clickable { toggle() }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = addr in cars, onCheckedChange = { toggle() })
                    Text(name, color = TextMain, fontSize = 17.sp)
                }
            }
            ToggleRow("פתח אוטומטית כשמתחברים לרכב", autoLaunch) { autoLaunch = it; p.autoLaunch = it }
            ToggleRow("סגור כשמתנתקים מהרכב", closeDisc) { closeDisc = it; p.closeOnDisconnect = it }
        }

        if (cat == "nav") CarCard(title = "ניווט") {
            OutlinedTextField(home, { home = it; p.homeAddress = it }, label = { Text("כתובת הבית") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(work, { work = it; p.workAddress = it }, label = { Text("כתובת העבודה") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("אפליקציית ניווט:", color = TextMain, modifier = Modifier.padding(end = 8.dp))
                FilterChip(nav == "waze", { nav = "waze"; p.navApp = "waze" }, label = { Text("Waze") })
                Spacer(Modifier.width(8.dp))
                FilterChip(nav == "maps", { nav = "maps"; p.navApp = "maps" }, label = { Text("Google Maps") })
            }
            var split by remember { mutableStateOf(p.splitNav) }
            ToggleRow("פתח את הניווט במסך מפוצל (מפה + מצב נהיגה)", split) { split = it; p.splitNav = it }
        }

        if (cat == "fav") CarCard(title = "מועדפים") {
            var fromC by remember { mutableStateOf(p.favFromContacts) }
            ToggleRow("מועדפים מ\"אנשי הקשר שלי\" (אנשי קשר עם כוכב, באותו סדר)", fromC) { fromC = it; p.favFromContacts = it; act.reloadFavorites() }
            if (act.favFromContacts) Text("הוספה והסרה: בכוכב באנשי הקשר שלי", color = TextDim, fontSize = 13.sp)
            if (act.favorites.isEmpty()) Text("עוד לא נוספו אנשי קשר", color = TextDim)
            else Text("לשינוי הסדר: לחיצה ארוכה על איש קשר במסך הראשי וגרירה", color = TextDim, fontSize = 13.sp)
            act.favorites.forEach { f ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(f.name, 38.dp, remember(f.number, act.refreshTick) { contactPhoto(act, f.number) }); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, color = TextMain, fontSize = 16.sp)
                        Text(f.number, color = TextDim, fontSize = 13.sp)
                    }
                    IconButton(onClick = { act.removeFavorite(f) }) { Icon(Icons.Filled.Delete, null, tint = Red) }
                }
            }
            TextButton(onClick = { act.addFavorite() }) { Text("+ הוסף איש קשר", fontSize = 16.sp) }
        }

        if (cat == "music") MusicSettingsCard(act)

        if (cat == "gates") GatesCard(act)

        if (cat == "leave") CarCard(title = "נסיעות מתוכננות") {
            val now = System.currentTimeMillis()
            val all = Leave.plans.filter { it.arriveAt > now - 15 * 60_000L }.sortedBy { it.departAt }
            if (all.isEmpty()) Text("אין נסיעות מתוכננות", color = TextDim, fontSize = 14.sp)
            all.forEach { LeaveRow(act, it, now) }
            TextButton(onClick = { act.leaveDraft = LeaveDraft() }) { Text("＋ תכנון יציאה", color = Accent, fontSize = 15.sp) }
        }
        if (cat == "leave") CarCard(title = "מתי לצאת") {
            var g by remember { mutableStateOf(p.leaveGoogle) }
            var w by remember { mutableStateOf(p.leaveWaze) }
            var key by remember { mutableStateOf(p.googleKey) }
            ToggleRow("הערכה מגוגל לפי התנועה הצפויה", g) { g = it; p.leaveGoogle = it }
            if (g) {
                OutlinedTextField(key, { key = it; p.googleKey = it }, label = { Text("מפתח Google (Routes API)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Text(if (key.isBlank()) "בלי מפתח – ההערכה הפנימית (מסלול + תוספת לשעות עומס)" else "✓ מפתח שמור",
                    color = if (key.isBlank()) Orange else Green, fontSize = 13.sp)
                Text("איך משיגים מפתח ↗", color = Accent, fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp).clickable {
                    runCatching { act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://console.cloud.google.com/apis/library/routes.googleapis.com"))) }
                })
            }
            ToggleRow("כפתור \"תכנן בוויז\" (ההערכה של וויז, בתוך וויז)", w) { w = it; p.leaveWaze = it }
            if (!g) Text("ללא גוגל: זמן היציאה והתזכורת לפי ההערכה הפנימית", color = TextDim, fontSize = 13.sp)

            // fixed (default) trips by weekday
            Spacer(Modifier.height(8.dp))
            Text("נסיעות קבועות", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("נסיעה שחוזרת כל שבוע נוצרת לבד בכל יום שבחרת. כשהלו״ז משתנה: משנים או מוחקים רק את הנסיעה של אותו יום, מכרטיס \"מתי לצאת\" או מהווידג'ט.",
                color = TextDim, fontSize = 13.sp)
            val dn = listOf("א׳", "ב׳", "ג׳", "ד׳", "ה׳", "ו׳", "ש׳")
            Leave.templates.forEach { t ->
                Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(CardBg2).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text("🔁 ${t.destName}", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(t.days.sorted().joinToString(" ") { dn[it - 1] } +
                            (when (t.every) { 1 -> ""; 2 -> " · כל שבועיים"; else -> " · כל ${t.every} שבועות" }) +
                            (if (t.anchor > 0 && t.every > 1) " מ-" + java.text.SimpleDateFormat("d.M", java.util.Locale.getDefault()).format(java.util.Date(t.anchor)) else "") +
                            (if (t.until > 0) " עד " + java.text.SimpleDateFormat("d.M", java.util.Locale.getDefault()).format(java.util.Date(t.until)) else "") + " · הגעה ${"%02d:%02d".format(t.hour, t.minute)} · מ${t.fromName}",
                            color = TextDim, fontSize = 13.sp, maxLines = 1)
                    }
                    IconButton(onClick = { act.leaveDraft = LeaveDraft(template = true, tplEdit = t) }) { Icon(Icons.Filled.Edit, "עריכה", tint = Accent) }
                    IconButton(onClick = { Leave.removeTemplate(act, t.id) }) { Icon(Icons.Filled.Delete, "מחק", tint = Red) }
                }
            }
            TextButton(onClick = { act.leaveDraft = LeaveDraft(template = true) }) { Text("＋ נסיעה קבועה", color = Accent, fontSize = 15.sp) }

            // trips from the calendar
            Spacer(Modifier.height(8.dp))
            var cal by remember { mutableStateOf(p.leaveCal) }
            var calIds by remember { mutableStateOf(p.leaveCalIds) }
            ToggleRow("📅 נסיעות מהיומן (אירועים עם כתובת)", cal) { cal = it; p.leaveCal = it; Leave.fillWeek(act) }
            Text("אירוע שיש בו כתובת בשדה \"מיקום\" הופך לנסיעה: הגעה בתחילת האירוע, יציאה מהבית או מהאירוע הקודם באותו יום. אירוע שזז או בוטל – הנסיעה מתעדכנת. ביום שיש ביומן אירוע לאותו מקום, הנסיעה הקבועה לא נוצרת.",
                color = TextDim, fontSize = 13.sp)
            if (cal) {
                val calOk = remember(act.refreshTick) { act.hasPerm(android.Manifest.permission.READ_CALENDAR) }
                if (!calOk) PermRow("גישה ליומן", false) { act.requestRuntimePerms() }
                if (p.homeAddress.isBlank()) Text("כדאי להגדיר כתובת בית (בהגדרות הרכב) – ממנה מחושבת היציאה", color = Orange, fontSize = 13.sp)
                val cals = remember(calOk) {
                    if (!calOk) emptyList() else runCatching {
                        val l = mutableListOf<Pair<String, String>>()
                        act.contentResolver.query(android.provider.CalendarContract.Calendars.CONTENT_URI,
                            arrayOf(android.provider.CalendarContract.Calendars._ID, android.provider.CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                                android.provider.CalendarContract.Calendars.VISIBLE), null, null, null)?.use { c ->
                            while (c.moveToNext()) if (c.getInt(2) == 1) l += c.getLong(0).toString() to (c.getString(1) ?: "")
                        }
                        l
                    }.getOrDefault(emptyList())
                }
                if (cals.size > 1) {
                    Text("מאילו יומנים (בלי בחירה = כולם):", color = TextDim, fontSize = 13.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        cals.forEach { (id, name) ->
                            FilterChip(id in calIds, {
                                calIds = if (id in calIds) calIds - id else calIds + id; p.leaveCalIds = calIds; Leave.fillWeek(act)
                            }, label = { Text(name, maxLines = 1) })
                        }
                    }
                }
            }
        }

        if (cat == "general") CarCard(title = "כללי") {
            ToggleRow("הקרא הודעות חדשות בקול (לא בזמן שיחה או מוזיקה)", readAloud) { readAloud = it; p.readAloud = it }
            var wx by remember { mutableStateOf(Weather.enabled(act)) }
            ToggleRow("התרעת מזג אוויר בתחילת נסיעה (גשם כבד / שרב)", wx) { wx = it; Weather.setEnabled(act, it) }
            ToggleRow("השאר את המסך דולק", screenOn) { screenOn = it; p.keepScreenOn = it; act.applyScreenOn() }
        }
        Text("מצב נהיגה · גרסה 1.47.1", color = TextDim, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
fun PermRow(label: String, ok: Boolean, fix: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = !ok) { fix() }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✓" else "✗", color = if (ok) Green else Red, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        Text(label, color = TextMain, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (!ok) Text("אשר", color = Accent, fontSize = 15.sp)
    }
}

@Composable
fun ToggleRow(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextMain, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(value, set)
    }
}

// ---------- gates near me (PalGate without auto-open) ----------

@Composable
fun GatesCard(act: MainActivity) {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(GateStore.enabled(ctx)) }
    var adding by remember { mutableStateOf<String?>(null) }   // "here" | "address" | "edit" | null
    var editIndex by remember { mutableIntStateOf(-1) }
    var locMode by remember { mutableStateOf("keep") }          // edit: "keep" | "here" | "address"
    var radius by remember { mutableIntStateOf(150) }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val locOk = remember(act.refreshTick) { ctx.hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION) }

    CarCard(title = "שערים – פלגייט נפתחת כשמתקרבים") {
        Text("כשמגיעים לטווח של שער, פלגייט עולה על המסך ומושמעת הודעה. נשאר רק ללחוץ על השער.",
            color = TextDim, fontSize = 13.sp)
        ToggleRow("פתיחה אוטומטית של פלגייט ליד שערים", enabled) { enabled = it; GateStore.setEnabled(ctx, it); GateWatchService.start(ctx) }
        Text(if (enabled) "אפשר לכבות שער מסוים במתג שלו ברשימה" else "כבוי – פלגייט לא תיפתח לבד. כפתור \"שערים\" למטה ממשיך לעבוד.",
            color = TextDim, fontSize = 12.sp)
        if (!locOk) PermRow("גישה למיקום", false) { act.requestRuntimePerms() }
        if (act.gates.size > 1) Text("לשינוי הסדר: לחיצה ארוכה על שער וגרירה", color = TextDim, fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 4.dp))
        // long-press + drag to reorder
        var dragIndex by remember { mutableIntStateOf(-1) }
        var dragOffset by remember { mutableFloatStateOf(0f) }
        val stepPx = with(LocalDensity.current) { (56.dp + 6.dp).toPx() }
        val haptic = LocalHapticFeedback.current
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            act.gates.forEachIndexed { i, g ->
              key(g.name + g.lat + g.lon) {
                val idx by rememberUpdatedState(i)
                val dragging = i == dragIndex
                Row(Modifier.fillMaxWidth().height(56.dp)
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer { if (dragging) { translationY = dragOffset; scaleX = 1.03f; scaleY = 1.03f } }
                    .clip(RoundedCornerShape(16.dp)).background(if (dragging) Accent.copy(alpha = .18f) else CardBg2)
                    .pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragIndex = idx; dragOffset = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                                val steps = (dragOffset / stepPx).roundToInt()
                                if (steps != 0 && dragIndex >= 0) {
                                    val target = (dragIndex + steps).coerceIn(0, act.gates.lastIndex)
                                    if (target != dragIndex) {
                                        val l = act.gates.toMutableList(); l.add(target, l.removeAt(dragIndex))
                                        act.gates = l
                                        dragOffset -= (target - dragIndex) * stepPx
                                        dragIndex = target
                                    }
                                }
                            },
                            onDragEnd = { dragIndex = -1; dragOffset = 0f; act.saveGates(act.gates) },
                            onDragCancel = { dragIndex = -1; dragOffset = 0f; act.saveGates(act.gates) },
                        )
                    }
                    .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🔒", fontSize = 20.sp); Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g.name, color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (g.auto && enabled) "טווח ${g.radius} מ׳ · אוטומטי" else "טווח ${g.radius} מ׳ · ידני בלבד", color = TextDim, fontSize = 12.sp)
                    }
                    // per gate: bring PalGate up automatically near it, or not
                    Switch(g.auto, { on -> act.saveGates(act.gates.mapIndexed { j, x -> if (j == i) x.copy(auto = on) else x }) },
                        enabled = enabled, modifier = Modifier.scale(0.8f))
                    IconButton(onClick = {
                        editIndex = i; name = g.name; address = ""; locMode = "keep"; radius = g.radius; error = null; adding = "edit"
                    }) { Icon(Icons.Filled.Edit, "עריכה", tint = Accent) }
                    IconButton(onClick = { act.saveGates(act.gates.filterIndexed { j, _ -> j != i }) }) {
                        Icon(Icons.Filled.Delete, null, tint = Red)
                    }
                }
              }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { adding = "here"; name = ""; radius = 150; error = null }, enabled = locOk) { Text("📍 הוסף כאן") }
            OutlinedButton(onClick = { adding = "address"; name = ""; address = ""; radius = 150; error = null }) { Text("🏠 הוסף לפי כתובת") }
        }
    }

    val mode = adding ?: return
    val editing = mode == "edit"
    val old = act.gates.getOrNull(editIndex)
    if (editing && old == null) { adding = null; return }
    // which location source applies right now
    val src = if (editing) locMode else mode
    AlertDialog(
        onDismissRequest = { if (!busy) adding = null },
        containerColor = CardBg,
        title = { Text(when (mode) { "here" -> "שער במיקום הנוכחי"; "address" -> "שער לפי כתובת"; else -> "עריכת שער" }, color = TextMain) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mode == "here") Text("עמוד ליד השער ותן לו שם.", color = TextDim, fontSize = 14.sp)
                OutlinedTextField(name, { name = it }, label = { Text("שם השער") }, singleLine = true)
                if (editing) {
                    Text("מיקום השער", color = TextMain, fontSize = 15.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(locMode == "keep", { locMode = "keep" }, label = { Text("ללא שינוי") })
                        FilterChip(locMode == "here", { locMode = "here" }, label = { Text("📍 המיקום הנוכחי") },
                            enabled = ctx.hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION))
                        FilterChip(locMode == "address", { locMode = "address" }, label = { Text("🏠 כתובת") })
                    }
                    if (locMode == "here") Text("עמוד ליד השער לפני השמירה.", color = TextDim, fontSize = 13.sp)
                    TextButton(onClick = { runCatching {
                        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("geo:${old!!.lat},${old.lon}?q=${old.lat},${old.lon}(${android.net.Uri.encode(old.name)})"))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    } }) { Text("🗺 הצג את המיקום השמור במפה") }
                }
                Text("טווח התראה", color = TextMain, fontSize = 15.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(10, 25, 50, 100, 150, 250, 400).forEach { r -> FilterChip(radius == r, { radius = r }, label = { Text("$r מ׳") }) }
                }
                if (src == "address") OutlinedTextField(address, { address = it }, label = { Text("כתובת (רחוב, מספר, עיר)") }, singleLine = true)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Red, fontSize = 14.sp) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && name.isNotBlank() && (src != "address" || address.isNotBlank()), onClick = {
                error = null
                val n = name.trim()
                // put the result in place (edit) or append (add); radius is kept when editing
                val put: (Double, Double) -> Unit = { lat, lon ->
                    if (editing) act.saveGates(act.gates.mapIndexed { j, x -> if (j == editIndex) x.copy(name = n, lat = lat, lon = lon, radius = radius) else x })
                    else act.saveGates(act.gates + Gate(n, lat, lon, radius))
                    adding = null
                }
                when (src) {
                    "keep" -> put(old!!.lat, old.lon)
                    "here" -> { busy = true; currentLocation(ctx) { loc ->
                        busy = false
                        if (loc == null) error = "לא התקבל מיקום – בדוק שה-GPS דולק" else put(loc.latitude, loc.longitude)
                    } }
                    else -> { busy = true; geocode(ctx, address.trim()) { lat, lon ->
                        busy = false
                        if (lat == null || lon == null) error = "הכתובת לא נמצאה" else put(lat, lon)
                    } }
                }
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = { adding = null }, enabled = !busy) { Text("ביטול") } },
    )
}

@Composable
fun MusicSettingsCard(act: MainActivity) {
    var card by remember { mutableStateOf(act.prefs.musicCard) }
    var button by remember { mutableStateOf(act.prefs.musicButton) }
    CarCard(title = "אפליקציית מוזיקה") {
        listOf("נגן המוזיקה במסך" to true).forEach { (label, isCard) ->
            Text(label, color = TextMain, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                MUSIC_APPS.forEach { (key, v) ->
                    val sel = if (isCard) card == key else button == key
                    FilterChip(sel, {
                        if (isCard) { card = key; act.prefs.musicCard = key; NotifListener.preferredPkg = musicPkg(key) }
                        else { button = key; act.prefs.musicButton = key }
                    }, label = { Text(v.first) })
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
        Text("כשמשהו כבר מתנגן, הנגן מציג אותו בכל מקרה.", color = TextDim, fontSize = 12.sp)
        Text("תחנות הרדיו", color = TextMain, fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(act.radioMode == "separate", { act.radioMode = "separate"; act.prefs.radioMode = "separate" },
                label = { Text("חלון נפרד") })
            FilterChip(act.radioMode == "combined", { act.radioMode = "combined"; act.prefs.radioMode = "combined" },
                label = { Text("בתוך חלון המוזיקה") })
        }
        Text(if (act.radioMode == "combined") "בחלון המוזיקה בוחרים בכל פעם: Spotify, Pocket Casts או רדיו."
            else "הרדיו מופיע כחלון משלו, בנוסף לחלון המוזיקה.", color = TextDim, fontSize = 12.sp)
    }
}

/** Classic glossy red power button with the white power symbol. */
@Composable
fun PowerButtonGlyph(size: Dp) {
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val c = center
        // body: red with a darker rim
        drawCircle(Color(0xFF9B0000), r, c)
        drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(
            listOf(Color(0xFFFF3B3B), Color(0xFFE00000), Color(0xFFB30000)),
            center = Offset(c.x, c.y - r * .25f), radius = r * 1.1f), r * .92f, c)
        // gloss on the upper half
        drawOval(androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color.White.copy(alpha = .45f), Color.White.copy(alpha = 0f)),
            startY = c.y - r * .85f, endY = c.y),
            topLeft = Offset(c.x - r * .62f, c.y - r * .85f), size = Size(r * 1.24f, r * .8f))
        // power symbol
        val stroke = r * .2f
        val ar = r * .5f
        drawArc(Color.White, startAngle = -60f, sweepAngle = 300f, useCenter = false,
            topLeft = Offset(c.x - ar, c.y - ar + r * .05f), size = Size(ar * 2, ar * 2),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        drawLine(Color.White, Offset(c.x, c.y - r * .62f), Offset(c.x, c.y - r * .05f),
            strokeWidth = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

fun clockFontFamily(key: String = Look.clockFont): androidx.compose.ui.text.font.FontFamily = when (key) {
    "sans" -> androidx.compose.ui.text.font.FontFamily.SansSerif
    "serif" -> androidx.compose.ui.text.font.FontFamily.Serif
    "mono" -> androidx.compose.ui.text.font.FontFamily.Monospace
    "cursive" -> androidx.compose.ui.text.font.FontFamily.Cursive
    else -> androidx.compose.ui.text.font.FontFamily.Default
}

@Composable
fun AgendaDialog(act: MainActivity, close: () -> Unit) {
    var day by remember { mutableIntStateOf(0) }
    val items = remember(day) { loadDay(act, day) }
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    val now = System.currentTimeMillis()
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("סדר יום", color = TextMain, modifier = Modifier.weight(1f))
                FilterChip(day == 0, { day = 0 }, label = { Text("היום") })
                Spacer(Modifier.width(6.dp))
                FilterChip(day == 1, { day = 1 }, label = { Text("מחר") })
            }
        },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (items.isEmpty()) Text("אין אירועים ביום הזה", color = TextDim, fontSize = 16.sp)
                items.forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider(color = CardBg2, modifier = Modifier.padding(vertical = 8.dp))
                    val past = !e.allDay && e.end <= now
                    val live = !e.allDay && e.begin <= now && e.end > now
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(4.dp).height(44.dp).clip(RoundedCornerShape(2.dp))
                            .background(when { live -> Green; past -> CardBg2; else -> Accent }))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (e.allDay) "כל היום" else fmt.format(Date(e.begin)) + "–" + fmt.format(Date(e.end)) + if (live) " · עכשיו" else "",
                                color = if (live) Green else TextDim, fontSize = 13.sp)
                            Text(e.title, color = if (past) TextDim else TextMain, fontSize = 17.sp)
                            if (e.location.isNotBlank()) Text(e.location, color = TextDim, fontSize = 14.sp)
                        }
                        if (e.location.isNotBlank() && !past && !e.allDay && e.begin > System.currentTimeMillis()) {
                            RoundBtn(42.dp, CardBg2, { close(); act.leaveDraft = LeaveDraft(e.location, e.begin) }) { Text("⏰", fontSize = 18.sp) }
                            Spacer(Modifier.width(6.dp))
                        }
                        if (e.location.isNotBlank() && !past) RoundBtn(42.dp, CardBg2, { close(); act.navigateTo(e.location, act.prefs.navApp) }) {
                            Icon(Icons.Filled.LocationOn, null, tint = Color(0xFF33CCFF), modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("סגור", fontSize = 16.sp) } },
        dismissButton = {
            TextButton(onClick = { close(); if (!act.openApp("com.ilan.reminders")) act.openApp("com.samsung.android.calendar") }) {
                Text("פתח ביומן", fontSize = 16.sp, color = TextDim)
            }
        },
    )
}

// ---------- weather alert + parking ----------

@Composable
fun WeatherBanner() {
    val a = Weather.alert ?: return
    val heat = a.contains("שרב") && !a.contains("גשם") && !a.contains("סופת")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
        .background(if (heat) Color(0xFF4A2508) else Color(0xFF0C2A4A)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(if (heat) "🌡️" else "⛈️", fontSize = 26.sp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("מזג אוויר בדרך", color = Color(0xFFF1F5F9), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(a, color = Color(0xFFE2E8F0), fontSize = 14.sp)
        }
        RoundBtn(36.dp, Color.Transparent, { Weather.alert = null }) {
            Icon(Icons.Filled.Close, "סגור", tint = Color(0xFFCBD5E1), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
fun ParkingCard(act: MainActivity) {
    val s = Parking.spot
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(Color(0xFF2563EB)), contentAlignment = Alignment.Center) {
                Text("P", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(8.dp))
            Text("איפה חניתי", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (s != null) RoundBtn(32.dp, Color.Transparent, { Parking.clear(ctx) }) {
                Icon(Icons.Filled.Close, "מחק", tint = TextDim, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        if (s == null) {
            Text("המיקום יישמר אוטומטית כשתתנתק מהרכב", color = TextDim, fontSize = 14.sp)
        } else {
            Text(s.address.ifBlank { "המיקום נשמר" }, color = TextMain, fontSize = 16.sp)
            Text("חנית " + (if (System.currentTimeMillis() - s.time < 3600_000L) timeAgo(s.time)
                else "ב-" + SimpleDateFormat(if (startOfDay(s.time) == startOfDay(System.currentTimeMillis())) "HH:mm" else "d/M HH:mm",
                    Locale.getDefault()).format(Date(s.time))), color = TextDim, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { Parking.walkTo(ctx) }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
                    Text("🚶 נווט ברגל", color = Color(0xFF0B0F14), fontSize = 15.sp)
                }
                OutlinedButton(onClick = { Parking.showOnMap(ctx) }) { Text("🗺 במפה", fontSize = 15.sp) }
            }
        }
        TextButton(onClick = {
            currentLocation(ctx) { loc -> if (loc != null) Parking.save(ctx, loc.latitude, loc.longitude) }
        }) { Text("📍 שמור את המיקום הנוכחי כחניה", fontSize = 13.sp, color = Accent) }
    }
}
