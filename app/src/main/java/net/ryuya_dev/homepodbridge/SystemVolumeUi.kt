package net.ryuya_dev.homepodbridge

import android.media.AudioManager
import android.util.Log
import net.ryuya_dev.homepodbridge.hook.HookCallback
import net.ryuya_dev.homepodbridge.hook.HookCallback.MethodHookParam
import net.ryuya_dev.homepodbridge.hook.Hooks
import net.ryuya_dev.homepodbridge.compat.VolumeUiSymbols
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.jvm.JvmStatic
import kotlin.math.log

/* Redirects only the active whole-device lease's local-media panel to its remote session. */
object SystemVolumeUi {
    @JvmField @Volatile var active: SystemVolumeEndpoint? = null
    @JvmField @Volatile var available: Boolean = false

    @JvmStatic
    fun install(loader: ClassLoader?) {
        try {
            val controller =
                VolumeUiSymbols.findClass(
                    "com.android.systemui.volume.VolumeDialogControllerImpl",
                    loader,
                )
            val volumeChangedHooks =
                VolumeUiSymbols.hookAllMethods(
                    controller,
                    "onVolumeChangedW",
                    object : HookCallback() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val endpoint = SystemVolumeUi.active
                            // AOSP/One UI は (int stream, int flags)、Motorola/FCNT 等は (int stream, int flags, boolean) を持つ
                            if (
                                endpoint == null ||
                                    param.args.size < 2 ||
                                    param.args[0] as? Int != AudioManager.STREAM_MUSIC
                            )
                                return
                            val flags = param.args[1] as? Int ?: return
                            if (endpoint.redirectLocalUi(param.thisObject ?: return, flags))
                                param.setResult(false)
                        }
                    },
                )
            check(volumeChangedHooks.isNotEmpty()) { "onVolumeChangedW unavailable" }
            Hooks.deoptimizeClassesSync(controller)
            val callbacks =
                VolumeUiSymbols.findClassIfExists(
                    "com.android.systemui.volume.VolumeDialogControllerImpl\$MediaSessionsCallbacks",
                    loader,
                )
            val remoteUpdateHooks =
                if (callbacks != null) {
                    VolumeUiSymbols.hookAllMethods(
                        callbacks,
                        "onRemoteUpdate",
                        object : HookCallback() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val endpoint = SystemVolumeUi.active
                                if (endpoint != null && param.args.size == 3) {
                                    val name = endpoint.receiverNameFor(param.args[0])
                                    if (name != null) param.args[1] = name
                                }
                            }

                            override fun afterHookedMethod(param: MethodHookParam) {
                                val endpoint = SystemVolumeUi.active
                                if (endpoint != null && param.args.size == 3 && !param.hasThrowable())
                                    endpoint.rememberRemoteStream(param.thisObject, param.args[0])
                            }
                        },
                    )
                } else emptySet()
            if (callbacks != null && remoteUpdateHooks.isNotEmpty()) {
                Hooks.deoptimizeClassesSync(callbacks)
            } else {
                // R8 最適化により MediaSessionsCallbacks.onRemoteUpdate がインライン化された ROM 向けフォールバック
                val mediaSessionsClass =
                    VolumeUiSymbols.findClassIfExists(
                        "com.android.settingslib.volume.MediaSessions",
                        loader,
                    )
                if (mediaSessionsClass != null) {
                    val mediaSessionHooks =
                        VolumeUiSymbols.hookAllMethods(
                            mediaSessionsClass,
                            "updateRemoteH",
                            object : HookCallback() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    val endpoint = SystemVolumeUi.active
                                    if (
                                        endpoint != null &&
                                            param.args.size == 3 &&
                                            param.args[1] is String?
                                    ) {
                                        val name = endpoint.receiverNameFor(param.args[0])
                                        if (name != null) param.args[1] = name
                                    }
                                }
                            },
                        )
                    if (mediaSessionHooks.isNotEmpty())
                        Hooks.deoptimizeClassesSync(mediaSessionsClass)
                }
            }
            SystemVolumeUi.available = true
            val reducer =
                VolumeUiSymbols.findClassIfExists(
                    "com.android.systemui.volume.reducer.VolumePanelReducer",
                    loader,
                )
            if (reducer != null) {
                val reducerHooks =
                    VolumeUiSymbols.hookAllMethods(
                        reducer,
                        "reduce",
                        object : HookCallback() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val endpoint = SystemVolumeUi.active
                                if (endpoint == null || param.args.size != 2) return
                                val handled =
                                    endpoint.handleIconAction(param.args[0], param.args[1])
                                if (handled != null) param.setResult(handled)
                            }

                            override fun afterHookedMethod(param: MethodHookParam) {
                                val endpoint = SystemVolumeUi.active
                                if (endpoint != null && !param.hasThrowable())
                                    param.setResult(endpoint.enableIconState(param.getResult()))
                            }
                        },
                    )
                if (reducerHooks.isNotEmpty()) Hooks.deoptimizeClassesSync(reducer)
                Log.i("HomePodBridgeUi", "Volume reducer integration loaded")
            }
        } catch (error: Throwable) {
            Hooks.log(
                ("HomePod Bridge: remote volume panel unavailable (" +
                    error.javaClass.getSimpleName() +
                    ")")
            )
        }
    }
}
