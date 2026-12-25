package net.ryuya_dev.homepodbridge

/** 終了処理の一部が失敗しても、残りの入力やポリシーの解放を続ける。 */
internal inline fun releaseCaptureResource(action: () -> Unit) {
    try {
        action()
    } catch (_: Exception) {
        // 切断に伴う二重解放や Binder の終了を許容する。
    } catch (_: LinkageError) {
        // 端末依存の API が使えない場合にも後続の解放を妨げない。
    }
}

/** 接続開始時のトークンを固定し、切替後に到着した入力も元の所有者へ返す。 */
internal class CaptureGeneration<T : Any>(
    val token: Int,
    val lifetime: T,
    private val cancelSender: (Long) -> Unit,
    private val releaseInput: (T) -> Unit,
) : AutoCloseable {
    private val resources = mutableListOf<AutoCloseable>()
    private var closed = false
    private var acknowledged = false
    private var instance = 0L

    fun own(resource: AutoCloseable): Boolean {
        synchronized(this) {
            if (!closed) {
                resources += resource
                return true
            }
        }
        releaseCaptureResource { resource.close() }
        return false
    }

    fun opened(pipe: AutoCloseable? = null): Boolean =
        own(
            AutoCloseable {
                try {
                    pipe?.close()
                } finally {
                    releaseInput(lifetime)
                }
            },
        )

    fun bindSender(id: Long): Boolean {
        check(id > 0) { "Sender startup failed" }
        synchronized(this) {
            if (!closed) {
                instance = id
                acknowledged = false
                return true
            }
        }
        cancelSender(id)
        return false
    }

    @Synchronized
    fun ready(id: Long): Boolean {
        if (closed || id <= 0 || id != instance) return false
        acknowledged = true
        return true
    }

    @Synchronized
    fun volume(owner: T?, value: Int, send: (Long, Int) -> Boolean): Boolean =
        owner === lifetime && !closed && acknowledged && send(instance, value)

    override fun close() {
        val id =
            synchronized(this) {
                if (closed) return
                closed = true
                instance
            }
        try {
            if (id > 0) cancelSender(id)
        } finally {
            for (resource in resources.asReversed()) releaseCaptureResource { resource.close() }
            resources.clear()
        }
    }
}

/** 起動確認に失敗した録音候補は、次のレートを試す前に必ず解放する。 */
internal fun <T : Any> openRecorder(
    create: (Int) -> T,
    start: (T) -> Boolean,
    release: (T) -> Unit,
): Pair<Int, T>? {
    for (rate in intArrayOf(PcmResampler.TARGET_RATE, PcmResampler.FALLBACK_RATE)) {
        val candidate =
            try {
                create(rate)
            } catch (_: RuntimeException) {
                continue
            }
        var started = false
        try {
            started = start(candidate)
            if (started) return rate to candidate
        } catch (_: RuntimeException) {
            // このレートを利用できない端末では次の候補を試す。
        } finally {
            if (!started) releaseCaptureResource { release(candidate) }
        }
    }
    return null
}
