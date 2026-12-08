package net.ryuya_dev.homepodbridge.compat

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import org.luckypray.dexkit.DexKitBridge

/**
 * 機能別 DexKit 解析結果の永続キャッシュ。
 * ヒット時は `libdexkit.so` をロードせず、モジュール更新時の道連れ終了を避けるため
 * 不安定プロバイダクライアント経由でモジュール側ストアと通信する。
 */
object DexRuntimeCache {
    @Volatile private var hostContext: Context? = null

    /** モジュールの [ApplicationInfo] を登録し、3 段ネイティブロードを有効化する。 */
    fun configureModule(info: ApplicationInfo) {
        DexKitNative.configureModule(info)
    }

    /** ホストプロセスの [Context] を登録する。 */
    fun configure(context: Context) {
        hostContext = context
    }

    /** 不安定プロバイダクライアント経由で安全に `call` を実行する。 */
    internal fun callUnstable(
        context: Context,
        uri: Uri,
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        val client = context.contentResolver.acquireUnstableContentProviderClient(uri) ?: return null
        return try {
            client.call(method, arg, extras)
        } finally {
            runCatching { client.close() }
        }
    }

    /** キャッシュを参照し、未解決時のみ [block] を実行して結果を永続化する。 */
    fun query(
        apk: String,
        rule: String,
        block: (DexKitBridge) -> Map<String, String?>,
    ): Map<String, String?> {
        val context = checkNotNull(hostContext) { "Discovery cache not configured" }
        val uri = Uri.parse("content://${DexKitConfig.MODULE_ID}.dexkit/ready")
        val request =
            Bundle().apply {
                putString("apk", apk)
                putString("rule", rule)
            }
        val start =
            checkNotNull(
                callUnstable(context, uri, "feature_begin", context.packageName, request)
            )
        val token = start.getString("token")
        val result =
            if (token == null) {
                GenerationStore.decode(checkNotNull(start.getByteArray("snapshot")))
            } else {
                val explored =
                    try {
                        DexKitNative.load()
                        DexKitBridge.create(apk).use { bridge ->
                            bridge.setThreadNum(2)
                            GenerationStore.Result("ready", block(bridge))
                        }
                    } catch (_: Exception) {
                        GenerationStore.Result("failed")
                    } catch (_: LinkageError) {
                        // 一時的なネイティブロード失敗は永久固定せず、クレームを解放して次回回復可能にする。
                        request.putString("token", token)
                        runCatching {
                            callUnstable(context, uri, "feature_release", context.packageName, request)
                        }
                        throw IllegalStateException("Discovery unavailable for this version: native-unavailable")
                    }
                val bytes = GenerationStore.encode(explored)
                check(bytes.size <= 512 * 1024) { "Feature result too large" }
                request.putString("token", token)
                request.putByteArray("snapshot", bytes)
                val saved =
                    callUnstable(
                        context,
                        uri,
                        "feature_finish",
                        context.packageName,
                        request,
                    )
                check(saved?.getBoolean("saved") == true) { "Discovery claim changed" }
                explored
            }
        check(result.state == "ready") { "Discovery unavailable for this version: ${result.state}" }
        return result.bindings
    }

    fun list(values: Map<String, String?>, key: String): List<String> =
        (0 until (values["$key.count"]?.toInt() ?: 0)).map { checkNotNull(values["$key.$it"]) }

    fun putList(values: MutableMap<String, String?>, key: String, list: List<String>) {
        values["$key.count"] = list.size.toString()
        list.forEachIndexed { index, value -> values["$key.$index"] = value }
    }
}
