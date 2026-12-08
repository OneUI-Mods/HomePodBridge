package net.ryuya_dev.homepodbridge

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageManager.NameNotFoundException
import android.content.pm.Signature
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.os.Binder
import android.os.HandlerThread
import android.os.IBinder
import android.os.IBinder.DeathRecipient
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ParcelFileDescriptor.AutoCloseOutputStream
import android.os.Parcelable
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import net.ryuya_dev.homepodbridge.hook.Hooks
import net.ryuya_dev.homepodbridge.hook.Reflect
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.jvm.Synchronized
import kotlin.math.log
import kotlin.math.max

/* Runs only inside SystemUI. Captures USAGE_MEDIA for one package, never a microphone. */
class SystemAudioBridge(context: Context, modulePath: String?) : Binder() {
    private val context: Context
    private val moduleSignatures: Array<Signature?>
    private var stream: SystemAudioBridge.Stream? = null
    private var external: SystemAudioBridge.ExternalSession? = null
    private val transactions = ReentrantLock()
    private val audioWorkers = AtomicInteger()
    private var retired = false
    // 毎秒のBinderトランザクションでPackageManagerServiceへ署名照会IPCを繰り返さないための短期キャッシュ
    private var verifiedCallerUid: Int = -1
    private var verifiedCallerAtElapsed: Long = Long.MIN_VALUE

    fun tryRetire(save: () -> Unit): Boolean {
        if (!transactions.tryLock()) return false
        try {
            if (audioWorkers.get() != 0 || external?.fullyClosed() == false ||
                SystemVolumeUi.active != null) return false
            save()
            retired = true
            return true
        } finally {
            transactions.unlock()
        }
    }

    init {
        this.context = context
        val archive =
            context
                .getPackageManager()
                .getPackageArchiveInfo(modulePath!!, PackageManager.GET_SIGNING_CERTIFICATES)
        check(!(archive == null || archive.signingInfo == null)) { "Module signature unavailable" }
        moduleSignatures = archive!!.signingInfo!!.getApkContentsSigners()
        attachInterface(null, RootProtocol.DESCRIPTOR)
    }

    @Throws(RemoteException::class)
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        transactions.withLock { transactBridge(code, data, reply, flags) }

    private fun transactBridge(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) {
            reply!!.writeString(RootProtocol.DESCRIPTOR)
            return true
        }
        if (
            code != RootProtocol.OPEN &&
                code != RootProtocol.OPEN_CONFIGURED &&
                code != RootProtocol.OPEN_TIMED &&
                code != RootProtocol.CAPTURE_TIMING &&
                code != RootProtocol.OPEN_SILENT_PROBE &&
                code != RootProtocol.OPEN_EXTERNAL &&
                code != RootProtocol.MEDIA_SESSION &&
                code != RootProtocol.VOLUME_ENDPOINT &&
                code != RootProtocol.CLOSE
        )
            return super.onTransact(code, data, reply, flags)
        data.enforceInterface(RootProtocol.DESCRIPTOR)
        verifyCaller()
        check(!retired) { "Bridge has been updated; request registration again" }
        val client = data.readStrongBinder()
        requireNotNull(client) { "Client lifetime token required" }
        val identity = Binder.clearCallingIdentity()
        try {
            if (code == RootProtocol.MEDIA_SESSION) {
                val ownedStream = stream?.takeIf { it.client == client && !it.closed.get() }
                val ownedExternal = external?.takeIf { it.client == client && !it.closed }
                val source = ownedStream?.sourcePackage ?: ownedExternal?.sourcePackage
                val whole = ownedStream?.wholeDevice ?: ownedExternal?.whole ?: false
                val token = if (source == null) null else sourceSession(source, whole)
                reply!!.writeNoException()
                reply.writeTypedObject(token, 0)
                return true
            }
            if (code == RootProtocol.CAPTURE_TIMING) {
                reply!!.writeNoException()
                reply!!.writeLongArray(
                    if (stream != null && stream!!.client == client) stream!!.timing else null
                )
                return true
            }
            if (code == RootProtocol.VOLUME_ENDPOINT) {
                val callback = data.readStrongBinder()
                if (
                    stream != null &&
                        stream!!.client == client &&
                        stream!!.wholeDevice &&
                        callback != null
                )
                    stream!!.volumeEndpoint(callback)
                if (external != null && external!!.client == client && callback != null)
                    external!!.endpoint(callback)
                reply!!.writeNoException()
                return true
            }
            if (code == RootProtocol.CLOSE) {
                if (external != null && external!!.client == client) {
                    external!!.close()
                    external = null
                }
                if (stream != null && stream!!.client == client) {
                    stream!!.close()
                    stream = null
                }
                reply!!.writeNoException()
                return true
            }
            if (code == RootProtocol.OPEN_EXTERNAL) {
                val whole = data.readBoolean()
                val source = if (data.dataAvail() > 0) data.readString() else null
                require(
                    source == null ||
                        (source != RootProtocol.PACKAGE &&
                            source.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")))
                )
                if (stream != null) {
                    stream!!.close()
                    stream = null
                }
                if (external != null) external!!.close()
                external = ExternalSession(client, whole, source)
                reply!!.writeNoException()
                return true
            }
            val targetPackage = data.readString()
            require(
                !(targetPackage == null ||
                    targetPackage.isEmpty() ||
                    targetPackage == RootProtocol.PACKAGE)
            ) {
                "Invalid media package"
            }
            val silentProbe: Boolean = code == RootProtocol.OPEN_SILENT_PROBE
            val configured: Boolean =
                code == RootProtocol.OPEN_CONFIGURED ||
                    code == RootProtocol.OPEN_TIMED ||
                    silentProbe
            val wholeDevice: Boolean = configured && data.readBoolean()
            val blockMs: Int = if (configured) data.readInt() else 10
            val fast: Boolean =
                (code == RootProtocol.OPEN_TIMED || silentProbe) && data.readBoolean()
            require(!(silentProbe && !wholeDevice)) { "Probe requires whole-device capture rules" }
            val targetUid: Int =
                if (wholeDevice) -1
                else context.getPackageManager().getApplicationInfo(targetPackage, 0).uid
            val settings = StreamSettings(wholeDevice, 150, blockMs, 1500)
            if (stream != null) {
                stream!!.close()
                stream = null
            }
            if (external != null) {
                external!!.close()
                external = null
            }
            val pipe = ParcelFileDescriptor.createPipe()
            try {
                stream =
                    Stream(
                        client,
                        targetPackage,
                        targetUid,
                        appUid(),
                        pipe[1],
                        settings,
                        code == RootProtocol.OPEN_TIMED || silentProbe,
                        fast,
                        silentProbe,
                    )
                reply!!.writeNoException()
                pipe[0].writeToParcel(reply!!, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                reply!!.writeString(stream!!.registration)
            } catch (e: Throwable) {
                pipe[0].close()
                pipe[1].close()
                throw IllegalStateException("System audio initialization failed", e)
            }
        } catch (e: Throwable) {
            reply!!.writeException(IllegalStateException("System audio capture is unavailable"))
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        return true
    }

    /** 呼び出し元UIDとAPK署名を検証する。同一UIDの連続呼び出しは30秒間キャッシュしてIPC負荷を抑える。 */
    private fun verifyCaller() {
        val callingUid = Binder.getCallingUid()
        val nowElapsed = SystemClock.elapsedRealtime()
        if (
            verifiedCallerUid > 0 &&
                callingUid == verifiedCallerUid &&
                nowElapsed - verifiedCallerAtElapsed in 0L until CALLER_VERIFY_CACHE_MS
        ) {
            return
        }
        try {
            val installed =
                context
                    .getPackageManager()
                    .getPackageInfo(RootProtocol.PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
            val expectedUid = installed.applicationInfo?.uid ?: -1
            if (
                expectedUid <= 0 ||
                    callingUid != expectedUid ||
                    installed.signingInfo == null ||
                    !moduleSignatures.contentEquals(
                        installed.signingInfo!!.getApkContentsSigners(),
                    )
            ) {
                verifiedCallerUid = -1
                verifiedCallerAtElapsed = Long.MIN_VALUE
                throw SecurityException("Caller is not the installed module")
            }
            verifiedCallerUid = expectedUid
            verifiedCallerAtElapsed = nowElapsed
        } catch (e: NameNotFoundException) {
            verifiedCallerUid = -1
            verifiedCallerAtElapsed = Long.MIN_VALUE
            throw SecurityException("Module not installed")
        }
    }

    @Throws(NameNotFoundException::class)
    private fun appUid(): Int {
        if (verifiedCallerUid > 0) return verifiedCallerUid
        return context.getPackageManager().getApplicationInfo(RootProtocol.PACKAGE, 0).uid
    }

    private fun sourceSession(
        source: String,
        whole: Boolean,
    ): android.media.session.MediaSession.Token? {
        val manager =
            context.getSystemService(android.media.session.MediaSessionManager::class.java)
        val sessions = manager.getActiveSessions(null)
        val choices = sessions.map { controller ->
            val usage = controller.playbackInfo?.audioAttributes?.usage
            MediaSessionChoice(
                controller.packageName,
                controller.playbackState?.state ?: 0,
                usage == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                    usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
            )
        }
        return MediaSessionChoice.choose(choices, source, whole)?.let { sessions[it].sessionToken }
    }

    private inner class ExternalSession(
        client: IBinder,
        whole: Boolean,
        val sourcePackage: String?,
    ) : DeathRecipient {
        @JvmField val client: IBinder
        @JvmField val whole: Boolean
        @JvmField var endpoint: SystemVolumeEndpoint? = null
        @JvmField var closed: Boolean = false

        init {
            this.client = client
            this.whole = whole
            client.linkToDeath(this, 0)
        }

        @Volatile private var cleanupComplete = false

        fun fullyClosed() = cleanupComplete

        @Synchronized
        fun endpoint(callback: IBinder?) {
            if (closed || !whole || endpoint != null) return
            try {
                endpoint = SystemVolumeEndpoint(context, callback!!)
            } catch (error: Throwable) {
                Hooks.log("HomePod Bridge: external volume unavailable")
            }
        }

        @Synchronized
        fun close() {
            if (closed) return
            closed = true
            if (endpoint != null) endpoint!!.close()
            try {
                client.unlinkToDeath(this, 0)
            } catch (alreadyDead: RuntimeException) {}
            cleanupComplete = true
        }

        override fun binderDied() {
            close()
        }
    }

    private inner class Stream(
        client: IBinder,
        val sourcePackage: String,
        uid: Int,
        bridgeUid: Int,
        writePipe: ParcelFileDescriptor,
        settings: StreamSettings,
        timed: Boolean,
        fast: Boolean,
        silentProbe: Boolean,
    ) : DeathRecipient {
        @JvmField val client: IBinder
        @JvmField val policy: Any
        @JvmField val registration: String?
        @JvmField val probeSource: SilentProbeSource?
        @JvmField val record: AudioRecord
        @JvmField val writePipe: ParcelFileDescriptor
        @JvmField val closed: AtomicBoolean = AtomicBoolean()
        @JvmField val blockSamples: Int
        @JvmField val captureSampleRate: Int
        @JvmField val captureBlockBytes: Int
        @JvmField val wholeDevice: Boolean
        @JvmField val timed: Boolean
        @JvmField val policyCallbacks: HandlerThread
        @JvmField @Volatile var timing: LongArray? = null
        private var captureRequest: Int = 0
        private var volumeEndpoint: SystemVolumeEndpoint? = null

        private fun openCaptureAtRate(
            manager: AudioManager?,
            loader: ClassLoader?,
            audioMixingRule: Any?,
            sampleRate: Int,
            blockMs: Int,
            fast: Boolean,
        ): OpenedCapture {
            val blockFrames = max(1, sampleRate * blockMs / 1000)
            val blockBytes = blockFrames * 4
            val mix =
                Reflect.newInstance(
                    Reflect.findClass("android.media.audiopolicy.AudioMix\$Builder", loader),
                    audioMixingRule,
                )
            val format =
                android.media.AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            Reflect.callMethod(mix, "setFormat", format)
            Reflect.callMethod(
                mix,
                "setRouteFlags",
                2,
            ) // LOOP_BACK, without RENDER: redirect this media stream
            val audioMix = Reflect.callMethod(mix, "build")
            val builder =
                Reflect.newInstance(
                    Reflect.findClass(
                        "android.media.audiopolicy.AudioPolicy\$Builder",
                        loader,
                    ),
                    context,
                )
            var registeredPolicy: Any? = null
            var created: AudioRecord? = null
            var requestState = 0
            try {
                Reflect.callMethod(builder, "setLooper", policyCallbacks.getLooper())
                Reflect.callMethod(builder, "addMix", audioMix)
                registeredPolicy = requireNotNull(Reflect.callMethod(builder, "build"))
                val result: Int =
                    Reflect.callMethod(manager, "registerAudioPolicy", registeredPolicy)
                        as Int
                check(result == 0) { "Policy registration failed ($sampleRate Hz)" }
                var registeredAddress: String? = null
                try {
                    registeredAddress = Reflect.callMethod(audioMix, "getRegistration") as String?
                } catch (ignored: Throwable) {
                    // Optional inspection must not prevent compatible capture on other framework
                    // versions.
                }
                val minRecordBytes =
                    AudioRecord.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                val recordBufferBytes =
                    if (minRecordBytes > 0) max(blockBytes, minRecordBytes) else blockBytes
                if (fast) {
                    // Request a smaller FAST sink only for this registered mix; the audio server
                    // has final say.
                    try {
                        val address: String? =
                            Reflect.callStaticMethod(
                                registeredPolicy.javaClass,
                                "addressForTag",
                                audioMix,
                            ) as String?
                        val attributes = android.media.AudioAttributes.Builder()
                        Reflect.callMethod(attributes, "setInternalCapturePreset", 8)
                        Reflect.callMethod(attributes, "addTag", address)
                        Reflect.callMethod(attributes, "addTag", "fixedVolume")
                        val inputFormat =
                            android.media.AudioFormat.Builder(format)
                                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                                .build()
                        val flagsClass =
                            Reflect.findClass(
                                "android.media.audio.common.AudioInputFlags",
                                loader,
                            )
                        val fastFlag: Int =
                            1 shl Reflect.getStaticIntField(flagsClass, "FAST")
                        // 最小許容バッファ未満だと STATE_UNINITIALIZED になる端末が多いため recordBufferBytes を渡す
                        created =
                            Reflect.newInstance(
                                AudioRecord::class.java,
                                attributes.build(),
                                inputFormat,
                                recordBufferBytes,
                                AudioManager.AUDIO_SESSION_ID_GENERATE,
                                context,
                                0,
                                fastFlag,
                            ) as AudioRecord?
                        if (created!!.getState() != AudioRecord.STATE_INITIALIZED) {
                            created!!.release()
                            created = null
                        }
                        requestState = if (created != null) 1 else 2
                    } catch (ignored: Throwable) {
                        if (created != null) created.release()
                        created = null
                        requestState = 2
                    }
                }
                if (created == null) {
                    // The builder overload can honor a smaller allocation on newer compatible
                    // frameworks.
                    try {
                        created =
                            Reflect.callMethod(
                                registeredPolicy,
                                "createAudioRecordSink",
                                audioMix,
                                android.media.AudioRecord.Builder()
                                    .setBufferSizeInBytes(recordBufferBytes),
                            ) as AudioRecord?
                    } catch (ignored: Throwable) {
                        created =
                            Reflect.callMethod(registeredPolicy, "createAudioRecordSink", audioMix)
                                as AudioRecord?
                    }
                }
                check(!(created == null || created.getState() != AudioRecord.STATE_INITIALIZED)) {
                    "Audio sink unavailable ($sampleRate Hz)"
                }
                created.startRecording()
                check(created.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    "Recording failed ($sampleRate Hz)"
                }
                return OpenedCapture(
                    policy = registeredPolicy,
                    registration = registeredAddress,
                    record = created,
                    sampleRate = sampleRate,
                    blockBytes = blockBytes,
                    captureRequest = requestState,
                )
            } catch (e: Throwable) {
                if (created != null) {
                    try {
                        created.stop()
                    } catch (_: RuntimeException) {}
                    created.release()
                }
                if (registeredPolicy != null) {
                    try {
                        Reflect.callMethod(manager, "unregisterAudioPolicy", registeredPolicy)
                    } catch (ignored: Throwable) {}
                }
                throw e
            }
        }

        init {
            this.client = client
            this.writePipe = writePipe
            this.wholeDevice = settings.wholeDevice
            this.timed = timed
            blockSamples = settings.samplesPerRead()
            val loader = context.getClassLoader()
            val rule =
                Reflect.newInstance(
                    Reflect.findClass(
                        "android.media.audiopolicy.AudioMixingRule\$Builder",
                        loader,
                    )
                )
            if (settings.wholeDevice) {
                Reflect.callMethod(rule, "setTargetMixRole", 0) // MIX_ROLE_PLAYERS
                Reflect.callMethod(rule, "excludeMixRule", 4, bridgeUid)
                for (usage in
                    intArrayOf(
                        AudioAttributes.USAGE_VOICE_COMMUNICATION,
                        AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                    )) {
                    Reflect.callMethod(
                        rule,
                        "excludeRule",
                        android.media.AudioAttributes.Builder().setUsage(usage).build(),
                        1,
                    )
                }
            } else {
                Reflect.callMethod(
                    rule,
                    "addRule",
                    android.media.AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build(),
                    1,
                )
                Reflect.callMethod(rule, "addMixRule", 4, uid) // RULE_MATCH_UID
            }
            val builtRule = Reflect.callMethod(rule, "build")
            val manager = context.getSystemService<AudioManager?>(AudioManager::class.java)
            policyCallbacks = HandlerThread("HomePod-policy", Process.THREAD_PRIORITY_AUDIO)
            policyCallbacks.start()
            val opened =
                try {
                    try {
                        // まず AirPlay 2 ネイティブの 44100 Hz を試行する
                        openCaptureAtRate(
                            manager,
                            loader,
                            builtRule,
                            PcmResampler.TARGET_RATE,
                            settings.effectiveBlockMs(),
                            fast,
                        )
                    } catch (firstError: Throwable) {
                        // r_submix が 48000 Hz 固定の端末（HIDL Audio HAL 等）は 48000 Hz で開いて変換する
                        Log.i(
                            "HomePodBridgeCapture",
                            "44100Hz capture unavailable (${firstError.javaClass.simpleName}); retrying 48000Hz",
                        )
                        openCaptureAtRate(
                            manager,
                            loader,
                            builtRule,
                            PcmResampler.FALLBACK_RATE,
                            settings.effectiveBlockMs(),
                            fast,
                        )
                    }
                } catch (e: Throwable) {
                    policyCallbacks.quitSafely()
                    throw IllegalStateException("System audio initialization failed", e)
                }
            policy = opened.policy
            registration = opened.registration
            record = opened.record
            captureSampleRate = opened.sampleRate
            captureBlockBytes = opened.blockBytes
            captureRequest = opened.captureRequest
            probeSource = if (silentProbe) SilentProbeSource() else null
            try {
                client.linkToDeath(this, 0)
            } catch (e: Throwable) {
                try {
                    record.stop()
                } catch (_: RuntimeException) {}
                record.release()
                try {
                    Reflect.callMethod(manager, "unregisterAudioPolicy", policy)
                } catch (ignored: Throwable) {}
                policyCallbacks.quitSafely()
                throw IllegalStateException("System audio initialization failed", e)
            }
            Log.i(
                "HomePodBridgeCapture",
                "System audio opened sampleRate=$captureSampleRate bufferFrames=${record.bufferSizeInFrames} fastReq=$captureRequest",
            )
            val thread = Thread({
                try {
                    pump()
                } finally {
                    audioWorkers.decrementAndGet()
                }
            }, "HomePod-system-audio")
            thread.setDaemon(true)
            audioWorkers.incrementAndGet()
            try {
                thread.start()
            } catch (error: Throwable) {
                audioWorkers.decrementAndGet()
                throw error
            }
            if (probeSource != null) probeSource.start()
        }

        fun pump() {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (ignored: RuntimeException) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            }
            try {
                AutoCloseOutputStream(writePipe).use { output ->
                    val channel = (output as FileOutputStream).getChannel()
                    val capture =
                        PcmCaptureReader(
                            captureBlockBytes,
                            timed,
                            PcmCaptureReader.Reader { buffer: ByteBuffer?, length: Int, mode: Int ->
                                record.read(buffer!!, length, mode)
                            },
                        )
                    val rawBytes = capture.buffer
                    val resampler =
                        if (captureSampleRate != PcmResampler.TARGET_RATE)
                            PcmResampler(captureSampleRate, PcmResampler.TARGET_RATE)
                        else null
                    val resampledBytes =
                        resampler?.let { ByteBuffer.allocateDirect(it.maxOutputBytes(captureBlockBytes)) }
                    val timestamp = AudioTimestamp()
                    val header = ByteBuffer.allocateDirect(16)
                    val packet = arrayOf<ByteBuffer?>(header, resampledBytes ?: rawBytes)
                    var maxReadUs: Long = 0
                    var maxWriteUs: Long = 0
                    var latestAgeUs: Long = -1
                    var ageObservedAt: Long = 0
                    var readFrames: Long = 0
                    var nextTimestamp: Long = System.nanoTime() + 1000000000L
                    var observations: Int = 0
                    while (!closed.get()) {
                        val readBegin = System.nanoTime()
                        val count = capture.read()
                        val readEnd = System.nanoTime()
                        if (count < 0) break
                        if (count == 0) continue
                        if (count % 4 != 0) break
                        readFrames += (count / 4).toLong()
                        val outBuf: ByteBuffer
                        val outCount: Int
                        if (resampler != null && resampledBytes != null) {
                            outCount = resampler.process(rawBytes, count, resampledBytes)
                            if (outCount <= 0) continue
                            outBuf = resampledBytes
                        } else {
                            rawBytes.position(0).limit(count)
                            outBuf = rawBytes
                            outCount = count
                        }
                        if (timed) {
                            header.clear()
                            header.putInt(PcmPipe.MAGIC).putInt(outCount).putLong(readEnd).flip()
                            while (
                                (header.hasRemaining() || outBuf.hasRemaining()) && !closed.get()
                            ) channel.write(packet)
                        } else {
                            while (outBuf.hasRemaining() && !closed.get()) channel.write(outBuf)
                        }
                        val writeEnd = System.nanoTime()
                        val readUs: Long = (readEnd - readBegin) / 1000
                        val writeUs: Long = (writeEnd - readEnd) / 1000
                        maxReadUs = max(maxReadUs, readUs)
                        maxWriteUs = max(maxWriteUs, writeUs)
                        if (writeEnd >= nextTimestamp) {
                            // Optional diagnostics must never interrupt capture when a sink lacks
                            // timestamps.
                            try {
                                val result =
                                    record.getTimestamp(
                                        timestamp,
                                        AudioTimestamp.TIMEBASE_MONOTONIC,
                                    )
                                if (result == 0) {
                                    latestAgeUs =
                                        ((System.nanoTime() - timestamp.nanoTime +
                                            (timestamp.framePosition - readFrames) * 1000000000L /
                                                captureSampleRate.toLong()) / 1000)
                                    ageObservedAt = System.nanoTime()
                                    if (observations < 5)
                                        Log.i(
                                            "HomePodBridgeCapture",
                                            "latestFrameAgeMicros=" + latestAgeUs,
                                        )
                                } else latestAgeUs = -1
                            } catch (ignored: RuntimeException) {
                                latestAgeUs = -1
                            }
                            observations++
                            nextTimestamp = System.nanoTime() + 1000000000L
                            timing =
                                longArrayOf(
                                    1,
                                    latestAgeUs,
                                    ageObservedAt,
                                    readUs,
                                    maxReadUs,
                                    writeUs,
                                    maxWriteUs,
                                    (record.getBufferSizeInFrames()).toLong(),
                                    (captureBlockBytes / 4).toLong(),
                                    (captureRequest).toLong(),
                                    if (probeSource == null) 0 else probeSource.writtenFrames(),
                                )
                        }
                    }
                }
            } catch (ignored: IOException) {
                // Pipe closure or process death ends this session without affecting SystemUI.
            } catch (ignored: RuntimeException) {} finally {
                close()
                record.release()
                try {
                    Reflect.callMethod(
                        context.getSystemService<AudioManager?>(AudioManager::class.java),
                        "unregisterAudioPolicy",
                        policy,
                    )
                } catch (ignored: Throwable) {}
                policyCallbacks.quitSafely()
                try {
                    client.unlinkToDeath(this, 0)
                } catch (ignored: RuntimeException) {}
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            if (probeSource != null) probeSource.close()
            synchronized(this) {
                if (volumeEndpoint != null) {
                    volumeEndpoint!!.close()
                    volumeEndpoint = null
                }
            }
            try {
                record.stop()
            } catch (ignored: RuntimeException) {}
            try {
                writePipe.close()
            } catch (ignored: IOException) {}
        }

        override fun binderDied() {
            close()
        }

        @Synchronized
        fun volumeEndpoint(callback: IBinder?) {
            if (closed.get()) return
            if (volumeEndpoint == null) {
                try {
                    volumeEndpoint = SystemVolumeEndpoint(context, callback!!)
                    Hooks.log("HomePod Bridge: system volume endpoint ready")
                } catch (e: Throwable) {
                    Hooks.log(
                        ("HomePod Bridge: system volume endpoint unavailable (" +
                            e.javaClass.getSimpleName() +
                            ")")
                    )
                    Hooks.log(e)
                }
            }
        }
    }

    private data class OpenedCapture(
        val policy: Any,
        val registration: String?,
        val record: AudioRecord,
        val sampleRate: Int,
        val blockBytes: Int,
        val captureRequest: Int,
    )

    companion object {
        private const val CALLER_VERIFY_CACHE_MS = 30_000L
    }
}
