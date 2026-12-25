package net.ryuya_dev.homepodbridge.compat

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/** 探索・保存・消去を同じ直列ワーカーに載せ、リセット前に予約した作業を無効にする。 */
internal class DiscoveryQueue(private val worker: Executor) {
    private val epoch = AtomicLong()
    private var queued: Long? = null
    private val failures = mutableMapOf<String, Int>()

    @Synchronized
    fun reset(invalidate: () -> Unit = {}, clear: () -> Unit) {
        epoch.incrementAndGet()
        invalidate()
        worker.execute {
            failures.clear()
            clear()
        }
    }

    @Synchronized
    fun refresh(action: (Long) -> Unit) {
        val ticket = epoch.get()
        if (queued == ticket) return
        queued = ticket
        worker.execute {
            try {
                if (current(ticket)) action(ticket)
            } finally {
                synchronized(this) { if (queued == ticket) queued = null }
            }
        }
    }

    @Synchronized
    fun publish(ticket: Long, action: () -> Unit): Boolean {
        if (!current(ticket)) return false
        action()
        return true
    }

    fun current(ticket: Long): Boolean = epoch.get() == ticket

    fun canAttempt(key: String): Boolean =
        failures.getOrDefault(key, 0) < GenerationStore.MAX_RETRY_ATTEMPTS

    fun failed(key: String): Boolean {
        failures[key] = failures.getOrDefault(key, 0) + 1
        return canAttempt(key)
    }
}
