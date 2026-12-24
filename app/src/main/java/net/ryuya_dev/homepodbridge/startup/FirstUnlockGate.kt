package net.ryuya_dev.homepodbridge.startup

import android.content.Context
import android.util.Log
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.UnlockGate
import java.util.concurrent.atomic.AtomicBoolean

/** 認証情報で暗号化された領域を使う初期化を、起動後最初のロック解除まで保留する。 */
internal class FirstUnlockGate {
    private val waiting = AtomicBoolean()
    private val stateLock = Any()
    @Volatile private var cancelled = false
    private var pending: CancelHandle? = null

    fun run(context: Context, ready: () -> Unit) {
        if (cancelled) return
        val host = context.applicationContext ?: context
        if (UnlockGate.isUnlocked(host)) {
            if (!cancelled) ready()
            return
        }
        if (!waiting.compareAndSet(false, true) || cancelled) return

        // 登録中に同期通知が届いた場合も、完了済みのハンドルを後から保存しない。
        var finished = false
        val handle =
            try {
                UnlockGate.whenUnlocked(host) {
                    synchronized(stateLock) {
                        finished = true
                        pending = null
                        if (cancelled) return@whenUnlocked
                    }
                    try {
                        ready()
                    } catch (error: Throwable) {
                        Log.e("FirstUnlockGate", "Deferred initialization stopped", error)
                    }
                }
            } catch (error: Throwable) {
                waiting.set(false)
                Log.e("FirstUnlockGate", "Failed to wait for first unlock", error)
                return
            }
        val cancelNow =
            synchronized(stateLock) {
                if (!cancelled && !finished) pending = handle
                cancelled
            }
        if (cancelNow) runCatching { handle.cancel() }
    }

    /** 旧世代の待機を解除し、以降の登録を禁止する。 */
    fun cancel() {
        val handle =
            synchronized(stateLock) {
                cancelled = true
                pending.also { pending = null }
            } ?: return
        runCatching { handle.cancel() }
    }
}
