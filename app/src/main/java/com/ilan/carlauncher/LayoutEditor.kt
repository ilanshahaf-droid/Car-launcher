package com.ilan.carlauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "עיצוב ופריסת המסך" — colours, block order, size, column, with a live miniature preview. */
@Composable
fun LayoutEditor(act: MainActivity, landscape: Boolean, back: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.Filled.ArrowBack, null, tint = TextMain) }
            Text("עיצוב ופריסת המסך", color = TextMain, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        }

        CarCard(title = "תצוגה מקדימה (מתעדכנת מיד)") { MiniPreview(act, landscape) }

        CarCard(title = "ערכת צבעים") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                run {
                    val sel = Look.choice == "auto"
                    val light = Look.palettes.first { it.name == "light" }
                    val dark = Look.palettes.first { it.name == "dark" }
                    Column(Modifier.clip(RoundedCornerShape(14.dp))
                        .border(2.dp, if (sel) Accent else Color.Transparent, RoundedCornerShape(14.dp))
                        .clickable { Look.choice = "auto"; Look.isDay = Look.computeDay(); Look.save(ctx) }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.size(width = 64.dp, height = 44.dp).clip(RoundedCornerShape(10.dp))) {
                            Box(Modifier.weight(1f).fillMaxHeight().background(light.bg), contentAlignment = Alignment.Center) { Text("☀", fontSize = 16.sp, color = Color(0xFFF59E0B)) }
                            Box(Modifier.weight(1f).fillMaxHeight().background(dark.bg), contentAlignment = Alignment.Center) { Text("☾", fontSize = 16.sp, color = Color(0xFFE2E8F0)) }
                        }
                        Text("אוטומטי", color = TextMain, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                Look.palettes.forEach { p ->
                    val sel = Look.choice == p.name
                    Column(Modifier.clip(RoundedCornerShape(14.dp))
                        .border(2.dp, if (sel) Accent else Color.Transparent, RoundedCornerShape(14.dp))
                        .clickable { Look.choice = p.name; Look.save(ctx) }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(width = 64.dp, height = 44.dp).clip(RoundedCornerShape(10.dp)).background(p.bg).padding(6.dp)) {
                            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(p.card))
                        }
                        Text(p.label, color = TextMain, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }

        CarCard(title = "צבע הדגשה") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Look.accents.forEach { c ->
                    Box(Modifier.size(44.dp).clip(CircleShape).background(c)
                        .border(3.dp, if (Look.accent == c) TextMain else Color.Transparent, CircleShape)
                        .clickable { Look.accent = c; Look.save(ctx) }, contentAlignment = Alignment.Center) {
                        if (Look.accent == c) Icon(Icons.Filled.Check, null, tint = Color(0xFF0B0F14))
                    }
                }
            }
        }

        CarCard(title = "שעון, יום ותאריך") {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Bg).padding(4.dp)) { ClockHeader(act) }
            Spacer(Modifier.height(8.dp))
            Text("גופן", color = TextMain)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Look.fonts.forEach { (k, label) ->
                    FilterChip(Look.clockFont == k, { Look.clockFont = k; Look.save(ctx) },
                        label = { Text(label, fontFamily = clockFontFamily(k)) })
                }
            }
            ClockStyleRows("שעה", Look.timeScale, Look.timeBold, Look.timeColor,
                { Look.timeScale = it }, { Look.timeBold = it; Look.save(ctx) }, { Look.timeColor = it; Look.save(ctx) }, { Look.save(ctx) })
            ClockStyleRows("יום ותאריך", Look.dateScale, Look.dateBold, Look.dateColor,
                { Look.dateScale = it }, { Look.dateBold = it; Look.save(ctx) }, { Look.dateColor = it; Look.save(ctx) }, { Look.save(ctx) })
        }

        CarCard(title = "מסך לרוחב") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("צד סרגל הכפתורים:", color = TextMain, modifier = Modifier.padding(end = 8.dp))
                FilterChip(Look.railLeft, { Look.railLeft = true; Look.save(ctx) }, label = { Text("שמאל") })
                Spacer(Modifier.width(8.dp))
                FilterChip(!Look.railLeft, { Look.railLeft = false; Look.save(ctx) }, label = { Text("ימין") })
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("קוביות בכל שורה:", color = TextMain, modifier = Modifier.padding(end = 8.dp))
                (1..4).forEach { n ->
                    FilterChip(Look.perRow == n, { Look.perRow = n; Look.save(ctx) }, label = { Text("$n", fontSize = 16.sp) })
                    Spacer(Modifier.width(6.dp))
                }
            }
            Text("שעון ומוזיקה בפס עליון; שאר החלקים בקוביות שממלאות את המסך. חלק \"גדול\" לרוחב תופס 2 קוביות.", color = TextDim, fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp))
        }

        CarCard(title = "חלקי המסך (לפי הסדר)") {
            val secs = Look.sections
            secs.forEachIndexed { i, sec ->
                if (i > 0) HorizontalDivider(color = CardBg2, modifier = Modifier.padding(vertical = 6.dp))
                SectionRow(sec, first = i == 0, last = i == secs.lastIndex)
            }
        }

        OutlinedButton(onClick = { Look.reset(ctx) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("איפוס לברירת המחדל", color = TextDim)
        }
    }
}

@Composable
private fun SectionRow(sec: Section, first: Boolean, last: Boolean) {
    val ctx = LocalContext.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(sec.visible, { v -> Look.update(ctx, sec.id) { it.copy(visible = v) } })
            Spacer(Modifier.width(10.dp))
            Text(Look.names[sec.id] ?: sec.id, color = if (sec.visible) TextMain else TextDim, fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = { Look.move(ctx, sec.id, -1) }, enabled = !first) {
                Icon(Icons.Filled.KeyboardArrowUp, "למעלה", tint = if (first) CardBg2 else TextMain)
            }
            IconButton(onClick = { Look.move(ctx, sec.id, 1) }, enabled = !last) {
                Icon(Icons.Filled.KeyboardArrowDown, "למטה", tint = if (last) CardBg2 else TextMain)
            }
        }
        if (sec.visible) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Text("📱 לאורך:", color = TextDim, fontSize = 13.sp)
            listOf("קטן", "רגיל", "גדול").forEachIndexed { s, label ->
                Spacer(Modifier.width(6.dp))
                FilterChip(sec.size == s, { Look.update(ctx, sec.id) { it.copy(size = s) } }, label = { Text(label) })
            }
        }
        if (sec.visible) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Text("🖥 לרוחב:", color = TextDim, fontSize = 13.sp)
            listOf("קטן", "רגיל", "גדול").forEachIndexed { s, label ->
                Spacer(Modifier.width(6.dp))
                FilterChip(sec.sizeL == s, { Look.update(ctx, sec.id) { it.copy(sizeL = s) } }, label = { Text(label) })
            }
        }
    }
}

/** The real dashboard drawn at full size, scaled down to fit, touches blocked. */
@Composable
private fun MiniPreview(act: MainActivity, landscape: Boolean) {
    val w = if (landscape) 800f else 380f
    val h = if (landscape) 380f else 760f
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val scale = minOf(maxWidth.value / w, (if (landscape) 320f else 340f) / h)
        Box(Modifier.size((w * scale).dp, (h * scale).dp).clip(RoundedCornerShape(12.dp)).clipToBounds()) {
            Box(Modifier.requiredSize(w.dp, h.dp).graphicsLayer {
                scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0.5f, 0.5f)
            }.background(Bg)) {
                if (landscape) Row(Modifier.fillMaxSize()) {
                    if (!Look.railLeft) NavBar(act, vertical = true, "home") {}
                    Box(Modifier.weight(1f).fillMaxHeight()) { Dashboard(act, true) {} }
                    if (Look.railLeft) NavBar(act, vertical = true, "home") {}
                } else Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { Dashboard(act, false) {} }
                    NavBar(act, vertical = false, "home") {}
                }
            }
            // block touches on the miniature
            Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {})
        }
    }
}

@Composable
private fun ClockStyleRows(title: String, scale: Float, bold: Boolean, color: Int,
                           setScale: (Float) -> Unit, setBold: (Boolean) -> Unit, setColor: (Int) -> Unit, done: () -> Unit) {
    HorizontalDivider(color = CardBg2, modifier = Modifier.padding(vertical = 8.dp))
    Text(title, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("גודל", color = TextDim, fontSize = 13.sp)
        Slider(scale, setScale, valueRange = 0.6f..1.6f, onValueChangeFinished = done, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("${(scale * 100).toInt()}%", color = TextDim, fontSize = 13.sp)
    }
    ToggleRow("כתב מודגש (בולד)", bold, setBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("צבע", color = TextDim, fontSize = 13.sp)
        Look.clockColors.forEach { c ->
            val shown = if (c == 0) TextMain else Color(c)
            Box(Modifier.size(34.dp).clip(CircleShape).background(shown)
                .border(3.dp, if (color == c) Accent else CardBg2, CircleShape).clickable { setColor(c) },
                contentAlignment = Alignment.Center) {
                if (c == 0) Text("A", color = Bg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
