package net.ryuya_dev.homepodbridge.compat

import java.io.*
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 世代ごとの DexKit 探索結果を永続管理するストア。
 *
 * 中断 (`interrupted`) は最大 [MAX_RETRY_ATTEMPTS] 回までリトライ可能とし、 一時的な `LinkageError`
 * (`native-unavailable`) はディスクに永久固定しない。
 */
class GenerationStore(
    private val directory: File,
    private val claimTimeoutMs: Long = DEFAULT_CLAIM_TIMEOUT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // 保存中の一時ファイルやロックファイルを別インスタンスの掃除から保護する。
    private val directoryLock = locks.computeIfAbsent(directory.absolutePath) { Any() }

    /** キャッシュに保存される探索結果。 */
    data class Result(val state: String, val bindings: Map<String, String?> = emptyMap()) {
        val temporary: Boolean
            get() = state == "native-unavailable" || state == "io-unavailable"
    }

    /** 既存の完了済みキャッシュのみを読み取る。未完了や一時失敗は null を返す。 */
    fun readExisting(generation: String): Result? =
        synchronized(directoryLock) {
            val file = File(directory, digest(generation) + ".bin")
            if (!file.exists()) return null
            val result = read(file)
            if (result.temporary) return null
            if (result.state == "interrupted" && retryAttempts(result) < MAX_RETRY_ATTEMPTS)
                return null
            return if (result.state == "interrupted") Result("interrupted") else result
        }

    private fun <T> locked(generation: String, block: (File) -> T): T {
        // 他プロセスが同時にディレクトリを作成した場合に mkdirs が false を返すことがあるため再確認する。
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Cache directory unavailable"
        }
        val key = digest(generation)
        return synchronized(directoryLock) {
            FileChannel.open(
                    File(directory, "$key.lock").toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                )
                .use { channel ->
                    channel.lock().use { block(File(directory, "$key.bin")) }
                }
        }
    }

    /**
     * キャッシュを読み取り、未探索またはリトライ可能な中断状態であれば [explore] を実行する。 `LinkageError` 発生時は結果を永久固定せず、次回の再試行を許容する。
     */
    fun readOrExplore(generation: String, explore: () -> Map<String, String?>): Result =
        locked(generation) { file ->
            var attempts = 0
            if (file.exists()) {
                val existing = read(file)
                when (existing.state) {
                    "interrupted" -> {
                        attempts = retryAttempts(existing)
                        if (attempts >= MAX_RETRY_ATTEMPTS) return@locked Result("interrupted")
                    }
                    "native-unavailable",
                    "io-unavailable" -> {
                        // 旧バージョンの永久固定ファイルが残っている場合も回復を許可する。
                        attempts = 0
                    }
                    else -> return@locked existing
                }
            }
            val nextAttempt = attempts + 1
            // ネイティブコード実行前に中断マーカーと試行回数を永続化する。
            write(
                file,
                Result(
                    "interrupted",
                    mapOf(
                        KEY_ATTEMPTS to nextAttempt.toString(),
                        KEY_CLAIMED_AT to clock().toString(),
                    ),
                ),
            )
            val result =
                try {
                    Result("ready", explore())
                } catch (_: IOException) {
                    file.delete()
                    return@locked Result("io-unavailable")
                } catch (_: Exception) {
                    Result("failed")
                } catch (_: LinkageError) {
                    // 一時的なネイティブロード失敗は永久固定せず、マーカーを削除して回復可能にする。
                    file.delete()
                    return@locked Result("native-unavailable")
                }
            write(file, result)
            result
        }

    /** ホストプロセス側での探索開始時に発行するクレーム結果。 */
    data class ExternalClaim(val result: Result, val token: String?)

    /**
     * ホストプロセスによる探索の排他権を取得する。 同時並行リクエストでは 1 件のみにトークンを発行し、リース期限切れの中断は最大 [MAX_RETRY_ATTEMPTS]
     * 回まで再試行する。
     */
    fun beginExternal(generation: String): ExternalClaim =
        locked(generation) { file ->
            val now = clock()
            var attempts = 0
            if (file.exists()) {
                val existing = read(file)
                when (existing.state) {
                    "interrupted" -> {
                        attempts = retryAttempts(existing)
                        val claimedAt = existing.bindings[KEY_CLAIMED_AT]?.toLongOrNull() ?: 0L
                        val leaseActive =
                            claimedAt > 0L && now >= claimedAt && (now - claimedAt) < claimTimeoutMs
                        if (leaseActive || attempts >= MAX_RETRY_ATTEMPTS) {
                            return@locked ExternalClaim(Result("interrupted"), null)
                        }
                    }
                    "native-unavailable",
                    "io-unavailable" -> {
                        // 旧バージョンの永久固定ファイルがあっても再試行を許可する。
                        attempts = 0
                    }
                    else -> return@locked ExternalClaim(existing, null)
                }
            }
            val token = java.util.UUID.randomUUID().toString()
            val nextAttempt = attempts + 1
            write(
                file,
                Result(
                    "interrupted",
                    mapOf(
                        KEY_CLAIM to token,
                        KEY_ATTEMPTS to nextAttempt.toString(),
                        KEY_CLAIMED_AT to now.toString(),
                    ),
                ),
            )
            ExternalClaim(Result("interrupted"), token)
        }

    /** ホストプロセスでの探索完了結果を保存する。失効または別クレームからの上書きは拒否する。 */
    fun finishExternal(generation: String, token: String, result: Result): Boolean =
        locked(generation) { file ->
            require(result.state in setOf("ready", "failed") || result.temporary)
            if (!file.exists()) return@locked false
            val current = read(file)
            if (current.state != "interrupted" || current.bindings[KEY_CLAIM] != token) {
                return@locked false
            }
            if (result.temporary) {
                // 一時的なネイティブロード失敗はディスクに永久保存せずクレームのみ解放する。
                file.delete()
                return@locked true
            }
            write(file, result)
            true
        }

    /** 一時的な失敗時に保持中の外部クレームを解放し、次回リトライ可能にする。 */
    fun releaseExternal(generation: String, token: String): Boolean =
        locked(generation) { file ->
            if (!file.exists()) return@locked false
            val current = read(file)
            if (current.state != "interrupted" || current.bindings[KEY_CLAIM] != token) {
                return@locked false
            }
            file.delete()
            true
        }

    /** 指定ダイジェスト集合以外の旧世代キャッシュファイル（`.bin` / `.lock` / `.tmp`）を削除する。 */
    fun pruneExcept(keepDigests: Set<String>): Unit =
        synchronized(directoryLock) {
            val entries = directory.listFiles() ?: return
            for (entry in entries) {
                if (!entry.isFile) continue
                val name = entry.name
                val base =
                    when {
                        name.endsWith(".bin.tmp") -> name.removeSuffix(".bin.tmp")
                        name.endsWith(".bin") -> name.removeSuffix(".bin")
                        name.endsWith(".lock") -> name.removeSuffix(".lock")
                        else -> continue
                    }
                if (base !in keepDigests) {
                    runCatching { entry.delete() }
                }
            }
        }

    /** 複数ルールが同居するディレクトリで、最新 [maxEntries] 件を超える旧世代ファイルを掃除する。 */
    fun pruneExcess(keepDigest: String, maxEntries: Int = 8): Unit =
        synchronized(directoryLock) {
            val bins =
                directory.listFiles { file -> file.isFile && file.name.endsWith(".bin") }?.toList()
                    ?: return
            val sorted = bins.sortedByDescending { it.lastModified() }
            val keep = linkedSetOf(keepDigest)
            for (file in sorted) {
                if (keep.size >= maxEntries) break
                keep += file.name.removeSuffix(".bin")
            }
            pruneExcept(keep)
        }

    /** 保存済みキャッシュをすべて削除し、手動リセット等による再探索を可能にする。 */
    fun clear(): Unit =
        synchronized(directoryLock) {
            val entries = directory.listFiles() ?: return
            for (entry in entries) {
                if (entry.isFile) runCatching { entry.delete() }
            }
        }

    private fun retryAttempts(result: Result): Int =
        result.bindings[KEY_ATTEMPTS]?.toIntOrNull()?.coerceAtLeast(1) ?: 1

    private fun read(file: File): Result =
        try {
            check(file.length() <= MAX_BYTES)
            decode(file.readBytes())
        } catch (_: Exception) {
            Result("corrupt")
        }

    private fun write(file: File, result: Result) {
        val bytes = encode(result)
        val pending = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(pending).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(
            pending.toPath(),
            file.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }

    companion object {
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        const val MAX_BYTES = 16 * 1024 * 1024
        const val MAX_RETRY_ATTEMPTS = 3
        const val DEFAULT_CLAIM_TIMEOUT_MS = 60_000L
        private const val MAGIC = 0x4f554431
        private const val KEY_CLAIM = "claim"
        private const val KEY_ATTEMPTS = "attempts"
        private const val KEY_CLAIMED_AT = "claimedAt"

        fun digest(value: String): String {
            val bytes =
                MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val hex = "0123456789abcdef"
            val output = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val byte = bytes[i].toInt() and 255
                output[i * 2] = hex[byte ushr 4]
                output[i * 2 + 1] = hex[byte and 15]
            }
            return output.concatToString()
        }

        fun encode(result: Result): ByteArray =
            ByteArrayOutputStream()
                .also { bytes ->
                    GZIPOutputStream(bytes).use { gzip ->
                        DataOutputStream(gzip).use { out ->
                            require(result.bindings.size <= 40_000)
                            out.writeInt(MAGIC)
                            out.writeUTF(result.state)
                            out.writeInt(result.bindings.size)
                            for ((key, value) in result.bindings.toSortedMap()) {
                                require(key.length <= 4096 && (value?.length ?: 0) <= 4096)
                                out.writeUTF(key)
                                out.writeBoolean(value != null)
                                if (value != null) out.writeUTF(value)
                            }
                        }
                    }
                }
                .toByteArray()

        fun decode(bytes: ByteArray): Result {
            require(bytes.size <= MAX_BYTES)
            // 解凍サイズを上限で制限して安全に読み取る（Java シリアライズは使用しない）。
            val expanded =
                GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(out.size() + count <= MAX_BYTES)
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
            return DataInputStream(ByteArrayInputStream(expanded)).use { input ->
                require(input.readInt() == MAGIC)
                val state = input.readUTF()
                require(
                    state in
                        setOf(
                            "ready",
                            "failed",
                            "interrupted",
                            "native-unavailable",
                            "io-unavailable",
                        ),
                )
                val count = input.readInt()
                require(count in 0..40_000)
                val map = linkedMapOf<String, String?>()
                repeat(count) {
                    val key = input.readUTF()
                    require(key.length <= 4096 && !map.containsKey(key))
                    val value = if (input.readBoolean()) input.readUTF() else null
                    require((value?.length ?: 0) <= 4096)
                    map[key] = value
                }
                require(input.available() == 0)
                Result(state, map)
            }
        }
    }
}
