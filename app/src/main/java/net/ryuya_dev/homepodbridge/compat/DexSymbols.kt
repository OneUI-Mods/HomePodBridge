package net.ryuya_dev.homepodbridge.compat

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.ryuya.xposedkit.UnlockGate
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.WeakHashMap
import net.ryuya_dev.homepodbridge.BackgroundExecutors
import net.ryuya_dev.homepodbridge.BuildConfig

/** APK 単位で検証済みのシンボルキャッシュを使ってリフレクションを解決する。 フックコールバック内では DexKit ブリッジ生成や Binder 呼び出しを一切行わない。 */
object DexSymbols {
    internal data class Group(
        val paths: List<String>,
        val bindings: Map<String, String?>,
        val ambiguous: Boolean = false,
    ) {
        val classes =
            bindings.entries
                .filter { it.key.startsWith("C:") && it.value != null }
                .associate { it.value!! to it.key.removePrefix("C:") }
        val invocations =
            bindings.entries
                .filter { it.key.startsWith("M:") }
                .groupBy { entry ->
                    val key = entry.key
                    val params = key.substringAfter('(').removeSuffix(")")
                    key.substringBefore('(') +
                        "#" +
                        if (params.isEmpty()) 0 else params.count { it == ',' } + 1
                }
                .mapValues { (_, entries) -> entries.map { it.value }.distinct() }
        val members =
            buildMap<String, String> {
                for ((key, value) in bindings) {
                    if (value == null || (!key.startsWith("M:") && !key.startsWith("F:"))) continue
                    val owner = key.substring(2).substringBefore('#')
                    val actualOwner = bindings["C:$owner"] ?: owner
                    val legacy = key.substringAfter('#').substringBefore('(')
                    val suffix = if (key.startsWith("M:")) "(" + key.substringAfter('(') else ""
                    val actualKey = key.take(2) + actualOwner + "#" + value + suffix
                    val old = get(actualKey)
                    put(actualKey, if (old != null && old != legacy) "!ambiguous" else legacy)
                }
            }
    }

    private data class Snapshot(val epoch: Long, val groups: List<Group>)

    @Volatile private var snapshot = Snapshot(0, emptyList())

    /** 現在のスナップショット世代番号を返す（呼び出し元のフィールドキャッシュ無効化用）。 */
    internal fun snapshotEpoch(): Long = snapshot.epoch

    @Volatile private var configured = false
    @Volatile private var prepared = false
    @Volatile private var reviewedHost = false
    private val waiting = mutableListOf<() -> Unit>()
    private var readyObserver: Pair<Context, ContentObserver>? = null
    private val binderWorker =
        BackgroundExecutors.serial("DexKitSymbols", daemon = true, idleMillis = 10_000L)

    /** 登録済みの監視オブザーバを解除し、待機コールバックを破棄する。 */
    fun detachObserver() {
        val pair =
            synchronized(waiting) {
                waiting.clear()
                readyObserver.also { readyObserver = null }
            }
        pair?.let { (context, observer) ->
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    /** 未知のホストバージョンではメインスレッドをブロックせずに検証完了を待機する。 */
    fun whenPrepared(context: Context, requireProof: Boolean = false, action: () -> Unit) {
        if (
            context.packageName in DexKitConfig.HOSTS &&
                !DexKitConfig.hasOneUiVolumeLibrary(context.classLoader)
        ) {
            // One UI 音量ライブラリを含まない System UI ではプロファイル照合を行わず標準 AOSP リフレクションを即時有効化する
            prepared = true
            action()
            return
        }
        configure(context)
        if (context.packageName !in DexKitConfig.HOSTS) {
            action()
            return
        }
        synchronized(waiting) {
            if (!prepared && (requireProof || !reviewedHost)) {
                waiting += action
                return
            }
        }
        action()
    }

    /** 記録済み契約がすべて成立した場合にのみ、完全一致バージョンゲートを解除する。 */
    fun provenTarget(loader: ClassLoader?): Boolean {
        if (!prepared) return false
        val data = group(loader)?.bindings ?: return false
        return data.isNotEmpty() && data.values.all { it != null }
    }

    private val owners = WeakHashMap<ClassLoader, Pair<Long, Group?>>()

    /**
     * ホストまたはモジュールプロセスでシンボルキャッシュを初期化する。 プロバイダへの初回読込および変更通知時の読込は専用バックグラウンドスレッドへ逃がし、 SystemUI
     * メインスレッドをブロックしない。
     */
    fun configure(context: Context) {
        if (!UnlockGate.isUnlocked(context)) return
        if (
            context.packageName != DexKitConfig.MODULE_ID &&
                context.packageName !in DexKitConfig.HOSTS
        )
            return
        synchronized(waiting) {
            if (configured) return
            configured = true
        }
        val appContext = context.applicationContext ?: context
        val isOneUiHost =
            appContext.packageName in DexKitConfig.HOSTS &&
                DexKitConfig.hasOneUiVolumeLibrary(appContext.classLoader)
        DexRuntimeCache.configure(appContext)
        // 検証済みバージョンは従来の起動経路を維持しつつ準備し、未知バージョンは証明完了まで待機させる。
        val initial = mutableListOf<Group>()
        val hostPathsByPackage = linkedMapOf<String, List<String>>()
        for ((pkg, versions) in DexKitConfig.KNOWN_VERSIONS) {
            try {
                val info = appContext.packageManager.getApplicationInfo(pkg, 0)
                val version = appContext.packageManager.getPackageInfo(pkg, 0).longVersionCode
                val paths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
                hostPathsByPackage[pkg] = paths
                if (pkg == appContext.packageName && version in versions) reviewedHost = true
                val bindings =
                    if (version in versions) emptyMap()
                    else DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
                initial += Group(paths, bindings)
            } catch (_: Exception) {
                /* 任意の対象パッケージが未インストールの場合は無視する。 */
            }
        }
        snapshot = Snapshot(snapshot.epoch + 1, initial)
        val uri = Uri.parse("content://${DexKitConfig.MODULE_ID}.dexkit/ready")
        val main = Handler(Looper.getMainLooper())

        fun read(): Boolean =
            try {
                val result =
                    DexRuntimeCache.callUnstable(
                        appContext,
                        uri,
                        "bindings",
                        appContext.packageName,
                        null,
                    )
                if (
                    result?.getInt("moduleVersion") != BuildConfig.VERSION_CODE ||
                        !result.getBoolean("ready")
                ) {
                    false
                } else {
                    val bytes = result.getByteArray("snapshot") ?: return false
                    val raw = GenerationStore.decode(bytes).bindings
                    val groups =
                        buildGroupsFromSnapshot(
                            raw = raw,
                            hostPackage = appContext.packageName,
                            requireOneUiBindings = isOneUiHost,
                            fallbackHostPaths =
                                hostPathsByPackage[appContext.packageName].orEmpty(),
                        )
                    snapshot = Snapshot(snapshot.epoch + 1, groups)
                    val actions =
                        synchronized(waiting) {
                            prepared = true
                            waiting.toList().also { waiting.clear() }
                        }
                    actions.forEach { main.post(it) }
                    true
                }
            } catch (_: Exception) {
                false
            }

        lateinit var observer: ContentObserver
        fun attempt(number: Int) {
            binderWorker.execute {
                if (synchronized(waiting) { readyObserver?.second !== observer }) return@execute
                if (read()) {
                    detachObserver()
                } else if (number < GenerationStore.MAX_RETRY_ATTEMPTS) {
                    main.postDelayed({ attempt(number + 1) }, number * 1000L)
                }
            }
        }
        observer =
            object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) {
                    if (synchronized(waiting) { readyObserver?.second === this }) attempt(1)
                }
            }
        synchronized(waiting) { readyObserver = Pair(appContext, observer) }
        runCatching { appContext.contentResolver.registerContentObserver(uri, false, observer) }
        attempt(1)
    }

    /**
     * プロバイダから受け取ったスナップショットを [Group] リストへ変換する純粋関数。
     *
     * One UI 音量ライブラリが存在するホスト環境で空のスナップショットが返った場合は、 未検証のまま直接リフレクションへすり抜けないようフェイルクローズ（全対象クラスを null
     * バインド）する。
     */
    internal fun buildGroupsFromSnapshot(
        raw: Map<String, String?>,
        hostPackage: String,
        requireOneUiBindings: Boolean,
        fallbackHostPaths: List<String>,
    ): List<Group> {
        val packages = raw.keys.map { it.substringBefore('|') }.distinct()
        val parsed = packages.map { pkg ->
            val values =
                raw.filterKeys { it.startsWith("$pkg|") }.mapKeys { it.key.substringAfter('|') }
            val paths =
                (0 until (values["paths.count"]?.toInt() ?: 0)).map {
                    checkNotNull(values["paths.$it"])
                }
            val symbolBindings = values.filterKeys {
                it.startsWith("C:") || it.startsWith("M:") || it.startsWith("F:")
            }
            val effectiveBindings =
                if (requireOneUiBindings && pkg == hostPackage && symbolBindings.isEmpty()) {
                    DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
                } else {
                    symbolBindings
                }
            Group(paths, effectiveBindings)
        }
        if (requireOneUiBindings && hostPackage !in packages && fallbackHostPaths.isNotEmpty()) {
            val guarded =
                DexKitConfig.CLASSES_BY_TARGET[hostPackage].orEmpty().associate { "C:$it" to null }
            return parsed + Group(fallbackHostPaths, guarded)
        }
        return parsed
    }

    private fun group(loader: ClassLoader?): Group? {
        if (loader == null) return null
        val current = snapshot
        synchronized(owners) {
            owners[loader]
                ?.takeIf { it.first == current.epoch }
                ?.let {
                    check(it.second?.ambiguous != true) { "Ambiguous APK classloader" }
                    return it.second
                }
        }
        val text = loader.toString()
        val matches = current.groups.filter { it.paths.any { path -> text.contains(path) } }
        // 他プラグインの同名クラスや曖昧な ClassLoader には絶対にフォールバックしない。
        val found =
            if (matches.size > 1) Group(emptyList(), emptyMap(), true) else matches.singleOrNull()
        synchronized(owners) { owners[loader] = current.epoch to found }
        check(found?.ambiguous != true) { "Ambiguous APK classloader" }
        return found
    }

    fun findClass(name: String?, initialize: Boolean, loader: ClassLoader?): Class<*> {
        if (name == null) throw NullPointerException("name")
        if (name.startsWith("[")) {
            var dimensions = 0
            while (name.getOrNull(dimensions) == '[') dimensions++
            if (name.getOrNull(dimensions) == 'L' && name.endsWith(';')) {
                val component =
                    findClass(name.substring(dimensions + 1, name.length - 1), false, loader)
                return java.lang.reflect.Array.newInstance(component, *IntArray(dimensions))
                    .javaClass
            }
        }
        val existing =
            try {
                Class.forName(name, false, loader)
            } catch (_: ClassNotFoundException) {
                null
            }
        val requested = group(loader)
        val source =
            if (requested?.bindings?.containsKey("C:$name") == true) requested
            else existing?.let { group(it.classLoader) } ?: requested
        if (source != null) {
            val key = "C:$name"
            if (source.bindings.containsKey(key)) {
                val actual =
                    source.bindings[key]
                        ?: throw ClassNotFoundException("Unproven updated class: $name")
                val resolved = Class.forName(actual, false, loader)
                // リネーム後のプラグインクラスが親ローダーの別 APK クラスと衝突するのを防ぐ。
                if (actual != name && group(resolved.classLoader) !== source) {
                    throw ClassNotFoundException("Updated class belongs to another APK: $name")
                }
                return if (initialize) Class.forName(actual, true, loader) else resolved
            }
        }
        if (existing != null) return if (initialize) Class.forName(name, true, loader) else existing
        val candidates =
            snapshot.groups
                .mapNotNull { candidate ->
                    val actual = candidate.bindings["C:$name"] ?: return@mapNotNull null
                    val type =
                        try {
                            Class.forName(actual, false, loader)
                        } catch (_: ClassNotFoundException) {
                            return@mapNotNull null
                        }
                    if (group(type.classLoader) !== candidate) null else type
                }
                .distinct()
        val type =
            candidates.singleOrNull()
                ?: throw ClassNotFoundException("Missing or ambiguous updated class: $name")
        return if (initialize) Class.forName(type.name, true, loader) else type
    }

    fun findClass(name: String?): Class<*> =
        findClass(name, true, DexSymbols::class.java.classLoader)

    fun findClass(name: String?, loader: ClassLoader?): Class<*> = findClass(name, false, loader)

    fun logicalName(type: Class<*>): String {
        if (!type.isArray) return group(type.classLoader)?.classes?.get(type.name) ?: type.name
        var component = type
        var dimensions = 0
        while (component.isArray) {
            dimensions++
            component = component.componentType!!
        }
        return if (component.isPrimitive) type.name
        else "[".repeat(dimensions) + "L" + logicalName(component) + ";"
    }

    private fun symbolType(type: Class<*>): String =
        if (type.isArray) symbolType(type.componentType!!) + "[]" else logicalName(type)

    private fun methodKey(owner: Class<*>, name: String, params: Array<out Class<*>?>): String =
        "M:${logicalName(owner)}#$name(${params.joinToString(",") { symbolType(it ?: throw NullPointerException("parameter type")) }})"

    private fun methodName(owner: Class<*>, name: String, params: Array<out Class<*>?>): String {
        val data = group(owner.classLoader)?.bindings ?: return name
        val key = methodKey(owner, name, params)
        return if (data.containsKey(key))
            data[key] ?: throw NoSuchMethodException("Unproven updated method: $key")
        else name
    }

    fun declaredMethod(owner: Class<*>, name: String?, vararg params: Class<*>?): Method =
        if (name == null) throw NullPointerException("name")
        else if (params.any { it == null }) owner.getDeclaredMethod(name, *params)
        else owner.getDeclaredMethod(methodName(owner, name, params), *params)

    fun publicMethod(owner: Class<*>, name: String?, vararg params: Class<*>?): Method {
        if (name == null) throw NullPointerException("name")
        if (params.any { it == null }) return owner.getMethod(name, *params)
        val visited = mutableSetOf<Class<*>>()
        val pending = java.util.ArrayDeque<Class<*>>()
        pending.add(owner)
        while (pending.isNotEmpty()) {
            val type = pending.removeFirst()
            if (!visited.add(type)) continue
            val actual = methodName(type, name, params)
            if (actual != name) return owner.getMethod(actual, *params)
            type.superclass?.let(pending::add)
            type.interfaces.forEach(pending::add)
        }
        return owner.getMethod(name, *params)
    }

    private fun fieldName(owner: Class<*>, name: String): String {
        val data = group(owner.classLoader)?.bindings ?: return name
        val key = "F:${logicalName(owner)}#$name"
        return if (data.containsKey(key))
            data[key] ?: throw NoSuchFieldException("Unproven updated field: $key")
        else name
    }

    fun declaredField(owner: Class<*>, name: String?): Field =
        if (name == null) throw NullPointerException("name")
        else owner.getDeclaredField(fieldName(owner, name))

    fun publicField(owner: Class<*>, name: String?): Field {
        if (name == null) throw NullPointerException("name")
        val visited = mutableSetOf<Class<*>>()
        fun translated(type: Class<*>): String? {
            if (!visited.add(type)) return null
            val actual = fieldName(type, name)
            if (actual != name) return actual
            for (contract in type.interfaces) translated(contract)?.let {
                return it
            }
            return type.superclass?.let(::translated)
        }
        translated(owner)?.let {
            return owner.getField(it)
        }
        return owner.getField(name)
    }

    /** 検証済みメソッド名に変換した上で、呼び出し元のオーバーロード解決ロジックを維持する。 */
    fun invocationName(owner: Class<*>, name: String, parameterCount: Int): String {
        var current: Class<*>? = owner
        while (current != null) {
            val group = group(current.classLoader)
            val names = group?.invocations?.get("M:${logicalName(current)}#$name#$parameterCount")
            if (names != null) {
                check(names.size == 1 && names.single() != null) {
                    "Unproven or ambiguous invocation"
                }
                return names.single()!!
            }
            current = current.superclass
        }
        return name
    }

    fun memberName(member: Member): String {
        val data = group(member.declaringClass.classLoader) ?: return member.name
        val prefix = if (member is Method) "M:" else "F:"
        val suffix =
            if (member is Method) "(${member.parameterTypes.joinToString(",") { symbolType(it) }})"
            else ""
        val legacy = data.members[prefix + member.declaringClass.name + "#" + member.name + suffix]
        check(legacy != "!ambiguous") { "Ambiguous updated member" }
        if (legacy != null) return legacy
        val key = prefix + logicalName(member.declaringClass) + "#" + member.name + suffix
        check(!data.bindings.containsKey(key) || data.bindings[key] != null) {
            "Unproven updated member"
        }
        return member.name
    }
}

fun Class<*>.compatibleDeclaredMethod(name: String?, vararg params: Class<*>?): Method =
    DexSymbols.declaredMethod(this, name, *params)

fun Class<*>.compatibleMethod(name: String?, vararg params: Class<*>?): Method =
    DexSymbols.publicMethod(this, name, *params)

fun Class<*>.compatibleDeclaredField(name: String?): Field = DexSymbols.declaredField(this, name)

fun Class<*>.compatibleField(name: String?): Field = DexSymbols.publicField(this, name)

fun ClassLoader.compatibleClass(name: String?): Class<*> = DexSymbols.findClass(name, false, this)

fun Class<*>.compatibleName(): String = DexSymbols.logicalName(this)

fun File.compatibleName(): String = name

fun java.lang.Thread.compatibleName(): String = name

fun java.lang.Package.compatibleName(): String = name

fun Member.compatibleName(): String = DexSymbols.memberName(this)
