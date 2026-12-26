package com.ilan.carlauncher

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    companion object {
        @Volatile var visible = false
    }

    lateinit var prefs: Prefs

    /** Bumped on resume / after permission changes so the UI re-reads statuses. */
    var refreshTick by mutableIntStateOf(0)
    var favorites by mutableStateOf<List<Favorite>>(emptyList())
    var favFromContacts by mutableStateOf(false)
    private var favLookups = mapOf<String, String>()

    /** favourites from "אנשי הקשר שלי" when it is installed (and chosen in settings), otherwise our own list */
    fun reloadFavorites() {
        if (!prefs.favFromContacts) { favFromContacts = false; favorites = prefs.favorites; return }
        Thread {
            val l = ContactsLink.favorites(this)
            runOnUiThread {
                if (l != null && l.isNotEmpty()) { favorites = l.map { it.first }; favLookups = l.associate { it.first.number to it.second }; favFromContacts = true }
                else { favFromContacts = false; favorites = prefs.favorites }
            }
        }.start()
    }
    /** True while driving mode shares the screen (split screen with the map) */
    var multiWindow by mutableStateOf(false)
    var gates by mutableStateOf<List<Gate>>(emptyList())
    /** Screen asked for from a notification ("car" = trips & car screen) */
    var pendingScreen by mutableStateOf<String?>(null)
    var pendingTab by mutableStateOf<String?>(null)
    /** Opened from the weekly reminder: show the odometer dialog */
    var pendingOdo by mutableStateOf(false)
    var radioMode by mutableStateOf("separate")
    /** non-null = the "מתי לצאת" planner is open */
    var leaveDraft by mutableStateOf<LeaveDraft?>(null)
    /** open Settings on this topic (e.g. "leave") */
    var settingsTopic by mutableStateOf<String?>(null)
    var musicSource by mutableStateOf("spotify")

    private var iconFor = -1
    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val i = iconFor; iconFor = -1
        if (uri == null || i !in Radio.stations.indices) return@registerForActivityResult
        runCatching {
            // decode at a sensible size, then let the user place it inside the circle
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > 1600) sample *= 2
            val src = contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@runCatching
            cropIndex = i; cropBitmap = src
        }
    }

    /** Picture waiting to be positioned in the circle (crop dialog) */
    var cropBitmap by mutableStateOf<android.graphics.Bitmap?>(null)
    var cropIndex = -1

    /** Saves the part of the picture the user placed inside the circle. */
    fun saveStationIcon(src: android.graphics.Bitmap, fx: Float, fy: Float, fw: Float, fh: Float) {
        val i = cropIndex
        cropBitmap = null
        if (i !in Radio.stations.indices) return
        runCatching {
            val out = android.graphics.Bitmap.createBitmap(256, 256, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(out)
            c.drawColor(android.graphics.Color.WHITE)
            val n = 256f
            c.drawBitmap(src, null, android.graphics.RectF(fx * n, fy * n, (fx + fw) * n, (fy + fh) * n),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            val f = java.io.File(filesDir, "radio_${System.currentTimeMillis()}.png")
            f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val old = Radio.stations[i].icon
            if (old.isNotBlank() && !old.startsWith("http")) runCatching { java.io.File(old).delete() }
            clearStationIcon(old)
            Radio.save(this, Radio.stations.mapIndexed { j, s -> if (j == i) s.copy(icon = f.absolutePath) else s })
        }
    }

    /** Choose a picture from the phone for a radio station (e.g. a logo you saved). */
    fun pickStationIcon(index: Int) {
        iconFor = index
        runCatching { pickImage.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    }

    // ---------- backup to / restore from a file ----------
    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        val ok = runCatching {
            val root = CarStore.toJson().also { SettingsBackup.addTo(this, it) }   // trip log + all settings
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(root.toString(2).toByteArray(Charsets.UTF_8)) }
        }.isSuccess
        Toast.makeText(this, if (ok) "הגיבוי נשמר ✓" else "שמירת הגיבוי נכשלה", Toast.LENGTH_SHORT).show()
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val msg = runCatching {
            val text = contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            val o = org.json.JSONObject(text)
            if (!o.has("trips") && !o.has("items") && !SettingsBackup.has(o)) error("bad")
            if (o.has("trips") || o.has("items")) { CarStore.applyJson(o); CarStore.save(this) }
            if (SettingsBackup.has(o)) { SettingsBackup.restore(this, o); restartAfterRestore = true }
            "השחזור הושלם ✓ (${CarStore.trips.size} נסיעות" + (if (restartAfterRestore) ", וכל ההגדרות) – האפליקציה נפתחת מחדש" else ")")
        }.getOrElse { "הקובץ לא נראה כמו גיבוי של מצב נהיגה" }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        if (restartAfterRestore) {
            // reopen so every screen reads the restored settings
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                android.os.Process.killProcess(android.os.Process.myPid())
            }, 1500)
        }
    }

    private var restartAfterRestore = false

    fun backupToFile() = runCatching {
        exportFile.launch("מצב-נהיגה-גיבוי-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".json")
    }

    fun restoreFromFile() = runCatching { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }

    fun saveGates(list: List<Gate>) {
        gates = list
        GateStore.save(this, list)
        GateWatchService.start(this)   // (re)starts with the new list, or stops if empty
    }

    /** Message being replied to + recognised text waiting for confirmation. */
    var replyTarget by mutableStateOf<Msg?>(null)
    var replyText by mutableStateOf<String?>(null)

    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { finishAndRemoveTask() }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        clearPhotoCache()
        refreshTick++
    }

    private val pickContact = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (!hasPerm(Manifest.permission.READ_CONTACTS)) requestContactsPerm()
        val uri = res.data?.data ?: return@registerForActivityResult
        if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        runCatching {
            contentResolver.query(uri, arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val f = Favorite(c.getString(0) ?: "", c.getString(1) ?: "")
                    if (f.number.isNotBlank()) {
                        favorites = (favorites.filterNot { it.number == f.number } + f).take(8)
                        prefs.favorites = favorites
                    }
                }
            }
        }
    }

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (res.resultCode == Activity.RESULT_OK && !text.isNullOrBlank()) replyText = text
        else replyTarget = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        favorites = prefs.favorites
        reloadFavorites()
        Look.load(this)
        Parking.load(this)
        Radio.load(this)
        Leave.load(this); Leave.fillWeek(this)
        radioMode = prefs.radioMode; musicSource = prefs.musicSource
        FavApps.load(this); FavApps.loadSplit(this)
        NotifListener.preferredPkg = musicPkg(prefs.musicCard)
        gates = GateStore.load(this)
        CarStore.load(this)
        pendingScreen = intent?.getStringExtra("screen")
        pendingTab = intent?.getStringExtra("tab")
        pendingOdo = intent?.getBooleanExtra("odo", false) == true
        CloudSync.init(this)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        applyScreenOn()
        ContextCompat.registerReceiver(this, closeReceiver, IntentFilter(ACTION_CLOSE), ContextCompat.RECEIVER_NOT_EXPORTED)
        Launch.cancelNotice(this)
        setContent { CarApp(this) }
    }

    fun applyScreenOn() {
        if (prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("tab")?.let { pendingTab = it }
        if (intent.getBooleanExtra("odo", false)) pendingOdo = true
        intent.getStringExtra("screen")?.let { pendingScreen = it }
    }

    override fun onResume() {
        reloadFavorites()
        super.onResume(); visible = true; multiWindow = isInMultiWindowMode; refreshTick++
        Launch.cancelNotice(this); GateWatchService.start(this)
        // trips: close one that was cut off, and (re)start recording if the car is connected
        TripService.finishStale(this)
        val conn = prefs.connectedAt
        // cloud: pull/push at most every 10 minutes when the screen opens
        val last = CloudSync.prefs(this).getLong("lastAuto", 0L)
        if (CloudSync.signedIn(this) && System.currentTimeMillis() - last > 10 * 60_000L) {
            CloudSync.prefs(this).edit().putLong("lastAuto", System.currentTimeMillis()).apply()
            CloudSync.syncAsync(this)
        }
        Weather.maybeCheck(this)
        if (CarStore.autoTrack && conn > 0 && carConnected(this) != null && !TripService.running) TripService.start(this)
    }
    override fun onPause() { super.onPause(); visible = false }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        multiWindow = isInMultiWindowMode
    }
    override fun onDestroy() {
        runCatching { unregisterReceiver(closeReceiver) }
        if (isFinishing) GateWatchService.stop(this)
        Speaker.stop()
        super.onDestroy()
    }

    // ---------- actions used by the UI ----------

    fun requestRuntimePerms() {
        val list = mutableListOf(Manifest.permission.READ_CALENDAR, Manifest.permission.CALL_PHONE,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= 31) list += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        permLauncher.launch(list.toTypedArray())
    }

    fun openNotificationAccess() = runCatching {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    fun openOverlaySetting() = runCatching {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private val contactsPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { clearPhotoCache(); refreshTick++ }

    fun requestContactsPerm() { runCatching { contactsPerm.launch(Manifest.permission.READ_CONTACTS) } }

    fun addFavorite() = if (favFromContacts) {
        ContactsLink.openFavorites(this)
        android.widget.Toast.makeText(this, "באנשי הקשר שלי: כוכב באיש קשר מוסיף אותו למועדפים", android.widget.Toast.LENGTH_LONG).show()
        Result.success(Unit)
    } else runCatching {
        pickContact.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
    }

    fun moveFavorite(from: Int, to: Int) {
        val l = favorites.toMutableList()
        if (from !in l.indices || to !in l.indices) return
        l.add(to, l.removeAt(from))
        favorites = l
    }

    fun saveFavorites() {
        if (favFromContacts) ContactsLink.saveOrder(this, favorites.mapNotNull { favLookups[it.number] }) else prefs.favorites = favorites
    }

    /** Turn driving mode off completely: stop gate tracking, clear our notifications, close. */
    fun exitApp() {
        exitDrivingMode(this)
        finishAndRemoveTask()
    }

    fun removeFavorite(f: Favorite) {
        if (favFromContacts) { addFavorite(); return }
        favorites = favorites.filterNot { it == f }
        prefs.favorites = favorites
    }

    fun startReply(m: Msg) {
        replyTarget = m
        replyText = null
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "תשובה ל${m.chat}")
        runCatching { speech.launch(i) }.onFailure {
            replyTarget = null
            Toast.makeText(this, "זיהוי דיבור לא זמין", Toast.LENGTH_SHORT).show()
        }
    }

    fun confirmReply() {
        val m = replyTarget ?: return
        val t = replyText ?: return
        val ok = m.reply?.let { sendReply(this, it, t) } ?: false
        Toast.makeText(this, if (ok) "נשלח ✓" else "השליחה נכשלה", Toast.LENGTH_SHORT).show()
        if (ok) NotifListener.dismiss(m.key)
        replyTarget = null; replyText = null
    }

    fun cancelReply() { replyTarget = null; replyText = null }

    fun openMessage(m: Msg) {
        val pi = m.open
        val ok = pi != null && runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(this, 0, null, null, null, null, opts.toBundle())
            } else pi.send()
            true
        }.getOrDefault(false)
        if (!ok) openApp(m.pkg)
    }
}
