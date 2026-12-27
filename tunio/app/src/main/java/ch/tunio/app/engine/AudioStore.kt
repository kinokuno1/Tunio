package ch.tunio.app.engine

import android.content.Context
import android.os.Environment
import ch.tunio.app.data.Library
import ch.tunio.app.data.Source
import ch.tunio.app.data.StreamInfo
import ch.tunio.app.data.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Where audio lives on the phone.
 * - cache: songs fetched for playback (auto-trimmed, may be deleted by Android)
 * - offline: songs you chose to download; kept until you remove them
 * Playback always plays a local file, so anything that has been played once replays instantly.
 */
object AudioStore {
    private const val CACHE_LIMIT = 600L * 1024 * 1024

    lateinit var offlineDir: File
        private set
    lateinit var cacheDir: File
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val inflight = mutableMapOf<String, Deferred<File>>()
    private val limiter = Semaphore(2)

    /** Track ids saved for offline listening. */
    val offline = MutableStateFlow<Set<String>>(emptySet())
    /** Track id -> download progress 0..1 (or -1 while still looking it up). */
    val progress = MutableStateFlow<Map<String, Float>>(emptyMap())

    fun init(context: Context) {
        app = context.applicationContext
        offlineDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "music"), "offline").apply { mkdirs() }
        cacheDir = File(context.cacheDir, "audio").apply { mkdirs() }
        offline.value = offlineDir.listFiles()?.filter { it.isFile && !it.name.contains(".part") }?.map { it.name.substringBeforeLast('.') }?.toSet().orEmpty()
        Covers.init(context)
        // Songs downloaded before covers were saved: save theirs now, quietly.
        scope.launch {
            kotlinx.coroutines.delay(5_000)
            offline.value.forEach { id -> Covers.save(ch.tunio.app.data.Library.track(id)?.thumbnail) }
        }
    }

    fun isOffline(id: String) = id in offline.value

    fun localFile(track: Track): File? =
        Engine.findAudio(offlineDir, track.id) ?: Engine.findAudio(cacheDir, track.id)?.also { it.setLastModified(System.currentTimeMillis()) }

    /** Returns a playable local file for [track], downloading it to the cache if needed. */
    suspend fun ensure(track: Track): File {
        localFile(track)?.let { return it }
        val d = lock.withLock {
            inflight[track.id] ?: scope.async { fetch(track) }.also { job ->
                inflight[track.id] = job
                job.invokeOnCompletion { scope.launch { lock.withLock { inflight.remove(track.id) } } }
            }
        }
        return d.await()
    }

    /** The URL yt-dlp should use for [track]; Spotify songs get matched to YouTube once (and remembered). */
    private suspend fun target(track: Track): String {
        (Library.track(track.id)?.downloadTarget ?: track.downloadTarget)?.let { return it }
        if (track.source != Source.SPOTIFY) error("Nothing to download for ${track.title}")
        val match = Engine.matchOnYouTube(track).url ?: error("No YouTube match for ${track.title}")
        Library.updateTrack((Library.track(track.id) ?: track).copy(matchedUrl = match))
        return match
    }

    private val streams = java.util.concurrent.ConcurrentHashMap<String, Pair<StreamInfo, Long>>()

    fun forgetStream(id: String) { streams.remove(id) }

    /** Songs playing from a NewPipe address (if that fails, the home server or yt-dlp takes over). */
    val servedDirect: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** NewPipe's address for [track] (reused for 3 hours, like yt-dlp's). */
    private fun newPipeStream(track: Track, target: String): suspend () -> StreamInfo? = {
        streams[track.id]?.takeIf { (_, at) -> System.currentTimeMillis() - at < 3 * 3600_000L }?.first
            ?: withContext(Dispatchers.IO) { NewPipeSource.audio(target) }?.also { streams[track.id] = it to System.currentTimeMillis() }
    }

    /** Songs the player is streaming from the home server (if that fails mid-song, the phone takes over). */
    val servedByHome: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * A URL to stream [track] from right away, or null if it has to be downloaded first.
     * YouTube URLs expire after ~6 h, so they are reused for 3 h at most.
     */
    suspend fun stream(track: Track, quiet: Boolean = false): StreamInfo? {
        if (HomeServer.usable()) {
            if (!quiet) setProgress(track.id, -1f)
            try {
                val target = target(track)
                // Ask both at once: NewPipe (in the app) and the home server; play whichever is ready first. A song the
                // server keeps wins in a blink; for a new one NewPipe usually wins, and the server still keeps a copy.
                val direct = if (NewPipeSource.handles(target) && track.id !in NewPipeSource.failed) newPipeStream(track, target) else null
                // Both run on their own (not waited for): the slower one is just ignored.
                val server = scope.async { if (HomeServer.ready(target, track)) HomeServer.audio(target, track) else null }
                val phone = scope.async { direct?.invoke() }
                var winner = kotlinx.coroutines.selects.select<Pair<String, StreamInfo>?> {
                    server.onAwait { info -> info?.let { "server" to it } }
                    phone.onAwait { info -> info?.let { "phone" to it } }
                }
                if (winner == null) { // the first one had nothing: wait for the other
                    winner = if (server.isCompleted) phone.await()?.let { "phone" to it } else server.await()?.let { "server" to it }
                }
                server.cancel()
                phone.cancel()
                if (winner != null) {
                    if (winner.first == "server") { servedByHome.add(track.id); servedDirect.remove(track.id) }
                    else { servedByHome.remove(track.id); servedDirect.add(track.id) }
                    return winner.second
                }
            } finally {
                progress.update { it - track.id }
            }
        }
        servedByHome.remove(track.id)
        if (track.source == Source.TIKTOK || track.source == Source.OTHER) return null
        streams[track.id]?.let { (info, at) -> if (System.currentTimeMillis() - at < 3 * 3600_000L) return info }
        if (!quiet) setProgress(track.id, -1f)
        try {
            val target = target(track)
            // NewPipe first (in the app, fast); yt-dlp if it can't.
            if (NewPipeSource.handles(target) && track.id !in NewPipeSource.failed) {
                newPipeStream(track, target)()?.let { servedDirect.add(track.id); return it }
            }
            servedDirect.remove(track.id)
            val info = Engine.streamInfo(target) ?: return null
            streams[track.id] = info to System.currentTimeMillis()
            return info
        } finally {
            progress.update { it - track.id }
        }
    }

    /**
     * Speculative loading: while you look at results, quietly find the audio of the first few songs (and match
     * Spotify songs on YouTube), so tapping one starts almost instantly. At most 2 at a time, cheap metadata only.
     */
    private val warmLimiter = Semaphore(2)

    fun prepareAhead(tracks: List<Track>, count: Int = 2) {
        val todo = tracks.take(count).filter { localFile(it) == null && !streams.containsKey(it.id) }
        if (todo.isEmpty()) return
        scope.launch {
            if (HomeServer.usable()) {
                // The home server fetches (and keeps) them; the phone only matches Spotify songs if needed.
                HomeServer.warm(todo.mapNotNull { t -> warmLimiter.withPermit { runCatching { target(t) }.getOrNull() } })
            } else {
                todo.forEach { t -> launch { warmLimiter.withPermit { runCatching { stream(t, quiet = true) } } } }
            }
        }
    }

    private suspend fun fetch(track: Track): File {
        setProgress(track.id, -1f)
        try {
            val target = target(track)
            val file = Engine.downloadAudio(target, cacheDir, track.id, { p -> setProgress(track.id, (p / 100f).coerceIn(0f, 1f)) }, track)
            trimCache()
            return file
        } finally {
            progress.update { it - track.id }
        }
    }

    private fun setProgress(id: String, p: Float) = progress.update { it + (id to p) }

    /** Keeps [track] on the phone for offline listening. */
    suspend fun download(track: Track) {
        Library.remember(track)
        val f = ensure(track)
        withContext(Dispatchers.IO) {
            if (f.parentFile != offlineDir) {
                val dest = File(offlineDir, f.name)
                f.copyTo(dest, overwrite = true)
                f.delete()
            }
        }
        offline.update { it + track.id }
        scope.launch { Covers.save(Library.track(track.id)?.thumbnail ?: track.thumbnail) }
    }

    /** Progress of the offline download queue (what the notification shows). */
    data class Queue(val total: Int = 0, val done: Int = 0, val failed: Int = 0, val current: String? = null, val currentId: String? = null) {
        val pending: Int get() = total - done - failed
    }

    val queue = MutableStateFlow(Queue())
    private val queued = mutableSetOf<String>()
    private lateinit var app: Context

    /** Called with a message when a queued download fails (shown as a snackbar). */
    var onFailure: ((String) -> Unit)? = null

    /**
     * Offline downloads (one song or a whole playlist). They run 2 at a time inside [DownloadService], a
     * foreground service, so they keep going when you leave the app or lock the phone.
     */
    fun downloadAll(tracks: List<Track>) {
        val fresh = synchronized(queued) {
            tracks.filter { !isOffline(it.id) && queued.add(it.id) }
        }
        if (fresh.isEmpty()) return
        fresh.forEach { Library.remember(it) }
        queue.update { q -> (if (q.pending == 0) Queue() else q).let { it.copy(total = it.total + fresh.size) } }
        DownloadService.start(app)
        fresh.forEach { t ->
            val job = scope.launch {
                limiter.withPermit {
                    queue.update { it.copy(current = t.title, currentId = t.id) }
                    val result = runCatching { download(t) }
                    synchronized(queued) { queued.remove(t.id) }
                    queue.update { if (result.isSuccess) it.copy(done = it.done + 1) else it.copy(failed = it.failed + 1) }
                    result.exceptionOrNull()?.let { e ->
                        if (e !is kotlinx.coroutines.CancellationException) {
                            onFailure?.invoke("Download failed: ${t.title}: ${e.message?.lines()?.lastOrNull { l -> l.isNotBlank() }?.take(120) ?: "error"}")
                        }
                    }
                }
            }
            synchronized(jobs) { jobs += job }
            job.invokeOnCompletion { synchronized(jobs) { jobs -= job } }
        }
    }

    fun isQueued(id: String) = synchronized(queued) { id in queued }

    /** Removes a download, with Undo for a few seconds (the file is only deleted when that runs out). */
    fun removeDownload(track: Track) {
        offline.update { it - track.id }
        Undo.offer("Removed the download of “${track.title}”", undo = {
            if (offlineDir.listFiles { f -> f.name.startsWith("${track.id}.") }?.isNotEmpty() == true) offline.update { it + track.id }
        }, commit = {
            offlineDir.listFiles { f -> f.name.startsWith("${track.id}.") }?.forEach { it.delete() }
        })
    }

    /** Stops every offline download (the ones in progress and the ones waiting). */
    fun cancelAll() {
        val ids = synchronized(queued) { queued.toSet().also { queued.clear() } }
        synchronized(jobs) { jobs.forEach { it.cancel() }; jobs.clear() }
        scope.launch { lock.withLock { ids.forEach { inflight.remove(it)?.cancel() } } }
        progress.update { it - ids }
        queue.value = Queue()
    }
    private val jobs = mutableListOf<kotlinx.coroutines.Job>()


    private fun trimCache() {
        val files = cacheDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= CACHE_LIMIT) break
            total -= f.length()
            f.delete()
        }
    }

    fun clearCache() = cacheDir.listFiles()?.forEach { it.delete() }

    fun sizeOf(dir: File): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L
}
