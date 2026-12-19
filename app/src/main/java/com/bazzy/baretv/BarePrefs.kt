package com.bazzy.baretv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BarePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("baretv_prefs_v1", Context.MODE_PRIVATE)
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(value) = prefs.edit().putBoolean("onboarding_done", value).apply()

    var userName: String
        get() = prefs.getString("user_name", "")?.trim() ?: ""
        set(value) = prefs.edit().putString("user_name", value.trim()).apply()

    var ambientSoundEnabled: Boolean
        get() = prefs.getBoolean("sound_enabled", true)
        set(value) = prefs.edit().putBoolean("sound_enabled", value).apply()

    var smartHabitsEnabled: Boolean
        get() = prefs.getBoolean("habits_enabled", true)
        set(value) = prefs.edit().putBoolean("habits_enabled", value).apply()

    fun hasShownTransitionInSlotToday(slotName: String): Boolean {
        val key = "${dayFmt.format(Date())}_$slotName"
        return prefs.getString("last_transition_slot", "") == key
    }

    fun markTransitionShownInSlotToday(slotName: String) {
        val key = "${dayFmt.format(Date())}_$slotName"
        prefs.edit().putString("last_transition_slot", key).apply()
    }

    fun isVideoWatched(videoId: String): Boolean {
        val set = prefs.getStringSet("watched_videos", emptySet()) ?: emptySet()
        return set.contains(videoId)
    }

    fun markVideoWatched(videoId: String) {
        val current = prefs.getStringSet("watched_videos", emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(videoId)
        val trimmed = if (current.size > 200) current.toList().takeLast(200).toSet() else current
        prefs.edit().putStringSet("watched_videos", trimmed).apply()
    }

    fun getTrackedChannels(): List<YouTubeChannel> {
        val raw = prefs.getString("tracked_channels", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<YouTubeChannel>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val name = o.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) {
                    list.add(YouTubeChannel(name, id))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addTrackedChannel(channel: YouTubeChannel) {
        val current = getTrackedChannels().toMutableList()
        if (current.any { it.channelId == channel.channelId }) return
        current.add(channel)
        saveTrackedChannels(current)
    }

    fun saveTrackedChannels(channels: List<YouTubeChannel>) {
        val arr = JSONArray()
        for (c in channels) {
            val o = JSONObject()
            o.put("name", c.name)
            o.put("id", c.channelId)
            arr.put(o)
        }
        prefs.edit().putString("tracked_channels", arr.toString()).apply()
    }

    fun saveCachedVideos(videos: List<YouTubeVideo>) {
        if (videos.isEmpty()) return
        try {
            val arr = JSONArray()
            for (v in videos) {
                val obj = JSONObject()
                obj.put("id", v.videoId)
                obj.put("title", v.title)
                obj.put("ch", v.channelName)
                obj.put("pub", v.publishedAtMs)
                obj.put("thumb", v.thumbnailUrl)
                obj.put("isNew", v.isNew)
                obj.put("rel", v.relativeTime)
                arr.put(obj)
            }
            prefs.edit().putString("cached_yt_videos", arr.toString()).apply()
        } catch (_: Exception) {
        }
    }

    fun loadCachedVideos(): List<YouTubeVideo> {
        val raw = prefs.getString("cached_yt_videos", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<YouTubeVideo>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    YouTubeVideo(
                        videoId = o.optString("id"),
                        title = o.optString("title"),
                        channelName = o.optString("ch"),
                        publishedAtMs = o.optLong("pub", 0L),
                        thumbnailUrl = o.optString("thumb"),
                        isNew = o.optBoolean("isNew", false),
                        relativeTime = o.optString("rel")
                    )
                )
            }
            list.filter { it.videoId.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
