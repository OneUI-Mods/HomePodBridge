#include "raop_sender.h"
#include "raop_time.h"
#include "ring_buffer.h"

#include <cstring>

namespace fxchain {
namespace {
constexpr int kChannels = 2;
constexpr auto kRaopRate = raop_time::rate;
constexpr size_t kInBufMaxFrames = 8192;
}

void RaopSender::writePcm_(const int16_t* frames, size_t sampleCount, uint8_t* out) {
    for (size_t i = 0; i < sampleCount; ++i) {
        const auto sample = static_cast<uint16_t>(frames[i]);
        out[i * 2] = uint8_t(sample >> 8);
        out[i * 2 + 1] = uint8_t(sample);
    }
}

// #90: 非圧縮ALACエスケープフレームを7ビット境界のバイト単位書き込みで高速生成する。
// ヘッダ長は 352フレーム時=23bit、部分パケット時=55bit でいずれも mod 8 == 7 のため、
// サンプル本体はビットループを使わず1サンプルあたり2バイト書き込みでビット完全一致となる。
void RaopSender::encodeAlacFrameInto_(const int16_t* frames, int nFrames, std::string& out) {
    const bool hasSize = (nFrames != 352);
    const size_t sampleCount = size_t(nFrames) * kChannels;
    const size_t totalBytes = (hasSize ? 8u : 4u) + sampleCount * 2u;
    out.resize(totalBytes);
    auto* dst = reinterpret_cast<uint8_t*>(out.data());
    size_t pos = 0;
    // 先頭16bit: tag(3b=001) + unused(4b=0) + unknown高位9b(0) => 0x20, 0x00
    dst[pos++] = 0x20u;
    dst[pos++] = 0x00u;
    // 残り7bit: unknown下位3b(0) + hasSize(1b) + wastedBytes(2b=0) + isNotCompressed(1b=1)
    uint8_t carry = hasSize ? 0x09u : 0x01u;
    if (hasSize) {
        const uint32_t sz = static_cast<uint32_t>(nFrames);
        dst[pos++] = uint8_t((carry << 1) | (sz >> 31));
        dst[pos++] = uint8_t((sz >> 23) & 0xFFu);
        dst[pos++] = uint8_t((sz >> 15) & 0xFFu);
        dst[pos++] = uint8_t((sz >> 7) & 0xFFu);
        carry = uint8_t(sz & 0x7Fu);
    }
    for (size_t i = 0; i < sampleCount; ++i) {
        const uint16_t u = static_cast<uint16_t>(frames[i]);
        dst[pos++] = uint8_t((carry << 1) | (u >> 15));
        dst[pos++] = uint8_t((u >> 7) & 0xFFu);
        carry = uint8_t(u & 0x7Fu);
    }
    // 終端タグ 7 (3b = 111) + 0パディング6bit
    dst[pos++] = uint8_t((carry << 1) | 0x01u);
    dst[pos++] = 0xC0u;
}

size_t RaopSender::fillFrames_(int16_t* dst, size_t want) {
    const size_t wantSamples = want * kChannels;
    if (!ring_) {
        std::memset(dst, 0, wantSamples * sizeof(int16_t));
        return 0;
    }

    if (inputRate_ == kRaopRate) {
        // 入力が途切れても無音で送信時刻を進める。
        size_t availFrames = ring_->availableRead() / kChannels;
        // ゼロリザーブ設定（Low latencyプリセットの352フレームおよび88/44フレーム短縮パケット）で
        // 起動直後や一時停止復帰時に溜まった古い無音プレフィックスが恒久遅延になるのを防ぐ。
        // 短縮パケット時は 1 HAL バースト(22フレーム=0.5ms)超過時点で即座に余剰無音を除去する。
        const size_t trimThreshold = (shortAudioPackets_ && packetFrames_ < 352)
            ? (want + 22)
            : (want + 88);
        if (inputBufferFrames_ == 0 && !adaptiveInputBuffer_ && availFrames > trimThreshold) {
            const size_t excess = availFrames - want;
            if (ring_->tryDiscardZeros(excess * kChannels)) {
                trimmedSilentFrames_ += excess;
                availFrames = ring_->availableRead() / kChannels;
            }
        }
        if (inputBufferFrames_ > 0 && !inputPrimed_) {
            const size_t threshold = std::min(inputBufferFrames_, ring_->capacity() / kChannels);
            if (availFrames < threshold) {
                std::memset(dst, 0, wantSamples * sizeof(int16_t));
                bufferingFrames_ += want;
                return 0;
            }
            inputPrimed_ = true;
        }
        const size_t take = std::min(availFrames, want);
        if (take > 0)
            ring_->tryPop(std::span<int16_t>(dst, take * kChannels));
        if (take < want) {
            std::memset(dst + take * kChannels, 0,
                        (want - take) * kChannels * sizeof(int16_t));
            inputUnderrunFrames_ += want - take;
            if (inputBufferFrames_ > 0) {
                inputPrimed_ = false;
                ++rebufferCount_;
                if (adaptiveInputBuffer_ && inputBufferFrames_ < size_t(352 * 6)) {
                    inputBufferFrames_ += 352;
                    ++adaptiveBufferChanges_;
                }
            }
            silentInputFrames_ = 0;
        } else if (adaptiveInputBuffer_) {
            const bool silent = std::all_of(dst, dst + wantSamples, [](int16_t value) { return value == 0; });
            silentInputFrames_ = silent ? silentInputFrames_ + take : 0;
            if (silentInputFrames_ >= kRaopRate * 2 && inputBufferFrames_ > size_t(352)) {
                const size_t queued = ring_->availableRead() / kChannels;
                const size_t excess = queued > size_t(352) ? queued - 352 : 0;
                if (ring_->tryDiscardZeros(excess * kChannels)) {
                    trimmedSilentFrames_ += excess;
                    inputBufferFrames_ = 352;
                    ++adaptiveBufferChanges_;
                }
            }
        }
        return take;
    }

    const double step = double(inputRate_) / double(kRaopRate);

    size_t bufFrames = inBuf_.size() / kChannels;
    const size_t room = kInBufMaxFrames > bufFrames
                            ? kInBufMaxFrames - bufFrames : 0;
    const size_t ringFrames = ring_->availableRead() / kChannels;
    const size_t pull = std::min(room, ringFrames);
    if (pull > 0) {
        const size_t old = inBuf_.size();
        inBuf_.resize(old + pull * kChannels);
        ring_->tryPop(std::span<int16_t>(inBuf_.data() + old, pull * kChannels));
        bufFrames += pull;
    }

    size_t produced = 0;
    while (produced < want) {
        const size_t i0 = size_t(srcPhase_);
        if (i0 + 1 >= bufFrames) break;
        const double frac = srcPhase_ - double(i0);
        const int16_t* a = inBuf_.data() + i0 * kChannels;
        const int16_t* b = a + kChannels;
        dst[produced * 2 + 0] = int16_t(a[0] + (b[0] - a[0]) * frac);
        dst[produced * 2 + 1] = int16_t(a[1] + (b[1] - a[1]) * frac);
        srcPhase_ += step;
        ++produced;
    }
    if (produced < want)
        std::memset(dst + produced * kChannels, 0,
                    (want - produced) * kChannels * sizeof(int16_t));

    const size_t keepFrom = size_t(srcPhase_);
    if (keepFrom > 0) {
        const size_t drop = std::min(keepFrom, bufFrames);
        inBuf_.erase(inBuf_.begin(), inBuf_.begin() + std::ptrdiff_t(drop * kChannels));
        srcPhase_ -= double(drop);
    }
    return produced;
}

}
