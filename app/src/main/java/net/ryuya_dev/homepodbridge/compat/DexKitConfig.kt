package net.ryuya_dev.homepodbridge.compat

internal object DexKitConfig {
    const val SCHEMA = 2
    const val MODULE_ID = "net.ryuya_dev.homepodbridge"
    val MODULE_VERSION
        get() = net.ryuya_dev.homepodbridge.BuildConfig.VERSION_CODE

    val ONEUI_VOLUME_MARKERS =
        listOf(
            "com.samsung.systemui.splugins.volume.VolumePanelState",
            "com.android.systemui.volume.reducer.VolumePanelReducer",
        )

    /**
     * 端末メーカー名ではなく、対象 ClassLoader に One UI 音量ライブラリが実際に含まれるかで判定する。
     */
    fun hasOneUiVolumeLibrary(loader: ClassLoader?): Boolean {
        if (loader == null) return false
        for (marker in ONEUI_VOLUME_MARKERS) {
            try {
                Class.forName(marker, false, loader)
                return true
            } catch (_: ClassNotFoundException) {
                /* 次のマーカーを確認する */
            }
        }
        return false
    }

    const val PROFILE_HASH = "cae4ad6001675f5ebc246b5e9433d2448cbc713b9b89b123eb3338b2c8028639"
    val FEATURE_PREFIXES = setOf<String>()
    val TARGETS = setOf("com.android.systemui")
    val HOSTS = setOf("com.android.systemui")
    val CLASSES_BY_TARGET =
        mapOf(
            "com.android.systemui" to
                listOf(
                    "com.android.settingslib.volume.MediaSessions",
                    "com.android.settingslib.volume.MediaSessions\$SessionId",
                    "com.android.settingslib.volume.MediaSessions\$SessionId\$Media",
                    "com.android.settingslib.volume.MediaSessions\$VolumeInfo",
                    "com.android.systemui.volume.VolumeDialogControllerImpl",
                    "com.android.systemui.volume.VolumeDialogControllerImpl\$MediaSessionsCallbacks",
                    "com.android.systemui.volume.reducer.VolumePanelReducer",
                    "com.samsung.systemui.splugins.volume.VolumePanelAction",
                    "com.samsung.systemui.splugins.volume.VolumePanelAction\$ActionType",
                    "com.samsung.systemui.splugins.volume.VolumePanelState",
                )
        )
    const val MIN_SUPPORTED_SDK = 35
    val KNOWN_VERSIONS = mapOf("com.android.systemui" to setOf(36L, 37L))
    val PROFILE_PACKAGES =
        mapOf(36 to setOf("com.android.systemui"), 37 to setOf("com.android.systemui"))

    /**
     * 実行中の API レベルに対応する探索プロファイルの SDK 番号を返す。
     *
     * API 35 や API 38+ のように固定マップに完全一致しない SDK でも検証をスキップせず、
     * `MIN_SUPPORTED_SDK` 以上であれば最寄りのプロファイル（35 → 36、38+ → 37）を選択して
     * 実クラス存在ベースの意味的検証を実施する。
     */
    fun resolveProfileSdk(pkg: String, sdkInt: Int): Int? {
        if (sdkInt < MIN_SUPPORTED_SDK) return null
        val available =
            PROFILE_PACKAGES.entries
                .filter { (_, packages) -> pkg in packages }
                .map { it.key }
        if (available.isEmpty()) return null
        if (sdkInt in available) return sdkInt
        return available.minWithOrNull(
            compareBy<Int> { kotlin.math.abs(it - sdkInt) }.thenByDescending { it },
        )
    }

    /** 指定パッケージに対して対象 SDK で探索すべきプロファイルが存在するか判定する。 */
    fun hasTargetProfile(pkg: String, sdkInt: Int): Boolean = resolveProfileSdk(pkg, sdkInt) != null
}
