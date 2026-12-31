package net.ryuya_dev.homepodbridge

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjection.Callback
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import android.os.PowerManager
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import java.io.FileDescriptor
import java.io.IOException
import java.io.PrintWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import java.util.function.LongSupplier
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic
import kotlin.math.max

class CaptureService : Service() {
    private val main: Handler = Handler(Looper.getMainLooper())
    private val generation: AtomicInteger = AtomicInteger()
    private var projection: MediaProjection? = null
    private var systemMode: Boolean = false
    private val idleLifetime = Binder()
    @Volatile private var active: CaptureGeneration<IBinder>? = null
    @Volatile private var deviceBufferSuppressed: Boolean = false
    private var destroyed: Boolean = false
    @Volatile private var zeroProbeActive: Boolean = false
    @Volatile private var zeroProbeFrames: Long = 0
    @Volatile private var dedicatedHalProbe: Boolean = false
    @Volatile private var halPendingFrames: Long = -1
    @Volatile private var halNonce: String? = null
    private var pendingCallback: CaptureService.ConnectionCallback? = null
    private var callbackGeneration: Int = 0
    private var selectedPackage: String? = BridgeState.MUSIC
    private var wholeDeviceVolume: WholeDeviceVolume? = null
    private var notificationChannelCreated: Boolean = false

    fun diagnosticAudio(): Boolean {
        return zeroProbeActive
    }

    fun lifetime(): IBinder {
        return active?.lifetime ?: idleLifetime
    }

    internal fun setVolume(owner: IBinder?, requested: Int): Boolean {
        val bounded = VolumePolicy.apply(requested)
        if (!BridgeState.connected || active?.volume(owner, bounded, NativeSender::volume) != true)
            return false
        if (BridgeState.volume != bounded) {
            BridgeState.volume = bounded
            BridgeState.publishVolume()
        }
        return true
    }

    override fun onCreate() {
        super.onCreate()
        wholeDeviceVolume = WholeDeviceVolume(this, main)
        ensureNotificationChannel()
    }

    fun reconfigure(narrowing: Boolean = false) {
        val receiver = BridgeState.selected ?: return
        // 範囲を狭める場合は、次の選択や権限確認が失敗しても旧入力を残さない。
        if (narrowing) disconnect()
        if (RootConnector.supportedOnPlatform) {
            if (HomePodRoutes.restartCurrent(selectedPackage)) return
            if (HomePodRoutes.available()) {
                HomePodRoutes.selectFromSystem(selectedPackage, receiver.id)
                return
            }
        }
        select(receiver, selectedPackage, CaptureService.ConnectionCallback { _ -> })
    }

    private val projectionCallback: Callback =
        object : Callback() {
            override fun onStop() {
                disconnect()
                stopSelf()
            }
        }

    fun interface ConnectionCallback {
        fun finished(success: Boolean)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || CaptureService.STOP == intent.getAction()) {
            if (active != null) disconnect()
            stopSelf()
            return Service.START_NOT_STICKY
        }
        if (projection != null || systemMode) return Service.START_NOT_STICKY
        if (intent.getBooleanExtra("system", false) && RootConnector.available()) {
            startForeground(
                1,
                notification(getString(R.string.sharing))!!,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            systemMode = true
            BridgeState.capture = this
            BridgeState.status = R.string.sharing
            BridgeState.publish()
            return Service.START_NOT_STICKY
        }
        val consent = intent.getParcelableExtra<Intent?>("consent", Intent::class.java)
        if (consent == null) {
            stopSelf()
            return Service.START_NOT_STICKY
        }
        try {
            startForeground(
                1,
                notification(getString(R.string.sharing))!!,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            projection =
                checkNotNull(
                        getSystemService<MediaProjectionManager?>(
                            MediaProjectionManager::class.java,
                        ),
                    ) {
                        "MediaProjectionManager unavailable"
                    }
                    .getMediaProjection(intent.getIntExtra("result", 0), consent)
            checkNotNull(projection) { "Projection not available" }
            projection!!.registerCallback(projectionCallback, main)
            BridgeState.capture = this
            BridgeState.status = R.string.sharing
            BridgeState.publish()
        } catch (e: Exception) {
            BridgeState.status = R.string.capture_failed
            stopSelf()
        }
        return Service.START_NOT_STICKY
    }

    fun select(receiver: Receiver, callback: CaptureService.ConnectionCallback) {
        select(receiver, BridgeState.MUSIC, callback)
    }

    fun select(
        receiver: Receiver,
        sourcePackage: String?,
        callback: CaptureService.ConnectionCallback,
    ) {
        select(receiver, sourcePackage, callback, false)
    }

    fun selectZeroProbe(receiver: Receiver, callback: CaptureService.ConnectionCallback) {
        select(receiver, BridgeState.MUSIC, callback, true)
    }

    @JvmOverloads
    fun selectZeroHalProbe(
        receiver: Receiver,
        callback: CaptureService.ConnectionCallback,
        whole: Boolean = StreamSettings.load(this)!!.wholeDevice,
        pulse: Boolean = false,
    ) {
        select(receiver, BridgeState.MUSIC, callback, true, true, whole, pulse)
    }

    private fun select(
        receiver: Receiver,
        sourcePackage: String?,
        callback: CaptureService.ConnectionCallback,
        zeroProbe: Boolean,
        dedicatedHal: Boolean = false,
        testWhole: Boolean = false,
        pulse: Boolean = false,
    ) {
        if (dedicatedHal && (!zeroProbe || !systemMode)) {
            callback.finished(false)
            return
        }
        if (destroyed || (projection == null && !systemMode)) {
            callback.finished(false)
            return
        }
        val settings = StreamSettings.load(this)!!
        if (!settings.wholeDevice && !systemMode && sourcePackage != BridgeState.MUSIC) {
            disconnect()
            callback.finished(false)
            return
        }
        cancelPending()
        selectedPackage = sourcePackage
        val token = generation.incrementAndGet()
        retireInput()
        val owner =
            CaptureGeneration<IBinder>(
                token,
                Binder(),
                { NativeSender.cancel(it) },
                RootConnector::closeAsync,
            )
        active = owner
        pendingCallback = callback
        callbackGeneration = token
        BridgeState.selected = receiver
        BridgeState.receiverRejection = ReceiverRejection.NONE
        ReceiverRejection.NONE.save(this)
        val connection = ConnectionTiming()
        BridgeState.connectionTiming = connection
        zeroProbeActive = zeroProbe
        zeroProbeFrames = 0
        dedicatedHalProbe = dedicatedHal
        halPendingFrames = -1
        halNonce = null
        BridgeState.status = R.string.connecting
        BridgeState.publish()
        CaptureService.worker!!.execute(
            Runnable {
                stream(
                    receiver,
                    sourcePackage,
                    owner,
                    settings,
                    zeroProbe,
                    dedicatedHal,
                    testWhole,
                    pulse,
                    connection,
                )
            },
        )
    }

    private fun stream(
        receiver: Receiver,
        sourcePackage: String?,
        owner: CaptureGeneration<IBinder>,
        savedSettings: StreamSettings,
        zeroProbe: Boolean,
        forceDedicated: Boolean,
        testWhole: Boolean,
        pulse: Boolean,
        connection: ConnectionTiming,
    ) {
        if (active !== owner) return
        val token = owner.token
        val connectionLifetime = owner.lifetime
        connection.mark(ConnectionTiming.Stage.WORKER)
        var recorder: AudioRecord? = null
        var zeroHal: RootHalInput? = null
        var restoreNetwork: (() -> Unit)? = null
        var wake: PowerManager.WakeLock? = null
        var localRoute: LocalRoute? = null
        var networkLease: NetworkLease? = null
        var idleWifiMonitor: IdleWifiMonitor? = null
        var nowPlaying: NowPlayingPublisher? = null
        var started: Boolean = false
        var capturedFrames: Long = 0
        var signalBlocks: Long = 0
        val settings: StreamSettings =
            if (forceDedicated) savedSettings.withWholeDevice(testWhole)
            else if (zeroProbe) savedSettings.withWholeDevice(true) else savedSettings
        var failure = R.string.connection_failed
        try {
            if (generation.get() != token) return
            if (CaptureService.halCleanupUnconfirmed)
                throw IOException("Previous capture cleanup unconfirmed")
            val connectivity =
                checkNotNull(
                    getSystemService<ConnectivityManager?>(ConnectivityManager::class.java),
                ) {
                    "ConnectivityManager unavailable"
                }
            val previousNetwork = connectivity.getBoundNetworkForProcess()
            val networkSettings = NetworkSettings.load(this)!!
            val dedicatedHalSupported = RootHalInput.isDedicatedHalAvailable()
            var dedicatedHal: Boolean =
                systemMode &&
                    (forceDedicated ||
                        (!zeroProbe &&
                            settings.effectiveDedicatedCapture() &&
                            dedicatedHalSupported))
            setBackend(
                token,
                if (dedicatedHal) BridgeState.CaptureBackend.CHECKING
                else BridgeState.CaptureBackend.STANDARD,
            )
            val powerManager =
                checkNotNull(getSystemService<PowerManager?>(PowerManager::class.java)) {
                    "PowerManager unavailable"
                }
            wake = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HomePodBridge:stream")
            wake.setReferenceCounted(false)
            wake.acquire(60000)
            var nextWakeRefresh: Long = SystemClock.elapsedRealtime() + 30000
            if (
                !systemMode &&
                    (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                        PackageManager.PERMISSION_GRANTED)
            ) {
                throw SecurityException("Audio permission revoked")
            }
            val projectionCapture =
                if (systemMode) null
                else {
                    val captureBuilder =
                        android.media.AudioPlaybackCaptureConfiguration.Builder(projection!!)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    if (settings.wholeDevice)
                        captureBuilder
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    else {
                        val uid =
                            packageManager.getApplicationInfo(checkNotNull(sourcePackage), 0).uid
                        check(uid > 0) { "Selected application unavailable" }
                        captureBuilder.addMatchingUid(uid)
                    }
                    captureBuilder.build()
                }
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (ignored: RuntimeException) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            }
            for (network in connectivity.getAllNetworks()) {
                val capabilities = connectivity.getNetworkCapabilities(network)
                if (
                    capabilities != null &&
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                        (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                ) {
                    if (connectivity.bindProcessToNetwork(network)) {
                        restoreNetwork = { connectivity.bindProcessToNetwork(previousNetwork) }
                        break
                    }
                }
            }
            if (restoreNetwork == null) localRoute = LocalRoute.acquire(receiver.host!!)
            // 低遅延・超低遅延（または低遅延マニュアル）時は Wi-Fi 低遅延ロックと WMM 優先送信を自動有効化する
            val effectiveNetworkPriority = networkSettings.priority || settings.isLowLatencyTarget()
            val allowRootWifiLowLatency =
                effectiveNetworkPriority && (dedicatedHal || RootConnector.available())
            networkLease = NetworkLease(this, effectiveNetworkPriority, allowRootWifiLowLatency)
            if (allowRootWifiLowLatency) {
                idleWifiMonitor = IdleWifiMonitor(this, main, powerManager, networkLease)
            }
            connection.mark(ConnectionTiming.Stage.NETWORK)
            var rootInput: PcmPipe? = null
            var recorderResampler: PcmResampler? = null
            var recorderRawPcm: ByteBuffer? = null
            if (dedicatedHal) {
                try {
                    if (
                        !RootConnector.openExternal(
                            connectionLifetime,
                            settings.wholeDevice,
                            sourcePackage,
                        )
                    )
                        dedicatedHal = false
                } catch (unavailable: RemoteException) {
                    dedicatedHal = false
                } catch (unavailable: RuntimeException) {
                    dedicatedHal = false
                }
                if (dedicatedHal && !owner.opened()) return
                if (!dedicatedHal) setBackend(token, BridgeState.CaptureBackend.FALLBACK)
            }
            val startingPacketFrames = settings.packetFramesForBackend(dedicatedHal)
            connection.mark(ConnectionTiming.Stage.SENDER)
            if (active !== owner) return
            var senderId = startSender(receiver, settings, dedicatedHal, networkSettings)
            if (!owner.bindSender(senderId)) return
            if (dedicatedHal) {
                var shortPeriodActive =
                    settings.effectiveShortMixerPeriod() &&
                        RootHalInput.isShortMixerPeriodAvailable()
                try {
                    zeroHal =
                        try {
                            RootHalInput(
                                this,
                                sourcePackage!!,
                                settings.wholeDevice,
                                zeroProbe,
                                pulse,
                                if (shortPeriodActive) settings.effectivePhoneTiming() else null,
                            )
                        } catch (shortFailure: RootHalInput.StartupException) {
                            if (!shortPeriodActive || !shortFailure.safeFallback) {
                                throw shortFailure
                            }
                            // 短縮ミキサー周期がこの OS ビルド非対応でも、通常の専用 HAL キャプチャへ安全にフォールバックする。
                            shortPeriodActive = false
                            RootHalInput(
                                this,
                                sourcePackage!!,
                                settings.wholeDevice,
                                zeroProbe,
                                pulse,
                                null,
                            )
                        }
                    if (!owner.own(zeroHal)) return
                    halNonce = zeroHal.nonce
                    rootInput =
                        PcmPipe(
                            Channels.newChannel(zeroHal.input()),
                            true,
                            LongSupplier { System.nanoTime() },
                            PcmPipe.HAL_MAGIC,
                        )
                    publishRegistration(owner, zeroHal.registration)
                    val activeTiming =
                        if (shortPeriodActive) settings.effectivePhoneTiming() else null
                    val activeReserve = zeroHal.reserveFrames
                    main.post(
                        Runnable {
                            if (!destroyed && generation.get() == token) {
                                BridgeState.activePhoneTiming = activeTiming
                                BridgeState.activeReserveFrames = activeReserve
                            }
                        },
                    )
                    setBackend(
                        token,
                        if (zeroProbe) BridgeState.CaptureBackend.DEDICATED_TEST
                        else if (shortPeriodActive) BridgeState.CaptureBackend.DEDICATED_SHORT
                        else BridgeState.CaptureBackend.DEDICATED,
                    )
                    if (generation.get() != token) return
                } catch (unavailable: RootHalInput.StartupException) {
                    if (!unavailable.safeFallback) {
                        CaptureService.halCleanupUnconfirmed = true
                        throw unavailable
                    }
                    RootConnector.close(connectionLifetime)
                    dedicatedHal = false
                    setBackend(token, BridgeState.CaptureBackend.FALLBACK)
                }
            }
            if (generation.get() != token) return
            if (systemMode && !dedicatedHal) {
                val opened =
                    RootConnector.open(sourcePackage, connectionLifetime, settings, zeroProbe)
                val pipe = opened.pipe
                if (!owner.opened(pipe)) return
                publishRegistration(owner, opened.registration)
                val input = AutoCloseInputStream(pipe)
                rootInput = PcmPipe(input.getChannel(), opened.timed)
                if (
                    dedicatedHalSupported &&
                        RootHalInput.isShortMixerPeriodAvailable() &&
                        settings.effectiveDeviceBuffer() &&
                        !deviceBufferSuppressed &&
                        opened.registration != null
                ) {
                    val app = getApplicationContext()
                    val devicePath =
                        OwnedAudioPath(
                            OwnedAudioPath.Backend { operation: Int ->
                                HalInspection.operateRoute(app, opened.registration, operation)
                            },
                            CaptureService.devicePaths!!,
                            Consumer { update: OwnedAudioPath.Update? ->
                                main.post(
                                    Runnable {
                                        if (destroyed || generation.get() != token) return@Runnable
                                        BridgeState.phonePath = update
                                        BridgeState.publishTiming()
                                        if (
                                            update!!.state ===
                                                OwnedAudioPath.State.RECOVERY_REQUIRED
                                        ) {
                                            deviceBufferSuppressed = true
                                            reconfigure()
                                        }
                                    },
                                )
                            },
                            settings.deviceBufferFrames,
                        )
                    if (!owner.own(devicePath)) return
                    devicePath.start()
                } else if (settings.effectiveDeviceBuffer()) {
                    main.post(
                        Runnable {
                            if (!destroyed && generation.get() == token) {
                                BridgeState.phonePath =
                                    OwnedAudioPath.Update(
                                        OwnedAudioPath.State.STANDARD,
                                        "Optional device buffering unavailable; existing capture retained",
                                    )
                                BridgeState.publishTiming()
                            }
                        },
                    )
                }
            } else if (!systemMode) {
                if (active !== owner) return
                val capture = checkNotNull(projectionCapture)
                fun createProjectionRecorder(sampleRate: Int): AudioRecord {
                    val format =
                        android.media.AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    val minimum =
                        AudioRecord.getMinBufferSize(
                            sampleRate,
                            AudioFormat.CHANNEL_IN_STEREO,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                    val targetBytes = max(1, sampleRate * settings.effectiveBlockMs() / 1000) * 4
                    check(minimum > 0)
                    return android.media.AudioRecord.Builder()
                        .setAudioFormat(format)
                        .setAudioPlaybackCaptureConfig(capture)
                        .setBufferSizeInBytes(max(targetBytes, minimum))
                        .build()
                }
                val (projectionRate, opened) =
                    checkNotNull(
                        openRecorder(
                            create = ::createProjectionRecorder,
                            start = { candidate ->
                                check(candidate.state == AudioRecord.STATE_INITIALIZED)
                                candidate.startRecording()
                                candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING
                            },
                            release = AudioRecord::release,
                        ),
                    ) {
                        "Recorder unavailable"
                    }
                recorder = opened
                if (projectionRate != PcmResampler.TARGET_RATE) {
                    val rawBytes = max(1, projectionRate * settings.effectiveBlockMs() / 1000) * 4
                    recorderResampler = PcmResampler(projectionRate, PcmResampler.TARGET_RATE)
                    recorderRawPcm =
                        ByteBuffer.allocateDirect(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
                }
            }
            connection.mark(ConnectionTiming.Stage.CAPTURE)
            if (active !== owner) return
            if (startingPacketFrames != settings.packetFramesForBackend(dedicatedHal)) {
                senderId = startSender(receiver, settings, dedicatedHal, networkSettings)
                if (!owner.bindSender(senderId)) return
            }
            if (active !== owner) return
            NativeSender.inputReady()
            val basePcmBytes = settings.samplesPerRead() * 2
            val pcmCapacity =
                when {
                    recorderResampler != null && recorderRawPcm != null ->
                        max(
                            basePcmBytes,
                            recorderResampler.maxOutputBytes(recorderRawPcm.capacity()),
                        )
                    systemMode && !dedicatedHal ->
                        PcmResampler.fallbackReceiveCapacityBytes(
                            settings.effectiveBlockMs(),
                            basePcmBytes,
                        )
                    else -> basePcmBytes
                }
            val pcm = ByteBuffer.allocateDirect(pcmCapacity).order(ByteOrder.LITTLE_ENDIAN)
            val deadline: Long = System.nanoTime() + 20000000000L
            var nextTiming: Long = 0
            while (generation.get() == token) {
                val now = SystemClock.elapsedRealtime()
                if (now >= nextWakeRefresh) {
                    wake.acquire(60000)
                    nextWakeRefresh = now + 30000
                }
                val state = NativeSender.state()
                if (state < 0 || (!started && System.nanoTime() > deadline)) break
                if (state == 2 && now >= nextTiming) {
                    val timing = NativeSender.timing()
                    val response = ReceiverRejection.fromNative(NativeSender.receiverRejection())
                    val networkTiming =
                        NetworkTiming(NativeSender.network(), networkLease.status(this))
                    if (timing != null && timing.size >= 4 && timing[1] > 0) {
                        val pipeline =
                            PipelineTiming(
                                if (systemMode && !dedicatedHal)
                                    RootConnector.captureTiming(connectionLifetime)
                                else null,
                                NativeSender.pipeline(),
                                if (rootInput == null) -1 else rootInput.transitMicros(),
                                System.nanoTime(),
                                if (dedicatedHal) rootInput!!.pendingFrames() else -1,
                            )
                        main.post(
                            Runnable {
                                if (generation.get() != token || destroyed) return@Runnable
                                BridgeState.timing = timing
                                BridgeState.receiverRejection = response
                                BridgeState.pipeline = pipeline
                                BridgeState.networkTiming = networkTiming
                                BridgeState.publishTiming()
                            },
                        )
                    }
                    // UIオブザーバ非接続時（バックグラウンド再生中）は音声スレッド上のIPC頻度を10秒間隔へ落とす
                    nextTiming = now + if (BridgeState.hasTimingObserver()) 2000L else 10000L
                }
                if (!started && state == 2) {
                    val authenticatedAt = NativeSender.preparedAtNanos()
                    connection.markAt(
                        ConnectionTiming.Stage.AUTHENTICATED,
                        if (authenticatedAt > 0) authenticatedAt else System.nanoTime(),
                    )
                    connection.mark(ConnectionTiming.Stage.READY)
                    started = true
                    if (systemMode && !zeroProbe) {
                        try {
                            nowPlaying =
                                NowPlayingPublisher(
                                    this,
                                    connectionLifetime,
                                    senderId,
                                )
                        } catch (_: RuntimeException) {
                            /* メタデータを取得できなくても音声の送信を続ける。 */
                        }
                    }
                    main.post(
                        Runnable {
                            if (generation.get() != token || destroyed) return@Runnable
                            if (!owner.ready(senderId)) return@Runnable
                            BridgeState.connected = true
                            deleteFile("last-capture-error.txt")
                            BridgeState.status = R.string.playing
                            BridgeState.publish()
                            getSystemService<NotificationManager?>(NotificationManager::class.java)
                                ?.notify(
                                    1,
                                    notification(getString(R.string.playing, receiver.name)),
                                )
                            complete(token, true)
                        },
                    )
                }
                val read: Int =
                    if (rootInput != null) rootInput.read(pcm)
                    else if (recorderResampler != null && recorderRawPcm != null) {
                        val rawRead =
                            recorder!!.read(
                                recorderRawPcm,
                                recorderRawPcm.capacity(),
                                AudioRecord.READ_NON_BLOCKING,
                            )
                        if (rawRead <= 0) rawRead
                        else recorderResampler.process(recorderRawPcm, rawRead, pcm)
                    } else recorder!!.read(pcm, pcm.capacity(), AudioRecord.READ_NON_BLOCKING)
                if (dedicatedHal) halPendingFrames = rootInput!!.pendingFrames()
                if (read < 0) {
                    failure = R.string.capture_failed
                    break
                }
                if (read > 0 && state == 2) {
                    if (read % 4 != 0) throw IOException("Truncated stereo frame")
                    capturedFrames += (read / 4).toLong()
                    // 64ビット単位で無音判定を行い、高頻度ブロック処理のCPU負荷を削減する。
                    // 音楽アプリに限らずゲーム・動画・通知などあらゆるPCM有音を検出し、スリープ省電力中なら即復帰する。
                    if (hasNonZeroPcm(pcm, read)) {
                        signalBlocks++
                        idleWifiMonitor?.onAudioActivity(now)
                    }
                    val acoustic: AcousticProbe? =
                        if (zeroProbe) AcousticProbe.forLifetime(connectionLifetime) else null
                    if (zeroProbe) {
                        ZeroProbePcm.clear(pcm, read)
                        if (acoustic != null) acoustic.render(pcm, read)
                        zeroProbeFrames += (read / 4).toLong()
                    }
                    val lowLatencyWait = settings.isLowLatencyTarget()
                    while (
                        active === owner &&
                            !NativeSender.write(pcm, read) &&
                            NativeSender.state() == 2
                    ) Thread.sleep(if (lowLatencyWait) 1L else 2L)
                    if (acoustic != null && generation.get() == token && NativeSender.state() == 2)
                        acoustic.accepted()
                }
                if (read == 0) Thread.sleep(if (settings.isLowLatencyTarget()) 1L else 5L)
            }
        } catch (e: Exception) {
            if (!destroyed && generation.get() == token) {
                try {
                    openFileOutput("last-capture-error.txt", Context.MODE_PRIVATE).use { error ->
                        error.write(
                            (e.javaClass.getSimpleName() + ": " + e.message).toByteArray(
                                StandardCharsets.UTF_8,
                            ),
                        )
                    }
                } catch (ignored: IOException) {}
            }
            failure =
                if (systemMode && !started) R.string.connection_failed else R.string.capture_failed
        } finally {
            owner.close()
            recorder?.let {
                releaseCaptureResource { it.stop() }
                releaseCaptureResource { it.release() }
            }
            try {
                try {
                    openFileOutput("last-connection.txt", Context.MODE_PRIVATE).use { diagnostics ->
                        diagnostics.write(
                            NativeSender.diagnostic().orEmpty().toByteArray(StandardCharsets.UTF_8),
                        )
                        diagnostics.write(
                            (("\ncapturedFrames=" +
                                    capturedFrames +
                                    " signalBlocks=" +
                                    signalBlocks +
                                    " wholeDevice=" +
                                    settings.wholeDevice +
                                    " bufferMs=" +
                                    settings.effectiveBufferMs() +
                                    " blockMs=" +
                                    settings.effectiveBlockMs() +
                                    " latencyMs=" +
                                    settings.requestedPresentationMs() +
                                    " receiverMinimumMs=" +
                                    settings.requestedReceiverMinimumMs() +
                                    " receiverMaximumMs=" +
                                    settings.requestedReceiverMaximumMs() +
                                    " independentTiming=" +
                                    settings.receiverTiming!!.independent +
                                    " profile=" +
                                    settings.profile() +
                                    " compressedAudio=" +
                                    settings.compressedAudio +
                                    " nativePcm=" +
                                    settings.effectiveNativePcm() +
                                    " ambientLlvad=" +
                                    settings.effectiveAmbientLowLatency() +
                                    " adaptiveBuffer=" +
                                    settings.effectiveAdaptiveBuffer() +
                                    "\n"))
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                } catch (_: Exception) {}
                val response = ReceiverRejection.fromNative(NativeSender.receiverRejection())
                releaseCaptureResource { nowPlaying?.close() }
                NativeSender.stop()
                if (zeroHal != null)
                    CaptureService.halCleanupUnconfirmed = !zeroHal.awaitCleanup(5000)
                releaseCaptureResource { localRoute?.close() }
                releaseCaptureResource { restoreNetwork?.invoke() }
                val message: Int = failure
                main.post(
                    Runnable {
                        if (destroyed || generation.get() != token) return@Runnable
                        active = null
                        BridgeState.endConnection()
                        BridgeState.status = message
                        BridgeState.receiverRejection = response
                        response?.save(this)
                        BridgeState.publish()
                        complete(token, false)
                        if (response != null && response.code != 0)
                            getSystemService<NotificationManager?>(NotificationManager::class.java)
                                ?.notify(1, notification(response.message(this, false)))
                    },
                )
            } finally {
                releaseCaptureResource { idleWifiMonitor?.close() }
                releaseCaptureResource { networkLease?.close() }
                releaseCaptureResource { if (wake?.isHeld == true) wake.release() }
            }
        }
    }

    private fun startSender(
        receiver: Receiver,
        settings: StreamSettings,
        dedicatedHal: Boolean,
        networkSettings: NetworkSettings,
    ): Long =
        NativeSender.start(
            receiver.host,
            receiver.port,
            receiver.name,
            receiver.deviceId,
            identity(),
            BuildConfig.VOLUME_LIMIT,
            settings.effectiveBufferMs(),
            settings.requestedPresentationMs(),
            settings.receiverTiming!!.independent,
            settings.requestedReceiverMinimumMs(),
            settings.requestedReceiverMaximumMs(),
            settings.packetFramesForBackend(dedicatedHal),
            settings.compressedAudio,
            settings.effectiveNativePcm(),
            settings.effectiveAmbientLowLatency(),
            settings.effectiveAdaptiveBuffer(),
            networkSettings.priority || settings.isLowLatencyTarget(),
            true,
        )

    fun disconnect() {
        cancelPending()
        generation.incrementAndGet()
        retireInput()
        BridgeState.status = R.string.sharing
        BridgeState.publish()
        getSystemService<NotificationManager?>(NotificationManager::class.java)
            ?.notify(1, notification(getString(R.string.sharing)))
    }

    private fun publishRegistration(owner: CaptureGeneration<IBinder>, registration: String?) {
        main.post { if (active === owner) BridgeState.captureRegistration = registration }
    }

    private fun retireInput() {
        val old = active
        active = null
        old?.close()
        BridgeState.endConnection()
    }

    private fun setBackend(token: Int, backend: BridgeState.CaptureBackend?) {
        main.post(
            Runnable {
                if (!destroyed && generation.get() == token) {
                    BridgeState.captureBackend = backend
                    BridgeState.publishTiming()
                }
            },
        )
    }

    private fun complete(token: Int, success: Boolean) {
        if (pendingCallback == null || callbackGeneration != token) return
        val callback: CaptureService.ConnectionCallback? = pendingCallback
        pendingCallback = null
        callback!!.finished(success)
    }

    private fun cancelPending() {
        if (pendingCallback != null) complete(callbackGeneration, false)
    }

    private fun identity(): String? {
        val preferences = getSharedPreferences("identity", Context.MODE_PRIVATE)
        var value = preferences.getString("device", null)
        if (value == null) {
            val random = UUID.randomUUID().toString().replace("-", "").substring(0, 12).uppercase()
            value =
                ("02:" +
                    random.substring(2, 4) +
                    ":" +
                    random.substring(4, 6) +
                    ":" +
                    random.substring(6, 8) +
                    ":" +
                    random.substring(8, 10) +
                    ":" +
                    random.substring(10, 12))
            preferences.edit().putString("device", value).apply()
        }
        return value
    }

    private fun ensureNotificationChannel() {
        if (notificationChannelCreated) return
        val manager = getSystemService<NotificationManager?>(NotificationManager::class.java)
        val channel =
            NotificationChannel(
                "sharing",
                getString(R.string.channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        channel.setDescription(getString(R.string.channel_description))
        manager?.createNotificationChannel(channel)
        notificationChannelCreated = true
    }

    private fun notification(text: String?): Notification? {
        ensureNotificationChannel()
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                1,
                Intent(this, CaptureService::class.java).setAction(CaptureService.STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return android.app.Notification.Builder(this, "sharing")
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_speaker)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                android.app.Notification.Action.Builder(null, getString(R.string.stop), stop)
                    .build(),
            )
            .build()
    }

    override fun onDestroy() {
        if (wholeDeviceVolume != null) wholeDeviceVolume!!.close()
        destroyed = true
        cancelPending()
        generation.incrementAndGet()
        retireInput()
        if (projection != null) {
            projection!!.unregisterCallback(projectionCallback)
            projection!!.stop()
            projection = null
        }
        BridgeState.capture = null
        BridgeState.status = R.string.idle
        BridgeState.publish()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun dump(fd: FileDescriptor?, writer: PrintWriter, args: Array<String?>?) {
        writer.println("HomePod Bridge sender diagnostics (no recorded PCM)")
        writer.println(
            ("connected=" +
                BridgeState.connected +
                " volume=" +
                BridgeState.volume +
                " wholeDevice=" +
                StreamSettings.load(this)!!.wholeDevice),
        )
        writer.println(NativeSender.diagnostic())
        if (BridgeState.connectionTiming != null)
            writer.println(BridgeState.connectionTiming!!.summary())
        writer.println("networkTiming=" + NativeSender.network().contentToString())
        writer.println(
            "wifiRequest=" +
                (if (BridgeState.networkTiming == null) -1
                else BridgeState.networkTiming!!.wifiRequest),
        )
        writer.println(
            ("captureBackend=" +
                BridgeState.captureBackend +
                " dedicatedRequested=" +
                StreamSettings.load(this)!!.effectiveDedicatedCapture()),
        )
        writer.println(
            ("dedicatedHalProbe=" +
                dedicatedHalProbe +
                " halQueuedFrames=" +
                halPendingFrames +
                " halNonce=" +
                halNonce +
                " captureScope=" +
                (if (dedicatedHalProbe) "self-root-zero" else "configured")),
        )
        writer.println(
            ("zeroProbe=" +
                zeroProbeActive +
                " zeroProbeFrames=" +
                zeroProbeFrames +
                " effectiveWholeDevice=" +
                (zeroProbeActive || StreamSettings.load(this)!!.wholeDevice)),
        )
        val path = BridgeState.phonePath
        writer.println(
            ("deviceBufferRequested=" +
                StreamSettings.load(this)!!.effectiveDeviceBuffer() +
                " deviceBufferSuppressed=" +
                deviceBufferSuppressed +
                " phonePath=" +
                (if (path == null) "OFF" else path.state)),
        )
        if (path != null) writer.println(path.report)
        val pipeline = BridgeState.pipeline
        if (pipeline != null) {
            writer.println("captureTiming=" + pipeline.capture?.contentToString())
            writer.println("pipeTransitMicros=" + pipeline.pipeMicros)
        }
    }

    companion object {
        const val STOP: String = "net.ryuya_dev.homepodbridge.STOP"
        // アイドル時にスレッドを自動解放しつつ直列実行を維持する
        private val worker: ExecutorService = BackgroundExecutors.serial("HomePodStream")
        private val devicePaths: ExecutorService = BackgroundExecutors.serial("HomePodDevicePath")
        // 専用経路の終了を確認できない場合、共有ワーカーで別の経路を開かない。
        @Volatile private var halCleanupUnconfirmed: Boolean = false

        @JvmStatic
        fun blockUnconfirmedHalCleanup() {
            CaptureService.halCleanupUnconfirmed = true
        }

        /** ダイレクトPCMバッファに非ゼロサンプルが含まれるかを64ビット単位で高速判定する。 */
        internal fun hasNonZeroPcm(pcm: ByteBuffer, byteLength: Int): Boolean {
            var offset = 0
            val longLimit = byteLength - 8
            while (offset <= longLimit) {
                if (pcm.getLong(offset) != 0L) return true
                offset += 8
            }
            while (offset + 4 <= byteLength) {
                if (pcm.getInt(offset) != 0) return true
                offset += 4
            }
            while (offset + 2 <= byteLength) {
                if (pcm.getShort(offset).toInt() != 0) return true
                offset += 2
            }
            return false
        }
    }

    /**
     * 画面オン／オフと実 PCM 有音状態を監視し、スリープかつ 15 秒連続無音時のみ Wi-Fi 強制低遅延モードを一時解除（電池優先）する。画面点灯またはゲーム・音楽等の あらゆる有音
     * PCM 検出で、再接続せずに即座に低遅延へ復帰させる。
     */
    private class IdleWifiMonitor(
        private val context: Context,
        private val main: Handler,
        private val powerManager: PowerManager,
        private val lease: NetworkLease,
    ) : AutoCloseable {
        private val policy = IdleWifiPolicy()
        private val lastAudioMs = AtomicLong(SystemClock.elapsedRealtime())
        private val suspended = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)
        private val checkRunnable = Runnable { evaluateOnMain() }
        private val screenReceiver =
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (closed.get()) return
                    val action = intent?.action ?: return
                    val now = SystemClock.elapsedRealtime()
                    if (action == Intent.ACTION_SCREEN_ON) {
                        main.removeCallbacks(checkRunnable)
                        policy.onScreenStateChanged(true, now)
                        suspended.set(false)
                        lease.setLowLatencySuspended(false)
                    } else if (action == Intent.ACTION_SCREEN_OFF) {
                        val audioAt = lastAudioMs.get()
                        if (audioAt > 0L) policy.onAudioDetected(audioAt)
                        policy.onScreenStateChanged(false, now)
                        scheduleEvaluationOnMain(now)
                    }
                }
            }

        init {
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
            context.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            main.post {
                if (closed.get()) return@post
                val now = SystemClock.elapsedRealtime()
                val screenOn = powerManager.isInteractive
                policy.onScreenStateChanged(screenOn, now)
                if (!screenOn) scheduleEvaluationOnMain(now)
            }
        }

        /** 音声取り込みスレッドから有音 PCM 検出時に呼ばれる（通常再生中はロック・確保ゼロ）。 */
        fun onAudioActivity(nowMs: Long) {
            lastAudioMs.lazySet(nowMs)
            if (suspended.get() && suspended.compareAndSet(true, false)) {
                lease.setLowLatencySuspended(false)
                main.post {
                    if (closed.get()) return@post
                    policy.onAudioDetected(nowMs)
                    if (!powerManager.isInteractive) scheduleEvaluationOnMain(nowMs)
                }
            }
        }

        private fun evaluateOnMain() {
            if (closed.get()) return
            val now = SystemClock.elapsedRealtime()
            val audioAt = lastAudioMs.get()
            if (audioAt > 0L) policy.onAudioDetected(audioAt)
            scheduleEvaluationOnMain(now)
        }

        private fun scheduleEvaluationOnMain(nowMs: Long) {
            main.removeCallbacks(checkRunnable)
            val nextDelay = policy.evaluate(powerManager.isInteractive, nowMs)
            if (policy.isSuspended()) {
                suspended.set(true)
                lease.setLowLatencySuspended(true)
            } else {
                suspended.set(false)
                lease.setLowLatencySuspended(false)
                if (nextDelay > 0L) {
                    main.postDelayed(checkRunnable, nextDelay)
                }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            main.removeCallbacks(checkRunnable)
            try {
                context.unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
                // 既に解除済みなら無視
            }
        }
    }
}
