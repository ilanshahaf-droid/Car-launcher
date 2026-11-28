package com.ilan.carlauncher

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Msg(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val time: Long,
    val open: PendingIntent?,
    val reply: Notification.Action?,
)

data class MediaInfo(
    val pkg: String,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val playing: Boolean,
)

/**
 * Notification listener: collects new chat messages (WhatsApp, SMS apps) and tracks the
 * active media session (Spotify etc.). State is exposed process-wide through StateFlows.
 */
class NotifListener : NotificationListenerService() {

    companion object {
        val MESSAGING_PKGS = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "com.ilan.messages" to "הודעות",
            "com.google.android.apps.messaging" to "הודעות",
            "com.samsung.android.messaging" to "הודעות",
        )

        private val _messages = MutableStateFlow<List<Msg>>(emptyList())
        val messages: StateFlow<List<Msg>> = _messages

        private val _media = MutableStateFlow<MediaInfo?>(null)
        val media: StateFlow<MediaInfo?> = _media

        @Volatile var connected = false
        private var controller: MediaController? = null

        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(ComponentName(ctx, NotifListener::class.java).flattenToString())
        }

        fun play() = controller?.transportControls?.play()
        fun pause() = controller?.transportControls?.pause()
        fun next() = controller?.transportControls?.skipToNext()
        fun prev() = controller?.transportControls?.skipToPrevious()

        fun dismiss(key: String) {
            _messages.value = _messages.value.filterNot { it.key == key }
        }
    }

    private var sessionManager: MediaSessionManager? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pickController(list ?: emptyList())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishMedia()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishMedia()
        override fun onSessionDestroyed() {
            controller = null
            _media.value = null
            sessionManager?.let { sm -> pickController(sm.getActiveSessions(ComponentName(this@NotifListener, NotifListener::class.java))) }
        }
    }

    override fun onListenerConnected() {
        connected = true
        runCatching {
            val sm = getSystemService(MediaSessionManager::class.java)
            sessionManager = sm
            val cn = ComponentName(this, NotifListener::class.java)
            sm.addOnActiveSessionsChangedListener(sessionsListener, cn)
            pickController(sm.getActiveSessions(cn))
        }
        runCatching { activeNotifications?.forEach { handle(it, announce = false) } }
    }

    override fun onListenerDisconnected() {
        connected = false
        runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        controller?.unregisterCallback(controllerCallback)
        controller = null
    }

    private fun pickController(list: List<MediaController>) {
        val best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (best?.sessionToken == controller?.sessionToken) { publishMedia(); return }
        controller?.unregisterCallback(controllerCallback)
        controller = best
        best?.registerCallback(controllerCallback)
        publishMedia()
    }

    private fun publishMedia() {
        val c = controller ?: run { _media.value = null; return }
        val md = c.metadata
        _media.value = MediaInfo(
            pkg = c.packageName,
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
            artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART),
            playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handle(sbn, announce = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName in MESSAGING_PKGS) dismiss(sbn.key)
    }

    private fun handle(sbn: StatusBarNotification, announce: Boolean) {
        val label = MESSAGING_PKGS[sbn.packageName] ?: return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        var sender = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        var text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        // Prefer the last message in a MessagingStyle notification
        val msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!msgs.isNullOrEmpty()) {
            val last = msgs.last() as? android.os.Bundle
            last?.getCharSequence("text")?.let { text = it.toString() }
            val conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            val who = last?.getCharSequence("sender")?.toString()
            if (!conv.isNullOrBlank() && !who.isNullOrBlank()) sender = "$who · $conv"
            else if (!who.isNullOrBlank()) sender = who
        }
        if (sender.isBlank() && text.isBlank()) return
        // Skip WhatsApp's "checking for new messages" / backup style notifications
        if (n.category != null && n.category != Notification.CATEGORY_MESSAGE && msgs.isNullOrEmpty()) return

        val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val m = Msg(sbn.key, sbn.packageName, label, sender, text, sbn.postTime, n.contentIntent, reply)

        val old = _messages.value
        val prev = old.firstOrNull { it.key == m.key }
        if (prev != null && prev.text == m.text) return
        _messages.value = (listOf(m) + old.filterNot { it.key == m.key }).sortedByDescending { it.time }.take(20)

        if (announce && MainActivity.visible && Prefs(this).readAloud) {
            Speaker.say(this, "הודעה מ$sender. $text")
        }
    }
}

/** Fill the RemoteInput of a notification reply action and send it. */
fun sendReply(ctx: Context, action: Notification.Action, text: String): Boolean = runCatching {
    val intent = android.content.Intent()
    val bundle = android.os.Bundle()
    val inputs = action.remoteInputs ?: return false
    inputs.forEach { bundle.putCharSequence(it.resultKey, text) }
    RemoteInput.addResultsToIntent(inputs, intent, bundle)
    action.actionIntent.send(ctx, 0, intent)
    true
}.getOrDefault(false)
