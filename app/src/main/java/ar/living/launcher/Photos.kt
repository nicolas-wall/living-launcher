package ar.living.launcher

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Photo sources:
 *  1. A shared Google Photos album link (config "albumUrl"). The public album page
 *     lists its photos as lh3.googleusercontent.com/pw/... URLs. This is not an
 *     official API, so Google can break it; the list is cached for a while.
 *  2. Images copied to /sdcard/Android/data/ar.living.launcher/files/photos/.
 */
object PhotoSource {
    private const val TAG = "LivingPhotos"
    private const val CACHE_MS = 6 * 60 * 60 * 1000L
    private val photoUrl = Regex("\"(https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]{40,})\"")
    private val imageExt = setOf("jpg", "jpeg", "png", "webp")

    private fun cacheFile(ctx: Context) = File(ctx.cacheDir, "album_urls.txt")

    fun clearCache(ctx: Context) {
        cacheFile(ctx).delete()
    }

    /** Blocking: call off the main thread. */
    fun list(ctx: Context, cfg: Config): List<String> {
        val local = File(ctx.getExternalFilesDir("photos") ?: ctx.filesDir, "")
            .listFiles { f -> f.extension.lowercase() in imageExt }
            ?.map { it.absolutePath }
            .orEmpty()
        val remote = cfg.albumUrl?.let { albumPhotos(ctx, it) }.orEmpty()
        return (remote + local).shuffled()
    }

    private fun albumPhotos(ctx: Context, albumUrl: String): List<String> {
        val cache = cacheFile(ctx)
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < CACHE_MS) {
            val lines = cache.readLines().filter { it.isNotBlank() }
            if (lines.size > 1 && lines[0] == albumUrl) return lines.drop(1)
        }
        return try {
            val html = String(download(albumUrl), Charsets.UTF_8)
            val urls = photoUrl.findAll(html).map { it.groupValues[1] }.distinct()
                .map { "$it=w1920-h1080" }.toList()
            Log.i(TAG, "album: ${urls.size} photos")
            if (urls.isNotEmpty()) cache.writeText((listOf(albumUrl) + urls).joinToString("\n"))
            urls
        } catch (e: Exception) {
            Log.w(TAG, "album fetch failed", e)
            // Keep showing the last known list if the network fails.
            if (cache.exists()) cache.readLines().drop(1).filter { it.isNotBlank() } else emptyList()
        }
    }

    private fun download(url: String): ByteArray {
        var current = URL(url)
        repeat(5) {
            val c = current.openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 Chrome/120 Safari/537.36")
            c.setRequestProperty("Accept-Language", "es-AR,es;q=0.9")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    current = URL(current, c.getHeaderField("Location"))
                    return@repeat
                }
                if (code != 200) throw IllegalStateException("HTTP $code for $current")
                return c.inputStream.use { it.readBytes() }
            } finally {
                c.disconnect()
            }
        }
        throw IllegalStateException("too many redirects")
    }

    /** Blocking: call off the main thread. */
    fun loadBitmap(src: String, reqW: Int, reqH: Int): Bitmap? = try {
        val bytes = if (src.startsWith("http")) download(src) else File(src).readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    } catch (e: Exception) {
        Log.w(TAG, "load failed: $src", e)
        null
    }
}

/** Cross-fades photos between two stacked ImageViews, with a slow zoom. */
class Slideshow(
    private val a: ImageView,
    private val b: ImageView,
    context: Context,
    private val cfg: Config,
) {
    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var photos: List<String> = emptyList()
    private var index = 0
    private var front = a
    private var running = false
    private var generation = 0

    fun start() {
        if (running) return
        running = true
        val gen = ++generation
        io.execute {
            val list = PhotoSource.list(ctx, cfg)
            main.post {
                if (gen != generation) return@post
                photos = list
                next(gen)
            }
        }
    }

    fun stop() {
        running = false
        generation++
        main.removeCallbacksAndMessages(null)
    }

    fun restart() {
        stop()
        start()
    }

    val isEmpty get() = photos.isEmpty()

    private fun next(gen: Int) {
        if (!running || gen != generation || photos.isEmpty()) return
        val src = photos[index++ % photos.size]
        val w = a.width.takeIf { it > 0 } ?: 1920
        val h = a.height.takeIf { it > 0 } ?: 1080
        io.execute {
            val bmp = PhotoSource.loadBitmap(src, w, h)
            main.post {
                if (!running || gen != generation) return@post
                if (bmp != null) show(bmp)
                main.postDelayed({ next(gen) }, if (bmp != null) cfg.photoIntervalSec * 1000L else 2000L)
            }
        }
    }

    private fun show(bmp: Bitmap) {
        val back = if (front === a) b else a
        back.setImageBitmap(bmp)
        back.scaleX = 1f
        back.scaleY = 1f
        back.animate().alpha(1f).setDuration(1600).start()
        front.animate().alpha(0f).setDuration(1600).start()
        ObjectAnimator.ofPropertyValuesHolder(
            back,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.06f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.06f),
        ).apply { duration = cfg.photoIntervalSec * 1000L + 2000L }.start()
        front = back
    }
}
