package net.ryuya_dev.homepodbridge.compat

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

/** DexKit プロファイル解決・空スナップショット防御・ID 区切り・3 段ネイティブロードの検証テスト。 */
class DexKitCompatTest {
    @Test
    fun resolveProfileSdkCoversApi35And38PlusWithoutBypass() {
        assertNull(DexKitConfig.resolveProfileSdk("com.android.systemui", 34))
        assertEquals(36, DexKitConfig.resolveProfileSdk("com.android.systemui", 35))
        assertEquals(36, DexKitConfig.resolveProfileSdk("com.android.systemui", 36))
        assertEquals(37, DexKitConfig.resolveProfileSdk("com.android.systemui", 37))
        assertEquals(37, DexKitConfig.resolveProfileSdk("com.android.systemui", 38))
        assertEquals(37, DexKitConfig.resolveProfileSdk("com.android.systemui", 40))
        assertNull(DexKitConfig.resolveProfileSdk("com.example.other", 36))
    }

    @Test
    fun emptySnapshotFailsClosedOnOneUiHostAndAllowsAospFallback() {
        val paths = listOf("/system_ext/priv-app/SystemUI/SystemUI.apk")
        // One UI マーカーが存在するホストで空スナップショットが返っても全対象クラスが null バインドで保護される。
        val oneUiGroups =
            DexSymbols.buildGroupsFromSnapshot(
                raw = emptyMap(),
                hostPackage = "com.android.systemui",
                requireOneUiBindings = true,
                fallbackHostPaths = paths,
            )
        assertEquals(1, oneUiGroups.size)
        assertEquals(paths, oneUiGroups.single().paths)
        val expectedClasses = DexKitConfig.CLASSES_BY_TARGET["com.android.systemui"].orEmpty()
        assertTrue(expectedClasses.isNotEmpty())
        for (cls in expectedClasses) {
            assertTrue(oneUiGroups.single().bindings.containsKey("C:$cls"))
            assertNull(oneUiGroups.single().bindings["C:$cls"])
        }

        // One UI マーカー不在の AOSP 環境では空スナップショットに null ガードを注入しない。
        val aospGroups =
            DexSymbols.buildGroupsFromSnapshot(
                raw = emptyMap(),
                hostPackage = "com.android.systemui",
                requireOneUiBindings = false,
                fallbackHostPaths = paths,
            )
        assertTrue(aospGroups.isEmpty())
    }

    @Test
    fun identityKeyInsertsSeparatorBetweenLastUpdateTimeAndPaths() {
        val key =
            DexKitProvider.buildIdentityKey(
                schema = 2,
                moduleVersion = 69L,
                profileHash = "hash",
                sdkInt = 35,
                fingerprint = "fp",
                packageName = "com.android.systemui",
                hostVersionCode = 35L,
                lastUpdateTime = 123456789L,
                apkEntries = listOf("/system/SystemUI.apk:100:200", "/system/split.apk:50:60"),
            )
        val parts = key.split("|")
        assertEquals(10, parts.size)
        assertEquals("123456789", parts[7])
        assertEquals("/system/SystemUI.apk:100:200", parts[8])
        assertEquals("/system/split.apk:50:60", parts[9])
    }

    @Test
    fun nativeLoaderPrefersExtractedThenStoredApkThenLoadLibrary() {
        val dir = Files.createTempDirectory("dexkit-native-test").toFile()
        try {
            val nativeDir = File(dir, "lib").apply { mkdirs() }
            val extracted = File(nativeDir, "libdexkit.so").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val apk = File(dir, "module.apk")
            ZipOutputStream(FileOutputStream(apk)).use { zip ->
                val payload = byteArrayOf(4, 5, 6, 7)
                val stored = ZipEntry("lib/arm64-v8a/libdexkit.so").apply {
                    method = ZipEntry.STORED
                    size = payload.size.toLong()
                    compressedSize = payload.size.toLong()
                    crc = CRC32().apply { update(payload) }.value
                }
                zip.putNextEntry(stored)
                zip.write(payload)
                zip.closeEntry()

                val deflated = ZipEntry("lib/x86_64/libdexkit.so").apply {
                    method = ZipEntry.DEFLATED
                }
                zip.putNextEntry(deflated)
                zip.write(payload)
                zip.closeEntry()
            }

            val candidates = DexKitNative.resolveCandidates(nativeDir, apk, arrayOf("arm64-v8a", "x86_64"))
            assertEquals(
                listOf(
                    DexKitNative.LoadCandidate.AbsolutePath(extracted.absolutePath),
                    DexKitNative.LoadCandidate.AbsolutePath("${apk.absolutePath}!/lib/arm64-v8a/libdexkit.so"),
                    DexKitNative.LoadCandidate.LibraryName("dexkit"),
                ),
                candidates,
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
