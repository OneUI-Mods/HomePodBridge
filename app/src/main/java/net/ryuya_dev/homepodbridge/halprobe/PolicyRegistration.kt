package net.ryuya_dev.homepodbridge.halprobe

import kotlin.jvm.JvmStatic

/**
 * AudioPolicy の仮想出力登録アドレス形式を検証する共通ユーティリティ。
 *
 * Android 17 以降では先頭の登録プレフィックスに符号付き 32 ビット整数（負数を含む）が
 * 割り当てられるため、任意の先頭マイナス符号を許可しつつ不正文字を厳格に拒否する。
 */
object PolicyRegistration {
    private val PATTERN: Regex = "-?[0-9]+:ap:[0-9]+mixp:[0-9]+".toRegex()

    @JvmStatic
    fun isValid(address: String?): Boolean = address != null && PATTERN.matches(address)
}
