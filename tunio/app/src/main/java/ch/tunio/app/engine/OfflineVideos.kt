package ch.tunio.app.engine

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import ch.tunio.app.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The music videos saved on this phone (Video mode › "Download video"). Android's downloader keeps them in
 * Movies/Tunio; this lists the ones Tunio downloaded, with the song's title, artist and cover.
 */
object OfflineVideos {
    data class Video(
        val id: Long,
        val title: String,
        val artist: String,
        val thumbnail: String?,
        val uri: Uri?,
        val done: Boolean,
        val failed: Boolean,
        val progress: Float,
        val bytes: Long,
    )

    val videos = MutableStateFlow<List<Video>>(emptyList())
    /** The video playing full screen, and where it was (kept when the phone rotates). */
    val playing = MutableStateFlow<Video?>(null)
    var position = 0L

    private fun prefs(c: Context) = c.getSharedPreferences("videos", 0)

    /** Called when a download starts: remembers which song it is, for the title and cover. */
    fun remember(c: Context, downloadId: Long, t: Track) {
        val info = JSONObject().put("title", t.title).put("artist", t.artist).put("thumbnail", t.thumbnail ?: "")
        prefs(c).edit().putString(downloadId.toString(), info.toString()).apply()
    }

    suspend fun refresh(c: Context) = withContext(Dispatchers.IO) {
        val dm = c.getSystemService(DownloadManager::class.java) ?: return@withContext
        val known = prefs(c)
        val out = mutableListOf<Video>()
        runCatching {
            dm.query(DownloadManager.Query()).use { cur ->
                val idCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val titleCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                val typeCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
                val statusCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val soFarCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val totalCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                while (cur.moveToNext()) {
                    val id = cur.getLong(idCol)
                    val info = known.getString(id.toString(), null)?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (info == null && cur.getString(typeCol)?.startsWith("video/") != true) continue
                    val status = cur.getInt(statusCol)
                    val done = status == DownloadManager.STATUS_SUCCESSFUL
                    val uri = if (done) dm.getUriForDownloadedFile(id) else null
                    // Deleted from the gallery or a file app: forget it.
                    if (done && (uri == null || runCatching { c.contentResolver.openFileDescriptor(uri, "r")?.close() }.isFailure)) {
                        known.edit().remove(id.toString()).apply()
                        continue
                    }
                    val total = cur.getLong(totalCol)
                    out += Video(
                        id = id,
                        title = info?.optString("title")?.takeIf { it.isNotBlank() } ?: cur.getString(titleCol) ?: "Video",
                        artist = info?.optString("artist").orEmpty(),
                        thumbnail = info?.optString("thumbnail")?.takeIf { it.isNotBlank() },
                        uri = uri,
                        done = done,
                        failed = status == DownloadManager.STATUS_FAILED,
                        progress = if (total > 0) cur.getLong(soFarCol).toFloat() / total else 0f,
                        bytes = if (total > 0) total else cur.getLong(soFarCol),
                    )
                }
            }
        }
        videos.value = out.sortedByDescending { it.id }
    }

    /** Deletes the file too. */
    suspend fun delete(c: Context, v: Video) = withContext(Dispatchers.IO) {
        c.getSystemService(DownloadManager::class.java)?.remove(v.id)
        prefs(c).edit().remove(v.id.toString()).apply()
        refresh(c)
    }
}
