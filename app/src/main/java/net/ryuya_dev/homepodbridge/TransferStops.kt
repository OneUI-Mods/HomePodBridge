package net.ryuya_dev.homepodbridge

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 同じセッションへの古い応答やタイマーが次の停止要求を解除しないようにする。 */
internal class TransferStops<T : Any>(private val schedule: (Runnable, Long) -> Boolean) {
    class Request<T>(val token: Long, val value: T)

    private val next = AtomicLong()
    private val pending = ConcurrentHashMap<String, Request<T>>()

    fun begin(session: String, value: T): Request<T> {
        val request = Request(next.incrementAndGet(), value)
        pending[session] = request
        if (!schedule(Runnable { finish(session, request.token) }, 5_000L)) {
            pending.remove(session, request)
        }
        return request
    }

    fun finish(session: String, token: Long): T? {
        val current = pending[session] ?: return null
        if (current.token != token || !pending.remove(session, current)) return null
        return current.value
    }

    fun isEmpty() = pending.isEmpty()
}
