package net.ryuya_dev.homepodbridge.compat

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import net.ryuya_dev.homepodbridge.BackgroundExecutors
import net.ryuya_dev.homepodbridge.BuildConfig
import org.json.JSONObject

/** モジュール管理下の固定ターゲットを解析しキャッシュするプロバイダ。外部から任意 APK やクエリは受け付けない。 */
class DexKitProvider : ContentProvider() {
    private val worker = BackgroundExecutors.serial("DexKitFirstStartup")
    private val results = ConcurrentHashMap<String, Pair<String, GenerationStore.Result>>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val discoveryStarts = java.util.concurrent.atomic.AtomicInteger()

    override fun onCreate(): Boolean {
        // 起動時のメインスレッドブロックを避けるため、バックグラウンド単一スレッドで初期化する。
        worker.execute { refresh() }
        return true
    }

    private fun catalog(): JSONObject =
        DexKitProvider::class
            .java
            .classLoader!!
            .getResourceAsStream("oneui-dexkit-profiles.json")!!
            .bufferedReader()
            .use { JSONObject(it.readText()) }

    private fun identity(pkg: String): Pair<String, List<File>>? =
        try {
            val c = context!!
            val info = c.packageManager.getApplicationInfo(pkg, 0)
            val version = c.packageManager.getPackageInfo(pkg, 0)
            val paths = (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).map(::File)
            val moduleVersion = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
            val key =
                buildIdentityKey(
                    schema = DexKitConfig.SCHEMA,
                    moduleVersion = moduleVersion,
                    profileHash = DexKitConfig.PROFILE_HASH,
                    sdkInt = Build.VERSION.SDK_INT,
                    fingerprint = Build.FINGERPRINT,
                    packageName = pkg,
                    hostVersionCode = version.longVersionCode,
                    lastUpdateTime = version.lastUpdateTime,
                    apkEntries = paths.map { "${it.path}:${it.length()}:${it.lastModified()}" },
                )
            key to paths
        } catch (_: Exception) {
            null
        }

    private fun refresh() {
        val c = context ?: return
        for (pkg in DexKitConfig.TARGETS) {
            val profileSdk = DexKitConfig.resolveProfileSdk(pkg, Build.VERSION.SDK_INT) ?: continue
            val (generation, files) = identity(pkg) ?: continue
            if (results[pkg]?.first == generation || generation in pending) continue
            val store = GenerationStore(File(c.filesDir, "dexkit-bindings/$pkg"))
            val cached = store.readExisting(generation)
            if (cached != null) {
                results[pkg] = generation to cached
                store.pruneExcept(setOf(GenerationStore.digest(generation)))
                continue
            }
            if (!pending.add(generation)) continue
            worker.execute {
                try {
                    val result =
                        store.readOrExplore(generation) {
                            discoveryStarts.incrementAndGet()
                            val profiles = catalog().getJSONArray("profiles")
                            val output = linkedMapOf<String, String?>()
                            var matchedProfile = false
                            for (i in 0 until profiles.length()) {
                                val profile = profiles.getJSONObject(i)
                                if (
                                    profile.getString("package") != pkg ||
                                        profile.getInt("sdk") != profileSdk
                                )
                                    continue
                                // プロファイルはベース APK を対象とする。未知の split は推測しない。
                                val resolved = DexKitEngine.explore(files.first(), profile)
                                for ((key, value) in resolved) {
                                    if (!output.containsKey(key)) output[key] = value
                                    else if (output[key] != value) output[key] = null
                                }
                                matchedProfile = true
                            }
                            check(matchedProfile) { "No reviewed Android profile" }
                            output
                        }
                    results[pkg] = generation to result
                    store.pruneExcept(setOf(GenerationStore.digest(generation)))
                    c.contentResolver.notifyChange(
                        Uri.parse("content://${c.packageName}.dexkit/ready"),
                        null,
                    )
                } finally {
                    pending.remove(generation)
                }
            }
        }
    }

    /** 手動リセット時に全世代のバインディング・機能別キャッシュを削除し再探索を可能にする。 */
    private fun clearAllCaches() {
        val c = context ?: return
        results.clear()
        for (dirName in listOf("dexkit-bindings", "dexkit-features")) {
            val root = File(c.filesDir, dirName)
            root.listFiles()?.forEach { sub ->
                if (sub.isDirectory) GenerationStore(sub).clear()
            }
        }
        worker.execute { refresh() }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val uid = Binder.getCallingUid()
        val own = uid == context!!.applicationInfo.uid
        if (method == "reset") {
            require(own) { "Reset caller unavailable" }
            clearAllCaches()
            return Bundle.EMPTY
        }
        if (method == "status") {
            require(own || uid == 2000 || uid == 0) { "Status caller unavailable" }
            refresh()
            return Bundle().apply {
                putString("state", if (pending.isEmpty()) "idle" else "preparing")
                putInt("completed", results.size)
                putInt("discoveryStarts", discoveryStarts.get())
                for ((pkg, value) in results) {
                    putString(pkg, value.second.state)
                    putInt("$pkg.unresolved", value.second.bindings.values.count { it == null })
                }
            }
        }
        require(
            method in setOf("bindings", "feature_begin", "feature_finish", "feature_release") &&
                arg != null &&
                (own || arg in DexKitConfig.HOSTS),
        ) {
            "Unsupported request"
        }
        require(own || context!!.packageManager.getPackagesForUid(uid).orEmpty().contains(arg)) {
            "Host UID mismatch"
        }
        if (method.startsWith("feature_")) return feature(method, checkNotNull(extras))
        refresh()
        val merged = linkedMapOf<String, String?>()
        var ready = true
        for (pkg in DexKitConfig.TARGETS) {
            if (!DexKitConfig.hasTargetProfile(pkg, Build.VERSION.SDK_INT)) continue
            val expected = identity(pkg) ?: continue
            val result = results[pkg]
            if (result == null || result.first != expected.first) {
                ready = false
                continue
            }
            val data =
                if (result.second.state == "ready") result.second.bindings
                else DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
            DexRuntimeCache.putList(merged, "$pkg|paths", expected.second.map { it.path })
            for ((key, value) in data) merged["$pkg|$key"] = value
        }
        return Bundle().apply {
            putInt("moduleVersion", BuildConfig.VERSION_CODE)
            putBoolean("ready", ready)
            if (ready) {
                val bytes = GenerationStore.encode(GenerationStore.Result("ready", merged))
                check(bytes.size <= 512 * 1024) { "Binding bundle too large" }
                putByteArray("snapshot", bytes)
            }
        }
    }

    /** 許可された機能プレフィックスかつインストール済みターゲット APK のみにキャッシュアクセスを許可する。 */
    private fun feature(method: String, request: Bundle): Bundle {
        val rule = checkNotNull(request.getString("rule"))
        require(rule.length <= 4096 && DexKitConfig.FEATURE_PREFIXES.any { rule.startsWith(it) }) {
            "Unrecognized feature rule"
        }
        val apk = checkNotNull(request.getString("apk"))
        val sources =
            DexKitConfig.TARGETS.mapNotNull { pkg ->
                identity(pkg)?.let { Triple(pkg, it.first, it.second) }
            }
        val source =
            sources.singleOrNull { (_, _, files) -> files.any { it.path == apk } }
                ?: throw SecurityException("Feature APK is not an installed target")
        val store = GenerationStore(File(context!!.filesDir, "dexkit-features/${source.first}"))
        val generation = source.second + "|feature=" + rule
        return Bundle().apply {
            when (method) {
                "feature_begin" -> {
                    val claim = store.beginExternal(generation)
                    claim.token?.let { putString("token", it) }
                    val bytes = GenerationStore.encode(claim.result)
                    check(bytes.size <= 512 * 1024)
                    putByteArray("snapshot", bytes)
                }
                "feature_release" -> {
                    putBoolean(
                        "released",
                        store.releaseExternal(generation, checkNotNull(request.getString("token"))),
                    )
                }
                else -> {
                    val bytes = checkNotNull(request.getByteArray("snapshot"))
                    require(bytes.size <= 512 * 1024)
                    val saved =
                        store.finishExternal(
                            generation,
                            checkNotNull(request.getString("token")),
                            GenerationStore.decode(bytes),
                        )
                    if (saved) {
                        store.pruneExcess(GenerationStore.digest(generation))
                    }
                    putBoolean("saved", saved)
                }
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = throw UnsupportedOperationException()

    companion object {
        /** 世代識別子キーを `|` 区切りで組み立てる。 */
        internal fun buildIdentityKey(
            schema: Int,
            moduleVersion: Long,
            profileHash: String,
            sdkInt: Int,
            fingerprint: String,
            packageName: String,
            hostVersionCode: Long,
            lastUpdateTime: Long,
            apkEntries: List<String>,
        ): String {
            val parts =
                buildList {
                    add(schema.toString())
                    add(moduleVersion.toString())
                    add(profileHash)
                    add(sdkInt.toString())
                    add(fingerprint)
                    add(packageName)
                    add(hostVersionCode.toString())
                    add(lastUpdateTime.toString())
                    addAll(apkEntries)
                }
            return parts.joinToString("|")
        }
    }
}
