# ==============================================================================
# HomePodBridge R8 最適化ルール
# ==============================================================================

# 積極的なインライン化・アクセス最適化・内部パッケージ集約を有効化
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'o'

# Vector (libxposed API 102) のエントリーポイントとライフサイクルメソッドを保持
-keep class net.ryuya_dev.homepodbridge.VectorModule {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
    public void onHotReloaded(io.github.libxposed.api.XposedModuleInterface$HotReloadedParam);
}

# AndroidManifest 登録コンポーネント
-keep class net.ryuya_dev.homepodbridge.MainActivity { *; }
-keep class net.ryuya_dev.homepodbridge.CaptureService { *; }
-keep class net.ryuya_dev.homepodbridge.CommandService { *; }
-keep class net.ryuya_dev.homepodbridge.SystemBridgeProvider { *; }
-keep class net.ryuya_dev.homepodbridge.HomePodRoutes { *; }
-keep class net.ryuya_dev.homepodbridge.compat.DexKitProvider { *; }
-keep class net.ryuya_dev.homepodbridge.LicenseDocumentsActivity { *; }

# app_process 経由で外部プロセスから main(String[]) を起動するクラスを保持
-keep class net.ryuya_dev.homepodbridge.AudioServiceRecovery {
    public static void main(java.lang.String[]);
}
-keep class net.ryuya_dev.homepodbridge.GalaxyReloadPrepare {
    public static void main(java.lang.String[]);
}
-keep class net.ryuya_dev.homepodbridge.HalRootProbe {
    public static void main(java.lang.String[]);
    native <methods>;
}
-keep class net.ryuya_dev.homepodbridge.halprobe.ReadOnlyHalState {
    public static void main(java.lang.String[]);
}
-keep class net.ryuya_dev.homepodbridge.halprobe.HalPortProbe {
    public static void main(java.lang.String[]);
}
-keep class net.ryuya_dev.homepodbridge.halprobe.HalCaptureHost {
    public static void main(java.lang.String[]);
}
-keep class net.ryuya_dev.homepodbridge.halprobe.HalQueueMapping {
    public static void main(java.lang.String[]);
    native <methods>;
}

# 自アプリ C/C++ JNI (Java_* シンボル) から直接参照される native メソッドを保持
-keep class net.ryuya_dev.homepodbridge.NativeSender {
    native <methods>;
}
-keep class net.ryuya_dev.homepodbridge.halprobe.OutputPeriodProbe {
    native <methods>;
}

# DexKit JNI (libdexkit.so) から直接参照される native メソッドを保持
-keep class org.luckypray.dexkit.** {
    native <methods>;
}

# compileOnly 依存に対する警告抑止
-dontwarn io.github.libxposed.**
-dontwarn org.luckypray.dexkit.**
