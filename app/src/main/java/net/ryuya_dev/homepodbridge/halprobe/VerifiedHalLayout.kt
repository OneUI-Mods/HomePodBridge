package net.ryuya_dev.homepodbridge.halprobe

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** 固定オフセットと非公開 ABI の検証用。通常の AIDL 互換性判定には使わない。 */
internal object VerifiedHalLayout {
    const val MODULE = "/vendor/lib64/libaudioserviceexampleimpl.so"
    const val PIPE = "/vendor/lib64/libnbaio_mono.so"
    const val SERVER = "/system/bin/audioserver"
    private const val MAX_BYTES = 4 * 1024 * 1024

    // 実測済みの組み合わせだけを許可する。別の HAL 実装に同じオフセットを転用しない。
    private val layout =
        mapOf(
            SERVER to "78d47cf72768eff61e5e47ad96c5cd10e6779b97301cf01c135bccda05c9e201",
            MODULE to "ef1bad7d1ae1d66a6ac6b39a009fba43e00031bb9a3316e435965d4e91564d61",
            PIPE to "c363ecab034babaa344163bc4aaf67dfe42945055c433e0640ba555b86d159aa",
        )
    private val outputAbi =
        mapOf(
            "/system/lib64/libaudiobase.so" to
                "73ee495af55db5beb3852923c0b9cdf74d5a9667639b9cc87eda34e1b646786f",
            "/system/lib64/libutils.so" to
                "e1eb96ad194e2b2191c3a2a11d7f2d876fd57b30583d9fdaee1da001ba5b5e23",
        )

    fun matchesFiles(digest: (String) -> String? = ::sha256): Boolean =
        layout.all { (path, expected) ->
            digest(path) == expected
        }

    fun supports(service: AudioHalService, digest: (String) -> String? = ::sha256): Boolean =
        service == AudioHalService.QUALCOMM && matchesFiles(digest)

    fun requireVerified(process: AudioHalProcess) {
        if (!supports(process.service)) throw SecurityException("Unverified HAL layout")
    }

    // 通常経路のポート探索結果を、番号まで固定された周期実験へ持ち込まない。
    fun requirePeriodPorts(ports: MixPortIds) {
        if (ports != MixPortIds(output = 3, input = 4))
            throw SecurityException("Unverified period ports")
    }

    fun requireOutputAbi() {
        if (!outputAbi.all { (path, expected) -> sha256(path) == expected })
            throw SecurityException("Unsupported platform ABI")
    }

    private fun sha256(file: String): String? {
        return try {
            val path = Path.of(file)
            val size = Files.size(path)
            if (size !in 1L..MAX_BYTES.toLong()) return null
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val block = ByteArray(16384)
                var total = 0L
                while (true) {
                    val count = input.read(block)
                    if (count < 0) break
                    total += count
                    if (total > size) return null
                    digest.update(block, 0, count)
                }
                if (total != size) return null
            }
            HexFormat.of().formatHex(digest.digest())
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
