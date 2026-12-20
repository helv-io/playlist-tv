package tv.playlist.app

import android.app.Activity
import android.graphics.Bitmap
import android.media.tv.TvContract
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import tv.playlist.app.grid.GridKey
import tv.playlist.app.grid.GridKeyResult
import tv.playlist.app.grid.GridPlayer
import tv.playlist.app.grid.GridStore
import tv.playlist.app.grid.gridIdOf
import tv.playlist.app.grid.isGridKey
import tv.playlist.app.setup.PhoneChannel
import tv.playlist.app.setup.SetupBridge
import tv.playlist.app.setup.decorateChannels
import tv.playlist.app.setup.qrBitmap
import tv.playlist.app.setup.readStoredChannelPrefs
import tv.playlist.app.home.FramePoster
import tv.playlist.app.home.HomePreviewPublisher
import tv.playlist.app.m3u.PlayLinks
import tv.playlist.app.m3u.channelKey
import tv.playlist.app.m3u.compareDisplayNumbers
import tv.playlist.app.m3u.entryKeyOf
import tv.playlist.app.m3u.playlistIdOf
import tv.playlist.app.m3u.resolvePlayableKey
import tv.playlist.app.player.PlaybackEngine
import tv.playlist.app.store.PlaylistStore
import tv.playlist.app.sync.ChannelSync

class PlayerActivity : Activity() {
    private lateinit var nameView: TextView
    private lateinit var statusView: TextView
    private lateinit var videoView: TextureView
    private lateinit var mjpegView: SurfaceView
    private lateinit var gridView: SurfaceView
    private var grid: GridPlayer? = null
    private var okDown = false
    private var engine: PlaybackEngine? = null
    private var channels: List<ChannelRef> = emptyList()
    private var posterThread: HandlerThread? = null
    private var posterHandler: Handler? = null

    @Volatile private var currentKey: String? = null
    @Volatile private var sawVideo = false
    @Volatile private var framesArmed = false
    @Volatile private var gotGoodFrame = false

    private val hideLabel: Runnable = Runnable {
        nameView.animate().alpha(0f).setDuration(PlayerChrome.LABEL_FADE_MS).start()
    }
    private val firstGrab: Runnable = Runnable { captureFrame() }
    private val repeatGrab: Runnable = Runnable {
        captureFrame()
        if (framesArmed) nameView.postDelayed(repeatGrab, FramePoster.INTERVAL_MS)
    }
    private val retryGrab: Runnable = Runnable { captureFrame() }
    private var stopToast: (() -> Unit)? = null
    private var stopCommand: (() -> Unit)? = null
    private lateinit var overlay: LinearLayout
    private lateinit var toastView: TextView
    private val hideToastView = Runnable { if (::toastView.isInitialized) toastView.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        nameView = findViewById(R.id.channel_name)
        statusView = findViewById(R.id.playback_status)
        videoView = findViewById(R.id.video)
        videoView.isOpaque = true
        mjpegView = findViewById(R.id.mjpeg_surface)
        gridView = findViewById(R.id.grid_surface)
        gridView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                grid?.setOutput(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                grid?.setOutput(null)
            }
        })
        channels = loadChannels()
        val requested = PlayLinks.decode(intent.dataString) ?: intent.getStringExtra(EXTRA_CHANNEL_KEY)
        currentKey = requested?.let { resolvePlayableKey(it, channels.map { row -> row.key }) }
        if (currentKey.isNullOrBlank()) {
            finish()
            return
        }
        showCurrent()
        overlay = findViewById(R.id.qr_overlay)
        toastView = findViewById(R.id.toast)
        findViewById<TextView>(R.id.qr_url).text = (application as PlaylistTvApp).setup.url
        findViewById<ImageView>(R.id.qr).setImageBitmap(qrBitmap((application as PlaylistTvApp).setup.url, 440))
        overlay.setOnClickListener { overlay.visibility = View.GONE }
        toastView.setOnClickListener { toastView.visibility = View.GONE }
        stopToast = SetupBridge.addToast { text ->
            toastView.text = text
            toastView.visibility = View.VISIBLE
            toastView.removeCallbacks(hideToastView)
            toastView.postDelayed(hideToastView, 5000)
        }
        stopCommand = SetupBridge.addCommand { action, key ->
            when (action) {
                "up" -> step(1)
                "down" -> step(-1)
                "play" -> if (key.isNotBlank()) tuneKey(key)
                "grid" -> {
                    channels = loadChannels()
                    if (key == currentKey) play(key)
                }
            }
        }
        val stepNow = intent.getIntExtra(EXTRA_STEP, 0)
        if (stepNow != 0) step(stepNow)
        val playback = PlaybackEngine(this) { available, reason ->
            if (isDestroyed) return@PlaybackEngine
            statusView.text = when {
                available -> ""
                reason == PlaybackEngine.REASON_BUFFERING -> getString(R.string.reconnecting)
                else -> getString(R.string.tuning)
            }
            if (available) armFrameCapture()
        }
        playback.setPresentationListener { mjpeg ->
            if (!isDestroyed && !inGrid()) mjpegView.visibility = if (mjpeg) View.VISIBLE else View.GONE
        }
        playback.setVideoTextureView(videoView)
        mjpegView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                engine?.setMjpegSurface(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                engine?.setMjpegSurface(null)
            }
        })
        engine = playback
        currentKey?.let { play(it) }
    }

    override fun onPause() {
        captureFrame()
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val player = grid
        if (player != null && inGrid() && overlay.visibility != View.VISIBLE) {
            val move = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> GridKey.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> GridKey.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> GridKey.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> GridKey.DOWN
                else -> null
            }
            if (move != null) {
                when (player.key(move)) {
                    GridKeyResult.CHANNEL_UP -> step(1)
                    GridKeyResult.CHANNEL_DOWN -> step(-1)
                    else -> Unit
                }
                return true
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_DPAD_UP -> {
                step(1)
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> {
                step(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                if (event.repeatCount == 0) okDown = true
                event.startTracking()
                return true
            }
            KeyEvent.KEYCODE_INFO -> {
                revealChannelLabel()
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                toggleOverlay()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            toggleOverlay()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            // A release whose press opened this screen is not ours.
            val pressed = okDown
            okDown = false
            if (pressed && !event.isCanceled) {
                if (overlay.visibility == View.VISIBLE) overlay.visibility = View.GONE
                else if (inGrid()) grid?.key(GridKey.OK)
                else revealChannelLabel()
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onBackPressed() {
        if (::overlay.isInitialized && overlay.visibility == View.VISIBLE) {
            overlay.visibility = View.GONE
            return
        }
        if (inGrid() && grid?.key(GridKey.BACK) == GridKeyResult.HANDLED) return
        super.onBackPressed()
    }

    private fun toggleOverlay() {
        if (overlay.visibility == View.VISIBLE) {
            overlay.visibility = View.GONE
        } else {
            overlay.alpha = 0f
            overlay.visibility = View.VISIBLE
            overlay.animate().alpha(1f).setDuration(150).start()
        }
    }

    private fun tuneKey(key: String) {
        val resolved = resolvePlayableKey(key, channels.map { it.key })
        if (channels.none { it.key == resolved }) return
        captureFrame()
        resetFrameCapture()
        currentKey = resolved
        showCurrent()
        play(resolved)
    }

    private fun inGrid(): Boolean = grid?.isOpen == true

    /** Plays a channel, or a grid in its own surface with the single-channel views out of the way. */
    private fun play(key: String) {
        val found = gridIdOf(key)?.let { GridStore(this).find(it) }
        if (found != null) {
            engine?.stop()
            statusView.text = ""
            nameView.visibility = View.GONE
            videoView.visibility = View.INVISIBLE
            mjpegView.visibility = View.GONE
            val player = grid ?: GridPlayer(this, interactive = true).also { grid = it }
            if (gridView.visibility != View.VISIBLE) gridView.visibility = View.VISIBLE
            else if (gridView.holder.surface.isValid) player.setOutput(gridView.holder.surface)
            player.open(found)
            return
        }
        if (inGrid()) {
            grid?.close()
            gridView.visibility = View.GONE
            nameView.visibility = View.VISIBLE
            videoView.visibility = View.VISIBLE
        }
        if (isGridKey(key)) {
            statusView.text = ""
            engine?.stop()
            return
        }
        statusView.setText(R.string.tuning)
        engine?.tune(key)
    }

    override fun onDestroy() {
        stopToast?.invoke()
        stopCommand?.invoke()
        if (::toastView.isInitialized) toastView.removeCallbacks(hideToastView)
        if (::nameView.isInitialized) {
            nameView.removeCallbacks(hideLabel)
            nameView.removeCallbacks(firstGrab)
            nameView.removeCallbacks(repeatGrab)
            nameView.removeCallbacks(retryGrab)
            nameView.animate().cancel()
        }
        framesArmed = false
        grid?.release()
        grid = null
        posterThread?.quitSafely()
        val playback = engine
        engine = null
        playback?.release()
        super.onDestroy()
    }

    private fun revealChannelLabel() {
        nameView.animate().cancel()
        nameView.alpha = 1f
        nameView.removeCallbacks(hideLabel)
        nameView.postDelayed(hideLabel, PlayerChrome.LABEL_HIDE_DELAY_MS)
    }

    private fun armFrameCapture() {
        sawVideo = true
        if (framesArmed) return
        framesArmed = true
        nameView.postDelayed(firstGrab, FramePoster.FIRST_DELAY_MS)
        nameView.postDelayed(repeatGrab, FramePoster.INTERVAL_MS)
    }

    private fun resetFrameCapture() {
        framesArmed = false
        sawVideo = false
        gotGoodFrame = false
        if (::nameView.isInitialized) {
            nameView.removeCallbacks(firstGrab)
            nameView.removeCallbacks(repeatGrab)
            nameView.removeCallbacks(retryGrab)
        }
    }

    private fun retryLater() {
        if (gotGoodFrame || !framesArmed) return
        nameView.removeCallbacks(retryGrab)
        nameView.postDelayed(retryGrab, RETRY_MS)
    }

    private fun captureFrame() {
        if (!sawVideo) return
        val key = currentKey ?: return
        val playlistId = playlistIdOf(key) ?: return
        val entryKey = entryKeyOf(key) ?: return
        val playlist = try {
            PlaylistStore(this).find(playlistId)
        } catch (_: Exception) {
            null
        } ?: return
        if (!playlist.useLastFrame) return
        val number = channels.firstOrNull { it.key == key }?.number.orEmpty()
        val bitmap = engine?.copyMjpegFrame() ?: videoView.bitmap
        if (bitmap == null) {
            Log.i(TAG, "tile art rejected $entryKey 0 luma 0")
            retryLater()
            return
        }
        posterHandler().post { writeFrame(key, playlistId, entryKey, number, bitmap) }
    }

    private fun writeFrame(key: String, playlistId: String, entryKey: String, number: String, bitmap: Bitmap) {
        try {
            val result = FramePoster.store(applicationContext, playlistId, entryKey, number, bitmap)
            if (!result.accepted || result.uri == null) {
                Log.i(TAG, "tile art rejected $entryKey ${result.bytes} luma ${result.luma}")
                if (framesArmed && currentKey == key) nameView.post { retryLater() }
                return
            }
            HomePreviewPublisher(applicationContext).updateArtwork(channelKey(playlistId, entryKey), result.uri)
            FramePoster.discardOlder(applicationContext, playlistId, entryKey, result.fileName)
            gotGoodFrame = true
            Log.i(TAG, "tile art saved $entryKey ${result.bytes} luma ${result.luma}")
        } catch (_: Exception) {
            Log.w(TAG, "tile art update failed")
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun posterHandler(): Handler {
        posterHandler?.let { return it }
        val thread = HandlerThread("tile-art")
        thread.start()
        val handler = Handler(thread.looper)
        posterThread = thread
        posterHandler = handler
        return handler
    }

    private fun step(delta: Int) {
        if (channels.isEmpty()) return
        captureFrame()
        resetFrameCapture()
        val index = channels.indexOfFirst { it.key == currentKey }
        val next = if (index < 0) {
            0
        } else {
            (index + delta).mod(channels.size)
        }
        val row = channels[next]
        currentKey = row.key
        showCurrent()
        play(row.key)
    }

    private fun showCurrent() {
        val row = channels.firstOrNull { it.key == currentKey }
        nameView.text = row?.label ?: ""
        SetupBridge.now = row?.let { SetupBridge.Now(it.key, it.name, it.number) }
        revealChannelLabel()
    }

    private fun loadChannels(): List<ChannelRef> {
        return try {
            val uri = TvContract.buildChannelsUriForInput(ChannelSync.tvInputId(this))
            val projection = arrayOf(
                TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID,
                TvContract.Channels.COLUMN_DISPLAY_NUMBER,
                TvContract.Channels.COLUMN_DISPLAY_NAME,
            )
            val rows = ArrayList<ChannelRef>()
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val key = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID)
                val number = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DISPLAY_NUMBER)
                val name = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val channelKey = cursor.getString(key).orEmpty()
                    if (channelKey.isEmpty()) continue
                    rows += ChannelRef(
                        channelKey,
                        cursor.getString(number).orEmpty(),
                        cursor.getString(name).orEmpty(),
                    )
                }
            }
            val sorted = rows.sortedWith { a, b -> compareDisplayNumbers(a.number, b.number) }
            val prefs = readStoredChannelPrefs(this)
            val ordered = decorateChannels(
                sorted.map { PhoneChannel(it.key, it.name, it.number, "", false, false) },
                prefs,
            )
            val byKey = sorted.associateBy { it.key }
            ordered.filterNot { it.hidden }.mapNotNull { byKey[it.key] }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private data class ChannelRef(val key: String, val number: String, val name: String) {
        val label: String get() = if (number.isBlank()) name else "$number  $name"
    }

    companion object {
        const val EXTRA_CHANNEL_KEY = "channel_key"
        const val EXTRA_STEP = "step"
        private const val TAG = "PlaylistTV"
        private const val RETRY_MS = 1_000L
    }
}
