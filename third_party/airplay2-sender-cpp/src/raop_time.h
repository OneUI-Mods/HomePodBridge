#pragma once

#include <cstdint>

namespace fxchain::raop_time {
inline constexpr uint64_t nanosPerSecond = 1'000'000'000;
inline constexpr uint32_t rate = 44'100;

// 長時間の累積値を直接乗算せず、秒未満の部分だけを拡大する。
constexpr uint64_t elapsedFrames(uint64_t nanos) {
    return nanos / nanosPerSecond * rate + nanos % nanosPerSecond * rate / nanosPerSecond;
}

constexpr uint64_t presentationNanos(uint64_t frames) {
    return frames / rate * nanosPerSecond + frames % rate * nanosPerSecond / rate;
}

// 送信期限は次のフレームに達する最初のナノ秒へ切り上げる。
constexpr uint64_t deadlineNanos(uint64_t frames) {
    return frames / rate * nanosPerSecond + (frames % rate * nanosPerSecond + rate - 1) / rate;
}
}
