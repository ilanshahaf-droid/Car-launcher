package com.ilan.carlauncher

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val Blue = Color(0xFF60A5FA)

private fun statusColor(s: Int) = when (s) { 2 -> Red; 1 -> Orange; 0 -> Green; else -> TextDim }
private fun num(s: String) = s.trim().replace(',', '.').toDoubleOrNull()

// ---------- dashboard block ----------

@Composable
fun CarSummaryCard(act: MainActivity, open: () -> Unit) {
    val a = CarStore.active
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(30_000) } }
    val month = CarStore.monthTrips(monthKey(now))
    val odo = CarStore.odometer()
    val next = CarStore.items.filter { itemStatus(it, odo) >= 0 }.maxByOrNull { itemStatus(it, odo) * 1e15 - (if (it.dueDate > 0) it.dueDate else Long.MAX_VALUE / 2).toDouble() }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).clickable { open() }.padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("הרכב", color = TextDim, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (odo > 0) Text("${fmtInt(odo)} ק״מ", color = TextDim, fontSize = 13.sp)
        }
        Spacer(Modifier.height(6.dp))
        if (a != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(Green))
                Spacer(Modifier.width(8.dp))
                Text("נסיעה נוכחית · ${fmtKm(a.km)} ק״מ · ${((now - a.start) / 60_000).coerceAtLeast(0)} דק׳",
                    color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
        }
        Text("החודש: ${fmtKm(month.sumOf { it.km })} ק״מ · עבודה ${fmtKm(month.filter { it.work }.sumOf { it.km })}",
            color = TextMain, fontSize = 15.sp)
        if (next != null) {
            val s = itemStatus(next, odo)
            Spacer(Modifier.height(4.dp))
            Text("${next.emoji} ${next.title}: ${itemDueText(next, odo)}", color = if (s >= 1) statusColor(s) else TextDim,
                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------- full screen ----------

@Composable
fun CarScreen(act: MainActivity, back: () -> Unit) {
    var tab by remember { mutableStateOf(act.pendingTab ?: "trips") }
    LaunchedEffect(act.pendingTab) { act.pendingTab?.let { tab = it; act.pendingTab = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.Filled.ArrowBack, null, tint = TextMain) }
            Text("הרכב שלי", color = TextMain, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("trips" to "🧭 יומן נסיעות", "car" to "🔧 טיפולים ומועדים", "fuel" to "⛽ תדלוק", "backup" to "☁️ גיבוי").forEach { (k, l) ->
                FilterChip(tab == k, { tab = k }, label = { Text(l, fontSize = 16.sp) })
            }
        }
        when (tab) {
            "trips" -> TripsTab(act)
            "car" -> CarItemsTab(act)
            "backup" -> BackupTab(act)
            else -> FuelTab(act)
        }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(CardBg2).padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, color = TextDim, fontSize = 13.sp, maxLines = 1)
    }
}

// ---------- trips ----------

@Composable
private fun TripsTab(act: MainActivity) {
    val ctx = LocalContext.current
    val locOk = remember(act.refreshTick) { ctx.hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION) }
    var month by remember { mutableIntStateOf(monthKey(System.currentTimeMillis())) }
    var editing by remember { mutableStateOf<Trip?>(null) }
    var openDays by remember(month) { mutableStateOf(setOf<Long>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(5_000) } }
    val a = CarStore.active

    CarCard(title = "הקלטת נסיעות") {
        if (a != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(Green))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("מקליט נסיעה · ${fmtKm(a.km)} ק״מ", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("מאז ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(a.start))} · ${((now - a.start) / 60_000).coerceAtLeast(0)} דק׳",
                        color = TextDim, fontSize = 13.sp)
                }
                Button(onClick = { TripService.stop(ctx) }, colors = ButtonDefaults.buttonColors(containerColor = Red)) {
                    Text("סיים", color = Color.Black)
                }
            }
        } else {
            OutlinedButton(onClick = { TripService.start(ctx) }, enabled = locOk) { Text("▶ התחל להקליט נסיעה עכשיו") }
        }
        if (!locOk) PermRow("גישה למיקום", false) { act.requestRuntimePerms() }
        ToggleRow("הקלט אוטומטית בכל חיבור לרכב", CarStore.autoTrack) { CarStore.autoTrack = it; CarStore.save(ctx) }
        Text("המרחק נמדד ב-GPS מהחיבור לבלוטות' של הרכב ועד הניתוק. נסיעה שמתחילה או נגמרת במקום שמסומן כ\"עבודה\" נרשמת כנסיעת עבודה.",
            color = TextDim, fontSize = 12.sp)
    }

    val list = CarStore.monthTrips(month)
    val total = list.sumOf { it.km }
    val work = list.filter { it.work }.sumOf { it.km }
    CarCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { month-- }) { Icon(Icons.Filled.KeyboardArrowRight, "חודש קודם", tint = TextMain) }
            Text(monthLabel(month), color = TextMain, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick = { month++ }, enabled = month < monthKey(System.currentTimeMillis())) {
                Icon(Icons.Filled.KeyboardArrowLeft, "חודש הבא", tint = TextMain)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat("סה״כ ק״מ", fmtKm(total), TextMain, Modifier.weight(1f))
            Stat("עבודה", fmtKm(work), Blue, Modifier.weight(1f))
            Stat("פרטי", fmtKm(total - work), TextDim, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "יומן נסיעות – ${monthLabel(month)}")
                    .putExtra(Intent.EXTRA_TEXT, CarStore.report(month))
                runCatching { ctx.startActivity(Intent.createChooser(i, "שיתוף הדוח").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }, enabled = list.isNotEmpty()) { Text("📤 שתף דוח חודשי") }
            OutlinedButton(onClick = {
                val t = System.currentTimeMillis()
                editing = Trip(id = -t, start = t, end = t, km = 0.0, manual = true)
            }) { Text("+ נסיעה ידנית") }
        }
        Spacer(Modifier.height(6.dp))
        if (list.isEmpty()) Text("אין נסיעות בחודש הזה", color = TextDim, fontSize = 15.sp)
        val dayFmt = SimpleDateFormat("EEEE d.M", Locale("he", "IL"))
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        // one line per day with its total; tap a day to see its trips
        list.groupBy { startOfDay(it.start) }.forEach { (day, trips) ->
            val open = day in openDays
            val dayKm = trips.sumOf { it.km }
            val dayWork = trips.filter { it.work }.sumOf { it.km }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(16.dp))
                .background(if (open) Accent.copy(alpha = .14f) else CardBg2)
                .clickable { openDays = if (open) openDays - day else openDays + day }
                .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(dayFmt.format(Date(day)), color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text("${trips.size} נסיעות" + (if (dayWork > 0) " · עבודה ${fmtKm(dayWork)}" else ""), color = TextDim, fontSize = 13.sp)
                }
                Text("${fmtKm(dayKm)} ק״מ", color = TextMain, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = TextDim)
            }
            if (open) trips.forEach { t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(CardBg2)
                    .clickable { editing = t }.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${t.from.ifBlank { "?" }} ← ${t.to.ifBlank { "?" }}", color = TextMain, fontSize = 16.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(timeFmt.format(Date(t.start)) + (if (t.end > t.start) "–" + timeFmt.format(Date(t.end)) else "") +
                            (if (t.note.isNotBlank()) " · ${t.note}" else "") + (if (t.manual) " · ידני" else ""),
                            color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${fmtKm(t.km)} ק״מ", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (t.work) "עבודה" else "פרטי", color = if (t.work) Blue else TextDim, fontSize = 13.sp,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp))
                                .clickable { CarStore.upsertTrip(ctx, t.copy(work = !t.work)) }
                                .background(if (t.work) Blue.copy(alpha = .18f) else CardBg).padding(horizontal = 10.dp, vertical = 3.dp))
                    }
                }
            }
        }
    }

    PlacesCard(act)

    editing?.let { t -> TripDialog(act, t) { editing = null } }
}

@Composable
private fun TripDialog(act: MainActivity, t: Trip, close: () -> Unit) {
    val ctx = LocalContext.current
    val isNew = t.id < 0
    var from by remember { mutableStateOf(t.from) }
    var to by remember { mutableStateOf(t.to) }
    var km by remember { mutableStateOf(if (t.km > 0) fmtKm(t.km).replace(",", "") else "") }
    var work by remember { mutableStateOf(t.work) }
    var note by remember { mutableStateOf(t.note) }
    var start by remember { mutableLongStateOf(t.start) }
    var confirmDelete by remember { mutableStateOf(false) }
    val fmt = SimpleDateFormat("d.M.yy HH:mm", Locale.getDefault())
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text(if (isNew) "נסיעה ידנית" else "עריכת נסיעה", color = TextMain) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { pickDateTime(act, start) { start = it } }) { Text("🕒 ${fmt.format(Date(start))}") }
                OutlinedTextField(from, { from = it }, label = { Text("מאיפה") }, singleLine = true)
                OutlinedTextField(to, { to = it }, label = { Text("לאן") }, singleLine = true)
                OutlinedTextField(km, { km = it }, label = { Text("ק״מ") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(work, { work = true }, label = { Text("עבודה") })
                    FilterChip(!work, { work = false }, label = { Text("פרטי") })
                }
                OutlinedTextField(note, { note = it }, label = { Text("הערה (מטרת הנסיעה)") }, singleLine = true)
                if (!isNew) {
                    if (!confirmDelete) TextButton(onClick = { confirmDelete = true }) { Text("🗑 מחק נסיעה", color = Red) }
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("למחוק את הנסיעה?", color = TextMain, modifier = Modifier.weight(1f))
                        TextButton(onClick = { CarStore.deleteTrip(ctx, t.id); close() }) { Text("כן, מחק", color = Red) }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = num(km) != null, onClick = {
                val k = num(km) ?: 0.0
                val dur = (t.end - t.start).coerceAtLeast(0L)
                val id = if (isNew) start else t.id
                CarStore.upsertTrip(ctx, t.copy(id = id, start = start, end = start + dur, km = k, from = from.trim(), to = to.trim(),
                    work = work, note = note.trim()))
                close()
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = close) { Text("ביטול") } },
    )
}

/** Date then time picker (classic Android dialogs). */
fun pickDateTime(act: MainActivity, initial: Long, done: (Long) -> Unit) {
    val c = Calendar.getInstance().apply { timeInMillis = initial }
    android.app.DatePickerDialog(act, { _, y, m, d ->
        android.app.TimePickerDialog(act, { _, h, min ->
            c.set(y, m, d, h, min, 0); done(c.timeInMillis)
        }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
    }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
}

fun pickDate(act: MainActivity, initial: Long, done: (Long) -> Unit) {
    val c = Calendar.getInstance().apply { timeInMillis = if (initial > 0) initial else System.currentTimeMillis() }
    android.app.DatePickerDialog(act, { _, y, m, d ->
        c.set(y, m, d, 9, 0, 0); done(c.timeInMillis)
    }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
}

@Composable
private fun PlacesCard(act: MainActivity) {
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf<String?>(null) }   // "here" | "address"
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var work by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val locOk = remember(act.refreshTick) { ctx.hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION) }

    CarCard(title = "מקומות קבועים") {
        Text("בית ומקומות העבודה. נסיעות שמתחילות או נגמרות בהם יקבלו את השם, ומקום עבודה יסמן את הנסיעה כ\"עבודה\".",
            color = TextDim, fontSize = 13.sp)
        CarStore.places.forEachIndexed { i, p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(CardBg2)
                .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (p.work) "💼" else "🏠", fontSize = 20.sp); Spacer(Modifier.width(8.dp))
                Text(p.name, color = TextMain, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (p.work) "עבודה" else "פרטי", color = if (p.work) Blue else TextDim, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                        CarStore.savePlaces(ctx, CarStore.places.mapIndexed { j, x -> if (j == i) x.copy(work = !x.work) else x })
                    }.padding(horizontal = 8.dp, vertical = 4.dp))
                IconButton(onClick = { CarStore.savePlaces(ctx, CarStore.places.filterIndexed { j, _ -> j != i }) }) {
                    Icon(Icons.Filled.Delete, null, tint = Red)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { adding = "here"; name = ""; work = true; error = null }, enabled = locOk) { Text("📍 הוסף כאן") }
            OutlinedButton(onClick = { adding = "address"; name = ""; address = ""; work = true; error = null }) { Text("🏠 לפי כתובת") }
        }
    }

    val mode = adding ?: return
    AlertDialog(
        onDismissRequest = { if (!busy) adding = null },
        containerColor = CardBg,
        title = { Text(if (mode == "here") "מקום במיקום הנוכחי" else "מקום לפי כתובת", color = TextMain) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("שם (למשל: שפ\"ח חיפה)") }, singleLine = true)
                if (mode == "address") OutlinedTextField(address, { address = it }, label = { Text("כתובת (רחוב, מספר, עיר)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(work, { work = true }, label = { Text("💼 מקום עבודה") })
                    FilterChip(!work, { work = false }, label = { Text("🏠 פרטי") })
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Red, fontSize = 14.sp) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && name.isNotBlank() && (mode != "address" || address.isNotBlank()), onClick = {
                error = null; busy = true
                val put: (Double, Double) -> Unit = { lat, lon ->
                    CarStore.savePlaces(ctx, CarStore.places + Place(name.trim(), lat, lon, work)); adding = null
                }
                if (mode == "here") currentLocation(ctx) { loc ->
                    busy = false
                    if (loc == null) error = "לא התקבל מיקום – בדוק שה-GPS דולק" else put(loc.latitude, loc.longitude)
                } else geocode(ctx, address.trim()) { lat, lon ->
                    busy = false
                    if (lat == null || lon == null) error = "הכתובת לא נמצאה" else put(lat, lon)
                }
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = { adding = null }, enabled = !busy) { Text("ביטול") } },
    )
}

// ---------- car: details, odometer, test / insurance / service ----------

@Composable
private fun CarItemsTab(act: MainActivity) {
    val ctx = LocalContext.current
    var editInfo by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CarItem?>(null) }
    LaunchedEffect(act.pendingOdo) { if (act.pendingOdo) { editInfo = true; act.pendingOdo = false } }
    val odo = CarStore.odometer()
    val info = CarStore.info

    CarCard(title = "פרטי הרכב") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🚗", fontSize = 30.sp); Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(info.name.ifBlank { "רכב" }, color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (info.plate.isNotBlank()) Text(info.plate, color = TextDim, fontSize = 14.sp)
                Text(if (odo > 0) "קילומטראז׳: ${fmtInt(odo)} ק״מ" else "קילומטראז׳ לא הוזן", color = if (odo > 0) TextMain else Orange, fontSize = 15.sp)
            }
            OutlinedButton(onClick = { editInfo = true }) { Text("עדכן") }
        }
        if (odo > 0) Text("מתעדכן לבד לפי הנסיעות המוקלטות ולפי הקילומטראז׳ שמוזן בתדלוק.", color = TextDim, fontSize = 12.sp)
    }

    CarCard(title = "מועדים וטיפולים") {
        if (CarStore.items.isEmpty()) Text("אין תזכורות", color = TextDim)
        val sorted = CarStore.items.sortedWith(compareByDescending<CarItem> { itemStatus(it, odo) }
            .thenBy { if (it.dueDate > 0) it.dueDate else Long.MAX_VALUE })
        sorted.forEach { i ->
            val s = itemStatus(i, odo)
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(CardBg2)
                .clickable { editing = i }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(4.dp).height(40.dp).clip(RoundedCornerShape(2.dp)).background(statusColor(s)))
                Spacer(Modifier.width(10.dp))
                Text(i.emoji, fontSize = 22.sp); Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(i.title, color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(itemDueText(i, odo), color = if (s >= 1) statusColor(s) else TextDim, fontSize = 13.sp)
                }
                if (i.everyMonths > 0 || i.everyKm > 0) TextButton(onClick = { CarStore.markDone(ctx, i) }) { Text("✓ בוצע") }
            }
        }
        Text("\"בוצע\" מקדם את המועד הבא לפי המחזור (למשל שנה מהיום). תזכורת קופצת בתחילת נסיעה כשנשארו 30 יום או 1,000 ק״מ.",
            color = TextDim, fontSize = 12.sp)
        TextButton(onClick = { editing = CarItem(id = -System.currentTimeMillis(), title = "", emoji = "🔧") }) { Text("+ תזכורת חדשה", fontSize = 16.sp) }
    }

    if (editInfo) CarInfoDialog { editInfo = false }
    editing?.let { CarItemDialog(act, it) { editing = null } }
}

@Composable
private fun CarInfoDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    val info = CarStore.info
    var name by remember { mutableStateOf(info.name) }
    var plate by remember { mutableStateOf(info.plate) }
    val odoNow = CarStore.odometer()
    var odo by remember { mutableStateOf(if (odoNow > 0) odoNow.toString() else "") }
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text("פרטי הרכב", color = TextMain) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("שם / דגם") }, singleLine = true)
                OutlinedTextField(plate, { plate = it }, label = { Text("מספר רישוי") }, singleLine = true)
                OutlinedTextField(odo, { odo = it.filter { c -> c.isDigit() } }, label = { Text("קילומטראז׳ נוכחי (ק״מ, מלוח השעונים)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = {
            Button(onClick = {
                CarStore.info = CarStore.info.copy(name = name.trim(), plate = plate.trim())
                val o = odo.toIntOrNull() ?: 0
                if (o > 0 && o != odoNow) CarStore.setOdometer(ctx, o) else CarStore.save(ctx)
                close()
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = close) { Text("ביטול") } },
    )
}

@Composable
private fun CarItemDialog(act: MainActivity, item: CarItem, close: () -> Unit) {
    val ctx = LocalContext.current
    val isNew = item.id < 0
    var title by remember { mutableStateOf(item.title) }
    var emoji by remember { mutableStateOf(item.emoji) }
    var dueDate by remember { mutableLongStateOf(item.dueDate) }
    var dueKm by remember { mutableStateOf(if (item.dueKm > 0) item.dueKm.toString() else "") }
    var months by remember { mutableIntStateOf(item.everyMonths) }
    var everyKm by remember { mutableStateOf(if (item.everyKm > 0) item.everyKm.toString() else "") }
    var confirmDelete by remember { mutableStateOf(false) }
    val fmt = SimpleDateFormat("d.M.yyyy", Locale.getDefault())
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text(if (isNew) "תזכורת חדשה" else item.title, color = TextMain) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("שם (טסט, ביטוח, צמיגים...)") }, singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("📋", "🛡", "🔧", "🛞", "🔋", "🧼", "🛢", "⚠️").forEach { e ->
                        FilterChip(emoji == e, { emoji = e }, label = { Text(e, fontSize = 18.sp) })
                    }
                }
                Text("המועד הבא", color = TextMain, fontSize = 15.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickDate(act, dueDate) { dueDate = it } }) {
                        Text(if (dueDate > 0) "📅 ${fmt.format(Date(dueDate))}" else "📅 בחר תאריך")
                    }
                    if (dueDate > 0) TextButton(onClick = { dueDate = 0L }) { Text("נקה", color = TextDim) }
                }
                OutlinedTextField(dueKm, { dueKm = it.filter { c -> c.isDigit() } }, label = { Text("או בקילומטראז׳ (ק״מ)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Text("חוזר כל", color = TextMain, fontSize = 15.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "לא חוזר", 6 to "חצי שנה", 12 to "שנה", 24 to "שנתיים").forEach { (m, l) ->
                        FilterChip(months == m, { months = m }, label = { Text(l) })
                    }
                }
                OutlinedTextField(everyKm, { everyKm = it.filter { c -> c.isDigit() } }, label = { Text("או כל ... ק״מ (לא חובה)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (!isNew) {
                    if (!confirmDelete) TextButton(onClick = { confirmDelete = true }) { Text("🗑 מחק תזכורת", color = Red) }
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("למחוק?", color = TextMain, modifier = Modifier.weight(1f))
                        TextButton(onClick = { CarStore.deleteItem(ctx, item.id); close() }) { Text("כן, מחק", color = Red) }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = title.isNotBlank(), onClick = {
                CarStore.upsertItem(ctx, item.copy(id = if (isNew) System.currentTimeMillis() else item.id, title = title.trim(), emoji = emoji,
                    dueDate = dueDate, dueKm = dueKm.toIntOrNull() ?: 0, everyMonths = months, everyKm = everyKm.toIntOrNull() ?: 0))
                close()
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = close) { Text("ביטול") } },
    )
}

// ---------- fuel ----------

@Composable
private fun FuelTab(act: MainActivity) {
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Fuel?>(null) }
    val nowKey = monthKey(System.currentTimeMillis())
    val month = CarStore.fuel.filter { monthKey(it.time) == nowKey }
    val avg = CarStore.consumption()

    CarCard(title = "תדלוק") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat("ק״מ לליטר", avg?.let { String.format(Locale.US, "%.1f", it) } ?: "–", Green, Modifier.weight(1f))
            Stat("₪ החודש", String.format(Locale.US, "%,.0f", month.sumOf { it.price }), TextMain, Modifier.weight(1f))
            Stat("ליטר החודש", String.format(Locale.US, "%.0f", month.sumOf { it.liters }), TextDim, Modifier.weight(1f))
        }
        if (avg == null) Text("הצריכה תחושב אחרי שני תדלוקים מלאים עם קילומטראז׳.", color = TextDim, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(6.dp))
        Button(onClick = { adding = true }) { Text("+ הוסף תדלוק", fontSize = 16.sp) }
    }

    CarCard(title = "היסטוריה") {
        if (CarStore.fuel.isEmpty()) Text("עוד לא נרשמו תדלוקים", color = TextDim)
        val fmt = SimpleDateFormat("d.M.yy", Locale.getDefault())
        CarStore.fuel.take(60).forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(CardBg2)
                .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("⛽", fontSize = 20.sp); Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text("${fmt.format(Date(f.time))} · ${String.format(Locale.US, "%.1f", f.liters)} ליטר · ₪${String.format(Locale.US, "%,.0f", f.price)}",
                        color = TextMain, fontSize = 15.sp)
                    Text((if (f.odo > 0) "${fmtInt(f.odo)} ק״מ" else "ללא קילומטראז׳") + (if (f.full) " · מיכל מלא" else " · חלקי") +
                        (if (f.liters > 0) " · ₪${String.format(Locale.US, "%.2f", f.price / f.liters)} לליטר" else ""),
                        color = TextDim, fontSize = 13.sp)
                }
                IconButton(onClick = { deleting = f }) { Icon(Icons.Filled.Delete, null, tint = Red) }
            }
        }
    }

    if (adding) FuelDialog(act) { adding = false }
    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = CardBg,
            title = { Text("למחוק את התדלוק?", color = TextMain) },
            confirmButton = { TextButton(onClick = { CarStore.deleteFuel(ctx, f); deleting = null }) { Text("מחק", color = Red) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("ביטול") } },
        )
    }
}

@Composable
private fun FuelDialog(act: MainActivity, close: () -> Unit) {
    val ctx = LocalContext.current
    var liters by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    val odoNow = CarStore.odometer()
    var odo by remember { mutableStateOf(if (odoNow > 0) odoNow.toString() else "") }
    var full by remember { mutableStateOf(true) }
    var time by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val fmt = SimpleDateFormat("d.M.yy HH:mm", Locale.getDefault())
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = { Text("תדלוק", color = TextMain) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { pickDateTime(act, time) { time = it } }) { Text("🕒 ${fmt.format(Date(time))}") }
                OutlinedTextField(liters, { liters = it }, label = { Text("ליטרים") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(price, { price = it }, label = { Text("סכום ששולם (₪)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(odo, { odo = it.filter { c -> c.isDigit() } }, label = { Text("קילומטראז׳ (ק״מ)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (odoNow > 0) Text("ממולא לפי ההערכה – כדאי לתקן לפי מה שרואים בלוח השעונים.", color = TextDim, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(full, { full = it })
                    Text("מילאתי מיכל מלא", color = TextMain)
                }
            }
        },
        confirmButton = {
            Button(enabled = (num(liters) ?: 0.0) > 0, onClick = {
                CarStore.addFuel(ctx, Fuel(time, num(liters) ?: 0.0, num(price) ?: 0.0, odo.toIntOrNull() ?: 0, full))
                close()
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = close) { Text("ביטול") } },
    )
}

// ---------- backup: Supabase (Google sign-in) + file ----------

@Composable
private fun BackupTab(act: MainActivity) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(CloudSync.url(ctx)) }
    var key by remember { mutableStateOf(CloudSync.key(ctx)) }
    val stored = remember(act.refreshTick, CloudSync.busy, CloudSync.account) { CloudSync.signedIn(ctx) }
    val signed = CloudSync.account.isNotBlank() || stored
    var confirmRestore by remember { mutableStateOf(false) }

    CarCard(title = "גיבוי לענן (Supabase)") {
        if (signed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("☁️", fontSize = 26.sp); Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("מחובר עם Google", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    if (CloudSync.account.isNotBlank()) Text(CloudSync.account, color = TextDim, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("כל שינוי נשמר בענן אוטומטית, וכל פתיחה של מצב נהיגה בודקת אם יש עדכונים. בטלפון חדש: מתחברים עם אותו חשבון והכל חוזר.",
                color = TextDim, fontSize = 12.sp)
            if (CloudSync.status.isNotBlank()) Text(CloudSync.status, color = if (CloudSync.status.startsWith("❌")) Red else Green,
                fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            if (CloudSync.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { CloudSync.syncAsync(ctx) }, enabled = !CloudSync.busy) { Text("🔄 סנכרן עכשיו") }
                TextButton(onClick = { CloudSync.signOut(ctx) }) { Text("התנתק", color = TextDim) }
            }
        } else {
            Text("התחברות עם Google דרך פרויקט ה-Supabase – אותו פרויקט כמו בסדר יום (my budget). את שני הפרטים מעתיקים מ-Supabase › Project Settings › API.",
                color = TextDim, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(url, { url = it }, label = { Text("Project URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(key, { key = it }, label = { Text("anon / publishable key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(onClick = { CloudSync.startGoogle(ctx, url, key) }, enabled = url.isNotBlank() && key.isNotBlank() && !CloudSync.busy,
                modifier = Modifier.fillMaxWidth()) { Text("התחבר עם Google", fontSize = 16.sp) }
            if (CloudSync.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
            if (CloudSync.status.startsWith("❌")) Text(CloudSync.status, color = Red, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }

    CarCard(title = "גיבוי לקובץ") {
        Text("קובץ אחד עם כל הנסיעות, המקומות, המועדים והתדלוקים, וגם כל ההגדרות: סידור המסך, המראה, האפליקציות המועדפות, השערים, תחנות הרדיו ותמונותיהן, היציאה מהבית, החנייה ומזג האוויר. החיבור לענן לא נשמר – אחרי שחזור מתחברים שוב.",
            color = TextDim, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { act.backupToFile() }) { Text("💾 שמור גיבוי") }
            OutlinedButton(onClick = { confirmRestore = true }) { Text("📂 שחזר מקובץ") }
        }
    }

    if (confirmRestore) AlertDialog(
        onDismissRequest = { confirmRestore = false },
        containerColor = CardBg,
        title = { Text("שחזור מקובץ", color = TextMain) },
        text = { Text("השחזור מחליף את כל הנתונים שבאפליקציה עכשיו בתוכן הקובץ (נסיעה שמוקלטת עכשיו נשארת). להמשיך?", color = TextMain) },
        confirmButton = { Button(onClick = { confirmRestore = false; act.restoreFromFile() }) { Text("בחר קובץ") } },
        dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("ביטול") } },
    )
}
