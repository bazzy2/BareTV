package com.bazzy.baretv

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.regex.Pattern

data class YouTubeChannel(
    val name: String,
    val channelId: String
)

data class YouTubeVideo(
    val videoId: String,
    val title: String,
    val channelName: String,
    val publishedAtMs: Long,
    val thumbnailUrl: String,
    val isNew: Boolean,
    val relativeTime: String
)

object YouTubeFeedManager {
    private val executor = Executors.newFixedThreadPool(6)
    private const val NEW_THRESHOLD_MS = 48L * 60L * 60L * 1000L

    /** Resolves a YouTube @handle (e.g. "@mkbhd") or UC... ID into a YouTubeChannel */
    fun resolveHandleAsync(rawInput: String, onResult: (YouTubeChannel?) -> Unit) {
        val input = rawInput.trim()
        if (input.isBlank()) {
            onResult(null)
            return
        }
        executor.execute {
            if (input.startsWith("UC") && input.length >= 20) {
                onResult(YouTubeChannel(input, input))
                return@execute
            }
            val handle = if (input.startsWith("@")) input else "@$input"
            var conn: HttpURLConnection? = null
            try {
                val url = URL("https://www.youtube.com/$handle")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 7000
                    readTimeout = 7000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (conn.responseCode == 200) {
                    val html = conn.inputStream.bufferedReader().use { it.readText() }
                    val idMatcher = Pattern.compile("\"externalId\":\"(UC[a-zA-Z0-9_-]{22})\"").matcher(html)
                    val channelId = if (idMatcher.find()) idMatcher.group(1) else null
                    val titleMatcher = Pattern.compile("<title>(.*?)</title>").matcher(html)
                    val title = if (titleMatcher.find()) {
                        (titleMatcher.group(1) ?: handle).replace(" - YouTube", "").trim()
                    } else handle
                    if (!channelId.isNullOrBlank()) {
                        onResult(YouTubeChannel(title, channelId))
                        return@execute
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
            onResult(null)
        }
    }

    /** Automatically resolves a YouTube channel display name (from MediaSession) to its UC channel ID */
    fun resolveChannelByNameAsync(channelName: String, onResult: (YouTubeChannel?) -> Unit) {
        val clean = channelName.trim()
        if (clean.isBlank()) {
            onResult(null)
            return
        }
        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                val q = URLEncoder.encode(clean, "UTF-8")
                // sp=EgIQAg%3D%3D filters YouTube search results strictly to Channels
                val url = URL("https://www.youtube.com/results?search_query=$q&sp=EgIQAg%253D%253D")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 7000
                    readTimeout = 7000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (conn.responseCode == 200) {
                    val html = conn.inputStream.bufferedReader().use { it.readText() }
                    val m = Pattern.compile("\"channelId\":\"(UC[a-zA-Z0-9_-]{22})\"").matcher(html)
                    if (m.find()) {
                        val cid = m.group(1)
                        if (!cid.isNullOrBlank()) {
                            onResult(YouTubeChannel(clean, cid))
                            return@execute
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
            onResult(null)
        }
    }

    fun fetchLatestVideos(channels: List<YouTubeChannel>, onResult: (List<YouTubeVideo>) -> Unit) {
        if (channels.isEmpty()) {
            onResult(emptyList())
            return
        }
        executor.execute {
            val tasks = channels.map { ch -> Callable { fetchChannelRegularVideos(ch) } }
            val allVideos = mutableListOf<YouTubeVideo>()
            try {
                val futures = executor.invokeAll(tasks)
                for (f in futures) {
                    try {
                        allVideos.addAll(f.get())
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
            allVideos.sortByDescending { it.publishedAtMs }
            onResult(allVideos.take(14))
        }
    }

    private fun fetchChannelRegularVideos(channel: YouTubeChannel): List<YouTubeVideo> {
        val candidates = mutableListOf<YouTubeVideo>()
        val url = URL("https://www.youtube.com/feeds/videos.xml?channel_id=${channel.channelId}")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 7000
            readTimeout = 7000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        try {
            if (conn.responseCode != 200) return emptyList()
            conn.inputStream.use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")

                var eventType = parser.eventType
                var inEntry = false
                var videoId = ""
                var title = ""
                var published = ""
                var entryLink = ""
                val now = System.currentTimeMillis()

                while (eventType != XmlPullParser.END_DOCUMENT && candidates.size < 12) {
                    when (eventType) {
                        XmlPullParser.START_TAG -> when (parser.name) {
                            "entry" -> {
                                inEntry = true; videoId = ""; title = ""; published = ""; entryLink = ""
                            }
                            "yt:videoId" -> if (inEntry) videoId = readText(parser)
                            "title" -> if (inEntry) title = readText(parser)
                            "published" -> if (inEntry) published = readText(parser)
                            "link" -> if (inEntry) {
                                val href = parser.getAttributeValue(null, "href")
                                if (!href.isNullOrBlank()) entryLink = href
                            }
                        }
                        XmlPullParser.END_TAG -> if (parser.name == "entry" && inEntry) {
                            inEntry = false
                            val looksShort = entryLink.contains("/shorts/", true) || title.contains("#shorts", true)
                            if (videoId.isNotBlank() && title.isNotBlank() && !looksShort) {
                                val pubMs = parseIsoDate(published)
                                val age = (now - pubMs).coerceAtLeast(0L)
                                candidates.add(
                                    YouTubeVideo(
                                        videoId = videoId,
                                        title = title,
                                        channelName = channel.name,
                                        publishedAtMs = pubMs,
                                        thumbnailUrl = "https://i.ytimg.com/vi/$videoId/maxresdefault.jpg",
                                        isNew = pubMs > 0 && age <= NEW_THRESHOLD_MS,
                                        relativeTime = formatRelativeTime(age, pubMs)
                                    )
                                )
                            }
                        }
                    }
                    eventType = parser.next()
                }
            }
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }

        val regular = mutableListOf<YouTubeVideo>()
        for (v in candidates) {
            if (regular.size >= 4) break
            if (!isYouTubeShort(v.videoId)) regular.add(v)
        }
        return regular
    }

    private fun isYouTubeShort(videoId: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://www.youtube.com/shorts/$videoId").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "HEAD"
                connectTimeout = 3500
                readTimeout = 3500
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            conn.responseCode == 200
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun readText(parser: XmlPullParser): String {
        var result = ""
        if (parser.next() == XmlPullParser.TEXT) {
            result = parser.text ?: ""
            parser.nextTag()
        }
        return result.trim()
    }

    private fun parseIsoDate(raw: String): Long {
        if (raw.isBlank()) return 0L
        val normalized = raw.replace("Z", "+00:00")
        for (p in arrayOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ssZ", "yyyy-MM-dd'T'HH:mm:ss")) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val d = sdf.parse(normalized)
                if (d != null) return d.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun formatRelativeTime(ageMs: Long, pubMs: Long): String {
        if (pubMs <= 0L) return ""
        val isTr = Locale.getDefault().language == "tr"
        val minutes = ageMs / 60_000L
        val hours = minutes / 60L
        val days = hours / 24L
        return if (isTr) {
            when {
                minutes < 60 -> "${minutes.coerceAtLeast(1)} dk önce"
                hours < 24 -> "$hours saat önce"
                days == 1L -> "Dün"
                days < 7 -> "$days gün önce"
                days < 30 -> "${days / 7} hafta önce"
                else -> "${days / 30} ay önce"
            }
        } else {
            when {
                minutes < 60 -> "${minutes.coerceAtLeast(1)}m ago"
                hours < 24 -> "${hours}h ago"
                days == 1L -> "Yesterday"
                days < 7 -> "${days}d ago"
                days < 30 -> "${days / 7}w ago"
                else -> "${days / 30}mo ago"
            }
        }
    }
}
