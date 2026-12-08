// SPDX-License-Identifier: Apache-2.0
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <span>
#include <string>
#include <thread>
#include <exception>
#include <optional>
#include <stdexcept>
#include <sys/prctl.h>
#include <sys/resource.h>
#include "raop_loop.h"
#include "raop_sender.h"
#include "ring_buffer.h"
#include "lossless_alac.h"

namespace {
std::atomic<jlong> nextInstance{1};
struct NowPlaying {
    std::string title, artist, album, cover;
    int64_t positionMs = -1, durationMs = -1;
};
struct Engine {
    const jlong instance = nextInstance.fetch_add(1);
    std::mutex metadataMutex;
    std::optional<NowPlaying> metadata;
    fxchain::RingBuffer<int16_t> ring{1u << 16};
    std::atomic<bool> stop{false};
    std::atomic<int> state{1}; // connecting, 2=RECORD accepted, negative=failure
    std::atomic<int> volume{-1};
    std::atomic<jlong> preparedAt{0};
    std::atomic<bool> inputReady{false};
    std::mutex diagnosticMutex;
    std::string diagnostic;
    jint timing[8] = {0, 0, -1, 0, 0, 0, -1, 0}; // requested / effective target / reported minimum / fallback
    jint rejection[2] = {0, 0}; // receiver stream response / terminal refusal
    jlong network[17] = {0,0,0,-1,-1,0,-1,-1,-1,0,-1,-1,0,0,0,0,0};
    jlong metadataStatus[3] = {0, 0, 0};
    uint64_t metadataApplied = 0;
    jlong pipeline[13] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1};
    // リアルタイム音声スレッド上での毎秒の文字列生成（ヒープ確保）を避けるため、PODスナップショットのみ保持する
    struct StatisticsSnapshot {
        bool valid = false;
        bool rawPcm = false;
        bool nonMediaLowLatency = false;
        uint32_t packetFrames = 0;
        size_t queueFrames = 0;
        jint timing[8] = {0, 0, -1, 0, 0, 0, -1, 0};
        uint64_t underrunFrames = 0;
        uint64_t bufferingFrames = 0;
        uint64_t rebuffers = 0;
        size_t adaptiveReserveFrames = 0;
        uint64_t adaptiveChanges = 0;
        uint64_t trimmedSilentFrames = 0;
        uint64_t backpressure = 0;
        uint64_t rawAudioBytes = 0;
        uint64_t encodedAudioBytes = 0;
        uint64_t maximumEncodeMicros = 0;
        int64_t minimumHandoffLeadMicros = 0;
        int64_t lastHandoffLeadMicros = 0;
        uint64_t lateHandoffPackets = 0;
        uint64_t measuredHandoffPackets = 0;
        jlong network[17] = {0,0,0,-1,-1,0,-1,-1,-1,0,-1,-1,0,0,0,0,0};
    } statsSnapshot;
    std::atomic<uint64_t> backpressure{0};
    std::thread worker;
};

std::string formatStatistics(const Engine::StatisticsSnapshot& s) {
    if (!s.valid) return {};
    std::string out;
    out.reserve(1024);
    out += "packetFrames=" + std::to_string(s.packetFrames)
        + " rawPcm=" + std::to_string(s.rawPcm ? 1 : 0)
        + " llvad=" + std::to_string(s.nonMediaLowLatency ? 1 : 0)
        + " queueFrames=" + std::to_string(s.queueFrames)
        + " requestedLatencyMs=" + std::to_string(s.timing[0])
        + " targetLatencyMs=" + std::to_string(s.timing[1])
        + " receiverMinimumMs=" + std::to_string(s.timing[2])
        + " advertisedMinimumMs=" + std::to_string(s.timing[4])
        + " advertisedMaximumMs=" + std::to_string(s.timing[5])
        + " receiverMaximumMs=" + std::to_string(s.timing[6])
        + " independentTiming=" + std::to_string(s.timing[7])
        + " latencyCompatibility=" + std::to_string(s.timing[3])
        + " underrunFrames=" + std::to_string(s.underrunFrames)
        + " bufferingFrames=" + std::to_string(s.bufferingFrames)
        + " rebuffers=" + std::to_string(s.rebuffers)
        + " adaptiveReserveFrames=" + std::to_string(s.adaptiveReserveFrames)
        + " adaptiveChanges=" + std::to_string(s.adaptiveChanges)
        + " trimmedSilentFrames=" + std::to_string(s.trimmedSilentFrames)
        + " backpressure=" + std::to_string(s.backpressure)
        + " rawAudioBytes=" + std::to_string(s.rawAudioBytes)
        + " encodedAudioBytes=" + std::to_string(s.encodedAudioBytes)
        + " maximumEncodeMicros=" + std::to_string(s.maximumEncodeMicros)
        + " minimumHandoffLeadMicros=" + std::to_string(s.minimumHandoffLeadMicros)
        + " lastHandoffLeadMicros=" + std::to_string(s.lastHandoffLeadMicros)
        + " lateHandoffPackets=" + std::to_string(s.lateHandoffPackets)
        + " measuredHandoffPackets=" + std::to_string(s.measuredHandoffPackets)
        + " udpSends=" + std::to_string(s.network[0])
        + " udpErrors=" + std::to_string(s.network[1])
        + " sendCallMaxUs=" + std::to_string(s.network[2])
        + " udpOutQueueBytes=" + std::to_string(s.network[3])
        + " txSamples=" + std::to_string(s.network[5])
        + " callToDriverP95Us=" + std::to_string(s.network[7])
        + " schedulerToDriverP95Us=" + std::to_string(s.network[8])
        + " priorityRequested=" + std::to_string(s.network[9])
        + " socketTos=" + std::to_string(s.network[10])
        + " socketPriority=" + std::to_string(s.network[11])
        + " resendRequested=" + std::to_string(s.network[14])
        + " resendServed=" + std::to_string(s.network[15])
        + " resendMissing=" + std::to_string(s.network[16]);
    return out;
}
std::mutex engineMutex;
std::shared_ptr<Engine> current;
std::mutex codecProbeMutex;
std::unique_ptr<fxchain::LosslessAlacEncoder> codecProbe;

std::shared_ptr<Engine> getEngine() {
    std::lock_guard<std::mutex> lock(engineMutex);
    return current;
}
std::string utf(JNIEnv* env, jstring value) {
    const char* text = env->GetStringUTFChars(value, nullptr);
    if (!text) return {};
    std::string result(text);
    env->ReleaseStringUTFChars(value, text);
    return result;
}
void closeEngine() {
    std::shared_ptr<Engine> old;
    {
        std::lock_guard<std::mutex> lock(engineMutex);
        old = std::move(current);
    }
    if (old) {
        old->stop.store(true);
        if (old->worker.joinable()) old->worker.join();
    }
}
}

extern "C" JNIEXPORT void JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_start(JNIEnv* env, jclass, jstring host,
        jint port, jstring name, jstring deviceId, jstring identity, jint volumeLimit, jint bufferMs, jint latencyMs, jboolean independentTiming, jint receiverMinimumMs, jint receiverMaximumMs, jint packetFrames, jboolean compressedAudio, jboolean preferRawPcm, jboolean nonMediaLowLatency, jboolean adaptiveBuffer, jboolean networkPriority, jboolean awaitCapture) {
    closeEngine();
    auto engine = std::make_shared<Engine>();
    auto ip = utf(env, host), label = utf(env, name), id = utf(env, deviceId);
    auto sourceId = utf(env, identity);
    if (env->ExceptionCheck()) return;
    {
        std::lock_guard<std::mutex> lock(engineMutex);
        current = engine;
    }
    engine->worker = std::thread([engine, ip, label, id, sourceId, port, volumeLimit, bufferMs, latencyMs, independentTiming, receiverMinimumMs, receiverMaximumMs, packetFrames, compressedAudio, preferRawPcm, nonMediaLowLatency, adaptiveBuffer, networkPriority, awaitCapture] {
        try {
            // 純粋なC++送信スレッドに専用名を付け、タイマースラックを1nsへ短縮する（root時はSCHED_FIFO昇格対象となる）
            prctl(PR_SET_NAME, "HomePod-TxRT", 0, 0, 0);
            prctl(PR_SET_TIMERSLACK, 1, 0, 0, 0);
            if (setpriority(PRIO_PROCESS, 0, -19) != 0)
                __android_log_write(ANDROID_LOG_INFO, "HomePodBridge", "Audio sender priority unchanged");
            fxchain::RaopLoop loop;
            loop.setNetworkPriority(networkPriority == JNI_TRUE);
            fxchain::RaopEvents events;
            events.receiverRejected = [engine](int status, bool retry) {
                std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
                engine->rejection[0] = status;
                engine->rejection[1] = retry ? 0 : 1;
            };
            events.launched = [engine](bool ok, const std::string& error) {
                if (!ok) { std::lock_guard<std::mutex> lock(engine->diagnosticMutex); engine->diagnostic += "Failure: " + error + "\n"; }
                if (!ok) __android_log_print(ANDROID_LOG_WARN, "HomePodBridge", "AirPlay connection failed: %s", error.c_str());
                engine->state.store(ok ? 2 : -1);
            };
            events.closed = [engine] {
                // The sender also calls closed after reporting a failed startup.
                if (engine->state.load() < 0) return;
                __android_log_write(ANDROID_LOG_WARN, "HomePodBridge", "AirPlay connection closed by receiver");
                engine->state.store(-2);
            };
            events.pinRequired = [engine](const std::string&) { engine->state.store(-3); };
            fxchain::RaopSender sender(loop, std::move(events), [engine](fxchain::RaopLogLevel level, const std::string& message) {
                { std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
                  if (engine->diagnostic.size() < 16384) engine->diagnostic += message + "\n"; }
                __android_log_print(level == fxchain::RaopLogLevel::Warn ? ANDROID_LOG_WARN : ANDROID_LOG_INFO,
                                    "HomePodBridge", "%s", message.c_str());
            });
            sender.setStrictReceiverAuth(true);
            sender.setDeferInputUntilReady(awaitCapture == JNI_TRUE);
            if (!sender.setAudioPacketFrames(static_cast<uint32_t>(packetFrames)))
                throw std::invalid_argument("Unsupported audio packet size");
            sender.setCompressedAudio(compressedAudio == JNI_TRUE);
            sender.setPreferRawPcm(preferRawPcm == JNI_TRUE);
            sender.setNonMediaLowLatency(nonMediaLowLatency == JNI_TRUE);
            sender.setVolumePolicy(0, std::max(0, std::min(100, static_cast<int>(volumeLimit))));
            sender.setStreamBeforeRecord(false);
            fxchain::RaopIdentity source;
            source.name = "HomePod Bridge";
            source.deviceId = sourceId;
            sender.setIdentity(source);
            sender.attachRing(&engine->ring);
            sender.setInputFormat(44100);
            sender.setInputBufferFrames(static_cast<size_t>(std::clamp(static_cast<int>(bufferMs), 0, 300)) * 44100 / 1000);
            sender.setAdaptiveInputBuffer(adaptiveBuffer == JNI_TRUE);
            sender.setPresentationLatencyMs(static_cast<uint32_t>(std::clamp(static_cast<int>(latencyMs), 10, 2000)));
            if (independentTiming == JNI_TRUE)
                sender.setReceiverLatencyRangeMs(
                    static_cast<uint32_t>(std::clamp(static_cast<int>(receiverMinimumMs), 0, 2000)),
                    static_cast<uint32_t>(std::clamp(static_cast<int>(receiverMaximumMs), 10, 2000)));
            sender.setAuth(fxchain::RaopDeviceInfo::Auth::HapTransient, true, id, {}, {});
            sender.start(ip, static_cast<uint16_t>(port), label);
            auto nextStatistics = std::chrono::steady_clock::now();
            while (!engine->stop.load() && engine->state.load() > 0) {
                if(engine->inputReady.exchange(false))sender.releaseInput();
                // At most one latest update, consumed on this sender's own thread. Never block audio
                // behind Binder/bitmap work and never apply a previous connection's callback.
                if (engine->state.load() == 2) {
                    std::optional<NowPlaying> metadata;
                    {
                        std::unique_lock<std::mutex> lock(engine->metadataMutex, std::try_to_lock);
                        if (lock.owns_lock()) metadata.swap(engine->metadata);
                    }
                    if (metadata) {
                        ++engine->metadataApplied;
                        sender.setNowPlaying(metadata->title, metadata->artist, metadata->album,
                                             metadata->cover, "image/jpeg");
                        sender.setProgress(metadata->positionMs, metadata->durationMs);
                    }
                }
                const int volume = engine->volume.exchange(-1);
                if (volume >= 0) sender.setVolume(volume);
                // 低遅延・短縮パケット時は最大待機を1msに抑え、音量・開始・タイマー起床のジッタを減らす
                const int pumpMaxWaitMs = (latencyMs <= 100 || packetFrames < 352) ? 1 : 10;
                loop.pump(sender, std::chrono::milliseconds(pumpMaxWaitMs));
                auto now = std::chrono::steady_clock::now();
                if(sender.transportReady() && !engine->preparedAt.load())
                    engine->preparedAt.store(std::chrono::duration_cast<std::chrono::nanoseconds>(now.time_since_epoch()).count());
                if (now >= nextStatistics) {
                    std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
                    auto ms = [](uint32_t frames) { return static_cast<jint>((uint64_t(frames) * 1000 + 44099) / 44100); };
                    engine->metadataStatus[0] = static_cast<jlong>(engine->metadataApplied);
                    engine->metadataStatus[1] = static_cast<jlong>(sender.metadataResponses());
                    engine->metadataStatus[2] = sender.metadataResponseCode();
                    engine->timing[0] = ms(sender.requestedLatencyFrames());
                    engine->timing[1] = ms(sender.presentationLatencyFrames());
                    engine->timing[2] = sender.receiverMinimumLatencyFrames() < 0 ? -1 : ms(sender.receiverMinimumLatencyFrames());
                    engine->timing[3] = sender.latencyCompatibilityFallback() ? 1 : 0;
                    engine->timing[4] = ms(sender.advertisedReceiverMinimumFrames());
                    engine->timing[5] = ms(sender.advertisedReceiverMaximumFrames());
                    engine->timing[6] = sender.receiverMaximumLatencyFrames() < 0 ? -1 : ms(sender.receiverMaximumLatencyFrames());
                    engine->timing[7] = sender.independentReceiverTiming() ? 1 : 0;
                    const auto rtt = loop.tcpRttMicros(fxchain::RaopTcp::Control);
                    const jlong pipeline[] = {
                        static_cast<jlong>(engine->ring.availableRead() / 2),
                        static_cast<jlong>(sender.inputBufferFrames()),
                        static_cast<jlong>(sender.maximumEncodeMicros()),
                        sender.minimumHandoffLeadMicros(), sender.lastHandoffLeadMicros(),
                        static_cast<jlong>(sender.lateHandoffPackets()),
                        static_cast<jlong>(sender.measuredHandoffPackets()),
                        static_cast<jlong>(sender.inputUnderrunFrames()),
                        static_cast<jlong>(sender.bufferingFrames()),
                        static_cast<jlong>(engine->backpressure.load()), static_cast<jlong>(sender.audioPacketFrames()), rtt[0], rtt[1]};
                    std::copy(std::begin(pipeline), std::end(pipeline), engine->pipeline);
                    const auto network=loop.networkStatistics();
                    std::copy(network.begin(),network.end(),engine->network);
                    engine->network[14]=jlong(sender.requestedResendPackets());
                    engine->network[15]=jlong(sender.servedResendPackets());
                    engine->network[16]=jlong(sender.missingResendPackets());
                    auto& snap = engine->statsSnapshot;
                    snap.valid = true;
                    snap.rawPcm = sender.usingRawPcm();
                    snap.nonMediaLowLatency = sender.usingNonMediaLowLatency();
                    snap.packetFrames = sender.audioPacketFrames();
                    snap.queueFrames = engine->ring.availableRead() / 2;
                    std::copy(std::begin(engine->timing), std::end(engine->timing), snap.timing);
                    snap.underrunFrames = sender.inputUnderrunFrames();
                    snap.bufferingFrames = sender.bufferingFrames();
                    snap.rebuffers = sender.rebufferCount();
                    snap.adaptiveReserveFrames = sender.inputBufferFrames();
                    snap.adaptiveChanges = sender.adaptiveBufferChanges();
                    snap.trimmedSilentFrames = sender.trimmedSilentFrames();
                    snap.backpressure = engine->backpressure.load();
                    snap.rawAudioBytes = sender.rawAudioBytes();
                    snap.encodedAudioBytes = sender.encodedAudioBytes();
                    snap.maximumEncodeMicros = sender.maximumEncodeMicros();
                    snap.minimumHandoffLeadMicros = sender.minimumHandoffLeadMicros();
                    snap.lastHandoffLeadMicros = sender.lastHandoffLeadMicros();
                    snap.lateHandoffPackets = sender.lateHandoffPackets();
                    snap.measuredHandoffPackets = sender.measuredHandoffPackets();
                    std::copy(std::begin(engine->network), std::end(engine->network), snap.network);
                    nextStatistics = now + std::chrono::seconds(1);
                }
            }
            // Clear this receiver's last track on deliberate disconnect before the flushed TEARDOWN.
            if (engine->metadataApplied > 0 && engine->state.load() == 2)
                sender.setNowPlaying("", "", "");
            sender.stop();
        } catch (const std::exception& error) {
            { std::lock_guard<std::mutex> lock(engine->diagnosticMutex); engine->diagnostic += std::string("Exception: ") + error.what() + "\n"; }
            engine->state.store(-4);
        } catch (...) {
            { std::lock_guard<std::mutex> lock(engine->diagnosticMutex); engine->diagnostic += "Unknown native exception\n"; }
            engine->state.store(-4);
        }
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_write(JNIEnv* env, jclass, jobject pcm, jint count) {
    auto engine = getEngine();
    if (!engine || !pcm || count <= 0 || count % 4 || count > env->GetDirectBufferCapacity(pcm)) return JNI_FALSE;
    auto* samples = static_cast<const int16_t*>(env->GetDirectBufferAddress(pcm));
    if (!samples || reinterpret_cast<uintptr_t>(samples) % alignof(int16_t)) return JNI_FALSE;
    if (engine->ring.tryPush(std::span<const int16_t>(samples, static_cast<size_t>(count) / 2))) return JNI_TRUE;
    ++engine->backpressure;
    return JNI_FALSE;
}
extern "C" JNIEXPORT jint JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_state(JNIEnv*, jclass) {
    auto engine = getEngine();
    return engine ? engine->state.load() : 0;
}
extern "C" JNIEXPORT jlong JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_preparedAtNanos(JNIEnv*, jclass) {
    auto engine=getEngine();return engine?engine->preparedAt.load():0;
}
extern "C" JNIEXPORT void JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_inputReady(JNIEnv*, jclass) {
    auto engine=getEngine();if(engine)engine->inputReady.store(true);
}
extern "C" JNIEXPORT void JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_volume(JNIEnv*, jclass, jint volume) {
    auto engine = getEngine();
    if (engine) engine->volume.store(std::max(0, std::min(100, static_cast<int>(volume))));
}
extern "C" JNIEXPORT void JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_stop(JNIEnv*, jclass) { closeEngine(); }
extern "C" JNIEXPORT jintArray JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_timing(JNIEnv* env, jclass) {
    auto engine = getEngine();
    if (!engine) return nullptr;
    jintArray result = env->NewIntArray(8);
    if (!result) return nullptr;
    std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
    env->SetIntArrayRegion(result, 0, 8, engine->timing);
    return result;
}
extern "C" JNIEXPORT jintArray JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_receiverRejection(JNIEnv* env, jclass) {
    auto engine = getEngine();
    if (!engine) return nullptr;
    auto result = env->NewIntArray(2);
    if (!result) return nullptr;
    std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
    env->SetIntArrayRegion(result, 0, 2, engine->rejection);
    return result;
}
extern "C" JNIEXPORT jlongArray JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_network(JNIEnv* env, jclass) {
    auto engine=getEngine();if(!engine)return nullptr;
    auto result=env->NewLongArray(17);if(!result)return nullptr;
    std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
    env->SetLongArrayRegion(result,0,17,engine->network);return result;
}
extern "C" JNIEXPORT jstring JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_diagnostic(JNIEnv* env, jclass) {
    auto engine = getEngine();
    if (!engine) return env->NewStringUTF("No sender instance");
    std::string diag;
    Engine::StatisticsSnapshot snap;
    {
        std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
        diag = engine->diagnostic;
        snap = engine->statsSnapshot;
    }
    std::string result = diag + "\n" + formatStatistics(snap);
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_pipeline(JNIEnv* env, jclass) {
    auto engine = getEngine();
    if (!engine) return nullptr;
    auto result = env->NewLongArray(13);
    if (!result) return nullptr;
    std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
    env->SetLongArrayRegion(result, 0, 13, engine->pipeline);
    return result;
}

// DUMP-protected Java diagnostics use fixed-zero PCM only. No receiver, socket or audio output.
extern "C" JNIEXPORT jboolean JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_openZeroCodecProbe(JNIEnv*,jclass) {
    std::lock_guard<std::mutex> lock(codecProbeMutex);
    if(codecProbe) return JNI_FALSE;
    try { codecProbe=std::make_unique<fxchain::LosslessAlacEncoder>();return JNI_TRUE; }
    catch(...) {return JNI_FALSE;}
}
extern "C" JNIEXPORT jlongArray JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_encodeZeroProbe(JNIEnv* env,jclass,jobject buffer,jint frames) {
    if(!buffer || (frames!=88 && frames!=352) || env->GetDirectBufferCapacity(buffer)<frames*4) return nullptr;
    auto* data=static_cast<const int16_t*>(env->GetDirectBufferAddress(buffer));
    if(!data || reinterpret_cast<uintptr_t>(data)%alignof(int16_t)
        || std::any_of(data,data+frames*2,[](int16_t sample){return sample!=0;})) return nullptr;
    std::lock_guard<std::mutex> lock(codecProbeMutex);
    if(!codecProbe) return nullptr;
    try {
        auto start=std::chrono::steady_clock::now();auto encoded=codecProbe->encode(data,static_cast<uint32_t>(frames));
        if(encoded.empty()) return nullptr;
        jlong values[]={std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-start).count(),jlong(encoded.size())};
        auto result=env->NewLongArray(2);if(result) env->SetLongArrayRegion(result,0,2,values);return result;
    } catch(...) {return nullptr;}
}
extern "C" JNIEXPORT void JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_closeZeroCodecProbe(JNIEnv*,jclass) {
    std::lock_guard<std::mutex> lock(codecProbeMutex);codecProbe.reset();
}

extern "C" JNIEXPORT jlong JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_instanceId(JNIEnv*, jclass) {
    auto engine = getEngine();
    return engine ? engine->instance : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_nowPlaying(JNIEnv* env, jclass, jlong instance,
        jbyteArray title, jbyteArray artist, jbyteArray album, jbyteArray artwork,
        jlong positionMs, jlong durationMs) {
    auto engine = getEngine();
    if (!engine || engine->instance != instance || engine->stop.load()) return;
    if (!title || !artist || !album || !artwork || env->GetArrayLength(title) > 4096 ||
        env->GetArrayLength(artist) > 4096 || env->GetArrayLength(album) > 4096 ||
        env->GetArrayLength(artwork) > 256 * 1024) return;
    auto bytes = [env](jbyteArray value) {
        std::string result(static_cast<size_t>(env->GetArrayLength(value)), '\0');
        if (!result.empty()) env->GetByteArrayRegion(value, 0, static_cast<jsize>(result.size()),
                                                    reinterpret_cast<jbyte*>(result.data()));
        return result;
    };
    NowPlaying metadata{bytes(title), bytes(artist), bytes(album), bytes(artwork), positionMs, durationMs};
    if (env->ExceptionCheck()) return;
    std::lock_guard<std::mutex> lock(engine->metadataMutex);
    engine->metadata = std::move(metadata);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_net_ryuya_1dev_homepodbridge_NativeSender_metadataStatus(JNIEnv* env, jclass) {
    auto engine = getEngine();
    if (!engine) return nullptr;
    std::lock_guard<std::mutex> lock(engine->diagnosticMutex);
    auto result = env->NewLongArray(3);
    if (result) env->SetLongArrayRegion(result, 0, 3, engine->metadataStatus);
    return result;
}
