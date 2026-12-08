package net.ryuya_dev.homepodbridge

import kotlin.math.max

/**
 * スリープ（画面オフ）かつ無音状態が続いたときに Wi-Fi 強制低遅延モードを一時解除し、
 * 画面点灯またはあらゆるアプリからの音声再開（音楽・ゲーム・通知など PCM 検出）で
 * 即座に復帰するための判定ロジック。
 */
internal class IdleWifiPolicy(
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    private var screenOffSinceMs: Long = -1L
    private var lastAudioActivityMs: Long = -1L
    private var suspended: Boolean = false

    /** 画面点灯またはスリープ移行を反映し、省電力へ移行すべきかを返す。 */
    fun onScreenStateChanged(screenOn: Boolean, nowMs: Long): Boolean {
        if (screenOn) {
            screenOffSinceMs = -1L
            suspended = false
        } else if (screenOffSinceMs < 0L) {
            screenOffSinceMs = nowMs
        }
        return suspended
    }

    /** 任意のアプリからの有音 PCM を検出した時刻を記録し、省電力中なら即座に解除する。 */
    fun onAudioDetected(nowMs: Long): Boolean {
        lastAudioActivityMs = max(lastAudioActivityMs, nowMs)
        suspended = false
        return false
    }

    /**
     * 現在時刻で省電力移行条件（画面オフかつ連続無音が idleTimeoutMs 以上）を満たすか評価し、
     * 次に再確認すべき残り時間 (ms) を返す。すでに省電力中、または画面オン中なら -1 を返す。
     */
    fun evaluate(screenOn: Boolean, nowMs: Long): Long {
        if (screenOn) {
            screenOffSinceMs = -1L
            suspended = false
            return -1L
        }
        if (screenOffSinceMs < 0L) {
            screenOffSinceMs = nowMs
        }
        val latestActivity = max(screenOffSinceMs, lastAudioActivityMs)
        val elapsed = nowMs - latestActivity
        if (elapsed >= idleTimeoutMs) {
            suspended = true
            return -1L
        }
        suspended = false
        return idleTimeoutMs - elapsed
    }

    fun isSuspended(): Boolean = suspended

    companion object {
        /** 画面オフ＋連続無音から Wi-Fi 省電力へ落とすまでの待機時間（15秒）。 */
        const val DEFAULT_IDLE_TIMEOUT_MS: Long = 15_000L
    }
}
