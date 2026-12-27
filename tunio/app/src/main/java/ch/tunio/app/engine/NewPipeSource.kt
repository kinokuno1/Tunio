package ch.tunio.app.engine

import android.util.Log
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube audio addresses found inside the app with NewPipeExtractor (the Android equivalent of YouTubeKit): no Python,
 * usually well under a second. yt-dlp and the home server stay as backups.
 */
object NewPipeSource {
    private const val TAG = "NewPipeSource"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile private var ready = false

    /** Songs whose NewPipe address failed to play: they use the other sources next time. */
    val failed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun init() {
        if (ready) return
        synchronized(this) {
            if (!ready) {
                NewPipe.init(Http)
                ready = true
            }
        }
    }

    fun handles(url: String) = "youtube.com" in url || "youtu.be" in url

    /** The best audio-only stream of a YouTube video (blocking: call it off the main thread). Null if none. */
    fun audio(url: String): ch.tunio.app.data.StreamInfo? = try {
        init()
        val info = org.schabi.newpipe.extractor.stream.StreamInfo.getInfo(ServiceList.YouTube, url)
        val best = info.audioStreams
            .filter { it.isUrl && it.content.isNotBlank() }
            .maxByOrNull { it.averageBitrate }
        best?.let { ch.tunio.app.data.StreamInfo(it.content, mapOf("User-Agent" to UA)) }
    } catch (e: Throwable) {
        Log.w(TAG, "no stream for $url", e)
        null
    }

    /** NewPipe's network access, with plain HttpURLConnection. */
    private object Http : Downloader() {
        override fun execute(request: Request): Response {
            val c = URL(request.url()).openConnection() as HttpURLConnection
            try {
                c.requestMethod = request.httpMethod()
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", UA)
                request.headers().forEach { (k, values) -> values.forEach { v -> c.addRequestProperty(k, v) } }
                request.dataToSend()?.let { body ->
                    c.doOutput = true
                    c.outputStream.use { it.write(body) }
                }
                val code = c.responseCode
                val body = (if (code in 200..399) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                val headers = c.headerFields.filterKeys { it != null }.mapValues { it.value.toList() }
                return Response(code, c.responseMessage ?: "", headers, body, c.url.toString())
            } finally {
                c.disconnect()
            }
        }
    }
}
