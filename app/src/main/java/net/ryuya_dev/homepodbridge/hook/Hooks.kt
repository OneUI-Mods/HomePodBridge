package net.ryuya_dev.homepodbridge.hook

import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.reflect.Method
import net.ryuya_dev.homepodbridge.compat.compatibleName

/** 現在接続している API 102 のフレームワークに属するフックを管理する。 */
object Hooks {
    @Volatile private var framework: XposedInterface? = null
    @Volatile private var deoptSession: AutoDeoptSession? = null
    private val gate = HotReloadGate(onError = ::log)

    // 保存を拒否した場合だけ退役を取り消し、実際の保存例外は呼び出し元に伝える。
    private object DeclineRetire : RuntimeException(null, null, false, false)

    fun tryRetire(save: () -> Boolean): Boolean =
        try {
            gate.tryRetire { if (!save()) throw DeclineRetire }
        } catch (_: DeclineRetire) {
            false
        }

    @JvmStatic
    fun attach(api: XposedInterface) {
        check(api.apiVersion >= 102) { "libxposed API 102 required" }
        framework = api
        gate.track()
        api.log(4, "HomePodBridge", "libxposed API 102 attached")
    }

    @JvmStatic
    fun attachDeoptSession(session: AutoDeoptSession?) {
        deoptSession = session
    }

    @JvmStatic
    fun deoptimizeClassesSync(vararg classes: Class<*>) {
        deoptSession?.deoptimizeClassesSync(*classes)
    }

    @kotlin.jvm.JvmStatic
    private fun api(): XposedInterface =
        checkNotNull(framework) { "Modern hook framework not attached" }

    @JvmStatic
    fun hook(method: Executable, callback: HookCallback): HookCallback.Unhook {
        val handle =
            api()
                .hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain -> gate.invoke(chain) { callback.intercept(chain) } }
        if (method is Method) deoptSession?.record(method)
        return HookCallback.Unhook(handle)
    }

    @JvmStatic
    fun hookAllMethods(
        type: Class<*>,
        name: String?,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> {
        val installed = linkedSetOf<HookCallback.Unhook>()
        val transaction = HookTransaction(onError = ::log)
        try {
            for (method in type.declaredMethods) {
                if (method.compatibleName() != name) continue
                val unhook = hook(method, callback)
                transaction.addHook(unhook.handle)
                installed += unhook
            }
            transaction.commit()
            return installed
        } catch (error: Throwable) {
            transaction.rollback()
            throw error
        }
    }

    @JvmStatic
    fun log(message: String) {
        framework?.log(4, "HomePodBridge", message)
    }

    @JvmStatic
    fun log(error: Throwable) {
        framework?.log(6, "HomePodBridge", error.toString(), error)
    }
}
