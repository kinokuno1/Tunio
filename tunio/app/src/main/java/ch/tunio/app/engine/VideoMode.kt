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
    }

    fun set(on: Boolean? = null, height: Int? = null, subs: String? = null) {
        on?.let { this.on.value = it }
        height?.let { this.height.value = it }
        subs?.let { this.subs.value = it }
        prefs.edit().putBoolean("on", this.on.value).putInt("height", this.height.value).putString("subs", this.subs.value).apply()
    }

    fun download(t: Track) {
        if (!HomeServer.configured) {
            messages.tryEmit("Video downloads go through your home server: set it up in Settings.")
            return
        }
        scope.launch {
            try {
                making.value = Making(t.title, t.thumbnail, 0f, waiting = true)
                val body = buildJsonObject {
                    put("track", Parsing.json.encodeToJsonElement(Track.serializer(), t))
                    put("height", height.value)
                    put("subs", subs.value)
                }
                val id = ((call("POST", "/api/video", body.toString()) as JsonObject)["id"] as JsonPrimitive).content
                while (true) { // the server downloads and joins it; this can take a minute
                    delay(2500)
                    val st = call("GET", "/api/video/$id") as JsonObject
                    val state = (st["state"] as? JsonPrimitive)?.content
                    val p = (st["progress"] as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0f
                    making.value = Making(t.title, t.thumbnail, p.coerceIn(0f, 1f), waiting = state == "waiting" || state == "tools")
                    when ((st["state"] as? JsonPrimitive)?.content) {
                        "done" -> {
                            save("${HomeServer.address}/api/video/$id/file", (st["name"] as? JsonPrimitive)?.content ?: "${t.title}.mp4", t)
                            return@launch
                        }
                        "error" -> {
                            messages.tryEmit("Couldn't make the video: ${(st["error"] as? JsonPrimitive)?.content}")
                            return@launch
                        }
                    }
                }
            } catch (e: Throwable) {
                messages.tryEmit("Couldn't make the video: ${e.message ?: "the home server didn't answer"}")
            } finally {
                making.value = null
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

    private fun call(method: String, path: String, body: String? = null) = run {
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
            val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (c.responseCode == 404 && path == "/api/video") throw IllegalStateException("update your home server (install command) for videos")
            if (c.responseCode !in 200..299) throw IllegalStateException("the home server answered ${c.responseCode}")
            Parsing.json.parseToJsonElement(text)
        } finally {
            c.disconnect()
        }
    }
}
