package net.ryuya_dev.homepodbridge.halprobe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** HalCaptureHost のクリーンアップ完了判定を検証する単体テスト。 */
class HalCaptureCleanupTest {
    @Test
    fun preCaptureFailureIsCleanOnceOwnPortIsAbsent() {
        // 短縮ミキサー周期準備中（capture 開始前）に失敗した場合、
        // 他アプリの再生終了等で HAL 全体スナップショットが変化しても自ポート不在なら解放済みとみなす。
        assertTrue(
            HalCaptureHost.isOwnedCleanupConfirmed(
                allocations = true,
                registration = "1000:ap:0mixp:1",
                captureEntered = false,
                ownPortPresent = false,
                ownedInputReleased = false,
            ),
        )
        assertTrue(
            HalCaptureHost.isOwnedCleanupConfirmed(
                allocations = true,
                registration = null,
                captureEntered = false,
                ownPortPresent = false,
                ownedInputReleased = false,
            ),
        )
    }

    @Test
    fun lingeringOwnPortOrUnreleasedCaptureInputRemainsUnconfirmed() {
        assertFalse(
            HalCaptureHost.isOwnedCleanupConfirmed(
                allocations = true,
                registration = "1000:ap:0mixp:1",
                captureEntered = false,
                ownPortPresent = true,
                ownedInputReleased = false,
            ),
        )
        assertFalse(
            HalCaptureHost.isOwnedCleanupConfirmed(
                allocations = true,
                registration = "1000:ap:0mixp:1",
                captureEntered = true,
                ownPortPresent = false,
                ownedInputReleased = false,
            ),
        )
        assertTrue(
            HalCaptureHost.isOwnedCleanupConfirmed(
                allocations = true,
                registration = "1000:ap:0mixp:1",
                captureEntered = true,
                ownPortPresent = false,
                ownedInputReleased = true,
            ),
        )
        assertTrue(
            HalCaptureHost.isOwnedCleanupConfirmed(
                allocations = false,
                registration = null,
                captureEntered = false,
                ownPortPresent = false,
                ownedInputReleased = false,
            ),
        )
    }
}
