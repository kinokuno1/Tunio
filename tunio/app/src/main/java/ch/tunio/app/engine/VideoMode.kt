package ch.tunio.app.engine

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import ch.tunio.app.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/**
 * Video mode (Settings): "Download video" on songs. The home server makes the MP4 (resolution and subtitles from
 * Settings; it has ffmpeg to join picture and sound), then the phone saves it in Movies/Tunio.
 */
object VideoMode {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    val on = MutableStateFlow(false)
    val height = MutableStateFlow(720)
    val subs = MutableStateFlow("")
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** The video the home server is making now (step 1 of 2; step 2 is the phone downloading it). */
    data class Making(val title: String, val thumbnail: String?, val progress: Float, val waiting: Boolean)
    val making = MutableStateFlow<Making?>(null)

    val heights = listOf(360, 480, 720, 1080, 1440, 2160)
    val subtitleChoices = listOf("" to "Off", "auto" to "Video's language", "en" to "English", "fr" to "French",
        "de" to "German", "es" to "Spanish", "it" to "Italian", "pt" to "Portuguese")

    private val prefs get() = app.getSharedPreferences("video", 0)

    fun init(context: Context) {
        app = context.applicationContext
        on.value = prefs.getBoolean("on", false)
        height.value = prefs.getInt("height", 720)
        subs.value = prefs.getString("subs", "") ?: ""
        loadPending()
    }

    fun set(on: Boolean? = null, height: Int? = null, subs: String? = null) {
        on?.let { this.on.value = it }
        height?.let { this.height.value = it }
        subs?.let { this.subs.value = it }
        prefs.edit().putBoolean("on", this.on.value).putInt("height", this.height.value).putString("subs", this.subs.value).apply()
    }

    /**
     * Videos waiting to be made (kept on disk, so they survive the app being closed). One is made at a time, in
     * [VideoService] so it keeps going in the background, and network drops only pause it, they never end it.
     */
    private data class Pending(val track: Track, val height: Int, val subs: String, val jobId: String? = null)
    val pendingCount = MutableStateFlow(0)
    private val pending = mutableListOf<Pending>()
    private var worker: kotlinx.coroutines.Job? = null

    private fun savePending() {
        val arr = org.json.JSONArray()
        synchronized(pending) {
            pending.forEach {
                arr.put(org.json.JSONObject()
                    .put("track", Parsing.json.encodeToString(Track.serializer(), it.track))
                    .put("height", it.height).put("subs", it.subs).put("job", it.jobId ?: ""))
            }
            pendingCount.value = pending.size
        }
        prefs.edit().putString("pending", arr.toString()).apply()
    }

    private fun loadPending() {
        val arr = runCatching { org.json.JSONArray(prefs.getString("pending", "[]")) }.getOrNull() ?: return
        synchronized(pending) {
            pending.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val t = runCatching { Parsing.json.decodeFromString(Track.serializer(), o.getString("track")) }.getOrNull() ?: continue
                pending += Pending(t, o.optInt("height", 720), o.optString("subs"), o.optString("job").ifBlank { null })
            }
            pendingCount.value = pending.size
        }
    }

    fun download(t: Track) {
        if (!HomeServer.configured) {
            messages.tryEmit("Video downloads go through your home server: set it up in Settings.")
            return
        }
        synchronized(pending) {
            if (pending.any { it.track.id == t.id }) return
            pending += Pending(t, height.value, subs.value)
        }
        savePending()
        messages.tryEmit("The video of \"${t.title}\" will download in the background")
        resume()
    }

    /** Starts (or continues after a restart) making the waiting videos. */
    fun resume() {
        if (pendingCount.value == 0 || worker?.isActive == true) return
        VideoService.start(app)
        worker = scope.launch {
            while (true) {
                val next = synchronized(pending) { pending.firstOrNull() } ?: break
                val ok = runCatching { make(next) }
                ok.exceptionOrNull()?.let { if (it !is kotlinx.coroutines.CancellationException) messages.tryEmit("Couldn't make the video: ${it.message}") }
                synchronized(pending) { pending.removeAll { it.track.id == next.track.id } }
                savePending()
                making.value = null
            }
        }
    }

    /** Stops the video being made and the ones waiting, and the phone downloads of finished videos. */
    fun cancel() {
        worker?.cancel()
        worker = null
        synchronized(pending) { pending.clear() }
        savePending()
        making.value = null
        scope.launch { OfflineVideos.cancelRunning(app) }
    }

    /** Thrown for answers that won't get better by retrying (the server said no). */
    private class Refused(msg: String) : Exception(msg)

    /** Runs [block] until it works; network problems (Wi-Fi drop, server restarting) just wait and try again. */
    private suspend fun <T> retrying(block: () -> T): T {
        var wait = 2_000L
        while (true) {
            try {
                return block()
            } catch (e: Refused) {
                throw e
            } catch (e: java.io.IOException) {
                delay(wait)
                wait = (wait * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun make(job: Pending) {
        val t = job.track
        var id = job.jobId
        making.value = Making(t.title, t.thumbnail, 0f, waiting = true)
        while (true) {
            if (id == null) {
                val body = buildJsonObject {
                    put("track", Parsing.json.encodeToJsonElement(Track.serializer(), t))
                    put("height", job.height)
                    put("subs", job.subs)
                }
                id = ((retrying { call("POST", "/api/video", body.toString()) } as JsonObject)["id"] as JsonPrimitive).content
                synchronized(pending) { pending.replaceAll { if (it.track.id == t.id) it.copy(jobId = id) else it } }
                savePending()
            }
            delay(2500)
            val st = retrying { call("GET", "/api/video/$id", allowMissing = true) } as JsonObject
            if (st["missing"] != null) { id = null; continue } // the server restarted and forgot it: ask again
            val state = (st["state"] as? JsonPrimitive)?.content
            val p = (st["progress"] as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0f
            making.value = Making(t.title, t.thumbnail, p.coerceIn(0f, 1f), waiting = state == "waiting" || state == "tools")
            when (state) {
                "done" -> {
                    save("${HomeServer.address}/api/video/$id/file", (st["name"] as? JsonPrimitive)?.content ?: "${t.title}.mp4", t)
                    return
                }
                "error" -> throw Refused((st["error"] as? JsonPrimitive)?.content ?: "the server couldn't make it")
            }
        }
    }

    /** Android's own downloader saves it (with a notification) where the gallery and file apps find it. */
    private fun save(url: String, name: String, t: Track) {
        val dm = app.getSystemService(DownloadManager::class.java) ?: return
        val req = DownloadManager.Request(Uri.parse(url))
            .addRequestHeader("Authorization", "Bearer ${HomeServer.password}")
            .setTitle(name.removeSuffix(".mp4"))
            .setMimeType("video/mp4")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "Tunio/${name.replace(Regex("[\\\\/:*?\"<>|]"), " ")}")
        OfflineVideos.remember(app, dm.enqueue(req), t)
    }

    private fun call(method: String, path: String, body: String? = null, allowMissing: Boolean = false): kotlinx.serialization.json.JsonElement {
        val c = URL(HomeServer.address + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("Authorization", "Bearer ${HomeServer.password}")
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code == 404 && path == "/api/video") throw Refused("update your home server (install command) for videos")
            if (code == 404 && allowMissing) return buildJsonObject { put("missing", true) }
            if (code == 401) throw Refused("wrong home server password")
            if (code >= 500 || code == 429) throw java.io.IOException("the home server answered $code") // try again later
            if (code !in 200..299) throw Refused("the home server answered $code")
            return Parsing.json.parseToJsonElement(text)
        } finally {
            c.disconnect()
        }
    }
}
