package ch.tunio.app.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Covers saved on the phone, so downloaded songs and videos show their cover without internet. A cover is saved when
 * a song or video is downloaded; every image checks here first ([model] gives Coil the file instead of the address).
 */
object Covers {
    private var dir: File? = null

    fun init(c: Context) {
        dir = File(c.filesDir, "covers").apply { mkdirs() }
    }

    private fun file(url: String): File? = dir?.let { d ->
        val h = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        File(d, "$h.img")
    }

    /** The saved cover for this address, or null. */
    fun local(url: String?): File? = url?.takeIf { it.isNotBlank() }?.let(::file)?.takeIf { it.exists() && it.length() > 0 }

    /** What to give an image: the saved file if there is one, else the address. */
    fun model(url: String?): Any? = local(url) ?: url

    /** Saves the cover (nothing if it's already saved or can't be fetched). */
    suspend fun save(url: String?) = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank() || !url.startsWith("http") || local(url) != null) return@withContext
        val dest = file(url) ?: return@withContext
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            try {
                if (c.responseCode !in 200..299 || c.contentType?.startsWith("image") == false) return@runCatching
                val tmp = File(dest.path + ".part")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(dest)
            } finally {
                c.disconnect()
            }
        }
    }
}
