package com.bazzy.baretv

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 100% on-device MediaSession listener that observes YouTube TV playback metadata
 * (channel name from METADATA_KEY_ARTIST) without any Google sign-in or API key.
 * Automatically discovers the user's most-watched channels and feeds HabitEngine.
 */
class YouTubeMediaListener : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private val trackedCallbacks = mutableMapOf<MediaController, MediaController.Callback>()
    private var lastRecordedChannel: String? = null
    private var lastRecordedAtMs: Long = 0L

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        attachToControllers(controllers ?: emptyList())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val sm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            sessionManager = sm
            val cn = ComponentName(this, YouTubeMediaListener::class.java)
            sm.addOnActiveSessionsChangedListener(sessionsChangedListener, cn)
            attachToControllers(sm.getActiveSessions(cn))
        } catch (_: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        cleanupControllers()
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Not needed; MediaSessionManager handles active YouTube playback directly.
    }

    private fun attachToControllers(controllers: List<MediaController>) {
        cleanupControllers()
        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            if (!pkg.contains("youtube", ignoreCase = true)) continue

            inspectMetadata(controller.metadata)
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    inspectMetadata(metadata)
                }
            }
            controller.registerCallback(cb)
            trackedCallbacks[controller] = cb
        }
    }

    private fun inspectMetadata(metadata: MediaMetadata?) {
        if (metadata == null) return
        val channelName = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: return
        val clean = channelName.trim()
        if (clean.length < 2 || clean.equals("YouTube", ignoreCase = true)) return

        val now = System.currentTimeMillis()
        // Debounce duplicate metadata updates for the same video/channel within 45s
        if (clean.equals(lastRecordedChannel, ignoreCase = true) && (now - lastRecordedAtMs) < 45_000L) {
            return
        }
        lastRecordedChannel = clean
        lastRecordedAtMs = now

        val habits = HabitEngine(applicationContext)
        val prefs = BarePrefs(applicationContext)
        if (!prefs.smartHabitsEnabled) return

        val count = habits.recordWatchedYouTubeChannel(clean)
        // Once a channel is watched >= 2 times, auto-resolve its UC channel ID and add to tracked list
        if (count >= 2 && prefs.getTrackedChannels().none { it.name.equals(clean, ignoreCase = true) }) {
            YouTubeFeedManager.resolveChannelByNameAsync(clean) { resolved ->
                if (resolved != null) {
                    prefs.addTrackedChannel(resolved)
                }
            }
        }
    }

    private fun cleanupControllers() {
        for ((controller, cb) in trackedCallbacks) {
            try {
                controller.unregisterCallback(cb)
            } catch (_: Exception) {
            }
        }
        trackedCallbacks.clear()
    }
}
