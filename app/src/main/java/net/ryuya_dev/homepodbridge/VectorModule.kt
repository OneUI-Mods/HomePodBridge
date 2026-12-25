package net.ryuya_dev.homepodbridge

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaRoute2Info
import android.media.RoutingSessionInfo
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.jvm.JvmStatic
import net.ryuya_dev.homepodbridge.compat.DexRuntimeCache
import net.ryuya_dev.homepodbridge.compat.DexSymbols
import net.ryuya_dev.homepodbridge.hook.HookCallback
import net.ryuya_dev.homepodbridge.hook.HookCallback.MethodHookParam
import net.ryuya_dev.homepodbridge.hook.Hooks
import net.ryuya_dev.homepodbridge.hook.Reflect
import net.ryuya_dev.homepodbridge.startup.FirstUnlockGate

/** 対象の SystemUI プロセス内でブリッジ所有の経路を公開する。 */
class VectorModule : XposedModule() {
    private val firstUnlock = FirstUnlockGate()
    private val pendingOldHooks = PendingOldHooks(onError = Hooks::log)
    private val main = Handler(Looper.getMainLooper())
    private var processName: String? = null
    private var host: Context? = null
    private var hostLoader: ClassLoader? = null
    private var registration: BridgeRegistration? = null
    private var crashGuard: SystemUiCrashGuard? = null
    @Volatile private var deoptSession: AutoDeoptSession? = null
    private var recoveryState: Array<*>? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        if (!RootConnector.supportedOnPlatform) {
            detach()
            return
        }
        processName = param.processName
        DexRuntimeCache.configureModule(moduleApplicationInfo)
        Hooks.attach(this)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return
        if (
            !RootConnector.supportedOnPlatform ||
                param.packageName != SYSTEM_UI ||
                !ProcessGuards.isEligibleAppProcess(
                    packageName = SYSTEM_UI,
                    processName = processName,
                    isFirstPackage = param.isFirstPackage,
                    requireMainProcess = true,
                )
        ) {
            // 対象外の補助プロセス（:screenshot等）はデタッチし、ホットリロード拒否によるDEXリークを防ぐ。
            detach()
            return
        }
        val loader = param.classLoader
        val bootstrap = arrayOfNulls<HookCallback.Unhook>(1)
        bootstrap[0] =
            Reflect.findAndHookMethod(
                Application::class.java,
                "attach",
                Context::class.java,
                object : HookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val context = param.args[0] as? Context ?: return
                        if (param.hasThrowable() || context.packageName != SYSTEM_UI) return
                        bootstrap[0]?.unhook()
                        host = context
                        hostLoader = loader
                        // CrashGuard で抑止中でないことを確認した上で SystemUI フックを登録する。
                        crashGuard =
                            SystemUiCrashGuard.open(context, main) {
                                val session = startDeoptSession(loader)
                                installRouteHooks(loader)
                                firstUnlock.run(context) {
                                    SystemRouteTransfer.context = context
                                    DexSymbols.whenPrepared(context) {
                                        // 探索完了の通知が退役後に届いた場合は旧フックを復活させない。
                                        if (deoptSession !== session) return@whenPrepared
                                        SystemVolumeUi.install(loader)
                                        session.scheduleCallGraph(context)
                                    }
                                    runCatching {
                                        startRegistration(
                                            context,
                                            loader,
                                            SystemAudioBridge(
                                                context,
                                                moduleApplicationInfo.sourceDir,
                                            ),
                                        )
                                    }
                                        .onFailure { Hooks.log(it) }
                                }
                            }
                    }
                },
            )
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (processName != SYSTEM_UI) return false
        return MainThreadReload.run(main) {
            val guard = crashGuard
            if (guard != null && !guard.readyForHotReload()) return@run false
            if (!SystemRouteTransfer.readyForHotReload()) return@run false
            val current = registration
            if (current == null) {
                val fallback =
                    recoveryState
                        ?: if (guard?.isBlocked() == true && host != null && hostLoader != null) {
                            arrayOf(host, hostLoader)
                        } else {
                            return@run false
                        }
                param.setSavedInstanceState(fallback)
            } else {
                if (current.registering.get()) return@run false
                val accepted = Hooks.tryRetire {
                    SystemRouteTransfer.readyForHotReload() &&
                        current.bridge.tryRetire {
                            param.setSavedInstanceState(arrayOf(host, hostLoader))
                        }
                }
                if (!accepted) return@run false
            }

            // 通常時も復旧待ちのときも、退役が確定してから旧世代の待機とフックを解除する。
            firstUnlock.cancel()
            pendingOldHooks.unhookAll()
            retireDeoptSession()
            guard?.retire()
            crashGuard = null
            if (current != null) {
                current.close()
                registration = null
            }
            SystemRouteTransfer.retire()
            DexSymbols.detachObserver()
            recoveryState = null
            true
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        pendingOldHooks.track(param.oldHookHandles)
        check(RootConnector.supportedOnPlatform)
        val state = requireNotNull(param.savedInstanceState as? Array<*>)
        val context = requireNotNull(state.getOrNull(0) as? Context)
        check(context.packageName == SYSTEM_UI && param.processName == SYSTEM_UI)
        onModuleLoaded(param)
        val dispatched =
            MainThreadReload.run(main) {
                host = context
                hostLoader = context.classLoader
                recoveryState = state
                crashGuard =
                    SystemUiCrashGuard.open(
                        context,
                        main,
                        onBlocked = { pendingOldHooks.unhookAll() },
                    ) {
                        firstUnlock.run(context) {
                            DexSymbols.whenPrepared(context, requireProof = true) {
                                if (recoveryState !== state) return@whenPrepared
                                pendingOldHooks.unhookAfter {
                                    runCatching { installAfterReload(context) }
                                        .onFailure(Hooks::log)
                                }
                            }
                        }
                    }
                true
            }
        check(dispatched) { "SystemUI main thread was unavailable" }
    }

    private fun installAfterReload(context: Context) {
        val loader = context.classLoader
        val session = startDeoptSession(loader)
        installRouteHooks(loader)
        SystemVolumeUi.install(loader)
        session.scheduleCallGraph(context)
        SystemRouteTransfer.context = context
        startRegistration(
            context,
            loader,
            SystemAudioBridge(context, moduleApplicationInfo.sourceDir),
        ) {
            Hooks.log(
                "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} " +
                    "version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}",
            )
        }
        recoveryState = null
    }

    private fun startDeoptSession(loader: ClassLoader): AutoDeoptSession {
        deoptSession?.retire()
        val session =
            AutoDeoptSession(
                module = this,
                loader = loader,
                moduleInfo = runCatching { moduleApplicationInfo }.getOrNull(),
                moduleVersion = BuildConfig.VERSION_CODE,
                feature = "systemui_hooks",
                logTag = "HomePodBridge",
            )
        deoptSession = session
        Hooks.attachDeoptSession(session)
        return session
    }

    private fun retireDeoptSession() {
        deoptSession?.retire()
        deoptSession = null
        Hooks.attachDeoptSession(null)
    }

    private fun startRegistration(
        context: Context,
        loader: ClassLoader,
        bridge: SystemAudioBridge,
        onRegistered: (() -> Unit)? = null,
    ) {
        val owner = BridgeRegistration(context, bridge, onRegistered)
        context.registerReceiver(
            owner,
            IntentFilter(RootProtocol.REQUEST),
            Context.RECEIVER_EXPORTED,
        )
        registration = owner
        host = context
        hostLoader = loader
        owner.request()
    }

    private fun installRouteHooks(loader: ClassLoader) {
        val manager = Reflect.findClassIfExists("android.media.MediaRouter2Manager", loader)
        if (manager == null) return
        SystemRouteTransfer.install(manager)
        val proxy =
            Reflect.findClassIfExists(
                "android.media.MediaRouter2\$ProxyMediaRouter2Impl",
                loader,
            )
        if (proxy != null) SystemRouteTransfer.install(proxy)
        val includeBridge: HookCallback =
            object : HookCallback() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val patternPrefix0 = param.hasThrowable() || param.args.size != 1
                    val original =
                        if (!patternPrefix0) param.getResult() as? MutableList<*> else null
                    if (patternPrefix0 || original == null) return
                    val target: Any? = param.args[0]
                    val client: String? =
                        if (target is String) target as String?
                        else if (target is RoutingSessionInfo)
                            (target as RoutingSessionInfo).getClientPackageName()
                        else null
                    if (client == null || client.isEmpty() || RootProtocol.PACKAGE == client) return
                    try {
                        val all = Reflect.callMethod(param.thisObject, "getAllRoutes")
                        if (all !is MutableList<*> || all.isEmpty()) return
                        // 非ブリッジ経路でリフレクションやMap/List確保を一切行わない高速パス
                        var extras: ArrayList<MediaRoute2Info>? = null
                        for (route in all) {
                            if (route !is MediaRoute2Info) continue
                            if (!route.getFeatures().contains(HomePodRoutes.FEATURE)) continue
                            if (RootProtocol.PACKAGE != VectorModule.providerPackage(route))
                                continue
                            if (extras == null) extras = ArrayList(2)
                            extras.add(route)
                        }
                        if (extras == null) return
                        val merged =
                            LinkedHashMap<String?, MediaRoute2Info?>(original.size + extras.size)
                        for (route in original) if (route is MediaRoute2Info)
                            merged.put(route.getId(), route)
                        var appended = false
                        for (route in extras) {
                            if (merged.putIfAbsent(route.getId(), route) == null) appended = true
                        }
                        if (appended) param.setResult(ArrayList<MediaRoute2Info?>(merged.values))
                    } catch (ignored: Throwable) {
                        // ROM によってシグネチャが異なるため、失敗時は元の結果を維持する。
                    }
                }
            }
        Hooks.hookAllMethods(manager, "getAvailableRoutes", includeBridge)
        Hooks.hookAllMethods(manager, "getTransferableRoutes", includeBridge)
        Hooks.deoptimizeClassesSync(manager)
        if (proxy != null) Hooks.deoptimizeClassesSync(proxy)
    }

    private class BridgeRegistration(
        private val context: Context,
        val bridge: SystemAudioBridge,
        private var onRegistered: (() -> Unit)?,
    ) : BroadcastReceiver() {
        val registering = AtomicBoolean(false)
        private val main = Handler(Looper.getMainLooper())
        private val retry = Runnable { request() }
        private val worker = BackgroundExecutors.serial("HomePod-register", daemon = true)
        @Volatile private var registered: IBinder? = null
        private var lastRequest = 0L
        private var attempts = 0
        private var closed = false

        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            if (
                intent?.action != RootProtocol.REQUEST ||
                    closed ||
                    registering.get() ||
                    registered?.isBinderAlive == true
            )
                return
            val now = SystemClock.elapsedRealtime()
            if (now - lastRequest < 1000) return
            lastRequest = now
            if (!registering.get()) {
                attempts = 0
                request()
            }
        }

        fun request() {
            if (
                closed ||
                    registered?.isBinderAlive == true ||
                    !registering.compareAndSet(false, true)
            )
                return
            main.removeCallbacks(retry)
            val attempt = ++attempts
            try {
                worker.execute {
                    var retryNeeded = false
                    try {
                        val data = Bundle().apply { putBinder("bridge", bridge) }
                        val result =
                            DexRuntimeCache.callUnstable(
                                context,
                                Uri.parse("content://" + RootProtocol.AUTHORITY),
                                "register",
                                null,
                                data,
                            )
                        checkNotNull(result) { "Provider did not register the bridge" }
                        // アプリの再起動でトークンが失効した場合だけ再登録を許す。
                        registered = result.getBinder("lifetime")
                        Hooks.log("HomePod Bridge: system audio bridge registered")
                        onRegistered?.invoke()
                        onRegistered = null
                    } catch (error: Exception) {
                        Hooks.log(
                            "HomePod Bridge: system audio bridge unavailable (${error.javaClass.simpleName})",
                        )
                        retryNeeded = attempt < 5
                    } finally {
                        if (retryNeeded) main.postDelayed(retry, attempt * 500L)
                        registering.set(false)
                    }
                }
            } catch (error: RuntimeException) {
                registering.set(false)
                Hooks.log(error)
            }
        }

        fun close() {
            closed = true
            registered = null
            worker.shutdown()
            main.removeCallbacks(retry)
            runCatching { context.unregisterReceiver(this) }.onFailure(Hooks::log)
        }
    }

    companion object {
        private const val SYSTEM_UI = "com.android.systemui"

        @JvmStatic
        private fun providerPackage(route: MediaRoute2Info?): String? {
            try {
                return Reflect.callMethod(route, "getProviderPackageName") as String?
            } catch (e: NoSuchMethodError) {
                return Reflect.callMethod(route, "getPackageName") as String?
            }
        }
    }
}
