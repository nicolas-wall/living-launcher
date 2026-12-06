package ar.living.launcher

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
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
    fun loadBitmap(src: String, reqW: Int, reqH: Int, centerX: Float = 0.5f): Bitmap? = try {
        val bytes = if (src.startsWith("http")) download(src) else File(src).readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let { fitScreen(it, reqW, reqH, centerX) }
    } catch (e: Exception) {
        Log.w(TAG, "load failed: $src", e)
        null
    }

    /**
     * Photos much narrower than the screen (portrait, square, 4:3) would lose a lot
     * when cropped. Show them whole instead, over a blurred, darkened copy of
     * themselves that fills the sides. [centerX] (0..1) is where the photo is
     * centered horizontally, so it can sit in the part of the screen left free.
     */
    private fun fitScreen(src: Bitmap, w: Int, h: Int, centerX: Float): Bitmap {
        val screen = w.toFloat() / h
        val aspect = src.width.toFloat() / src.height
        if (aspect >= screen * 0.85f) return src

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        // Background: tiny center-cropped copy, box-blurred, stretched to the screen.
        val smallW = 96
        val smallH = (smallW / screen).toInt()
        val crop = cropRect(src.width, src.height, screen)
        val small = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(src, crop, Rect(0, 0, smallW, smallH), paint)
        boxBlur(small, 3, 3)
        canvas.drawBitmap(small, null, Rect(0, 0, w, h), paint)
        small.recycle()
        canvas.drawColor(0x66000000)

        // Foreground: the whole photo, fit to the screen height.
        val fh = h
        val fw = (h * aspect).toInt()
        val left = (w * centerX - fw / 2f).toInt().coerceIn(0, maxOf(0, w - fw))
        canvas.drawBitmap(src, null, Rect(left, 0, left + fw, fh), paint)
        src.recycle()
        return out
    }

    /** Largest rect of [ratio] (w/h) centered in a w x h image. */
    private fun cropRect(w: Int, h: Int, ratio: Float): Rect {
        return if (w.toFloat() / h > ratio) {
            val cw = (h * ratio).toInt()
            Rect((w - cw) / 2, 0, (w + cw) / 2, h)
        } else {
            val ch = (w / ratio).toInt()
            Rect(0, (h - ch) / 2, w, (h + ch) / 2)
        }
    }

    /** Simple separable box blur, repeated [passes] times (approximates a gaussian). */
    private fun boxBlur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        val tmp = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        repeat(passes) {
            blurLine(px, tmp, w, h, radius, horizontal = true)
            blurLine(tmp, px, w, h, radius, horizontal = false)
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun blurLine(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        for (line in 0 until lines) {
            for (i in 0 until len) {
                var a = 0; var rr = 0; var g = 0; var b = 0; var n = 0
                for (k in -r..r) {
                    val j = (i + k).coerceIn(0, len - 1)
                    val c = src[if (horizontal) line * w + j else j * w + line]
                    a += c ushr 24; rr += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
                }
                dst[if (horizontal) line * w + i else i * w + line] =
                    ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
            }
        }
    }
}

/** Cross-fades photos between two stacked ImageViews, with a slow zoom. */
class Slideshow(
    private val a: ImageView,
    private val b: ImageView,
    context: Context,
    private val cfg: Config,
    /** Horizontal center (0..1) for photos narrower than the screen. */
    private val centerX: Float = 0.5f,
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
            val bmp = PhotoSource.loadBitmap(src, w, h, centerX)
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
