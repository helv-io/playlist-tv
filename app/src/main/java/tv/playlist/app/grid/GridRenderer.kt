package tv.playlist.app.grid

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import tv.playlist.app.PlayerChrome
import tv.playlist.app.player.fitCenter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws every grid cell into one output surface with OpenGL ES 2. Each cell
 * has its own SurfaceTexture: a decoder (or the MJPEG painter) writes into the
 * cell's Surface, and every new frame redraws the grid. The output is the Live
 * TV session surface or a SurfaceView, so one path serves both.
 *
 * Labels fade like the full-screen channel label: shown on tune and on a key,
 * gone after LABEL_HIDE_DELAY_MS. Status lines ("Connecting…") stay up.
 */
class GridRenderer {
    private val thread = HandlerThread("playlist-grid-gl").apply { start() }
    private val gl = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var idle: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var oesProgram = 0
    private var texProgram = 0
    private var whiteTex = 0
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val texMatrix = FloatArray(16)

    private var layout: GridLayout? = null
    private var cells: List<Cell> = emptyList()
    private var focus = -1
    private var solo = -1
    private var showFocus = false
    private var chromeAt = 0L
    private var drawPosted = false
    private var released = false
    private var frames = 0
    private var statsAt = 0L

    private class Cell(val index: Int) {
        var oesTex = 0
        var texture: SurfaceTexture? = null
        var surface: Surface? = null
        var fresh = false
        var hasFrame = false
        var videoW = 0
        var videoH = 0
        var pixelRatio = 1f
        var stillTex = 0
        var stillW = 0
        var stillH = 0
        var name = ""
        var status = ""
        var nameTex = 0
        var nameW = 0
        var nameH = 0
        var nameDirty = true
        var statusTex = 0
        var statusW = 0
        var statusH = 0
        var statusDirty = true
        var frameCount = 0
    }

    init {
        runSync { setUpEgl() }
    }

    /** Creates one SurfaceTexture per layout cell. Returns their Surfaces in cell order. */
    fun setLayout(next: GridLayout): List<Surface> {
        val out = ArrayList<Surface>()
        runSync {
            dropCells()
            layout = next
            focus = -1
            solo = -1
            cells = List(next.cells.size) { index -> Cell(index).also { makeTexture(it) } }
            cells.forEach { out += it.surface!! }
            requestDraw()
        }
        return out
    }

    /** Drops every cell; the output shows black until the next layout. */
    fun clear() {
        runSync {
            dropCells()
            layout = null
            requestDraw()
        }
    }

    /** A fresh Surface for one cell, so a new producer (decoder or MJPEG painter) can connect. */
    fun resetCell(index: Int): Surface? {
        var out: Surface? = null
        runSync {
            val cell = cells.getOrNull(index) ?: return@runSync
            releaseTexture(cell)
            cell.hasFrame = false
            cell.videoW = 0
            cell.videoH = 0
            makeTexture(cell)
            out = cell.surface
            requestDraw()
        }
        return out
    }

    fun setOutput(surface: Surface?) {
        runSync {
            if (window != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(display, idle, idle, context)
                EGL14.eglDestroySurface(display, window)
                window = EGL14.EGL_NO_SURFACE
            }
            if (surface != null && surface.isValid) {
                window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
                if (window == EGL14.EGL_NO_SURFACE) Log.w(TAG, "grid output failed ${EGL14.eglGetError()}")
                requestDraw()
            }
        }
    }

    fun setVideoSize(index: Int, width: Int, height: Int, pixelRatio: Float) = post {
        cells.getOrNull(index)?.let {
            it.videoW = width
            it.videoH = height
            it.pixelRatio = if (pixelRatio > 0f) pixelRatio else 1f
            requestDraw()
        }
    }

    /** The cell's video stopped; show its still until a new frame arrives. */
    fun clearVideo(index: Int) = post {
        cells.getOrNull(index)?.let {
            it.hasFrame = false
            requestDraw()
        }
    }

    /** Takes ownership of the bitmap. */
    fun setStill(index: Int, bitmap: Bitmap) = post {
        val cell = cells.getOrNull(index)
        if (cell == null || released) {
            bitmap.recycle()
            return@post
        }
        if (cell.stillTex == 0) cell.stillTex = newTexture(GLES20.GL_TEXTURE_2D)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cell.stillTex)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        cell.stillW = bitmap.width
        cell.stillH = bitmap.height
        bitmap.recycle()
        requestDraw()
    }

    fun setLabel(index: Int, name: String) = post {
        cells.getOrNull(index)?.let {
            if (it.name != name) {
                it.name = name
                it.nameDirty = true
                requestDraw()
            }
        }
    }

    fun setStatus(index: Int, status: String) = post {
        cells.getOrNull(index)?.let {
            if (it.status != status) {
                it.status = status
                it.statusDirty = true
                requestDraw()
            }
        }
    }

    fun setFocus(index: Int, visible: Boolean) = post {
        focus = index
        showFocus = visible
        requestDraw()
    }

    fun setSolo(index: Int) = post {
        solo = index
        requestDraw()
    }

    /** Shows labels (and the focus ring) now; they fade after the usual delay. */
    fun showChrome() = post {
        chromeAt = SystemClock.uptimeMillis()
        requestDraw()
    }

    fun release() {
        runSync {
            released = true
            dropCells()
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            window = EGL14.EGL_NO_SURFACE
            if (idle != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, idle)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
        thread.quitSafely()
    }

    private fun post(block: () -> Unit) {
        gl.post { if (!released) block() }
    }

    private fun runSync(block: () -> Unit) {
        if (Thread.currentThread() == thread) {
            block()
            return
        }
        val done = CountDownLatch(1)
        gl.post {
            try {
                block()
            } catch (e: Exception) {
                Log.w(TAG, "grid gl ${e.message}")
            } finally {
                done.countDown()
            }
        }
        done.await(2, TimeUnit.SECONDS)
    }

    private fun setUpEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(display, version, 0, version, 1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)
        if (count[0] == 0) {
            // Some drivers have no config that is both window and pbuffer capable.
            attribs[attribs.size - 2] = EGL14.EGL_WINDOW_BIT
            EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)
        }
        config = configs[0]
        context = EGL14.eglCreateContext(
            display,
            config,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0,
        )
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, idle, idle, context)
        oesProgram = program(VERTEX_OES, FRAGMENT_OES)
        texProgram = program(VERTEX_TEX, FRAGMENT_TEX)
        whiteTex = newTexture(GLES20.GL_TEXTURE_2D)
        val white = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, white, 0)
        white.recycle()
    }

    private fun makeTexture(cell: Cell) {
        cell.oesTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val texture = SurfaceTexture(cell.oesTex)
        val size = cellPixels(cell.index)
        texture.setDefaultBufferSize(size.first, size.second)
        texture.setOnFrameAvailableListener({
            cell.fresh = true
            requestDraw()
        }, gl)
        cell.texture = texture
        cell.surface = Surface(texture)
    }

    private fun releaseTexture(cell: Cell) {
        cell.texture?.setOnFrameAvailableListener(null)
        cell.surface?.release()
        cell.texture?.release()
        cell.surface = null
        cell.texture = null
        if (cell.oesTex != 0) GLES20.glDeleteTextures(1, intArrayOf(cell.oesTex), 0)
        cell.oesTex = 0
    }

    private fun dropCells() {
        for (cell in cells) {
            releaseTexture(cell)
            val textures = intArrayOf(cell.stillTex, cell.nameTex, cell.statusTex).filter { it != 0 }.toIntArray()
            if (textures.isNotEmpty()) GLES20.glDeleteTextures(textures.size, textures, 0)
        }
        cells = emptyList()
    }

    /** MJPEG paints at the cell's size on a 1080p screen; decoders ignore this. */
    private fun cellPixels(index: Int): Pair<Int, Int> {
        val grid = layout ?: return 960 to 540
        val rect = grid.cells.getOrNull(index) ?: return 960 to 540
        return max(64, 1920 * rect.w / grid.cols) to max(64, 1080 * rect.h / grid.rows)
    }

    private fun requestDraw() {
        if (drawPosted || released) return
        drawPosted = true
        gl.post {
            drawPosted = false
            if (!released) draw()
        }
    }

    private fun draw() {
        for (cell in cells) {
            if (!cell.fresh) continue
            cell.fresh = false
            try {
                cell.texture?.updateTexImage()
                cell.hasFrame = true
                cell.frameCount++
            } catch (_: Exception) {
            }
        }
        if (window == EGL14.EGL_NO_SURFACE) return
        if (!EGL14.eglMakeCurrent(display, window, window, context)) return
        val size = IntArray(2)
        EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, size, 0)
        EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, size, 1)
        val width = size[0]
        val height = size[1]
        if (width <= 0 || height <= 0) return
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val chromeAlpha = chromeAlpha()
        val grid = layout
        if (grid != null) {
            val gap = max(2, height / 540)
            for (cell in cells) {
                if (solo >= 0 && cell.index != solo) continue
                val box = if (solo >= 0) intArrayOf(0, 0, width, height) else cellBox(grid, cell.index, width, height, gap)
                drawCell(cell, box, width, height, chromeAlpha, grid.cells.size > 4 && solo < 0)
            }
            if (showFocus && solo < 0 && chromeAlpha > 0f && focus in cells.indices) {
                drawRing(cellBox(grid, focus, width, height, gap), width, height, max(4, height / 270), chromeAlpha)
            }
        }
        EGL14.eglSwapBuffers(display, window)
        countFrames()
        if (chromeAlpha > 0f && chromeAlpha < 1f || chromeAlpha == 1f && labelsShown()) {
            val wait = if (chromeAlpha == 1f) {
                (chromeAt + PlayerChrome.LABEL_HIDE_DELAY_MS - SystemClock.uptimeMillis()).coerceAtLeast(16)
            } else {
                33L
            }
            gl.postDelayed({ requestDraw() }, wait)
        }
    }

    private fun labelsShown(): Boolean = cells.any { it.name.isNotEmpty() } || showFocus

    private fun chromeAlpha(): Float {
        if (chromeAt == 0L) return 0f
        val age = SystemClock.uptimeMillis() - chromeAt
        val hide = PlayerChrome.LABEL_HIDE_DELAY_MS
        return when {
            age < hide -> 1f
            age < hide + PlayerChrome.LABEL_FADE_MS -> 1f - (age - hide).toFloat() / PlayerChrome.LABEL_FADE_MS
            else -> 0f
        }
    }

    /** Pixel box (left, top, right, bottom) of a cell, with the GL origin flipped later. */
    private fun cellBox(grid: GridLayout, index: Int, width: Int, height: Int, gap: Int): IntArray {
        val rect = grid.cells[index]
        val left = width * rect.x / grid.cols
        val top = height * rect.y / grid.rows
        val right = width * (rect.x + rect.w) / grid.cols
        val bottom = height * (rect.y + rect.h) / grid.rows
        return intArrayOf(left + gap / 2, top + gap / 2, right - (gap + 1) / 2, bottom - (gap + 1) / 2)
    }

    private fun drawCell(cell: Cell, box: IntArray, width: Int, height: Int, alpha: Float, dense: Boolean) {
        val boxW = box[2] - box[0]
        val boxH = box[3] - box[1]
        if (boxW <= 0 || boxH <= 0) return
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(box[0], height - box[3], boxW, boxH)
        GLES20.glClearColor(BG_R, BG_G, BG_B, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        val texture = cell.texture
        if (cell.hasFrame && texture != null) {
            val srcW = if (cell.videoW > 0) (cell.videoW * cell.pixelRatio).roundToInt() else boxW
            val srcH = if (cell.videoH > 0) cell.videoH else boxH
            val fit = fitCenter(srcW, srcH, boxW, boxH)
            texture.getTransformMatrix(texMatrix)
            drawQuad(oesProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cell.oesTex,
                box[0] + fit.left, box[1] + fit.top, box[0] + fit.right, box[1] + fit.bottom, width, height, 1f, oes = true)
        } else if (cell.stillTex != 0) {
            val fit = fitCenter(cell.stillW, cell.stillH, boxW, boxH)
            drawQuad(texProgram, GLES20.GL_TEXTURE_2D, cell.stillTex,
                box[0] + fit.left, box[1] + fit.top, box[0] + fit.right, box[1] + fit.bottom, width, height, 1f, oes = false)
        }
        val textSize = if (dense) height / 45f else height / 34f
        val pad = (textSize * 0.8f).roundToInt()
        val empty = cell.name.isEmpty()
        if (cell.nameDirty) {
            cell.nameTex = textTexture(cell.nameTex, cell.name, textSize, TEXT, cell, isName = true)
            cell.nameDirty = false
        }
        if (cell.statusDirty) {
            cell.statusTex = textTexture(cell.statusTex, cell.status, textSize * 0.75f, ACCENT, cell, isName = false)
            cell.statusDirty = false
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val labelAlpha = if (cell.hasFrame || empty) alpha else max(alpha, 1f)
        if (cell.nameTex != 0 && labelAlpha > 0f) {
            val w = min(cell.nameW, boxW - pad * 2)
            drawQuad(texProgram, GLES20.GL_TEXTURE_2D, cell.nameTex,
                box[0] + pad, box[1] + pad / 2, box[0] + pad + w, box[1] + pad / 2 + cell.nameH, width, height, labelAlpha, oes = false,
                cropU = if (cell.nameW > 0) w.toFloat() / cell.nameW else 1f)
        }
        if (cell.statusTex != 0 && cell.status.isNotEmpty()) {
            val w = min(cell.statusW, boxW - pad * 2)
            val top = box[1] + pad / 2 + cell.nameH
            drawQuad(texProgram, GLES20.GL_TEXTURE_2D, cell.statusTex,
                box[0] + pad, top, box[0] + pad + w, top + cell.statusH, width, height, 1f, oes = false,
                cropU = if (cell.statusW > 0) w.toFloat() / cell.statusW else 1f)
        }
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawRing(box: IntArray, width: Int, height: Int, thick: Int, alpha: Float) {
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val l = box[0]
        val t = box[1]
        val r = box[2]
        val b = box[3]
        val tint = floatArrayOf(ACCENT_R * alpha, ACCENT_G * alpha, ACCENT_B * alpha, alpha)
        drawQuad(texProgram, GLES20.GL_TEXTURE_2D, whiteTex, l, t, r, t + thick, width, height, 1f, false, tint = tint)
        drawQuad(texProgram, GLES20.GL_TEXTURE_2D, whiteTex, l, b - thick, r, b, width, height, 1f, false, tint = tint)
        drawQuad(texProgram, GLES20.GL_TEXTURE_2D, whiteTex, l, t, l + thick, b, width, height, 1f, false, tint = tint)
        drawQuad(texProgram, GLES20.GL_TEXTURE_2D, whiteTex, r - thick, t, r, b, width, height, 1f, false, tint = tint)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    /** Renders one line of shadowed text; returns the texture id (0 when the text is empty). */
    private fun textTexture(old: Int, text: String, size: Float, color: Int, cell: Cell, isName: Boolean): Int {
        if (old != 0) GLES20.glDeleteTextures(1, intArrayOf(old), 0)
        if (text.isEmpty()) {
            if (isName) {
                cell.nameW = 0
                cell.nameH = 0
            } else {
                cell.statusW = 0
                cell.statusH = 0
            }
            return 0
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = Typeface.DEFAULT
            setShadowLayer(size / 4f, 0f, size / 16f, Color.BLACK)
        }
        val shadow = (size / 2f).roundToInt()
        val w = (paint.measureText(text) + shadow * 2).roundToInt().coerceIn(1, 2048)
        val h = (size * 1.4f + shadow).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawText(text, shadow.toFloat(), size * 1.05f, paint)
        val id = newTexture(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
        if (isName) {
            cell.nameW = w
            cell.nameH = h
        } else {
            cell.statusW = w
            cell.statusH = h
        }
        return id
    }

    private fun drawQuad(
        program: Int,
        target: Int,
        texture: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        width: Int,
        height: Int,
        alpha: Float,
        oes: Boolean,
        cropU: Float = 1f,
        tint: FloatArray? = null,
    ) {
        val x0 = left * 2f / width - 1f
        val x1 = right * 2f / width - 1f
        val y0 = 1f - bottom * 2f / height
        val y1 = 1f - top * 2f / height
        // Position x, y then texture u, v. Bitmaps load top row first; SurfaceTexture uses GL's bottom-up order.
        val vTop = if (oes) 1f else 0f
        val vBottom = if (oes) 0f else 1f
        quad.clear()
        quad.put(floatArrayOf(
            x0, y0, 0f, vBottom,
            x1, y0, cropU, vBottom,
            x0, y1, 0f, vTop,
            x1, y1, cropU, vTop,
        ))
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val uv = GLES20.glGetAttribLocation(program, "aTex")
        quad.position(0)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(pos)
        quad.position(2)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        if (oes) {
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexM"), 1, false, texMatrix, 0)
        } else {
            val t = tint ?: floatArrayOf(alpha, alpha, alpha, alpha)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "uTint"), t[0], t[1], t[2], t[3])
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(pos)
        GLES20.glDisableVertexAttribArray(uv)
    }

    private fun newTexture(target: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(target, ids[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun program(vertex: String, fragment: String): Int {
        fun shader(type: Int, source: String): Int {
            val id = GLES20.glCreateShader(type)
            GLES20.glShaderSource(id, source)
            GLES20.glCompileShader(id)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.w(TAG, "grid shader ${GLES20.glGetShaderInfoLog(id)}")
            return id
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(id)
        return id
    }

    /** Logs rendered frames per cell every 10 seconds, to measure how many decodes a TV sustains. */
    private fun countFrames() {
        frames++
        val now = SystemClock.uptimeMillis()
        if (statsAt == 0L) statsAt = now
        val span = now - statsAt
        if (span < 10_000) return
        val perCell = cells.joinToString(" ") { "%.1f".format(it.frameCount * 1000f / span) }
        Log.i(TAG, "grid fps draw %.1f cells %s".format(frames * 1000f / span, perCell))
        cells.forEach { it.frameCount = 0 }
        frames = 0
        statsAt = now
    }

    companion object {
        private const val TAG = "PlaylistTV"
        private const val TEXT = 0xFFF2F4F7.toInt()
        private const val ACCENT = 0xFF9040F0.toInt()
        private const val BG_R = 0x10 / 255f
        private const val BG_G = 0x13 / 255f
        private const val BG_B = 0x18 / 255f
        private const val ACCENT_R = 0x90 / 255f
        private const val ACCENT_G = 0x40 / 255f
        private const val ACCENT_B = 0xF0 / 255f

        private const val VERTEX_OES = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTexM;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uTexM * aTex).xy;
            }
        """
        private const val FRAGMENT_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTex;
            varying vec2 vTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """
        private const val VERTEX_TEX = """
            attribute vec4 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = aTex;
            }
        """
        private const val FRAGMENT_TEX = """
            precision mediump float;
            uniform sampler2D sTex;
            uniform vec4 uTint;
            varying vec2 vTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex) * uTint;
            }
        """
    }
}
