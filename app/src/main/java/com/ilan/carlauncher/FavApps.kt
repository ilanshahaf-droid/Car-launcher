package com.ilan.carlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.drawable.toBitmap
import org.json.JSONArray
import kotlin.math.roundToInt

// ---------- favourite apps (bottom-bar "אפליקציות" button) ----------

/** 3×3 "apps" grid icon (not in the core icon set). */
val AppsIcon: ImageVector by lazy {
    ImageVector.Builder("Apps", 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes("M4,8h4V4H4v4zM10,20h4v-4h-4v4zM4,20h4v-4H4v4zM4,14h4v-4H4v4zM10,14h4v-4h-4v4zM16,4v4h4V4h-4zM10,8h4V4h-4v4zM16,14h4v-4h-4v4zM16,20h4v-4h-4v4z"),
        fill = SolidColor(Color.Black),
    ).build()
}

data class AppEntry(val pkg: String, val label: String)

object FavApps {
    var list by mutableStateOf<List<String>>(emptyList())
    private val icons = mutableMapOf<String, Bitmap?>()

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("favapps", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        val raw = sp(ctx).getString("list", null)
        list = if (raw == null) {
            // first run: a few likely ones that are installed
            listOf("com.spotify.music", "au.com.shiftyjelly.pocketcasts", "com.whatsapp", "com.waze",
                "com.google.android.apps.maps", "com.bluegate.app").filter { ctx.installed(it) }
        } else runCatching { JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
    }

    fun save(ctx: Context, l: List<String>) {
        list = l
        sp(ctx).edit().putString("list", JSONArray(l).toString()).apply()
    }

    var split: Boolean = true
        private set
    fun loadSplit(ctx: Context) { split = sp(ctx).getBoolean("split", true) }
    fun setSplit(ctx: Context, v: Boolean) { split = v; sp(ctx).edit().putBoolean("split", v).apply() }

    fun label(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun icon(ctx: Context, pkg: String): Bitmap? = icons.getOrPut(pkg) {
        runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(144, 144) }.getOrNull()
    }

    /** All apps with a launcher icon (except this one), sorted by name. */
    fun installedApps(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.distinct()
            .filter { it != ctx.packageName }
            .map { AppEntry(it, label(ctx, it)) }
            .sortedBy { it.label.lowercase() }
    }

    /** Opens the app next to driving mode (split screen) when enabled, otherwise full screen. */
    fun launch(ctx: Context, pkg: String) {
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
        var f = Intent.FLAG_ACTIVITY_NEW_TASK
        if (split) f = f or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
        runCatching { ctx.startActivity(i.addFlags(f)) }.onFailure { ctx.openApp(pkg) }
    }
}

@Composable
private fun AppIcon(act: MainActivity, pkg: String, size: androidx.compose.ui.unit.Dp) {
    val bmp = remember(pkg) { FavApps.icon(act, pkg) }
    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(size))
    else Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(CardBg2))
}

/** The panel opened from the bottom bar: tap an app to open it; ✎ to add / remove / reorder. */
@Composable
fun FavAppsDialog(act: MainActivity, close: () -> Unit) {
    var edit by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (edit) "עריכת אפליקציות" else "אפליקציות", color = TextMain, modifier = Modifier.weight(1f))
                if (!edit) IconButton(onClick = { edit = true }) { Icon(Icons.Filled.Edit, "עריכה", tint = Accent) }
            }
        },
        text = {
            if (!edit) {
                if (FavApps.list.isEmpty()) Text("עוד לא נבחרו אפליקציות. הקש על ✎ כדי להוסיף.", color = TextDim, fontSize = 15.sp)
                // grid, 4 per row
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    FavApps.list.chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth()) {
                            row.forEach { pkg ->
                                Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                    .clickable { close(); FavApps.launch(act, pkg) }.padding(vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    AppIcon(act, pkg, 52.dp)
                                    Text(remember(pkg) { FavApps.label(act, pkg) }, color = TextMain, fontSize = 12.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else EditList(act) { picking = true }
        },
        confirmButton = {
            if (edit) TextButton(onClick = { edit = false }) { Text("סיום", fontSize = 16.sp) }
            else TextButton(onClick = close) { Text("סגור", fontSize = 16.sp) }
        },
    )
    if (picking) AppPicker(act) { picking = false }
}

@Composable
private fun EditList(act: MainActivity, add: () -> Unit) {
    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val stepPx = with(LocalDensity.current) { (56.dp + 6.dp).toPx() }
    val haptic = LocalHapticFeedback.current
    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState(), enabled = dragIndex < 0)) {
        if (FavApps.list.size > 1) Text("לשינוי הסדר: לחיצה ארוכה וגרירה", color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FavApps.list.forEachIndexed { i, pkg ->
              key(pkg) {
                val idx by rememberUpdatedState(i)
                val dragging = i == dragIndex
                Row(Modifier.fillMaxWidth().height(56.dp)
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
                                    val target = (dragIndex + steps).coerceIn(0, FavApps.list.lastIndex)
                                    if (target != dragIndex) {
                                        val l = FavApps.list.toMutableList(); l.add(target, l.removeAt(dragIndex))
                                        FavApps.list = l
                                        dragOffset -= (target - dragIndex) * stepPx
                                        dragIndex = target
                                    }
                                }
                            },
                            onDragEnd = { dragIndex = -1; dragOffset = 0f; FavApps.save(act, FavApps.list) },
                            onDragCancel = { dragIndex = -1; dragOffset = 0f; FavApps.save(act, FavApps.list) },
                        )
                    }
                    .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(act, pkg, 36.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(remember(pkg) { FavApps.label(act, pkg) }, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = { FavApps.save(act, FavApps.list - pkg) }) { Icon(Icons.Filled.Close, "הסר", tint = Red) }
                }
              }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = add, modifier = Modifier.fillMaxWidth()) { Text("＋ הוסף אפליקציה", fontSize = 15.sp) }
        var split by remember { mutableStateOf(FavApps.split) }
        ToggleRow("פתח במסך מפוצל לצד מצב נהיגה", split) { split = it; FavApps.setSplit(act, it) }
    }
}

@Composable
private fun AppPicker(act: MainActivity, close: () -> Unit) {
    val all = remember { FavApps.installedApps(act) }
    var q by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text("הוספת אפליקציה", color = TextMain) },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, label = { Text("חיפוש") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    all.filter { q.isBlank() || it.label.contains(q, ignoreCase = true) }.forEach { a ->
                        val chosen = a.pkg in FavApps.list
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            FavApps.save(act, if (chosen) FavApps.list - a.pkg else FavApps.list + a.pkg)
                        }.padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(act, a.pkg, 34.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(a.label, color = TextMain, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Checkbox(chosen, { FavApps.save(act, if (chosen) FavApps.list - a.pkg else FavApps.list + a.pkg) })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("סיום", fontSize = 16.sp) } },
    )
}
