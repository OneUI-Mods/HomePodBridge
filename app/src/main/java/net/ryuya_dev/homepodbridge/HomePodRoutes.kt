package net.ryuya_dev.homepodbridge

import android.content.Intent
import android.content.IntentFilter
import android.media.MediaRoute2Info
import android.media.MediaRoute2ProviderService
import android.media.RouteDiscoveryPreference
import android.media.RoutingSessionInfo
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.ArrayList
import java.util.HashSet
import kotlin.jvm.JvmStatic

class HomePodRoutes : MediaRoute2ProviderService(), BridgeState.Observer {
    private val main: Handler = Handler(Looper.getMainLooper())
    private var discovery: Discovery? = null
    private var session: RoutingSessionInfo? = null
    private var sessionOwner: IBinder? = null
    private var pending: Long = MediaRoute2ProviderService.REQUEST_ID_NONE
    private var sequence: Long = 0
    private var creating: Boolean = false
    private var destroyed: Boolean = false
    // CaptureService起動完了を固定待機せず即時検知してセッション作成を再開するための保留状態
    private var pendingCaptureStart: PendingCaptureStart? = null
    // 最後にnotifyRoutes()へ配信したルート構成を保持し、無変化時の無駄なBinder IPCを抑える
    private var lastPublishedRoutesKey: PublishedRoutesKey? = null

    private data class PendingCaptureStart(
        val requestId: Long,
        val packageName: String,
        val routeId: String,
        val hints: Bundle?,
        val timeout: Runnable,
    )

    private data class PublishedRoutesKey(
        val receivers: List<Receiver?>,
        val selectedId: String?,
        val connected: Boolean,
        val volume: Int,
        val castCategories: Set<String?>,
    )

    override fun onCreate() {
        super.onCreate()
        HomePodRoutes.active = this
        Diagnostics.route(this, "provider created")
        RootConnector.request(this)
        BridgeState.observe(this)
    }

    override fun onDiscoveryPreferenceChanged(preference: RouteDiscoveryPreference) {
        if (!RootConnector.supportedOnPlatform) return
        var added: Boolean = false
        for (feature in preference.getPreferredFeatures()) {
            if (
                feature.startsWith("com.google.android.gms.cast.CATEGORY_") &&
                    BridgeState.castCategories.size < 32
            )
                added = added or BridgeState.castCategories.add(feature)
        }
        if (added) BridgeState.publish()
        if (preference.getPreferredFeatures().isEmpty()) {
            if (discovery != null && BridgeState.capture == null) discovery!!.close()
            return
        }
        if (discovery == null) discovery = Discovery.forBridge(this)
        discovery!!.start()
    }

    override fun changed() {
        if (destroyed || !RootConnector.supportedOnPlatform) return
        val waiting = pendingCaptureStart
        if (waiting != null && BridgeState.capture != null) {
            pendingCaptureStart = null
            main.removeCallbacks(waiting.timeout)
            Diagnostics.route(this, "capture ready immediately for request " + waiting.requestId)
            onCreateSession(waiting.requestId, waiting.packageName, waiting.routeId, waiting.hints)
        }
        val currentReceivers = BridgeState.receivers ?: emptyList()
        val routesKey =
            PublishedRoutesKey(
                receivers = ArrayList(currentReceivers),
                selectedId = BridgeState.selected?.id,
                connected = BridgeState.connected,
                volume = BridgeState.volume,
                castCategories = HashSet(BridgeState.castCategories),
            )
        if (routesKey != lastPublishedRoutesKey) {
            lastPublishedRoutesKey = routesKey
            val routes = ArrayList<MediaRoute2Info?>(currentReceivers.size)
            val categories = BridgeState.castCategories
            val sharedFilters = ArrayList<IntentFilter?>(categories.size)
            for (category in categories) {
                val filter = IntentFilter()
                filter.addCategory(category)
                sharedFilters.add(filter)
            }
            val description = getString(R.string.route_description)
            for (receiver in currentReceivers) {
                val builder =
                    android.media.MediaRoute2Info.Builder(receiver!!.id!!, receiver.name!!)
                        .addFeature(MediaRoute2Info.FEATURE_LIVE_AUDIO)
                        .addFeature(MediaRoute2Info.FEATURE_REMOTE_PLAYBACK)
                        .addFeature(MediaRoute2Info.FEATURE_REMOTE_AUDIO_PLAYBACK)
                        .addFeature(HomePodRoutes.FEATURE)
                        .setType(MediaRoute2Info.TYPE_REMOTE_SPEAKER)
                        .setDescription(description)
                        .setConnectionState(
                            if (BridgeState.connected && receiver.id == BridgeState.selected?.id)
                                MediaRoute2Info.CONNECTION_STATE_CONNECTED
                            else MediaRoute2Info.CONNECTION_STATE_DISCONNECTED,
                        )
                        .setVolumeHandling(MediaRoute2Info.PLAYBACK_VOLUME_VARIABLE)
                        .setVolumeMax(100)
                        .setVolume(BridgeState.volume)
                for (category in categories) builder.addFeature(category!!)
                // AndroidX の選択画面に経路を表示するため、必要なメタデータを付加する。
                val extras = Bundle()
                extras.putBundle("androidx.mediarouter.media.KEY_EXTRAS", Bundle.EMPTY)
                extras.putInt("androidx.mediarouter.media.KEY_DEVICE_TYPE", 2)
                extras.putInt("androidx.mediarouter.media.KEY_PLAYBACK_TYPE", 1)
                extras.putString("androidx.mediarouter.media.KEY_ORIGINAL_ROUTE_ID", receiver.id)
                extras.putParcelableArrayList(
                    "androidx.mediarouter.media.KEY_CONTROL_FILTERS",
                    ArrayList(sharedFilters),
                )
                builder.setExtras(extras)
                routes.add(builder.build())
            }
            notifyRoutes(routes)
        }
        volumeChanged()
        if (
            session != null &&
                !creating &&
                (sessionOwner !== BridgeState.capture?.lifetime() ||
                    !BridgeState.connected ||
                    BridgeState.selected == null ||
                    !session!!.selectedRoutes.contains(BridgeState.selected!!.id))
        ) {
            val old: RoutingSessionInfo? = session
            session = null
            sessionOwner = null
            notifySessionReleased(old!!.getId())
        }
    }

    override fun volumeChanged() {
        val current = session ?: return
        if (
            creating ||
                !BridgeState.connected ||
                current.volume == BridgeState.volume ||
                sessionOwner !== BridgeState.capture?.lifetime()
        )
            return
        session = RoutingSessionInfo.Builder(current).setVolume(BridgeState.volume).build()
        notifySessionUpdated(session!!)
    }

    override fun onCreateSession(
        requestId: Long,
        packageName: String,
        routeId: String,
        hints: Bundle?,
    ) {
        if (!RootConnector.supportedOnPlatform) {
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_REJECTED)
            return
        }
        Diagnostics.route(this, "create " + requestId + " capture=" + (BridgeState.capture != null))
        if (packageName.isEmpty() || BridgeState.PACKAGE == packageName) {
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_REJECTED)
            return
        }
        val receiver =
            BridgeState.receivers!!.stream()
                .filter { r: Receiver? -> r!!.id.equals(routeId) }
                .findFirst()
                .orElse(null)
        if (receiver == null) {
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_REJECTED)
            prompt()
            return
        }
        if (BridgeState.capture == null) {
            RootConnector.request(this)
            if (RootConnector.available()) {
                try {
                    val previous = pendingCaptureStart
                    if (previous != null) {
                        pendingCaptureStart = null
                        main.removeCallbacks(previous.timeout)
                        if (previous.requestId != MediaRoute2ProviderService.REQUEST_ID_NONE) {
                            notifyRequestFailed(
                                previous.requestId,
                                MediaRoute2ProviderService.REASON_REJECTED,
                            )
                        }
                    }
                    startForegroundService(
                        Intent(this, CaptureService::class.java).putExtra("system", true),
                    )
                    // CaptureService起動完了はchanged()で即時再開し、タイムアウト時のみ失敗応答を返す
                    lateinit var start: PendingCaptureStart
                    val timeout = Runnable {
                        if (destroyed || pendingCaptureStart !== start) return@Runnable
                        pendingCaptureStart = null
                        Diagnostics.route(
                            this,
                            ("capture wait complete destroyed=" +
                                destroyed +
                                " capture=" +
                                (BridgeState.capture != null)),
                        )
                        if (BridgeState.capture != null) {
                            onCreateSession(requestId, packageName, routeId, hints)
                        } else {
                            notifyRequestFailed(
                                requestId,
                                MediaRoute2ProviderService.REASON_REJECTED,
                            )
                            prompt()
                        }
                    }
                    start = PendingCaptureStart(requestId, packageName, routeId, hints, timeout)
                    pendingCaptureStart = start
                    main.postDelayed(timeout, 250)
                    return
                } catch (ignored: RuntimeException) {}
            }
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_REJECTED)
            prompt()
            return
        }
        if (pending != MediaRoute2ProviderService.REQUEST_ID_NONE)
            notifyRequestFailed(pending, MediaRoute2ProviderService.REASON_REJECTED)
        pending = requestId
        val token: Long = ++sequence
        creating = true
        BridgeState.capture!!.select(
            receiver,
            packageName,
            CaptureService.ConnectionCallback { success: Boolean ->
                Diagnostics.route(this, "native ready=" + success + " sequence=" + token)
                if (destroyed || sequence != token) return@ConnectionCallback
                creating = false
                pending = MediaRoute2ProviderService.REQUEST_ID_NONE
                if (!success) {
                    notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_NETWORK_ERROR)
                    changed()
                    return@ConnectionCallback
                }
                if (session != null) notifySessionReleased(session!!.getId())
                sessionOwner = BridgeState.capture?.lifetime()
                session =
                    android.media.RoutingSessionInfo.Builder(
                            "airplay-" + java.util.UUID.randomUUID(),
                            packageName,
                        )
                        .setName(receiver.name)
                        .addSelectedRoute(routeId!!)
                        .setVolumeHandling(MediaRoute2Info.PLAYBACK_VOLUME_VARIABLE)
                        .setVolumeMax(100)
                        .setVolume(0)
                        .build()
                notifySessionCreated(requestId, session!!)
                notifySessionUpdated(session!!)
                Diagnostics.route(this, "session announced " + session!!.getId())
                changed()
            },
        )
        main.postDelayed(
            Runnable {
                if (destroyed || sequence != token || !creating) return@Runnable
                creating = false
                pending = MediaRoute2ProviderService.REQUEST_ID_NONE
                ++sequence
                if (BridgeState.capture != null) BridgeState.capture!!.disconnect()
                notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_NETWORK_ERROR)
            },
            25000,
        )
    }

    private fun prompt() {
        // バックグラウンドで画面を開かず、共有通知からアプリを開けるようにする。
        BridgeState.status(R.string.route_not_ready)
    }

    override fun onReleaseSession(requestId: Long, sessionId: String) {
        Diagnostics.route(this, "release " + requestId + " " + sessionId)
        if (
            creating || session?.id != sessionId || sessionOwner !== BridgeState.capture?.lifetime()
        ) {
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_INVALID_COMMAND)
            return
        }
        session = null
        sessionOwner = null
        BridgeState.capture?.disconnect()
        notifySessionReleased(sessionId)
    }

    override fun onSetRouteVolume(requestId: Long, routeId: String, volume: Int) {
        if (creating || session == null || !session!!.getSelectedRoutes().contains(routeId)) {
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_INVALID_COMMAND)
            return
        }
        onSetSessionVolume(requestId, session!!.getId(), volume)
    }

    override fun onSetSessionVolume(requestId: Long, sessionId: String, volume: Int) {
        Log.i("HomePodBridgeVolume", "Route set=" + volume)
        if (
            creating ||
                session?.id != sessionId ||
                BridgeState.capture?.setVolume(sessionOwner, volume) != true
        ) {
            notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_INVALID_COMMAND)
        }
    }

    override fun onSelectRoute(requestId: Long, sessionId: String, routeId: String) {
        notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_INVALID_COMMAND)
    }

    override fun onDeselectRoute(requestId: Long, sessionId: String, routeId: String) {
        notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_INVALID_COMMAND)
    }

    override fun onTransferToRoute(requestId: Long, sessionId: String, routeId: String) {
        notifyRequestFailed(requestId, MediaRoute2ProviderService.REASON_INVALID_COMMAND)
    }

    override fun onDestroy() {
        Diagnostics.route(this, "provider destroyed")
        destroyed = true
        if (creating || (session != null && sessionOwner === BridgeState.capture?.lifetime())) {
            BridgeState.capture?.disconnect()
        }
        pendingCaptureStart = null
        if (HomePodRoutes.active == this) HomePodRoutes.active = null
        ++sequence
        main.removeCallbacksAndMessages(null)
        BridgeState.remove(this)
        if (discovery != null) discovery!!.close()
        super.onDestroy()
    }

    companion object {
        const val FEATURE: String = "net.ryuya_dev.homepodbridge.AIRPLAY"
        private var active: HomePodRoutes? = null

        @JvmStatic
        fun available(): Boolean {
            return HomePodRoutes.active != null && !HomePodRoutes.active!!.destroyed
        }

        @JvmStatic
        fun ensureDiscovery() {
            if (HomePodRoutes.available() && HomePodRoutes.active!!.discovery != null)
                HomePodRoutes.active!!.discovery!!.start()
        }

        @JvmStatic
        fun selectFromSystem(packageName: String?, routeId: String?) {
            if (HomePodRoutes.available())
                HomePodRoutes.active!!.onCreateSession(
                    MediaRoute2ProviderService.REQUEST_ID_NONE,
                    packageName!!,
                    routeId!!,
                    null,
                )
        }

        @JvmStatic
        fun restartCurrent(packageName: String?): Boolean {
            if (
                !HomePodRoutes.available() ||
                    HomePodRoutes.active!!.creating ||
                    HomePodRoutes.active!!.session == null ||
                    BridgeState.selected == null ||
                    BridgeState.capture == null
            )
                return false
            val provider = active ?: return false
            val receiver = BridgeState.selected
            val token: Long = ++provider.sequence
            provider.creating = true
            BridgeState.capture!!.select(
                receiver!!,
                packageName,
                CaptureService.ConnectionCallback { success: Boolean ->
                    if (provider.destroyed || provider.sequence != token) return@ConnectionCallback
                    provider.creating = false
                    if (success && provider.session != null) {
                        provider.sessionOwner = BridgeState.capture?.lifetime()
                        provider.session =
                            android.media.RoutingSessionInfo.Builder(provider.session!!)
                                .setVolume(0)
                                .build()
                        provider.notifySessionUpdated(provider.session!!)
                    }
                    provider.changed()
                },
            )
            return true
        }

        @JvmStatic
        fun stopFromSystem(sessionId: String? = null): Boolean {
            val provider = active ?: return false
            if (provider.destroyed) return false
            if (sessionId != null && provider.session?.id != sessionId) return false
            val hadSession = provider.session != null
            val ownsCapture =
                provider.creating ||
                    (hadSession && provider.sessionOwner === BridgeState.capture?.lifetime())
            ++provider.sequence
            provider.pendingCaptureStart?.let { provider.main.removeCallbacks(it.timeout) }
            provider.pendingCaptureStart = null
            provider.pending = REQUEST_ID_NONE
            provider.creating = false
            val id = provider.session?.id
            provider.session = null
            provider.sessionOwner = null
            if (ownsCapture) BridgeState.capture?.disconnect()
            if (id != null) provider.notifySessionReleased(id)
            return hadSession
        }
    }
}
