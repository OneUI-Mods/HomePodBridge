package net.ryuya_dev.homepodbridge

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.AtomicFile
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.UnlockGate
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties
import java.util.StringJoiner
import java.util.TreeSet
import net.ryuya_dev.homepodbridge.compat.DexRuntimeCache
import net.ryuya_dev.homepodbridge.hook.Hooks

/**
 * SystemUI プロセス向け CrashGuard の永続判定ロジック。
 *
 * JVM ユニットテストから直接検証できるよう Android 固有の I/O と分離している。
 * - 600 秒以内に 3 回連続クラッシュ（`ApplicationExitInfo` または `healthy()` 未到達終了）したら自動抑止する。
 * - モジュール版・SystemUI 版・`Build.FINGERPRINT` の更新、または `resetEpoch` 更新で自動解除する。
 */
internal class SystemUiCrashGuardState {
    /** `ApplicationExitInfo` から抽出した終了記録。 */
    data class ExitRecord(
        val pid: Int,
        val time: Long,
        val reason: Int,
        val signal: Int,
        val importance: Int = 0,
        val description: String? = null,
    )

    var blocked: Boolean = false
    var cause: String = ""
    var moduleVersion: Int = 0
    var hostVersion: Long = 0L
    var fingerprint: String = ""
    var resetEpoch: Long = 0L
    var boot: Int = -1
    var lastObserved: Long = 0L
    var lastStopAt: Long = 0L
    var armedPid: Int = -1
    var armedAt: Long = 0L
    var armedHealthy: Boolean = false
    val crashes: TreeSet<Long> = TreeSet()

    /** 前回起動の終了履歴・`healthy()` 到達状況・更新有無・手動リセットを評価して状態を更新する。 */
    fun observe(
        now: Long,
        currentBoot: Int,
        currentPid: Int,
        requestedResetEpoch: Long,
        exits: List<ExitRecord>,
        currentModuleVersion: Int,
        currentHostVersion: Long,
        currentFingerprint: String,
    ) {
        val versionOrOsChanged =
            (currentModuleVersion > 0 &&
                moduleVersion > 0 &&
                moduleVersion != currentModuleVersion) ||
                (currentHostVersion > 0L &&
                    hostVersion > 0L &&
                    hostVersion != currentHostVersion) ||
                (currentFingerprint.isNotEmpty() &&
                    fingerprint.isNotEmpty() &&
                    fingerprint != currentFingerprint)
        if (versionOrOsChanged) {
            clearSuppression()
        }
        if (currentModuleVersion > 0) moduleVersion = currentModuleVersion
        if (currentHostVersion > 0L) hostVersion = currentHostVersion
        if (currentFingerprint.isNotEmpty()) fingerprint = currentFingerprint

        if (requestedResetEpoch > 0L && requestedResetEpoch > resetEpoch) {
            clearSuppression()
            resetEpoch = requestedResetEpoch
        }

        if (now < lastObserved) {
            crashes.clear()
        }
        pruneCrashes(now)

        var countedUnhealthy = false
        if (armedPid > 0 && armedPid != currentPid) {
            val sameBoot = boot == -1 || boot == currentBoot
            val matchingExits =
                if (sameBoot) {
                    exits.filter { exit ->
                        exit.pid == armedPid &&
                            exit.time >= armedAt &&
                            exit.time <= now &&
                            exit.reason != ApplicationExitInfo.REASON_UNKNOWN
                    }
                } else {
                    emptyList()
                }
            if (matchingExits.isNotEmpty()) {
                for (exit in matchingExits) {
                    if (isCrashExit(exit) && now - exit.time <= WINDOW_MS) {
                        crashes.add(exit.time)
                    }
                }
            } else if (
                !armedHealthy &&
                    boot == currentBoot &&
                    armedAt > 0L &&
                    now >= armedAt &&
                    now - armedAt <= WINDOW_MS
            ) {
                // 同一ブート内で healthy() 到達前にプロセスが終了し、正常終了記録もない場合は異常終了として計上する。
                var stamp = now
                while (crashes.contains(stamp)) stamp--
                crashes.add(stamp)
                countedUnhealthy = true
            }
            armedPid = -1
            armedAt = 0L
            armedHealthy = false
        }

        while (crashes.size > MAX_STORED_CRASHES) {
            crashes.pollFirst()
        }
        boot = currentBoot
        lastObserved = now

        if (!blocked && crashes.isNotEmpty()) {
            // 期間内の最新の終了を今回の 1 件として扱い、残りを過去の回数として渡す。
            val scopeSignature = "$fingerprint|$hostVersion"
            val (_, next) =
                CrashGuardPolicy.evaluateBegin(
                    CrashGuardState(
                        moduleVersion = moduleVersion,
                        scopeSignature = scopeSignature,
                        strikes = crashes.size - 1,
                        disabled = false,
                        resetEpoch = resetEpoch,
                        lastAttemptAtMs = crashes.last(),
                        windowStartAtMs = crashes.first(),
                    ),
                    moduleVersion = moduleVersion,
                    scopeSignature = scopeSignature,
                    resetEpoch = resetEpoch,
                    nowMs = crashes.last(),
                    maxStrikes = LIMIT,
                    strikeWindowMs = WINDOW_MS,
                )
            if (next.disabled) {
                blocked = true
                cause = if (countedUnhealthy) CAUSE_UNHEALTHY_LOOP else CAUSE_CRASH_LOOP
                lastStopAt = now
            }
        }
    }

    /** フック登録直前に現在プロセスを監視対象として記録する。 */
    fun arm(pid: Int, now: Long) {
        check(!blocked) { "SystemUI CrashGuard is blocked" }
        armedPid = pid
        armedAt = now
        armedHealthy = false
    }

    /** 一定時間安定稼働した現在プロセスを正常到達済みとして記録する。 */
    fun markHealthy(pid: Int): Boolean {
        if (armedPid != pid || armedHealthy) return false
        armedHealthy = true
        return true
    }

    /** 予期せぬ永続化障害時に安全側へ倒して保護を発動する。 */
    fun failClosed(reason: String, now: Long) {
        blocked = true
        cause = reason
        lastStopAt = now
        armedPid = -1
        armedAt = 0L
        armedHealthy = false
    }

    /** 状態を [Properties] 形式へ直列化する。 */
    fun encode(): Properties {
        val properties = Properties()
        properties.setProperty("format", FORMAT_VERSION)
        properties.setProperty("blocked", blocked.toString())
        properties.setProperty("cause", cause)
        if (moduleVersion > 0) properties.setProperty("module_version", moduleVersion.toString())
        if (hostVersion > 0L) properties.setProperty("host_version", hostVersion.toString())
        if (fingerprint.isNotEmpty()) properties.setProperty("fingerprint", fingerprint)
        properties.setProperty("reset_epoch", resetEpoch.toString())
        properties.setProperty("boot", boot.toString())
        properties.setProperty("last_observed", lastObserved.toString())
        properties.setProperty("last_stop_at", lastStopAt.toString())
        properties.setProperty("armed_pid", armedPid.toString())
        properties.setProperty("armed_at", armedAt.toString())
        properties.setProperty("armed_healthy", armedHealthy.toString())
        val joiner = StringJoiner(";")
        for (time in crashes) joiner.add(time.toString())
        properties.setProperty("crashes", joiner.toString())
        return properties
    }

    private fun clearSuppression() {
        val clean =
            CrashGuardPolicy.evaluateHealthy(moduleVersion, "$fingerprint|$hostVersion", resetEpoch)
        blocked = clean.disabled
        cause = ""
        crashes.clear()
        armedPid = -1
        armedAt = 0L
        armedHealthy = false
    }

    private fun pruneCrashes(now: Long) {
        crashes.removeIf { time -> time > now || now - time > WINDOW_MS }
    }

    companion object {
        const val LIMIT: Int = CrashGuardPolicy.DEFAULT_MAX_STRIKES
        const val WINDOW_MS: Long = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS
        const val HEALTHY_DELAY_MS: Long = 18_000L
        const val IMPORTANCE_VISIBLE: Int = 200
        const val CAUSE_CRASH_LOOP: String = "crash_loop"
        const val CAUSE_UNHEALTHY_LOOP: String = "unhealthy_loop"
        const val CAUSE_GUARD_ERROR: String = "guard_error"
        private const val FORMAT_VERSION: String = "1"
        private const val MAX_STORED_CRASHES: Int = 16

        /**
         * `ApplicationExitInfo` の終了理由が SystemUI クラッシュ保護の対象かを判定する。
         *
         * `REASON_CRASH` / `REASON_CRASH_NATIVE` / フォアグラウンド `REASON_ANR` / 初期化失敗 /
         * 致命的シグナル（SIGABRT/SIGBUS/SIGSEGV）のみ計上し、手動再起動や背景 ANR は除外する。
         */
        fun isCrashExit(exit: ExitRecord): Boolean {
            return when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
                ApplicationExitInfo.REASON_ANR -> {
                    val isBackgroundAnr =
                        exit.importance > IMPORTANCE_VISIBLE ||
                            exit.description
                                ?.trimStart()
                                ?.startsWith("bg anr", ignoreCase = true) == true
                    !isBackgroundAnr
                }
                ApplicationExitInfo.REASON_SIGNALED ->
                    exit.signal == 6 || exit.signal == 7 || exit.signal == 11
                else -> false
            }
        }

        /** [Properties] から状態を復元する。破損時は例外を送出する。 */
        fun decode(properties: Properties): SystemUiCrashGuardState {
            require(properties.getProperty("format") == FORMAT_VERSION) {
                "Unexpected guard format"
            }
            val blockedRaw = properties.getProperty("blocked")
            require(blockedRaw == "true" || blockedRaw == "false") { "Invalid blocked flag" }
            val state = SystemUiCrashGuardState()
            state.blocked = blockedRaw.toBoolean()
            state.cause = properties.getProperty("cause", "")
            state.moduleVersion = properties.getProperty("module_version", "0").toIntOrNull() ?: 0
            state.hostVersion = properties.getProperty("host_version", "0").toLongOrNull() ?: 0L
            state.fingerprint = properties.getProperty("fingerprint", "")
            state.resetEpoch = properties.getProperty("reset_epoch", "0").toLongOrNull() ?: 0L
            state.boot = properties.getProperty("boot", "-1").toInt()
            state.lastObserved = properties.getProperty("last_observed", "0").toLong()
            state.lastStopAt = properties.getProperty("last_stop_at", "0").toLong()
            state.armedPid = properties.getProperty("armed_pid", "-1").toInt()
            state.armedAt = properties.getProperty("armed_at", "0").toLong()
            state.armedHealthy = properties.getProperty("armed_healthy", "false").toBoolean()
            val crashesRaw = properties.getProperty("crashes", "")
            if (crashesRaw.isNotEmpty()) {
                for (token in crashesRaw.split(';')) {
                    if (token.isNotEmpty()) state.crashes.add(token.toLong())
                }
            }
            require(state.crashes.size <= MAX_STORED_CRASHES) { "Guard crash history overflow" }
            return state
        }
    }
}

/**
 * SystemUI プロセス内で動作する軽量 CrashGuard。
 *
 * DE ストレージ専用サブディレクトリ（`homepodbridge_guard/guard.properties`）へ `AtomicFile` + `fd.sync()` で同期保存し、ホスト
 * `filesDir` 本体の権限は変更しない。
 */
internal class SystemUiCrashGuard
private constructor(
    private val context: Context,
    private val mainHandler: Handler,
) {
    private val stateLock = Any()
    private val file: AtomicFile by lazy {
        val deviceContext = context.createDeviceProtectedStorageContext()
        AtomicFile(File(File(deviceContext.filesDir, GUARD_DIR_NAME), GUARD_FILE_NAME))
    }
    @Volatile private var initializing = true
    private val worker =
        BackgroundExecutors.serial("HomePodGuard", daemon = true, idleMillis = 10_000L)
    private var state = SystemUiCrashGuardState()
    private var unlockCancel: CancelHandle? = null
    private var healthyRunnable: Runnable? = null
    @Volatile private var retired: Boolean = false
    private var hostVersion: Long = 0L

    /** 現在フック登録が抑止中かどうかを返す。 */
    fun isBlocked(): Boolean = synchronized(stateLock) { state.blocked }

    /** バックグラウンド処理が空であり、ホットリロード可能かどうかを返す。 */
    fun readyForHotReload(): Boolean =
        !initializing && worker.activeCount == 0 && worker.queue.isEmpty()

    /** ホットリロード時や終了時に旧 `healthy()` タイマーとアンロック監視を確実に解除する。 */
    fun retire() {
        retired = true
        val pendingTimer =
            synchronized(stateLock) {
                healthyRunnable.also { healthyRunnable = null }
            }
        if (pendingTimer != null) {
            mainHandler.removeCallbacks(pendingTimer)
        }
        cancelUnlockWait()
        worker.shutdown()
    }

    private fun start(onBlocked: () -> Unit, onAllowed: () -> Unit) {
        val now = System.currentTimeMillis()
        val currentPid = Process.myPid()
        hostVersion = readHostVersion(context)
        val bootCount = readBootCount(context)
        val exits = readRecentExits(context)

        val allowedImmediately =
            synchronized(stateLock) {
                try {
                    loadLocked()
                    state.observe(
                        now = now,
                        currentBoot = bootCount,
                        currentPid = currentPid,
                        requestedResetEpoch = 0L,
                        exits = exits,
                        currentModuleVersion = BuildConfig.VERSION_CODE,
                        currentHostVersion = hostVersion,
                        currentFingerprint = Build.FINGERPRINT,
                    )
                    if (!state.blocked) {
                        state.arm(currentPid, now)
                        saveLocked()
                        true
                    } else {
                        saveLocked()
                        false
                    }
                } catch (error: Throwable) {
                    state.failClosed(SystemUiCrashGuardState.CAUSE_GUARD_ERROR, now)
                    runCatching { saveLocked() }
                    Hooks.log("HomePod Bridge: SystemUI CrashGuard failed closed: $error")
                    false
                }
            }

        // 永続化を終えてからメインスレッドへ戻す。退役した世代の登録は行わない。
        mainHandler.post {
            initializing = false
            if (retired) return@post
            if (allowedImmediately) {
                scheduleHealthyTimer(currentPid)
                runCatching(onAllowed).onFailure(Hooks::log)
                runAfterUnlock { publishStatus() }
                Hooks.log(
                    "HomePod Bridge: SystemUI CrashGuard armed (recent crashes=${crashCount()})",
                )
            } else {
                onBlocked()
                Hooks.log(
                    "HomePod Bridge: SystemUI CrashGuard BLOCKED (cause=${currentCause()}, " +
                        "recent crashes=${crashCount()})",
                )
                runAfterUnlock { checkRemoteResetAndPublish(onAllowed) }
            }
        }
    }

    private fun scheduleHealthyTimer(pid: Int) {
        val timer = Runnable {
            if (retired) return@Runnable
            if (worker.isShutdown) return@Runnable
            runCatching {
                worker.execute {
                    if (retired) return@execute
                    synchronized(stateLock) {
                        if (state.markHealthy(pid)) {
                            runCatching { saveLocked() }
                                .onFailure { Hooks.log("HomePod Bridge: healthy save failed: $it") }
                        }
                    }
                }
            }
        }
        val previous =
            synchronized(stateLock) {
                healthyRunnable.also { healthyRunnable = timer }
            }
        if (previous != null) {
            mainHandler.removeCallbacks(previous)
        }
        if (!retired) {
            mainHandler.postDelayed(timer, SystemUiCrashGuardState.HEALTHY_DELAY_MS)
        }
    }

    private fun checkRemoteResetAndPublish(onAllowed: () -> Unit) {
        if (retired || worker.isShutdown) return
        runCatching {
            worker.execute {
                if (retired) return@execute
                val remoteEpoch = fetchRemoteResetEpoch()
                val unlockedByReset =
                    if (remoteEpoch > 0L) {
                        synchronized(stateLock) {
                            if (state.blocked && remoteEpoch > state.resetEpoch) {
                                val now = System.currentTimeMillis()
                                val pid = Process.myPid()
                                state.observe(
                                    now = now,
                                    currentBoot = readBootCount(context),
                                    currentPid = pid,
                                    requestedResetEpoch = remoteEpoch,
                                    exits = emptyList(),
                                    currentModuleVersion = BuildConfig.VERSION_CODE,
                                    currentHostVersion = hostVersion,
                                    currentFingerprint = Build.FINGERPRINT,
                                )
                                if (!state.blocked) {
                                    state.arm(pid, now)
                                    runCatching { saveLocked() }
                                        .onFailure {
                                            state.failClosed(
                                                SystemUiCrashGuardState.CAUSE_GUARD_ERROR,
                                                now,
                                            )
                                            Hooks.log(it)
                                        }
                                        .isSuccess
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }
                    } else {
                        false
                    }
                publishStatusSync()
                if (unlockedByReset && !retired) {
                    val pid = Process.myPid()
                    mainHandler.post {
                        if (retired) return@post
                        scheduleHealthyTimer(pid)
                        runCatching(onAllowed).onFailure(Hooks::log)
                    }
                    Hooks.log("HomePod Bridge: SystemUI CrashGuard released by manual reset")
                }
            }
        }
    }

    private fun publishStatus() {
        if (retired || worker.isShutdown) return
        runCatching {
            worker.execute {
                if (!retired) publishStatusSync()
            }
        }
    }

    private fun publishStatusSync() {
        val payload =
            synchronized(stateLock) {
                Bundle().apply {
                    putBoolean("blocked", state.blocked)
                    putInt("crashCount", state.crashes.size)
                    putString("cause", state.cause)
                    putLong("resetEpoch", state.resetEpoch)
                    putInt("moduleVersion", BuildConfig.VERSION_CODE)
                    putLong("hostVersion", hostVersion)
                    putString("fingerprint", Build.FINGERPRINT)
                }
            }
        val uri = Uri.parse("content://${RootProtocol.AUTHORITY}")
        for (attempt in 0..2) {
            if (retired) return
            val result = runCatching {
                DexRuntimeCache.callUnstable(context, uri, "guard_status", null, payload)
            }
                .getOrNull()
            if (result != null) return
            if (attempt < 2) SystemClock.sleep(1000L)
        }
    }

    private fun fetchRemoteResetEpoch(): Long {
        val uri = Uri.parse("content://${RootProtocol.AUTHORITY}")
        for (attempt in 0..2) {
            if (retired) return 0L
            val result = runCatching {
                DexRuntimeCache.callUnstable(context, uri, "guard_config", null, null)
            }
                .getOrNull()
            if (result != null) return result.getLong("resetEpoch", 0L)
            if (attempt < 2) SystemClock.sleep(1000L)
        }
        return 0L
    }

    private fun runAfterUnlock(action: () -> Unit) {
        if (retired) return
        val handle =
            runCatching { UnlockGate.whenUnlocked(context) { if (!retired) action() } }.getOrNull()
                ?: return
        if (handle === CancelHandle.NO_OP) return

        // 登録中に退役した場合や別の待機が先に登録された場合は、ロックの外で解除する。
        val cancelNow =
            synchronized(stateLock) {
                if (retired || unlockCancel != null) true
                else {
                    unlockCancel = handle
                    false
                }
            }
        if (cancelNow) runCatching { handle.cancel() }
    }

    private fun cancelUnlockWait() {
        val handle = synchronized(stateLock) { unlockCancel.also { unlockCancel = null } } ?: return
        runCatching { handle.cancel() }
    }

    private fun crashCount(): Int = synchronized(stateLock) { state.crashes.size }

    private fun currentCause(): String = synchronized(stateLock) { state.cause }

    @Throws(IOException::class)
    private fun loadLocked() {
        val base = file.baseFile
        val backup = File(base.path + ".bak")
        if (!base.exists() && !backup.exists()) return
        if (base.exists() && base.length() > MAX_FILE_BYTES) {
            throw IOException("CrashGuard file exceeds size limit")
        }
        val properties = Properties()
        file.openRead().use { input -> properties.load(input) }
        state = SystemUiCrashGuardState.decode(properties)
    }

    @Throws(IOException::class)
    private fun saveLocked() {
        val dir = file.baseFile.parentFile
        if (dir != null && !dir.exists()) {
            // 専用サブディレクトリのみ作成し、ホスト filesDir 本体の権限には一切触れない。
            dir.mkdirs()
        }
        var output: FileOutputStream? = null
        try {
            output = file.startWrite()
            state.encode().store(output, "HomePodBridge SystemUI CrashGuard")
            output.flush()
            output.fd.sync()
            file.finishWrite(output)
        } catch (error: Throwable) {
            if (output != null) file.failWrite(output)
            throw IOException("Could not persist SystemUI CrashGuard", error)
        }
    }

    companion object {
        const val GUARD_DIR_NAME: String = "homepodbridge_guard"
        const val GUARD_FILE_NAME: String = "guard.properties"
        private const val MAX_FILE_BYTES: Long = 16_384L

        /** CrashGuard を初期化・評価し、フック登録が許可された場合のみ [onAllowed] を呼び出す。 */
        fun open(
            context: Context,
            mainHandler: Handler,
            onBlocked: () -> Unit = {},
            onAllowed: () -> Unit,
        ): SystemUiCrashGuard {
            val guard = SystemUiCrashGuard(context, mainHandler)
            guard.worker.execute { guard.start(onBlocked, onAllowed) }
            return guard
        }

        private fun readHostVersion(context: Context): Long = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }
            .getOrDefault(0L)

        private fun readBootCount(context: Context): Int = runCatching {
            Global.getInt(context.contentResolver, Global.BOOT_COUNT, -1)
        }
            .getOrDefault(-1)

        private fun readRecentExits(context: Context): List<SystemUiCrashGuardState.ExitRecord> =
            runCatching {
                val manager =
                    context.getSystemService(ActivityManager::class.java) ?: return emptyList()
                manager
                    .getHistoricalProcessExitReasons(context.packageName, 0, 16)
                    .filter { it.processName == context.packageName }
                    .map { exit ->
                        SystemUiCrashGuardState.ExitRecord(
                            pid = exit.pid,
                            time = exit.timestamp,
                            reason = exit.reason,
                            signal = exit.status,
                            importance = exit.importance,
                            description = exit.description,
                        )
                    }
            }
            .getOrDefault(emptyList())
    }
}
