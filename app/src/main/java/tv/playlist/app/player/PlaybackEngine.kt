package tv.playlist.app.player

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import tv.playlist.app.m3u.StreamKind
import tv.playlist.app.m3u.TuneResolver
import tv.playlist.app.m3u.entryKeyOf
import tv.playlist.app.m3u.findByKey
import tv.playlist.app.m3u.playlistIdOf
import tv.playlist.app.m3u.M3uParser
import tv.playlist.app.net.ConnHolder
import tv.playlist.app.net.HeaderHttpDataSource
import tv.playlist.app.net.HttpRequest
import tv.playlist.app.net.HttpStatusException
import tv.playlist.app.net.JavaHttp
import tv.playlist.app.net.OpenedHttp
import tv.playlist.app.net.PlaylistClient
import tv.playlist.app.net.PlaylistFetchException
import tv.playlist.app.net.USER_AGENT
import tv.playlist.app.net.headersFor
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.PlaylistStore
import tv.playlist.app.store.StreamCache
import java.io.IOException
import java.util.concurrent.Executors

class PlaybackEngine(
    context: Context,
    /** Grid cells turn this off: a software decoder cannot keep up, so a cell should become a still instead. */
    private val decoderFallback: Boolean = true,
    private val callbacks: (available: Boolean, reason: Int) -> Unit,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "playlist-io").apply { isDaemon = true }
    }
    private val mjpeg = MjpegPlayer()
    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playerGen != generation) return
            when (playbackState) {
                Player.STATE_READY -> {
                    retryMs = 1_000
                    retryPosted = false
                    callbacks(true, 0)
                }
                Player.STATE_BUFFERING -> callbacks(false, REASON_BUFFERING)
                Player.STATE_ENDED -> fail()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (playerGen != generation) return
            Log.w(TAG, "player ${error.errorCodeName}")
            if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
            ) {
                callbacks(false, REASON_DECODER)
            }
            fail()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (playerGen != generation || videoSize.width <= 0 || videoSize.height <= 0) return
            sizeListener?.invoke(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio)
        }
    }
    private var sizeListener: ((Int, Int, Float) -> Unit)? = null

    private var surface: Surface? = null
    private var videoTexture: TextureView? = null
    private var mjpegSurface: Surface? = null
    private var usingMjpeg = false
    private var waitingForMjpegSurface = false
    private var presentation: ((Boolean) -> Unit)? = null
    private var exo: ExoPlayer? = null
    private var currentKey: String? = null
    private var generation = 0
    private var playerGen = 0
    private var forceRefresh = false
    private var retryMs = 1_000L
    private var retryPosted = false
    private var volume = 1f
    private var released = false
    private var fetchCancel: ConnHolder? = null

    private val retryRunnable = Runnable {
        retryPosted = false
        if (!released) begin()
    }

    fun setSurface(newSurface: Surface?) {
        surface = newSurface
        if (newSurface == null) {
            generation++
            main.removeCallbacks(retryRunnable)
            retryPosted = false
            stopPlayers()
            return
        }
        if (currentKey == null) return
        generation++
        main.removeCallbacks(retryRunnable)
        retryPosted = false
        stopPlayers()
        begin()
    }

    /** Hardware-decoded video is drawn here so a frame can be copied with getBitmap. */
    fun setVideoTextureView(view: TextureView?) {
        videoTexture = view
        if (!usingMjpeg) exo?.setVideoTextureView(view)
        if (view != null && currentKey != null && !usingMjpeg && !released && exo == null && surface == null) {
            begin()
        }
    }

    fun setMjpegSurface(newSurface: Surface?) {
        mjpegSurface = newSurface
        if (newSurface != null && waitingForMjpegSurface && !released) {
            waitingForMjpegSurface = false
            begin()
        }
    }

    fun setVideoSizeListener(listener: (width: Int, height: Int, pixelRatio: Float) -> Unit) {
        sizeListener = listener
    }

    fun setPresentationListener(listener: (Boolean) -> Unit) {
        presentation = listener
    }

    fun setVolume(newVolume: Float) {
        volume = newVolume
        exo?.volume = newVolume
    }

    fun copyMjpegFrame(): Bitmap? {
        if (released) return null
        return mjpeg.copyLastFrame()
    }

    fun tune(channelKey: String) {
        currentKey = channelKey
        forceRefresh = false
        retryMs = 1_000
        retryPosted = false
        main.removeCallbacks(retryRunnable)
        generation++
        stopPlayers()
        callbacks(false, REASON_TUNING)
        if (surface != null || videoTexture != null || mjpegSurface != null) begin()
    }

    /** Stops playback but keeps the outputs, so a later tune starts again. */
    fun stop() {
        currentKey = null
        generation++
        retryPosted = false
        main.removeCallbacks(retryRunnable)
        stopPlayers()
    }

    fun release() {
        released = true
        generation++
        main.removeCallbacks(retryRunnable)
        fetchCancel?.cancel()
        stopPlayers()
        exo?.release()
        exo = null
        surface = null
        videoTexture = null
        mjpegSurface = null
        presentation = null
        sizeListener = null
        io.shutdown()
    }

    private fun hasOutput(): Boolean = surface != null || videoTexture != null || mjpegSurface != null

    private fun begin() {
        val key = currentKey ?: return
        if (released || !hasOutput()) return
        val gen = generation
        val refresh = forceRefresh
        fetchCancel?.cancel()
        val cancel = ConnHolder()
        fetchCancel = cancel
        io.execute {
            val resolved = try {
                resolve(key, refresh, cancel)
            } catch (_: IOException) {
                null
            } catch (e: PlaylistFetchException) {
                if (gen == generation) {
                    main.post {
                        if (gen == generation) {
                            Log.w(TAG, e.message ?: "playback failed")
                            fail()
                        }
                    }
                }
                return@execute
            }
            if (resolved == null || gen != generation) {
                resolved?.opened?.close()
                return@execute
            }
            main.post {
                if (gen != generation || released) {
                    resolved.opened?.close()
                    return@post
                }
                start(resolved, gen)
            }
        }
    }

    private fun resolve(key: String, refresh: Boolean, cancel: ConnHolder): Resolved {
        val playlistId = playlistIdOf(key) ?: throw PlaylistFetchException("Channel is not in a playlist")
        val entryKey = entryKeyOf(key) ?: throw PlaylistFetchException("Channel is not in a playlist")
        val playlist = PlaylistStore(app).find(playlistId)
            ?: throw PlaylistFetchException("Playlist was removed")
        val cache = StreamCache(app)
        val cached = if (playlist.cacheStreams) cache.get(key) else null
        val selected = TuneResolver.selectUrl(playlist.cacheStreams, cached, null, refresh)
        val url = if (selected != null) {
            selected
        } else {
            val text = PlaylistClient().fetchText(playlist, cancel)
            val entry = M3uParser.parse(text, playlist.url).findByKey(entryKey)
                ?: throw PlaylistFetchException("Channel is not in the playlist")
            if (playlist.cacheStreams) cache.put(key, entry.url)
            entry.url
        }
        return openIfNeeded(playlist, url, cancel)
    }

    private fun openIfNeeded(playlist: Playlist, url: String, cancel: ConnHolder): Resolved {
        val kind = StreamKind.detect(url)
        if (kind != StreamKind.UNKNOWN) return Resolved(playlist, url, kind, null)
        val opened = try {
            JavaHttp.open(
                HttpRequest(
                    url = url,
                    headers = headersFor(playlist),
                    connectTimeoutMs = 10_000,
                    readTimeoutMs = 15_000,
                ),
                cancel,
            )
        } catch (e: HttpStatusException) {
            throw PlaylistFetchException("Could not open the stream (HTTP ${e.code})")
        } catch (e: IOException) {
            if (e.message == "cancelled") throw e
            throw PlaylistFetchException("Could not open the stream")
        }
        val detected = StreamKind.detectContentType(opened.contentType)
        cancel.current = null
        if (detected == StreamKind.MJPEG) return Resolved(playlist, url, StreamKind.MJPEG, opened)
        opened.close()
        val finalKind = if (detected == StreamKind.UNKNOWN) StreamKind.PROGRESSIVE else detected
        return Resolved(playlist, url, finalKind, null)
    }

    private fun start(resolved: Resolved, gen: Int) {
        stopPlayers()
        playerGen = gen
        if (resolved.kind == StreamKind.MJPEG) {
            presentation?.invoke(true)
            val output = mjpegSurface ?: surface
            if (output == null) {
                waitingForMjpegSurface = true
                resolved.opened?.close()
                return
            }
            waitingForMjpegSurface = false
            usingMjpeg = true
            detachExo()
            mjpeg.start(
                existing = resolved.opened,
                open = {
                    JavaHttp.open(
                        HttpRequest(
                            url = resolved.url,
                            headers = headersFor(resolved.playlist),
                            readTimeoutMs = 20_000,
                        ),
                    )
                },
                surface = output,
                onFrame = { main.post { if (gen == generation) callbacks(true, 0) } },
                onError = { main.post { if (gen == generation) fail() } },
            )
            return
        }
        waitingForMjpegSurface = false
        usingMjpeg = false
        presentation?.invoke(false)
        resolved.opened?.close()
        val texture = videoTexture
        val output = surface
        if (texture == null && output == null) return
        val player = player()
        if (texture != null) {
            player.setVideoTextureView(texture)
        } else {
            player.setVideoSurface(output)
        }
        player.volume = volume
        player.setMediaSource(mediaSource(resolved))
        player.prepare()
        player.playWhenReady = true
    }

    private fun mediaSource(resolved: Resolved): MediaSource {
        val item = MediaItem.Builder().setUri(resolved.url).apply {
            when (resolved.kind) {
                StreamKind.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8).setLiveConfiguration(LIVE)
                StreamKind.DASH -> setMimeType(MimeTypes.APPLICATION_MPD).setLiveConfiguration(LIVE)
                StreamKind.RTSP -> setMimeType(MimeTypes.APPLICATION_RTSP)
                else -> Unit
            }
        }.build()
        val http = HeaderHttpDataSource.Factory(USER_AGENT, 10_000, 20_000).apply {
            setDefaultRequestProperties(headersFor(resolved.playlist))
        }
        val policy = DefaultLoadErrorHandlingPolicy(4)
        return when (resolved.kind) {
            StreamKind.HLS -> HlsMediaSource.Factory(http)
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(policy)
                .createMediaSource(item)
            StreamKind.DASH -> DashMediaSource.Factory(http)
                .setLoadErrorHandlingPolicy(policy)
                .createMediaSource(item)
            StreamKind.RTSP -> RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .setDebugLoggingEnabled(false)
                .setUserAgent(USER_AGENT)
                .setTimeoutMs(12_000)
                .createMediaSource(item)
            else -> ProgressiveMediaSource.Factory(http)
                .setLoadErrorHandlingPolicy(policy)
                .createMediaSource(item)
        }
    }

    private fun player(): ExoPlayer {
        exo?.let { return it }
        val renderers = DefaultRenderersFactory(app)
            .setEnableDecoderFallback(decoderFallback)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        val created = ExoPlayer.Builder(app)
            .setRenderersFactory(renderers)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1_500, 8_000, 500, 1_500)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build()
        created.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            false,
        )
        created.addListener(listener)
        created.volume = volume
        exo = created
        return created
    }

    private fun fail() {
        if (released || retryPosted) return
        retryPosted = true
        forceRefresh = true
        callbacks(false, REASON_BUFFERING)
        val delay = retryMs
        retryMs = (retryMs * 2).coerceAtMost(15_000)
        main.postDelayed(retryRunnable, delay)
    }

    private fun stopPlayers() {
        fetchCancel?.cancel()
        mjpeg.stop()
        detachExo()
    }

    private fun detachExo() {
        exo?.let { player ->
            player.clearVideoSurface()
            player.stop()
            player.clearMediaItems()
        }
    }

    private data class Resolved(
        val playlist: Playlist,
        val url: String,
        val kind: StreamKind,
        val opened: OpenedHttp?,
    )

    companion object {
        private const val TAG = "PlaylistTV"
        const val REASON_TUNING = 1
        const val REASON_BUFFERING = 3
        const val REASON_DECODER = 4
        private val LIVE = MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(3_000)
            .setMinOffsetMs(1_000)
            .setMaxOffsetMs(12_000)
            .build()
    }
}
