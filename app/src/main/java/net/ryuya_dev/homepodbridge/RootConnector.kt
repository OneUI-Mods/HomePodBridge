package net.ryuya_dev.homepodbridge

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.IBinder.DeathRecipient
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmRecord
import kotlin.jvm.JvmStatic

object RootConnector {
    internal val supportedOnPlatform: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    @JvmStatic
    @Throws(RemoteException::class)
    fun openExternal(lifetime: IBinder?, whole: Boolean, sourcePackage: String? = null): Boolean {
        val target = RootConnector.bridge
        if (target == null) return false
        val input = Parcel.obtain()
        val output = Parcel.obtain()
        try {
            input.writeInterfaceToken(RootProtocol.DESCRIPTOR)
            input.writeStrongBinder(lifetime)
            input.writeBoolean(whole)
            input.writeString(sourcePackage)
            if (!target.transact(RootProtocol.OPEN_EXTERNAL, input, output, 0)) return false
            output.readException()
            RootConnector.captureBridges.put(lifetime, target)
            return true
        } catch (failure: Exception) {
            closeOn(target, lifetime)
            throw failure
        } finally {
            input.recycle()
            output.recycle()
        }
    }

    @Volatile private var bridge: IBinder? = null
    private val registrationLock = Any()
    private var bridgeDeath: DeathRecipient? = null
    private val captureBridges: ConcurrentHashMap<IBinder?, IBinder?> =
        ConcurrentHashMap<IBinder?, IBinder?>()
    private val inputCleanup = BackgroundExecutors.serial("HomePodInputClose")
    private val controls: ExecutorService? = BackgroundExecutors.serial("HomePodControls")

    @JvmStatic
    fun volumeEndpoint(lifetime: IBinder?, callback: IBinder?) {
        val target = RootConnector.captureBridges.getOrDefault(lifetime, RootConnector.bridge)
        if (target == null) return
        RootConnector.controls!!.execute(
            Runnable {
                val input = Parcel.obtain()
                val output = Parcel.obtain()
                try {
                    input.writeInterfaceToken(RootProtocol.DESCRIPTOR)
                    input.writeStrongBinder(lifetime)
                    input.writeStrongBinder(callback)
                    if (target.transact(RootProtocol.VOLUME_ENDPOINT, input, output, 0))
                        output.readException()
                } catch (ignored: RemoteException) {
                    // この API を持たない端末でも通常のリモートセッションは維持する。
                } catch (ignored: RuntimeException) {} finally {
                    input.recycle()
                    output.recycle()
                }
            },
        )
    }

    @JvmStatic
    @Throws(RemoteException::class)
    fun register(value: IBinder?) {
        requireNotNull(value) { "Missing system bridge" }
        if (!supportedOnPlatform) return
        synchronized(registrationLock) {
            val previous = bridge
            if (previous === value) return
            val death = DeathRecipient {
                synchronized(registrationLock) {
                    if (bridge === value) {
                        bridge = null
                        bridgeDeath = null
                    }
                    captureBridges.entries.removeIf { it.value == value }
                }
            }
            value.linkToDeath(death, 0)
            val previousDeath = bridgeDeath
            bridge = value
            bridgeDeath = death
            if (previous != null && previousDeath != null) {
                // 待機中の引き継ぎが完了した時点で、この Binder を使うストリームは残っていない。
                releaseCaptureResource { previous.unlinkToDeath(previousDeath, 0) }
            }
        }
        Handler(Looper.getMainLooper()).post(Runnable { BridgeState.publish() })
    }

    @JvmStatic
    fun request(context: Context) {
        if (supportedOnPlatform && !available())
            context.sendBroadcast(Intent(RootProtocol.REQUEST).setPackage("com.android.systemui"))
    }

    @JvmStatic
    fun available(): Boolean {
        val value = RootConnector.bridge
        return supportedOnPlatform && value != null && value.isBinderAlive()
    }

    internal data class MediaSessionRead(
        val supported: Boolean,
        val token: android.media.session.MediaSession.Token?,
    )

    internal fun readMediaSession(lifetime: IBinder): MediaSessionRead {
        val target = captureBridges[lifetime] ?: return MediaSessionRead(false, null)
        val input = Parcel.obtain()
        val output = Parcel.obtain()
        try {
            input.writeInterfaceToken(RootProtocol.DESCRIPTOR)
            input.writeStrongBinder(lifetime)
            if (!target.transact(RootProtocol.MEDIA_SESSION, input, output, 0))
                return MediaSessionRead(false, null)
            output.readException()
            return MediaSessionRead(
                true,
                output.readTypedObject(android.media.session.MediaSession.Token.CREATOR),
            )
        } catch (_: RemoteException) {
            return MediaSessionRead(false, null)
        } catch (_: RuntimeException) {
            return MediaSessionRead(false, null)
        } finally {
            input.recycle()
            output.recycle()
        }
    }

    @JvmStatic
    fun captureTiming(lifetime: IBinder?): LongArray? {
        val target = RootConnector.captureBridges.getOrDefault(lifetime, RootConnector.bridge)
        if (target == null) return null
        val input = Parcel.obtain()
        val output = Parcel.obtain()
        try {
            input.writeInterfaceToken(RootProtocol.DESCRIPTOR)
            input.writeStrongBinder(lifetime)
            if (!target.transact(RootProtocol.CAPTURE_TIMING, input, output, 0)) return null
            output.readException()
            return output.createLongArray()
        } catch (ignored: RemoteException) {
            return null
        } catch (ignored: RuntimeException) {
            return null
        } finally {
            input.recycle()
            output.recycle()
        }
    }

    @JvmStatic
    @JvmOverloads
    @Throws(RemoteException::class)
    fun open(
        packageName: String?,
        lifetime: IBinder?,
        settings: StreamSettings,
        silentProbe: Boolean = false,
    ): RootConnector.Input {
        val target = RootConnector.bridge
        if (target == null) throw RemoteException("System bridge unavailable")
        val input = Parcel.obtain()
        val output = Parcel.obtain()
        try {
            input.writeInterfaceToken(RootProtocol.DESCRIPTOR)
            input.writeStrongBinder(lifetime)
            input.writeString(packageName)
            input.writeBoolean(settings.wholeDevice)
            input.writeInt(settings.effectiveBlockMs())
            input.writeBoolean(settings.isLowLatencyTarget())
            val timed =
                target.transact(
                    if (silentProbe) RootProtocol.OPEN_SILENT_PROBE else RootProtocol.OPEN_TIMED,
                    input,
                    output,
                    0,
                )
            if (silentProbe && !timed)
                throw RemoteException("Reload SystemUI for silent capture diagnostics")
            if (!timed) {
                output.setDataSize(0)
                output.setDataPosition(0)
                if (!target.transact(RootProtocol.OPEN_CONFIGURED, input, output, 0))
                    throw RemoteException("Reload SystemUI to load the updated audio bridge")
            }
            output.readException()
            val pipe = ParcelFileDescriptor.CREATOR.createFromParcel(output)
            try {
                val opened =
                    Input(pipe, timed, if (output.dataAvail() > 0) output.readString() else null)
                captureBridges[lifetime] = target
                return opened
            } catch (failure: Exception) {
                releaseCaptureResource { pipe.close() }
                throw failure
            }
        } catch (failure: Exception) {
            closeOn(target, lifetime)
            throw failure
        } finally {
            input.recycle()
            output.recycle()
        }
    }

    internal fun closeAsync(lifetime: IBinder) {
        val target = captureBridges.remove(lifetime) ?: return
        inputCleanup.execute { closeOn(target, lifetime) }
    }

    @JvmStatic
    fun close(lifetime: IBinder?) {
        val target = captureBridges.remove(lifetime) ?: return
        closeOn(target, lifetime)
    }

    private fun closeOn(target: IBinder, lifetime: IBinder?) {
        val input = Parcel.obtain()
        val output = Parcel.obtain()
        try {
            input.writeInterfaceToken(RootProtocol.DESCRIPTOR)
            input.writeStrongBinder(lifetime)
            if (target.transact(RootProtocol.CLOSE, input, output, 0)) output.readException()
        } catch (ignored: RemoteException) {} catch (ignored: RuntimeException) {} finally {
            input.recycle()
            output.recycle()
        }
    }

    @JvmRecord
    data class Input(
        val pipe: ParcelFileDescriptor?,
        val timed: Boolean,
        val registration: String?,
    ) {
        override fun toString(): String =
            "Input[pipe=$pipe, timed=$timed, registration=$registration]"
    }
}
