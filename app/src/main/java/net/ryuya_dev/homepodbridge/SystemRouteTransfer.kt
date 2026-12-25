package net.ryuya_dev.homepodbridge

import android.content.Context
import android.media.MediaRoute2Info
import android.media.RoutingSessionInfo
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.jvm.JvmRecord
import kotlin.jvm.JvmStatic
import kotlin.math.log
import net.ryuya_dev.homepodbridge.compat.DexRuntimeCache
import net.ryuya_dev.homepodbridge.compat.compatibleName
import net.ryuya_dev.homepodbridge.hook.HookCallback
import net.ryuya_dev.homepodbridge.hook.HookCallback.MethodHookParam
import net.ryuya_dev.homepodbridge.hook.Hooks
import net.ryuya_dev.homepodbridge.hook.Reflect

/* アプリ側の Cast ルーターは AirPlay 経路を扱えないため、SystemUI がセッションを管理する。 */
object SystemRouteTransfer {
    @JvmField @Volatile var context: Context? = null

    private val selections: ConcurrentHashMap<String?, SystemRouteTransfer.Pending?> =
        ConcurrentHashMap<String?, SystemRouteTransfer.Pending?>()
    private val stops = TransferStops<Stop> { task, delay -> mainHandler.postDelayed(task, delay) }

    fun readyForHotReload(): Boolean = selections.isEmpty() && stops.isEmpty() && calls.get() == 0

    private val calls = java.util.concurrent.atomic.AtomicInteger()
    // 毎回HandlerやThreadを生成せず、共有Main Handlerとアイドル時自動終了Executorを再利用する
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val controlExecutor =
        BackgroundExecutors.serial("HomePod-route", daemon = true, idleMillis = 10_000L)

    fun retire() {
        context = null
        mainHandler.removeCallbacksAndMessages(null)
        controlExecutor.shutdown()
    }

    @JvmStatic
    fun install(manager: Class<*>) {
        val proxy = manager.compatibleName().contains("\$ProxyMediaRouter2Impl")
        val transfer: HookCallback =
            object : HookCallback() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val patternPrefix0 = SystemRouteTransfer.context == null || param.args.size < 2
                    val old = if (!patternPrefix0) param.args[0] as? RoutingSessionInfo else null
                    val patternPrefix1 = patternPrefix0 || old == null
                    val route = if (!patternPrefix1) param.args[1] as? MediaRoute2Info else null
                    if (patternPrefix1 || route == null) return
                    try {
                        if (SystemRouteTransfer.isBridgeRoute(route)) {
                            val source = old.getClientPackageName()
                            if (source == null || source.isEmpty()) return
                            val pending = SystemRouteTransfer.Pending(param.thisObject, old, route)
                            SystemRouteTransfer.selections.put(source, pending)
                            val args = Bundle()
                            args.putString("source", source)
                            val id = route.getId()
                            args.putString("route", id.substring(id.lastIndexOf(':') + 1))
                            SystemRouteTransfer.control(
                                "select",
                                args,
                                Runnable { SystemRouteTransfer.fail(source, pending) },
                            )
                            mainHandler.postDelayed(
                                Runnable { SystemRouteTransfer.fail(source, pending) },
                                26000,
                            )
                            param.setResult(null)
                        } else if (SystemRouteTransfer.isBridgeSession(old)) {
                            val local =
                                SystemRouteTransfer.localSession(
                                    param.thisObject,
                                    old.getClientPackageName(),
                                    proxy,
                                )
                            if (local == null) return
                            if (Reflect.callMethod(route, "isSystemRoute") as Boolean) {
                                requestStop(param.thisObject, old, local, proxy)
                                param.setResult(null)
                            } else {
                                param.args[0] = local
                                requestStop(param.thisObject, old, null, proxy)
                            }
                        }
                    } catch (error: Throwable) {
                        Hooks.log(
                            ("HomePod Bridge: transfer hook unavailable (" +
                                error.javaClass.getSimpleName() +
                                ")"),
                        )
                    }
                }
            }
        var hooks: Int = if (proxy) 0 else Hooks.hookAllMethods(manager, "transfer", transfer).size
        hooks += Hooks.hookAllMethods(manager, "requestCreateSession", transfer).size
        Hooks.log("HomePod Bridge: system transfer hooks installed=" + hooks)
        Hooks.hookAllMethods(
            manager,
            if (proxy) "onSessionCreatedOnHandler" else "createSessionOnHandler",
            object : HookCallback() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val patternPrefix2 = param.hasThrowable() || param.args.size != 2
                    val session =
                        if (!patternPrefix2) param.args[1] as? RoutingSessionInfo else null
                    if (
                        patternPrefix2 ||
                            session == null ||
                            !SystemRouteTransfer.isBridgeSession(session)
                    )
                        return
                    try {
                        val pending =
                            SystemRouteTransfer.selections.get(session.getClientPackageName())
                        if (
                            pending != null &&
                                pending.manager === param.thisObject &&
                                SystemRouteTransfer.selections.remove(
                                    session.getClientPackageName(),
                                    pending,
                                )
                        )
                            Reflect.callMethod(
                                param.thisObject,
                                if (proxy) "onTransferred" else "notifyTransferred",
                                pending.old,
                                session,
                            )
                    } catch (ignored: Throwable) {}
                }
            },
        )
    }

    private fun requestStop(
        manager: Any?,
        old: RoutingSessionInfo,
        local: RoutingSessionInfo?,
        proxy: Boolean,
    ) {
        val id = old.id
        val token = stops.begin(id, Stop(manager, local)).token
        val completion =
            object : ResultReceiver(mainHandler) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (resultData?.getLong("token") != token) return
                    val stop = stops.finish(id, token) ?: return
                    if (resultCode != 1 || stop.local == null) return
                    runCatching {
                            Reflect.callMethod(
                                stop.manager,
                                if (proxy) "onTransferred" else "notifyTransferred",
                                old,
                                stop.local,
                            )
                        }
                        .onFailure(Hooks::log)
                }
            }
        val args =
            Bundle().apply {
                putLong("token", token)
                putString("session", id.substringAfterLast(':'))
                putParcelable("completion", completion)
            }
        control("stop", args, Runnable { stops.finish(id, token) })
    }

    @JvmStatic
    private fun fail(source: String?, pending: SystemRouteTransfer.Pending) {
        if (!SystemRouteTransfer.selections.remove(source, pending)) return
        try {
            Reflect.callMethod(
                pending.manager,
                if (
                    pending.manager!!.javaClass.compatibleName().contains("\$ProxyMediaRouter2Impl")
                )
                    "onTransferFailed"
                else "notifyTransferFailed",
                pending.old,
                pending.route,
            )
        } catch (ignored: Throwable) {}
    }

    @JvmStatic
    private fun localSession(manager: Any?, source: String?, proxy: Boolean): RoutingSessionInfo? {
        val sessions: Any? =
            if (proxy) Reflect.callMethod(manager, "getRoutingSessions")
            else Reflect.callMethod(manager, "getRoutingSessions", source)
        if (sessions is MutableList<*>)
            for (item in sessions) if (
                item is RoutingSessionInfo && Reflect.callMethod(item, "isSystemSession") as Boolean
            )
                return item
        return null
    }

    @JvmStatic
    private fun isBridgeRoute(route: MediaRoute2Info): Boolean {
        return route.getId().startsWith("net.ryuya_dev.homepodbridge/") &&
            route.getFeatures().contains("net.ryuya_dev.homepodbridge.AIRPLAY")
    }

    @JvmStatic
    private fun isBridgeSession(session: RoutingSessionInfo): Boolean {
        return session.getId().startsWith("net.ryuya_dev.homepodbridge/")
    }

    @JvmStatic
    private fun control(method: String?, args: Bundle?, failure: Runnable) {
        calls.incrementAndGet()
        try {
            controlExecutor.execute {
                try {
                    val result =
                        DexRuntimeCache.callUnstable(
                            context!!,
                            Uri.parse("content://" + RootProtocol.AUTHORITY),
                            method!!,
                            null,
                            args,
                        )
                    if (result == null || !result.getBoolean("accepted")) failure.run()
                } catch (error: Exception) {
                    failure.run()
                } finally {
                    calls.decrementAndGet()
                }
            }
        } catch (error: Throwable) {
            calls.decrementAndGet()
            failure.run()
            throw error
        }
    }

    @JvmRecord
    private data class Pending(
        val manager: Any?,
        val old: RoutingSessionInfo?,
        val route: MediaRoute2Info?,
    ) {
        override fun toString(): String = "Pending[manager=$manager, old=$old, route=$route]"
    }

    @JvmRecord
    private data class Stop(val manager: Any?, val local: RoutingSessionInfo?) {
        override fun toString(): String = "Stop[manager=$manager, local=$local]"
    }
}
