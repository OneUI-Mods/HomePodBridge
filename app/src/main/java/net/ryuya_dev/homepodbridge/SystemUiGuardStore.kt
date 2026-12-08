package net.ryuya_dev.homepodbridge

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import kotlin.math.max

/**
 * モジュールアプリ側で SystemUI CrashGuard の状態と手動リセットエポックを同期管理するストア。
 *
 * ブロック状態および手動リセットは直後クラッシュでもロストしないよう `commit()` で同期保存する。
 */
internal object SystemUiGuardStore {
    /** アプリ UI・Provider 間で共有する保護状態スナップショット。 */
    data class Status(
        val blocked: Boolean,
        val crashCount: Int,
        val cause: String,
        val resetEpoch: Long,
        val updatedAt: Long,
        val moduleVersion: Int,
        val hostVersion: Long,
        val fingerprint: String,
    )

    private const val PREFS_NAME = "system_ui_guard"
    private const val KEY_BLOCKED = "blocked"
    private const val KEY_CRASH_COUNT = "crash_count"
    private const val KEY_CAUSE = "cause"
    private const val KEY_RESET_EPOCH = "reset_epoch"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val KEY_MODULE_VERSION = "blocked_module_version"
    private const val KEY_HOST_VERSION = "blocked_host_version"
    private const val KEY_FINGERPRINT = "blocked_fingerprint"

    private val resetWorker =
        BackgroundExecutors.serial("HomePodGuardReset", daemon = true, idleMillis = 10_000L)

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 保存済み状態を読み取り、モジュール・SystemUI・OS が更新されていればブロックを自動解除する。
     */
    fun read(context: Context): Status {
        val prefs = preferences(context)
        val currentHostVersion = currentSystemUiVersion(context)
        val current =
            Status(
                blocked = prefs.getBoolean(KEY_BLOCKED, false),
                crashCount = prefs.getInt(KEY_CRASH_COUNT, 0),
                cause = prefs.getString(KEY_CAUSE, "") ?: "",
                resetEpoch = prefs.getLong(KEY_RESET_EPOCH, 0L),
                updatedAt = prefs.getLong(KEY_UPDATED_AT, 0L),
                moduleVersion = prefs.getInt(KEY_MODULE_VERSION, 0),
                hostVersion = prefs.getLong(KEY_HOST_VERSION, 0L),
                fingerprint = prefs.getString(KEY_FINGERPRINT, "") ?: "",
            )
        if (
            shouldAutoRelease(
                status = current,
                currentModuleVersion = BuildConfig.VERSION_CODE,
                currentHostVersion = currentHostVersion,
                currentFingerprint = Build.FINGERPRINT,
            )
        ) {
            val released =
                current.copy(
                    blocked = false,
                    crashCount = 0,
                    cause = "",
                    moduleVersion = BuildConfig.VERSION_CODE,
                    hostVersion = currentHostVersion,
                    fingerprint = Build.FINGERPRINT,
                )
            prefs
                .edit()
                .putBoolean(KEY_BLOCKED, false)
                .putInt(KEY_CRASH_COUNT, 0)
                .putString(KEY_CAUSE, "")
                .putInt(KEY_MODULE_VERSION, BuildConfig.VERSION_CODE)
                .putLong(KEY_HOST_VERSION, currentHostVersion)
                .putString(KEY_FINGERPRINT, Build.FINGERPRINT)
                .commit()
            return released
        }
        return current
    }

    /** SystemUI 側から報告された保護状態を同期保存 (`commit()`) する。 */
    fun saveReported(
        context: Context,
        blocked: Boolean,
        crashCount: Int,
        cause: String,
        moduleVersion: Int,
        hostVersion: Long,
        fingerprint: String,
    ) {
        val prefs = preferences(context)
        val effectiveHostVersion =
            if (hostVersion > 0L) hostVersion else currentSystemUiVersion(context)
        val effectiveFingerprint = fingerprint.ifEmpty { Build.FINGERPRINT }
        prefs
            .edit()
            .putBoolean(KEY_BLOCKED, blocked)
            .putInt(KEY_CRASH_COUNT, crashCount.coerceAtLeast(0))
            .putString(KEY_CAUSE, cause)
            .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            .putInt(KEY_MODULE_VERSION, if (moduleVersion > 0) moduleVersion else BuildConfig.VERSION_CODE)
            .putLong(KEY_HOST_VERSION, effectiveHostVersion)
            .putString(KEY_FINGERPRINT, effectiveFingerprint)
            .commit()
    }

    /**
     * ユーザーの手動操作により `resetEpoch` を更新し、ブロック状態を同期解除 (`commit()`) する。
     * あわせて DexKit キャッシュも非同期でリセットして再探索を促す。
     */
    fun reset(context: Context): Long {
        val prefs = preferences(context)
        val nextEpoch = nextResetEpoch(prefs.getLong(KEY_RESET_EPOCH, 0L), System.currentTimeMillis())
        prefs
            .edit()
            .putBoolean(KEY_BLOCKED, false)
            .putInt(KEY_CRASH_COUNT, 0)
            .putString(KEY_CAUSE, "")
            .putLong(KEY_RESET_EPOCH, nextEpoch)
            .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            .putInt(KEY_MODULE_VERSION, BuildConfig.VERSION_CODE)
            .putLong(KEY_HOST_VERSION, currentSystemUiVersion(context))
            .putString(KEY_FINGERPRINT, Build.FINGERPRINT)
            .commit()
        val appContext = context.applicationContext ?: context
        resetWorker.execute {
            runCatching {
                appContext.contentResolver.call(
                    Uri.parse("content://${BuildConfig.APPLICATION_ID}.dexkit/ready"),
                    "reset",
                    null,
                    null,
                )
            }
        }
        return nextEpoch
    }

    /** ブロック記録時からモジュール版・SystemUI 版・OS フィンガープリントのいずれかが変化したか判定する純粋関数。 */
    internal fun shouldAutoRelease(
        status: Status,
        currentModuleVersion: Int,
        currentHostVersion: Long,
        currentFingerprint: String,
    ): Boolean {
        if (!status.blocked) return false
        if (currentModuleVersion > 0 && status.moduleVersion != currentModuleVersion) return true
        if (currentHostVersion > 0L && status.hostVersion > 0L && status.hostVersion != currentHostVersion) {
            return true
        }
        if (
            currentFingerprint.isNotEmpty() &&
                status.fingerprint.isNotEmpty() &&
                status.fingerprint != currentFingerprint
        ) {
            return true
        }
        return false
    }

    /** 単調増加する手動リセットエポック値を計算する純粋関数。 */
    internal fun nextResetEpoch(previousEpoch: Long, now: Long): Long =
        max(previousEpoch + 1L, now.coerceAtLeast(1L))

    private fun currentSystemUiVersion(context: Context): Long =
        runCatching {
            context.packageManager.getPackageInfo("com.android.systemui", 0).longVersionCode
        }.getOrDefault(0L)
}
