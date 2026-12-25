package net.ryuya_dev.homepodbridge

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager.NameNotFoundException
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.ResultReceiver

class SystemBridgeProvider : ContentProvider() {
    private val main: Handler = Handler(Looper.getMainLooper())
    private val registrationLifetime = Binder()
    @Volatile private var cachedSystemUiUid: Int = -1

    override fun onCreate(): Boolean {
        return true
    }

    private fun resolveSystemUiUid(): Int {
        val cached = cachedSystemUiUid
        if (cached > 0) return cached
        val uid =
            getContext()!!.getPackageManager().getApplicationInfo("com.android.systemui", 0).uid
        cachedSystemUiUid = uid
        return uid
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        try {
            val callingUid = Binder.getCallingUid()
            val own = callingUid == context!!.applicationInfo.uid
            if (!own && callingUid != resolveSystemUiUid()) {
                // UIDが変わっていた場合に備えて1度だけ再照会して検証する
                cachedSystemUiUid = -1
                if (callingUid != resolveSystemUiUid())
                    throw SecurityException("Only SystemUI can control routes")
            }
            if ("guard_config" == method) {
                val current = SystemUiGuardStore.read(context!!)
                return Bundle().apply {
                    putLong("resetEpoch", current.resetEpoch)
                    putBoolean("blocked", current.blocked)
                }
            }
            if ("guard_status" == method && extras != null) {
                SystemUiGuardStore.saveReported(
                    context = context!!,
                    blocked = extras.getBoolean("blocked", false),
                    crashCount = extras.getInt("crashCount", 0),
                    cause = extras.getString("cause", "") ?: "",
                    moduleVersion = extras.getInt("moduleVersion", BuildConfig.VERSION_CODE),
                    hostVersion = extras.getLong("hostVersion", 0L),
                    fingerprint = extras.getString("fingerprint", "") ?: "",
                )
                main.post(Runnable { BridgeState.publish() })
                return Bundle.EMPTY
            }
            if (own) throw SecurityException("Only SystemUI can control routes")
            if ("register" == method && extras != null) {
                RootConnector.register(extras.getBinder("bridge"))
                return Bundle().apply { putBinder("lifetime", registrationLifetime) }
            }
            if ("select" == method && extras != null) {
                val source = extras.getString("source")
                val route = extras.getString("route")
                require(
                    !(source == null ||
                        source.isEmpty() ||
                        route == null ||
                        !route.startsWith("homepod-")),
                ) {
                    "Invalid route selection"
                }
                main.post(Runnable { HomePodRoutes.selectFromSystem(source, route) })
            } else if ("stop" == method) {
                val id = extras?.getString("session")
                val completion = extras?.getParcelable("completion", ResultReceiver::class.java)
                val token = extras?.getLong("token") ?: 0L
                val queued = main.post {
                    val released = runCatching {
                        HomePodRoutes.stopFromSystem(id)
                    }
                        .getOrDefault(false)
                    completion?.send(
                        if (released) 1 else 0,
                        Bundle().apply { putLong("token", token) },
                    )
                }
                return Bundle().apply { putBoolean("accepted", queued) }
            } else throw IllegalArgumentException("Unknown call")
            val result = Bundle()
            result.putBoolean("accepted", true)
            return result
        } catch (e: NameNotFoundException) {
            throw IllegalStateException("System bridge registration failed")
        } catch (e: RemoteException) {
            throw IllegalStateException("System bridge registration failed")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        args: Array<out String>?,
        sort: String?,
    ): Cursor? {
        throw UnsupportedOperationException()
    }

    override fun getType(uri: Uri): String? {
        return null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException()
    }

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
        throw UnsupportedOperationException()
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        args: Array<out String>?,
    ): Int {
        throw UnsupportedOperationException()
    }
}
