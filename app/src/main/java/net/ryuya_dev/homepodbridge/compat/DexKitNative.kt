package net.ryuya_dev.homepodbridge.compat

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * ホストプロセスおよびモジュールプロセス内で `libdexkit.so` を安全にロードするローダー。
 *
 * 1. モジュールの `nativeLibraryDir/libdexkit.so`
 * 2. モジュール APK 内の非圧縮 (`STORED`) エントリ `sourceDir!/lib/<abi>/libdexkit.so`
 * 3. 通常の `System.loadLibrary("dexkit")`
 * の 3 段フォールバックで解決する。
 */
internal object DexKitNative {
    /** ロード候補の種別を表す。 */
    internal sealed interface LoadCandidate {
        /** 絶対パスまたは `apk!/entry` 形式で `System.load` を呼ぶ候補。 */
        data class AbsolutePath(val path: String) : LoadCandidate

        /** `System.loadLibrary` でロードする候補。 */
        data class LibraryName(val name: String) : LoadCandidate
    }

    @Volatile private var moduleInfo: ApplicationInfo? = null
    @Volatile private var loaded: Boolean = false

    /** モジュールの [ApplicationInfo] を登録する。 */
    fun configureModule(info: ApplicationInfo) {
        moduleInfo = info
    }

    /** 3 段フォールバックで `libdexkit.so` をロードする。失敗時は状態を固定しない。 */
    @Synchronized
    fun load() {
        if (loaded) return
        val info = moduleInfo
        val nativeDir = info?.nativeLibraryDir?.takeIf { it.isNotEmpty() }?.let(::File)
        val sourceApk = info?.sourceDir?.takeIf { it.isNotEmpty() }?.let(::File)
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        val candidates = resolveCandidates(nativeDir, sourceApk, abis)
        var lastError: LinkageError? = null
        for (candidate in candidates) {
            try {
                when (candidate) {
                    is LoadCandidate.AbsolutePath -> System.load(candidate.path)
                    is LoadCandidate.LibraryName -> System.loadLibrary(candidate.name)
                }
                loaded = true
                return
            } catch (error: LinkageError) {
                lastError = error
            }
        }
        throw lastError ?: UnsatisfiedLinkError("libdexkit.so could not be loaded")
    }

    /**
     * 利用可能なロード候補を優先順位順に列挙する純粋関数。
     * ユニットテストから直接検証できるよう Android API 依存を排除している。
     */
    internal fun resolveCandidates(
        nativeLibDir: File?,
        sourceApk: File?,
        abis: Array<String>,
    ): List<LoadCandidate> {
        val candidates = mutableListOf<LoadCandidate>()
        if (nativeLibDir != null) {
            val extracted = File(nativeLibDir, LIBRARY_FILE_NAME)
            if (extracted.isFile) {
                candidates += LoadCandidate.AbsolutePath(extracted.absolutePath)
            }
        }
        if (sourceApk != null && sourceApk.isFile) {
            runCatching {
                ZipFile(sourceApk).use { zip ->
                    for (abi in abis) {
                        val entryName = "lib/$abi/$LIBRARY_FILE_NAME"
                        val entry = zip.getEntry(entryName)
                        if (entry != null && entry.method == ZipEntry.STORED) {
                            candidates += LoadCandidate.AbsolutePath("${sourceApk.absolutePath}!/$entryName")
                        }
                    }
                }
            }
        }
        candidates += LoadCandidate.LibraryName(LIBRARY_NAME)
        return candidates
    }

    private const val LIBRARY_NAME = "dexkit"
    private const val LIBRARY_FILE_NAME = "libdexkit.so"
}
