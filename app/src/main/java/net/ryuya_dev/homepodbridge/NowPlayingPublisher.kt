package net.ryuya_dev.homepodbridge

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Now Playing メタデータ送信の重複・過剰な256KBアートワークJNIコピーやRTSP連打を抑える判定ポリシー。
 * 曲切替・再生状態変化・シーク（2.5秒以上のずれ）は即時送信し、通常再生中の定常ドリフト補正のみ低頻度で行う。
 */
internal class NowPlayingPublishPolicy(
    private val periodicSyncMs: Long = PERIODIC_SYNC_MS,
    private val driftThresholdMs: Long = DRIFT_THRESHOLD_MS,
) {
    private var lastMetadataRevision: Long = -1L
    private var lastPlaying: Boolean? = null
    private var lastPositionMs: Long = -1L
    private var lastPublishedElapsedMs: Long = Long.MIN_VALUE

    fun shouldPublish(
        metadataRevision: Long,
        playing: Boolean,
        positionMs: Long,
        nowElapsedMs: Long,
    ): Boolean {
        if (lastPublishedElapsedMs == Long.MIN_VALUE) return true
        if (metadataRevision != lastMetadataRevision) return true
        if (playing != lastPlaying) return true
        val elapsedSinceLast = (nowElapsedMs - lastPublishedElapsedMs).coerceAtLeast(0L)
        if (!playing) {
            return positionMs != lastPositionMs &&
                kotlin.math.abs(positionMs - lastPositionMs) >= driftThresholdMs
        }
        val expectedPosition =
            if (lastPositionMs >= 0L) lastPositionMs + elapsedSinceLast else positionMs
        val drift =
            if (positionMs >= 0L && expectedPosition >= 0L) {
                kotlin.math.abs(positionMs - expectedPosition)
            } else {
                0L
            }
        return drift >= driftThresholdMs || elapsedSinceLast >= periodicSyncMs
    }

    fun recordPublished(
        metadataRevision: Long,
        playing: Boolean,
        positionMs: Long,
        nowElapsedMs: Long,
    ) {
        lastMetadataRevision = metadataRevision
        lastPlaying = playing
        lastPositionMs = positionMs
        lastPublishedElapsedMs = nowElapsedMs
    }

    companion object {
        const val PERIODIC_SYNC_MS = 30_000L
        const val DRIFT_THRESHOLD_MS = 2_500L
    }
}

/** セッション確立中はコールバックで変化を受け取り、未検出が続く間は探索間隔を段階的に延ばす。 */
internal class NowPlayingPollCadence {
    private var consecutiveMisses = 0

    fun nextDelayMs(hasSession: Boolean): Long {
        if (hasSession) {
            reset()
            return ACTIVE_POLL_INTERVAL_MS
        }
        val delayMs = IDLE_POLL_INTERVALS_MS[consecutiveMisses]
        if (consecutiveMisses < IDLE_POLL_INTERVALS_MS.lastIndex) consecutiveMisses++
        return delayMs
    }

    fun reset() {
        consecutiveMisses = 0
    }

    private companion object {
        const val ACTIVE_POLL_INTERVAL_MS = 15_000L
        val IDLE_POLL_INTERVALS_MS = longArrayOf(2_000L, 4_000L, 8_000L, 15_000L)
    }
}

/** 接続単位のNow Playingリーダー。Bitmap処理とBinder通信を音声・UIスレッドから分離して実行する。 */
internal class NowPlayingPublisher(
    context: Context,
    private val lifetime: IBinder,
    private val instance: Long,
) : AutoCloseable {
    private val context = context.applicationContext
    private val thread = HandlerThread("HomePod-now-playing").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private val publishPolicy = NowPlayingPublishPolicy()
    private val pollCadence = NowPlayingPollCadence()
    private var controller: MediaController? = null
    private var title = ""
    private var artist = ""
    private var album = ""
    private var titleBytes = byteArrayOf()
    private var artistBytes = byteArrayOf()
    private var albumBytes = byteArrayOf()
    private var cover = byteArrayOf()
    private var duration = -1L
    private var metadataRevision = 0L
    private var published = false
    private var pendingMetadata: MediaMetadata? = null
    private val refreshMetadata = Runnable { updateMetadata(pendingMetadata) }
    private var callback: MediaController.Callback? = null
    private val poll =
        object : Runnable {
            override fun run() {
                if (closed.get()) return
                try {
                    bind(RootConnector.readMediaSession(lifetime).token)
                    // コールバックで即時反映されるため、定期ポーリング時は変化または周期同期時のみ送信する
                    if (controller != null) publish(controller?.playbackState, force = false)
                } catch (_: RuntimeException) {
                    bind(null)
                }
                scheduleNextPoll()
            }
        }

    init {
        handler.post(poll)
    }

    private fun scheduleNextPoll() {
        if (closed.get()) return
        handler.postDelayed(poll, pollCadence.nextDelayMs(hasSession = controller != null))
    }

    private fun bind(token: MediaSession.Token?) {
        if (closed.get() || token == controller?.sessionToken) return
        callback?.let { cb -> runCatching { controller?.unregisterCallback(cb) } }
        callback = null
        controller = null
        handler.removeCallbacks(refreshMetadata)
        pendingMetadata = null
        if (token != null) {
            val next = MediaController(context, token)
            controller = next
            val cb =
                object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        if (controller === next && !closed.get()) {
                            pendingMetadata = metadata
                            handler.removeCallbacks(refreshMetadata)
                            handler.postDelayed(refreshMetadata, 250)
                        }
                    }

                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        if (controller === next) publish(state, force = false)
                    }

                    override fun onSessionDestroyed() {
                        if (controller !== next || closed.get()) return
                        bind(null)
                        // 確立中の予約を取り消し、切断から2秒後に次のセッションを探す。
                        handler.removeCallbacks(poll)
                        scheduleNextPoll()
                    }
                }
            callback = cb
            next.registerCallback(cb, handler)
            updateMetadata(next.metadata)
        } else {
            pollCadence.reset()
            updateMetadata(null)
        }
    }

    private fun updateMetadata(metadata: MediaMetadata?) {
        if (closed.get()) return
        fun text(vararg keys: String): String =
            keys
                .firstNotNullOfOrNull { key ->
                    metadata?.getText(key)?.toString()?.takeIf { it.isNotBlank() }
                }
                ?.take(1024) ?: ""
        val nextTitle =
            text(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val nextArtist =
            text(
                MediaMetadata.METADATA_KEY_ARTIST,
                MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
            )
        val nextAlbum = text(MediaMetadata.METADATA_KEY_ALBUM)
        val nextDuration =
            metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: -1L
        val nextCover = artwork(metadata)
        val changed =
            nextTitle != title ||
                nextArtist != artist ||
                nextAlbum != album ||
                nextDuration != duration ||
                !nextCover.contentEquals(cover)
        if (changed) {
            title = nextTitle
            artist = nextArtist
            album = nextAlbum
            titleBytes = title.toByteArray(Charsets.UTF_8)
            artistBytes = artist.toByteArray(Charsets.UTF_8)
            albumBytes = album.toByteArray(Charsets.UTF_8)
            duration = nextDuration
            cover = nextCover
            metadataRevision++
        }
        publish(controller?.playbackState, force = changed)
    }

    private fun artwork(metadata: MediaMetadata?): ByteArray {
        if (metadata == null) return byteArrayOf()
        try {
            val original =
                sequenceOf(
                        MediaMetadata.METADATA_KEY_ART,
                        MediaMetadata.METADATA_KEY_ALBUM_ART,
                        MediaMetadata.METADATA_KEY_DISPLAY_ICON,
                    )
                    .mapNotNull { metadata.getBitmap(it) }
                    .firstOrNull() ?: return byteArrayOf()
            if (original.isRecycled || original.width <= 0 || original.height <= 0)
                return byteArrayOf()
            val ratio = minOf(1.0, 512.0 / maxOf(original.width, original.height))
            val scaled =
                Bitmap.createScaledBitmap(
                    original,
                    maxOf(1, (original.width * ratio).roundToInt()),
                    maxOf(1, (original.height * ratio).roundToInt()),
                    true,
                )
            try {
                val bytes = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 80, bytes)) return byteArrayOf()
                return bytes.toByteArray().takeIf { it.size <= 256 * 1024 } ?: byteArrayOf()
            } finally {
                if (scaled !== original) scaled.recycle()
            }
        } catch (_: RuntimeException) {
            return byteArrayOf()
        }
    }

    private fun publish(state: PlaybackState?, force: Boolean) {
        if (closed.get()) return
        if (title.isEmpty() && artist.isEmpty() && album.isEmpty() && cover.isEmpty() && !published)
            return
        val nowElapsed = SystemClock.elapsedRealtime()
        val playing = state?.state == PlaybackState.STATE_PLAYING
        val position =
            NowPlayingPosition.estimate(
                state?.position ?: -1L,
                state?.lastPositionUpdateTime ?: 0L,
                nowElapsed,
                state?.playbackSpeed ?: 0f,
                playing,
                duration,
            )
        if (
            !force && !publishPolicy.shouldPublish(metadataRevision, playing, position, nowElapsed)
        ) {
            return
        }
        NativeSender.nowPlaying(
            instance,
            titleBytes,
            artistBytes,
            albumBytes,
            cover,
            position,
            duration,
        )
        publishPolicy.recordPublished(metadataRevision, playing, position, nowElapsed)
        published = true
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.removeCallbacksAndMessages(null)
        handler.post {
            try {
                callback?.let { controller?.unregisterCallback(it) }
            } finally {
                controller = null
                cover = byteArrayOf()
                thread.quitSafely()
            }
        }
    }
}
