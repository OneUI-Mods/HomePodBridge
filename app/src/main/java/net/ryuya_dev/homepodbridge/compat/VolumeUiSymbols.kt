package net.ryuya_dev.homepodbridge.compat

import net.ryuya_dev.homepodbridge.hook.HookCallback
import net.ryuya_dev.homepodbridge.hook.Hooks
import net.ryuya_dev.homepodbridge.hook.Reflect
import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap

/** Aliases only the private volume UI. Android's audio/Binder implementation stays untouched. */
internal object VolumeUiSymbols {
    private data class FieldKey(val epoch: Long, val owner: Class<*>, val name: String)

    private val fieldCache = ConcurrentHashMap<FieldKey, Field>()
    @Volatile private var cachedEpoch: Long = -1L

    fun findClass(name: String, loader: ClassLoader?): Class<*> =
        DexSymbols.findClass(name, false, loader)

    fun findClassIfExists(name: String, loader: ClassLoader?): Class<*>? =
        try {
            findClass(name, loader)
        } catch (_: ClassNotFoundException) {
            null
        }

    fun findAndHookMethod(owner: Class<*>, name: String, vararg args: Any?): HookCallback.Unhook {
        val callback = args.last() as HookCallback
        val params = args.dropLast(1).map { it as Class<*> }.toTypedArray()
        val method = owner.compatibleDeclaredMethod(name, *params).apply { isAccessible = true }
        return Hooks.hook(method, callback)
    }

    fun hookAllMethods(
        owner: Class<*>,
        name: String,
        callback: HookCallback,
    ): Set<HookCallback.Unhook> =
        owner.declaredMethods
            .filter { it.compatibleName() == name }
            .mapTo(linkedSetOf()) {
                Hooks.hook(it, callback)
            }

    private fun field(owner: Class<*>, name: String): Field {
        val epoch = DexSymbols.snapshotEpoch()
        if (cachedEpoch != epoch) {
            fieldCache.clear()
            cachedEpoch = epoch
        }
        return fieldCache.computeIfAbsent(FieldKey(epoch, owner, name)) {
            var current: Class<*>? = owner
            while (current != null) {
                try {
                    return@computeIfAbsent current.compatibleDeclaredField(name).apply {
                        isAccessible = true
                    }
                } catch (_: NoSuchFieldException) {
                    current = current.superclass
                }
            }
            throw NoSuchFieldException(name)
        }
    }

    fun getObjectField(owner: Any?, name: String): Any? = field(owner!!.javaClass, name).get(owner)

    fun getStaticObjectField(owner: Class<*>, name: String): Any? = field(owner, name).get(null)

    fun getStaticIntField(owner: Class<*>, name: String): Int = field(owner, name).getInt(null)

    fun callMethod(owner: Any?, name: String, vararg args: Any?): Any? =
        Reflect.callMethod(
            owner,
            DexSymbols.invocationName(owner!!.javaClass, name, args.size),
            *args,
        )

    fun newInstance(owner: Class<*>, vararg args: Any?): Any =
        Reflect.newInstance(owner, *args)

    fun callStaticMethod(owner: Class<*>, name: String, vararg args: Any?): Any? =
        Reflect.callStaticMethod(
            owner,
            DexSymbols.invocationName(owner, name, args.size),
            *args,
        )
}
