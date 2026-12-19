package com.bazzy.baretv

import android.content.Context
import org.json.JSONObject
import java.util.Calendar

enum class TimeSlot {
    MORNING,   // 06:00 - 11:59
    AFTERNOON, // 12:00 - 17:59
    EVENING,   // 18:00 - 21:59
    NIGHT;     // 22:00 - 05:59

    companion object {
        fun current(): TimeSlot {
            return when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
                in 6..11 -> MORNING
                in 12..17 -> AFTERNOON
                in 18..21 -> EVENING
                else -> NIGHT
            }
        }
    }
}

data class HabitStats(
    val totalLaunches: Int,
    val totalTransitions: Int,
    val discoveredChannels: Int
)

/**
 * 100% On-Device Routine & Transition Prediction Engine.
 * Never transmits any data off the device.
 *
 * Tracks:
 * 1) Time-slot app launch frequency (e.g., MORNING -> YouTube, EVENING -> Netflix)
 * 2) Directed app-to-app transitions per time slot (Markov chain: e.g., NIGHT: Netflix -> YouTube)
 */
class HabitEngine(context: Context) {
    private val prefs = context.getSharedPreferences("baretv_habits_v1", Context.MODE_PRIVATE)

    private var lastExitedPackage: String? = null
    private var lastExitedAtMs: Long = 0L

    /** Call whenever the user launches an app from BareTV */
    fun recordAppLaunch(packageName: String) {
        if (packageName.isBlank()) return
        val slot = TimeSlot.current().name

        // 1. Increment launch frequency for current time slot
        val launchMap = loadJsonMap("slot_launches")
        val slotObj = launchMap.optJSONObject(slot) ?: JSONObject()
        slotObj.put(packageName, slotObj.optInt(packageName, 0) + 1)
        launchMap.put(slot, slotObj)
        saveJsonMap("slot_launches", launchMap)

        // 2. If user recently returned from another app (< 120s), record directed transition A -> B
        val prev = lastExitedPackage
        val now = System.currentTimeMillis()
        if (prev != null && prev != packageName && (now - lastExitedAtMs) <= 120_000L) {
            val transMap = loadJsonMap("slot_transitions")
            val key = "$slot|$prev"
            val nextObj = transMap.optJSONObject(key) ?: JSONObject()
            nextObj.put(packageName, nextObj.optInt(packageName, 0) + 1)
            transMap.put(key, nextObj)
            saveJsonMap("slot_transitions", transMap)
        }
        lastExitedPackage = null
    }

    /** Call when the user returns to BareTV after using an app */
    fun markReturnedFromApp(packageName: String) {
        if (packageName.isBlank()) return
        lastExitedPackage = packageName
        lastExitedAtMs = System.currentTimeMillis()
    }

    /**
     * Predicts the best app to suggest on TV Boot/Wake (Flow 1) for the current time slot.
     * Falls back to overall top app, or null if not enough history yet.
     */
    fun predictBootApp(installedPackages: Set<String>): String? {
        val launchMap = loadJsonMap("slot_launches")
        val slot = TimeSlot.current().name

        val slotBest = pickTopPackage(launchMap.optJSONObject(slot), installedPackages, minCount = 1)
        if (slotBest != null) return slotBest

        // Fallback: aggregate across all slots
        val aggregate = JSONObject()
        val keys = launchMap.keys()
        while (keys.hasNext()) {
            val sObj = launchMap.optJSONObject(keys.next()) ?: continue
            val pkgs = sObj.keys()
            while (pkgs.hasNext()) {
                val p = pkgs.next()
                aggregate.put(p, aggregate.optInt(p, 0) + sObj.optInt(p, 0))
            }
        }
        return pickTopPackage(aggregate, installedPackages, minCount = 1)
    }

    /**
     * Predicts the next app the user usually opens right after exiting [fromPackage]
     * during the current time slot. Requires at least 2 occurrences and >= 50% confidence.
     */
    fun predictNextAppAfter(fromPackage: String, installedPackages: Set<String>): String? {
        val transMap = loadJsonMap("slot_transitions")
        val slot = TimeSlot.current().name
        val nextObj = transMap.optJSONObject("$slot|$fromPackage") ?: return null

        var bestPkg: String? = null
        var bestCount = 0
        var total = 0
        val keys = nextObj.keys()
        while (keys.hasNext()) {
            val pkg = keys.next()
            val c = nextObj.optInt(pkg, 0)
            total += c
            if (pkg in installedPackages && pkg != fromPackage && c > bestCount) {
                bestCount = c
                bestPkg = pkg
            }
        }
        val confidence = if (total > 0) bestCount.toFloat() / total.toFloat() else 0f
        return if (bestPkg != null && bestCount >= 2 && confidence >= 0.50f) bestPkg else null
    }

    /** Records a YouTube channel observed via MediaSession and returns total watch count */
    fun recordWatchedYouTubeChannel(channelName: String): Int {
        if (channelName.isBlank()) return 0
        val map = loadJsonMap("yt_watched_channels")
        val next = map.optInt(channelName, 0) + 1
        map.put(channelName, next)
        saveJsonMap("yt_watched_channels", map)
        return next
    }

    fun getTopWatchedYouTubeChannels(limit: Int = 5): List<Pair<String, Int>> {
        val map = loadJsonMap("yt_watched_channels")
        val list = mutableListOf<Pair<String, Int>>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            list.add(k to map.optInt(k, 0))
        }
        return list.sortedByDescending { it.second }.take(limit)
    }

    fun getStats(): HabitStats {
        var launches = 0
        val launchMap = loadJsonMap("slot_launches")
        val lk = launchMap.keys()
        while (lk.hasNext()) {
            val obj = launchMap.optJSONObject(lk.next()) ?: continue
            val pk = obj.keys()
            while (pk.hasNext()) launches += obj.optInt(pk.next(), 0)
        }

        var transitions = 0
        val transMap = loadJsonMap("slot_transitions")
        val tk = transMap.keys()
        while (tk.hasNext()) {
            val obj = transMap.optJSONObject(tk.next()) ?: continue
            val pk = obj.keys()
            while (pk.hasNext()) transitions += obj.optInt(pk.next(), 0)
        }

        val ytCount = loadJsonMap("yt_watched_channels").length()
        return HabitStats(launches, transitions, ytCount)
    }

    fun resetAll() {
        prefs.edit().clear().apply()
        lastExitedPackage = null
    }

    private fun pickTopPackage(obj: JSONObject?, installed: Set<String>, minCount: Int): String? {
        if (obj == null) return null
        var best: String? = null
        var max = 0
        val keys = obj.keys()
        while (keys.hasNext()) {
            val pkg = keys.next()
            val c = obj.optInt(pkg, 0)
            if (pkg in installed && c >= minCount && c > max) {
                max = c
                best = pkg
            }
        }
        return best
    }

    private fun loadJsonMap(key: String): JSONObject {
        val raw = prefs.getString(key, null) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveJsonMap(key: String, obj: JSONObject) {
        prefs.edit().putString(key, obj.toString()).apply()
    }
}
