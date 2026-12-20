package tv.playlist.app.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.Surface
import tv.playlist.app.net.OpenedHttp
import java.io.EOFException

class MjpegPlayer {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val frameLock = Any()
    private var worker: Thread? = null
    private var lastFrame: Bitmap? = null

    @Volatile private var stopRequested = false
    @Volatile private var opened: OpenedHttp? = null

    fun copyLastFrame(): Bitmap? = synchronized(frameLock) {
        if (stopRequested) return null
        val frame = lastFrame ?: return null
        frame.copy(frame.config ?: Bitmap.Config.ARGB_8888, false)
    }

    fun start(
        existing: OpenedHttp?,
        open: () -> OpenedHttp,
        surface: Surface,
        onFrame: () -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        stopRequested = false
        opened = existing
        val thread = Thread({
            var resource = existing
            var announced = false
            val scanner = JpegScanner()
            try {
                if (resource == null) {
                    resource = open()
                    opened = resource
                }
                val buffer = ByteArray(16 * 1024)
                while (!stopRequested) {
                    val n = resource.stream.read(buffer)
                    if (n < 0) throw EOFException()
                    for (frame in scanner.push(buffer, 0, n)) {
                        if (stopRequested) return@Thread
                        draw(surface, frame)
                        if (!announced) {
                            announced = true
                            onFrame()
                        }
                    }
                }
            } catch (_: Exception) {
                if (!stopRequested) onError("playback failed")
            } finally {
                try {
                    resource?.close()
                } catch (_: Exception) {
                }
            }
        }, "mjpeg")
        thread.isDaemon = true
        worker = thread
        thread.start()
    }

    fun stop(): Boolean {
        stopRequested = true
        try {
            opened?.close()
        } catch (_: Exception) {
        }
        val thread = worker
        if (thread != null && Thread.currentThread() != thread) thread.join(5_000)
        val done = thread == null || !thread.isAlive
        if (done) worker = null
        synchronized(frameLock) {
            lastFrame?.recycle()
            lastFrame = null
        }
        return done
    }

    private fun draw(surface: Surface, jpeg: ByteArray) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return
        val options = BitmapFactory.Options().apply {
            inSampleSize = bitmapSampleSize(bounds.outWidth, bounds.outHeight, 1920)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return
        remember(bitmap)
        var canvas: Canvas? = null
        try {
            canvas = surface.lockCanvas(null)
            canvas.drawColor(Color.BLACK)
            if (canvas.width > 0 && canvas.height > 0) {
                val fit = fitCenter(bitmap.width, bitmap.height, canvas.width, canvas.height)
                canvas.drawBitmap(bitmap, null, Rect(fit.left, fit.top, fit.right, fit.bottom), paint)
            }
        } finally {
            if (canvas != null) {
                try {
                    surface.unlockCanvasAndPost(canvas)
                } catch (_: Exception) {
                }
            }
            bitmap.recycle()
        }
    }

    private fun remember(bitmap: Bitmap) {
        val copy = bitmap.copy(bitmap.config ?: Bitmap.Config.RGB_565, false) ?: return
        synchronized(frameLock) {
            if (stopRequested) {
                copy.recycle()
                return
            }
            lastFrame?.recycle()
            lastFrame = copy
        }
    }
}
