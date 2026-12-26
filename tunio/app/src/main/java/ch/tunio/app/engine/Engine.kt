package ch.tunio.app.engine

import android.content.Context
import android.util.Log
import ch.tunio.app.data.Source
import ch.tunio.app.data.StreamInfo
import ch.tunio.app.data.Track
import ch.tunio.app.data.TrackList
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

sealed interface EngineStatus {
    data object Starting : EngineStatus
    data object Updating : EngineStatus
    data object Ready : EngineStatus
    data class Failed(val message: String) : EngineStatus
}

/** Thin wrapper around yt-dlp (via youtubedl-android). Every call is a separate yt-dlp process. */
object Engine {
    private const val TAG = "TunioEngine"
    private const val PREFS = "engine"
    private const val KEY_LAST_UPDATE = "last_update"
    private const val KEY_EXTRA_ARGS = "extra_args"

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var ready = CompletableDeferred<Unit>()
    private val active = AtomicInteger(0)

    val status = MutableStateFlow<EngineStatus>(EngineStatus.Starting)
    val version = MutableStateFlow<String?>(null)

    var extraArgs: String
        get() = app.getSharedPreferences(PREFS, 0).getString(KEY_EXTRA_ARGS, "").orEmpty()
        set(v) { app.getSharedPreferences(PREFS, 0).edit().putString(KEY_EXTRA_ARGS, v.trim()).apply() }

    fun start(context: Context) {
        app = context.applicationContext
        if (status.value == EngineStatus.Ready) return
        status.value = EngineStatus.Starting
        ready = CompletableDeferred()
        scope.launch {
            try {
                YoutubeDL.init(app)
                FFmpeg.init(app)
                version.value = YoutubeDL.versionName(app) ?: YoutubeDL.version(app)
                val last = app.getSharedPreferences(PREFS, 0).getLong(KEY_LAST_UPDATE, 0)
                if (last == 0L) {
                    // Very first launch: the yt-dlp inside the APK may be too old for YouTube, so update first.
                    status.value = EngineStatus.Updating
                    withTimeoutOrNull(60_000) { runCatching { doUpdate() } }
                }
                status.value = EngineStatus.Ready
                ready.complete(Unit)
                // With a home server, the server searches and fetches songs, so Python + yt-dlp aren't loaded at
                // startup (faster launch, less battery); they start only if the phone needs them (server offline).
                // Without one, load them now so the first search/song doesn't wait.
                if (!HomeServer.configured) PyWorker.warmUp()
                // Daily refresh in the background (doesn't block searching or playing any more).
                if (!HomeServer.configured && last != 0L && System.currentTimeMillis() - last > 24L * 3600 * 1000) {
                    legacyUpdating = true
                    try {
                        while (active.get() > 0) delay(500)
                        withTimeoutOrNull(90_000) { runCatching { doUpdate() } }
                    } finally {
                        legacyUpdating = false
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "init failed", e)
                status.value = EngineStatus.Failed(e.message ?: e.toString())
                ready.complete(Unit)
            }
        }
    }

    /** True while yt-dlp's file is being replaced: one-off yt-dlp processes wait (the worker uses its own copy). */
    @Volatile private var legacyUpdating = false

    private fun doUpdate(): String {
        val result = YoutubeDL.updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
        if (result == YoutubeDL.UpdateStatus.DONE) PyWorker.restartWhenIdle = true
        app.getSharedPreferences(PREFS, 0).edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
        version.value = YoutubeDL.versionName(app) ?: YoutubeDL.version(app)
        return if (result == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "yt-dlp is already up to date" else "yt-dlp updated to ${version.value}"
    }

    /** Manual update from Settings. Waits for running yt-dlp processes to finish first. */
    suspend fun update(): String = withContext(Dispatchers.IO) {
        ready.await()
        status.value = EngineStatus.Updating
        try {
            while (active.get() > 0) delay(300)
            doUpdate()
        } finally {
            status.value = EngineStatus.Ready
        }
    }

    private fun splitArgs(s: String): List<String> =
        Regex("\"([^\"]*)\"|'([^']*)'|(\\S+)").findAll(s).map { m ->
            m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
        }.toList()

    private suspend fun run(request: YoutubeDLRequest, onProgress: ((Float) -> Unit)? = null): YoutubeDLResponse {
        ready.await()
        (status.value as? EngineStatus.Failed)?.let { throw IllegalStateException("Engine failed to start: ${it.message}") }
        while (status.value == EngineStatus.Updating || legacyUpdating) delay(300)
        // youtubedl-android disables yt-dlp's cache unless a dir is given. The cache holds YouTube's
        // pre-processed player code; without it every song re-downloads (~2 MB) and re-runs it in QuickJS.
        if (!request.hasOption("--cache-dir")) request.addOption("--cache-dir", File(app.filesDir, "ytdlp-cache").absolutePath)
        extraArgs.takeIf { it.isNotBlank() }?.let { request.addCommands(splitArgs(it)) }
        val pid = UUID.randomUUID().toString()
        val callback: (Float, Long, String) -> Unit = { progress, _, _ -> onProgress?.invoke(progress) }
        return coroutineScope {
            val job = async(Dispatchers.IO) {
                active.incrementAndGet()
                try {
                    YoutubeDL.execute(request, pid, callback)
                } finally {
                    active.decrementAndGet()
                }
            }
            try {
                job.await()
            } catch (e: CancellationException) {
                YoutubeDL.destroyProcessById(pid)
                throw e
            }
        }
    }

    /**
     * Runs [block] in the long-lived yt-dlp worker when possible. Returns null (-> use a one-off yt-dlp process)
     * if the worker isn't usable on this phone or custom yt-dlp options are set in Settings.
     */
    private suspend fun <T> viaWorker(block: suspend () -> T): T? {
        if (!PyWorker.available || extraArgs.isNotBlank()) return null
        ready.await()
        if (status.value is EngineStatus.Failed) return null
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!PyWorker.available) null else throw e
        }
    }

    // Recent searches are remembered for 10 minutes: going back to results or switching tabs is instant.
    private val searchCache = object : LinkedHashMap<String, Pair<List<Track>, Long>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<List<Track>, Long>>?) = size > 30
    }

    suspend fun search(source: Source, query: String, count: Int = 25): List<Track> {
        val key = "$source|$count|${query.trim().lowercase()}"
        synchronized(searchCache) { searchCache[key] }?.let { (r, at) -> if (System.currentTimeMillis() - at < 600_000) return r }
        val result = searchUncached(source, query, count)
        synchronized(searchCache) { searchCache[key] = result to System.currentTimeMillis() }
        return result
    }

    private suspend fun searchUncached(source: Source, query: String, count: Int): List<Track> {
        val prefix = if (source == Source.SOUNDCLOUD) "scsearch$count:" else "ytsearch$count:"
        val fallback = if (source == Source.SOUNDCLOUD) Source.SOUNDCLOUD else Source.YOUTUBE
        HomeServer.flat(prefix + query)?.let { return Parsing.parseResult(it, fallback).tracks }
        viaWorker { PyWorker.call("flat", mapOf("url" to prefix + query)) }?.let { return Parsing.parseResult(it, fallback).tracks }
        return legacySearch(source, query, count)
    }

    private suspend fun legacySearch(source: Source, query: String, count: Int = 25): List<Track> {
        val prefix = when (source) {
            Source.SOUNDCLOUD -> "scsearch$count:"
            else -> "ytsearch$count:"
        }
        val req = YoutubeDLRequest(prefix + query)
            .addOption("--flat-playlist")
            .addOption("-J")
        val out = run(req).out
        return Parsing.parseResult(out, if (source == Source.SOUNDCLOUD) Source.SOUNDCLOUD else Source.YOUTUBE).tracks
    }

    /** Turns any supported link (YouTube/SoundCloud/TikTok/Spotify, single or playlist) into tracks. */
    suspend fun resolveLink(url: String): TrackList {
        if (Spotify.isSpotify(url) || SpotifyJson.trackIds(url).isNotEmpty()) return Spotify.resolveAny(url)
        val out = HomeServer.flat(url)
            ?: viaWorker { PyWorker.call("flat", mapOf("url" to url)) }
            ?: run(YoutubeDLRequest(url).addOption("--flat-playlist").addOption("-J")).out
        val result = Parsing.parseResult(out, Parsing.sourceOf(url))
        return if (result.sourceUrl == null) result.copy(sourceUrl = url) else result
    }

    /**
     * Songs similar to [track], like Spotify's autoplay: YouTube's own "Mix" for that song
     * (https://www.youtube.com/watch?v=ID&list=RDID). Non-YouTube songs are first looked up on YouTube.
     */
    suspend fun similar(track: Track, exclude: Collection<Track>, max: Int = 10): List<Track> {
        val id = Parsing.youtubeId(track)
            ?: Parsing.youtubeId(search(Source.YOUTUBE, track.searchQuery, count = 1).firstOrNull() ?: return emptyList())
            ?: return emptyList()
        val mixUrl = "https://www.youtube.com/watch?v=$id&list=RD$id"
        val out = HomeServer.flat(mixUrl, "1:40")
            ?: viaWorker { PyWorker.call("flat", mapOf("url" to mixUrl, "items" to "1:40")) }
            ?: run(YoutubeDLRequest(mixUrl).addOption("--flat-playlist").addOption("-J").addOption("--playlist-items", "1:40")).out
        val mix = Parsing.parseResult(out, Source.YOUTUBE).tracks
        return Parsing.pickSimilar(mix, exclude + track, max)
    }

    /** Finds the YouTube upload that best matches a Spotify track. */
    suspend fun matchOnYouTube(track: Track): Track {
        val candidates = search(Source.YOUTUBE, track.searchQuery + " audio", count = 6)
        return Matching.pick(candidates, track) ?: error("No YouTube match for ${track.searchQuery}")
    }

    /**
     * Asks yt-dlp only *where* the best audio is (no download), so playback can start right away.
     * Returns null when the audio is not a plain HTTP file (e.g. HLS-only SoundCloud tracks).
     */
    suspend fun streamInfo(target: String): StreamInfo? {
        viaWorker { PyWorker.call("stream", mapOf("url" to target)) }?.let { return Parsing.streamInfo(it) }
        val req = YoutubeDLRequest(target)
            .addOption("-f", "ba/b")
            .addOption("-j")
            .addOption("--no-playlist")
            .addOption("--playlist-items", "1")
        return Parsing.streamInfo(run(req).out)
    }

    /**
     * Downloads the best audio of [target] into [dir] as `<key>.<ext>` and returns the file. From the home server
     * when it's reachable (fast, and it keeps a copy), otherwise with the phone's own yt-dlp.
     */
    suspend fun downloadAudio(target: String, dir: File, key: String, onProgress: (Float) -> Unit, track: Track? = null): File {
        dir.mkdirs()
        HomeServer.download(target, track ?: Track(key, Source.OTHER, key), dir, key, onProgress)?.let { return it }
        val workerResult = try {
            viaWorker { PyWorker.call("download", mapOf("url" to target, "outtmpl" to File(dir, "$key.%(ext)s").absolutePath)) { onProgress(it * 100f) } }
        } catch (e: Throwable) {
            cleanup(dir, key)
            throw e
        }
        if (workerResult != null) {
            return findAudio(dir, key) ?: throw IllegalStateException("yt-dlp finished but no audio file was written")
        }
        val req = YoutubeDLRequest(target)
            .addOption("-f", "bestaudio/best")
            .addOption("-x")
            .addOption("--no-playlist")
            .addOption("--playlist-items", "1")
            .addOption("--no-mtime")
            .addOption("--no-continue")
            .addOption("-o", File(dir, "$key.%(ext)s").absolutePath)
        try {
            run(req, onProgress)
        } catch (e: Throwable) {
            cleanup(dir, key)
            throw e
        }
        return findAudio(dir, key) ?: throw IllegalStateException("yt-dlp finished but no audio file was written")
    }

    private val partialExt = setOf("part", "ytdl", "temp", "tmp", "webp", "jpg", "png", "json")

    fun findAudio(dir: File, key: String): File? =
        dir.listFiles { f -> f.isFile && f.name.startsWith("$key.") && f.extension.lowercase() !in partialExt && !f.name.contains(".part") }
            ?.maxByOrNull { it.length() }

    private fun cleanup(dir: File, key: String) {
        dir.listFiles { f -> f.name.startsWith("$key.") }?.forEach { it.delete() }
    }
}
