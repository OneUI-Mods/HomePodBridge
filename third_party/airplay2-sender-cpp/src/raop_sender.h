// SPDX-License-Identifier: Apache-2.0
// Modified for HomePod Bridge: optional stream-SETUP-before-RECORD ordering.
#pragma once
//
// raop_sender.h -- the airplay sender state machine. this IS the recipe.
// ----------------------------------------------------------------------------
// RAOP is a PUSH protocol. you don't hand the receiver a url like google cast;
// you drive the whole transport yourself. this class does both eras:
//
//   AirPlay 1 (the old, unencrypted way -- shairport-sync, apple tv 3, raop
//   speakers/avrs): plain RTSP OPTIONS -> ANNOUNCE (SDP L16/44100/2, 352
//   frames/packet) -> SETUP -> RECORD -> [SET_PARAMETER volume] -> TEARDOWN,
//   with the audio as RTP type 0x60 (big-endian L16), a 1 Hz SYNC mapping the
//   RTP timeline onto NTP wall time, our own timing + retransmit udp servers.
//
//   AirPlay 2 realtime (the modern apple tv 4K / homepod / macOS path -- the
//   one nobody published): HAP pairing, then EVERYTHING rides an encrypted
//   ChaCha20-Poly1305 RTSP control channel, the `SETUP rtsp://host/sessionId`
//   METHOD, an event channel opened before RECORD, a HARDCODED-ALAC realtime
//   stream, and a ~30 s keep-alive that IS the encrypted event channel. the
//   full seven-step order -- and the pair-verify-vs-transient audio-key story
//   that decides between "plays" and "shows the cover and is silent" -- is in
//   the README. this file is that recipe written as a state machine.
//
// pacing: a precise ~8 ms deadline ticks a token bucket so frames-on-the-wire
// track wall clock at 44100/s (pyatv paces the same way off NTP); when the tap
// runs dry (player paused) we push silence to keep the receiver's timeline
// alive. audio is pulled from a lock-free spsc ring the host's audio thread
// feeds (see ring_buffer.h).
//
// clean-room: the protocol was reconstructed from pyatv / owntone /
// shairport-sync / emanuelecozzi's AP2 notes as a SPEC -- not a line of their
// code is here. see README + the .cpp for the per-section attribution.
//
// i/o model (ROADMAP m1): this class is sans-i/o. it owns no socket, timer or
// thread. it sends through the six-method RaopIo seam (raop_io.h) and the
// host pushes everything that happens back in through the on*() / tick()
// methods below. RaopLoop (raop_loop.h) is the bundled portable host; a Qt
// app plugs in RaopQtHost instead. nothing on the wire depends on the host.

#include "raop_auth.h"
#include "raop_io.h"
#include "raop_log.h"

#include <chrono>
#include <algorithm>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <optional>
#include <span>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace fxchain {

template <typename T> class RingBuffer;

// v0.66.x Phase 2/3, opaque pairing/crypto state lives in the .cpp so the
// header stays free of the airplay_crypto includes (the SrpClient / ChaCha
// cipher state). Forward-declared here.
struct RaopAp2State;
class LosslessAlacEncoder;

// What the sender tells the host application. Every callback fires from
// inside a sender call (onTcpData / tick / stop ...), i.e. on the thread that
// drives the sender; none may destroy the sender, calling stop() is fine.
struct RaopEvents {
    std::function<void(bool ok, const std::string& error)> launched;   // RECORD accepted / failed
    std::function<void()>                                  closed;     // session ended
    // The receiver shows a PIN; collect 4 digits and call submitPin().
    std::function<void(const std::string& deviceName)>     pinRequired;
    // A successful FIRST pairing produced long-term credentials the host
    // should persist for this device id (later connects skip the PIN).
    // `credsJson` is opaque to the host.
    std::function<void(const std::string& deviceId, const std::string& credsJson)> credentialsObtained;
    // Bounded stream-SETUP refusal only. retry=true means a compatibility attempt follows.
    std::function<void(int status, bool retry)> receiverRejected;
};

// How the receiver sees us: the name on its PIN dialog / as the AirPlay
// source, the device id it keys its access list on, and the model string.
// The defaults are the values the recipe was verified with; only the name
// used to be a product name.
struct RaopIdentity {
    std::string name     = "airplay2-sender-cpp";
    std::string deviceId = "AA:BB:CC:DD:EE:FF";   // deviceID + macAddress in the AP2 session SETUP
    std::string model    = "iPhone14,3";
};

class RaopSender {
public:
    using Clock = std::chrono::steady_clock;

    // `io` is borrowed and must outlive the sender. Pass an empty `log` to
    // silence logging.
    RaopSender(RaopIo& io, RaopEvents events, RaopLogSink log = {});
    ~RaopSender();

    RaopSender(const RaopSender&) = delete;
    RaopSender& operator=(const RaopSender&) = delete;

    // ── host application api ──────────────────────────────────────────

    // The engine's network-tap ring (16-bit interleaved stereo at the
    // DEVICE sample rate). Same attach pattern as PcmStreamServer.
    void attachRing(RingBuffer<int16_t>* ring) { ring_ = ring; }

    // Sample rate of the PCM in the ring (engine device rate). 44100
    // passes through; anything else is linear-resampled to 44100.
    void setInputFormat(uint32_t sampleRate);
    // HomePod Bridge: optional input jitter reserve, preserving the RTP clock while priming.
    void setInputBufferFrames(size_t frames) { inputBufferFrames_ = frames; inputPrimed_ = false; }
    void setAdaptiveInputBuffer(bool enabled) {
        adaptiveInputBuffer_ = enabled;
        if (enabled) inputBufferFrames_ = 352;
        inputPrimed_ = false;
        silentInputFrames_ = 0;
    }
    size_t inputBufferFrames() const { return inputBufferFrames_; }
    uint64_t adaptiveBufferChanges() const { return adaptiveBufferChanges_; }
    uint64_t trimmedSilentFrames() const { return trimmedSilentFrames_; }
    uint64_t requestedResendPackets() const { return requestedResendPackets_; }
    uint64_t servedResendPackets() const { return servedResendPackets_; }
    uint64_t missingResendPackets() const { return missingResendPackets_; }
    // Opt-in AP2 partial ALAC frames. Configure only before start; classic RAOP stays at 352.
    bool setShortAudioPackets(bool enabled) {
        if (state_ != State::Idle) return false;
        shortAudioPackets_ = enabled;
        shortPacketFrames_ = 88;
        return true;
    }
    bool setAudioPacketFrames(uint32_t frames) {
        if (state_ != State::Idle || (frames != 44 && frames != 88 && frames != 352)) return false;
        shortAudioPackets_ = frames != 352;
        shortPacketFrames_ = frames == 44 ? 44 : 88;
        return true;
    }
    uint32_t audioPacketFrames() const { return packetFrames_; }
    bool transportReady() const { return state_ == State::Streaming && !waitingInitialVolume_; }
    bool setDeferInputUntilReady(bool enabled) {
        if(state_!=State::Idle)return false;
        deferInput_=enabled;return true;
    }
    void releaseInput();
    void setPresentationLatencyMs(uint32_t milliseconds) {
        requestedLatency_ = latency_ = std::clamp(milliseconds, 10u, 2000u) * 44100u / 1000u;
        if (!independentReceiverTiming_) {
            // AirPlayReceiver は latencyMin >= L_platform 時に audioLatencyOffset = latencyMin - L_platform を
            // 再生時刻へ上乗せして二重加算する。Apple公式のシステム音声(APSAudioLatencyMinForSystemAudioMs == 0)と
            // 同様に linked 時は 0 を要求し、実遅延を presentationMs と一致させる。
            requestedReceiverMinimum_ = 0u;
            requestedReceiverMaximum_ = requestedLatency_;
        }
    }
    // Configure before start. Explicit timing keeps the RTP offset independent of receiver bounds.
    void setReceiverLatencyRangeMs(uint32_t minimum, uint32_t maximum) {
        independentReceiverTiming_ = true;
        requestedReceiverMinimum_ = std::clamp(minimum, 0u, 2000u) * 44100u / 1000u;
        requestedReceiverMaximum_ = std::max(requestedReceiverMinimum_,
            std::clamp(maximum, 10u, 2000u) * 44100u / 1000u);
    }
    bool usingRawPcm() const;
    uint32_t advertisedReceiverMinimumFrames() const {
        return latencyCompatibilityFallback_ ? 11025u : requestedReceiverMinimum_;
    }
    uint32_t advertisedReceiverMaximumFrames() const {
        return latencyCompatibilityFallback_ ? 88200u : requestedReceiverMaximum_;
    }
    bool independentReceiverTiming() const { return independentReceiverTiming_; }
    uint32_t requestedLatencyFrames() const { return requestedLatency_; }
    uint32_t presentationLatencyFrames() const { return latency_; }
    int32_t receiverMinimumLatencyFrames() const { return receiverMinimumLatency_; }
    int32_t receiverMaximumLatencyFrames() const { return receiverMaximumLatency_; }
    bool latencyCompatibilityFallback() const { return latencyCompatibilityFallback_; }
    uint64_t inputUnderrunFrames() const { return inputUnderrunFrames_; }
    uint64_t bufferingFrames() const { return bufferingFrames_; }
    uint64_t rebufferCount() const { return rebufferCount_; }
    void setCompressedAudio(bool enabled);
    // HomePod等の対応機でネイティブPCM (ct=1, audioFormat=0x800) を優先使用するか（false時は通常ALAC ct=2を使用）
    void setPreferRawPcm(bool enabled) { preferRawPcm_ = enabled; }
    bool preferRawPcm() const { return preferRawPcm_; }
    // HomePod mini の Ambient セッション (isMedia=false) を要求して LLVAD (256フレーム=5.33ms) を使うか
    void setNonMediaLowLatency(bool enabled) { nonMediaLowLatency_ = enabled; }
    bool nonMediaLowLatency() const { return nonMediaLowLatency_; }
    bool usingNonMediaLowLatency() const;
    uint64_t rawAudioBytes() const { return rawAudioBytes_; }
    uint64_t encodedAudioBytes() const { return encodedAudioBytes_; }
    uint64_t maximumEncodeMicros() const { return maximumEncodeMicros_; }
    int64_t minimumHandoffLeadMicros() const { return minimumHandoffLeadMicros_; }
    int64_t lastHandoffLeadMicros() const { return lastHandoffLeadMicros_; }
    uint64_t lateHandoffPackets() const { return lateHandoffPackets_; }
    uint64_t measuredHandoffPackets() const { return measuredHandoffPackets_; }

    // v0.66.x Phase 2/3, describe how the receiver must be reached BEFORE
    // start(). `auth` selects auth-setup / legacy-PIN / HAP-transient /
    // HAP-PIN / password / none; `airplay2` switches to the encrypted AP2
    // transport (bplist SETUP + ChaCha20 audio). `credsJson` carries stored
    // long-term credentials for a device we've paired before (empty = first
    // pairing). `password` is the RTSP digest password for pw=true devices.
    void setAuth(RaopDeviceInfo::Auth auth, bool airplay2,
                 const std::string& deviceId, const std::string& credsJson,
                 const std::string& password);

    // The sender identity the receiver displays / keys on. CR/LF are
    // stripped so a caller-supplied name can't break a request line.
    void setIdentity(const RaopIdentity& identity);

    // Fail closed when the receiver's SRP proof or its pair-verify signature
    // does not check out. Default false = log and continue (SECURITY.md).
    void setStrictReceiverAuth(bool strict) { strictAuth_ = strict; }
    void setStreamBeforeRecord(bool enabled) { streamBeforeRecord_ = enabled; }
    // HomePod Bridge: apply the initial volume before allowing any audio packets,
    // and clamp every subsequent command at the protocol boundary.
    void setVolumePolicy(double initialPercent, double maximumPercent);

    // Connect + handshake + stream. One session at a time. `host` is what
    // the host's RaopIo can connect to (a dotted-quad from mDNS, or a name).
    void start(const std::string& host, uint16_t port, const std::string& name);
    void stop();   // TEARDOWN + close
    bool active() const { return state_ != State::Idle; }

    // v0.66.x Phase 2, supply the on-screen PIN the user typed (drives the
    // legacy/HAP PIN pairing). Only meaningful while waitingForPin() is true.
    void submitPin(const std::string& code);
    bool waitingForPin() const { return waitingForPin_; }

    // Receiver volume, 0..100 % -> AirPlay dBFS (-30..0; 0 % = -144 mute,
    // the pyatv pct_to_dbfs mapping). Not sent automatically at start so
    // the receiver keeps its own current volume.
    void setVolume(double pct);

    // Now-playing metadata pushed to the receiver via DMAP-tagged
    // SET_PARAMETER (title/artist/album) + the cover as image/jpeg|png.
    // Stored when not streaming and (re)sent on the next RECORD; sent
    // immediately on a track change while streaming. `cover`/`coverMime`
    // may be empty (no artwork sent then).
    void setNowPlaying(const std::string& title, const std::string& artist,
                       const std::string& album,
                       const std::string& cover = {},
                       const std::string& coverMime = {});

    // Source playback position in milliseconds; audio RTP timestamps are never rebased.
    void setProgress(int64_t positionMs, int64_t durationMs);
    uint64_t metadataResponses() const { return metadataResponses_; }
    int metadataResponseCode() const { return metadataResponseCode_; }

    // ── host i/o api: the host pushes in what happened ────────────────
    // (RaopLoop / RaopQtHost call these; an application never does.)

    void onTcpConnected(RaopTcp ch, const RaopEndpoint& local, const RaopEndpoint& peer);
    void onTcpConnectFailed(RaopTcp ch, const std::string& reason);
    void onTcpData(RaopTcp ch, std::span<const uint8_t> bytes);
    // The peer closed (reason empty) or the socket failed (reason text). The
    // host has already released the socket when it calls this.
    void onTcpClosed(RaopTcp ch, const std::string& reason);
    void onUdpDatagram(RaopUdp s, std::span<const uint8_t> bytes, const RaopEndpoint& from);

    // Timers: the host calls tick() whenever nextDeadline() has passed.
    // Calling it more often is harmless; calling it late is absorbed by the
    // pacer's token bucket.
    void tick();
    std::optional<Clock::time_point> nextDeadline() const;

    // Test hook: substitute the clock the timers + pacer read.
    void setClock(std::function<Clock::time_point()> clock);

private:
    using Headers = std::unordered_map<std::string, std::string>;
    using Extra   = std::vector<std::pair<std::string, std::string>>;

    // v0.66.x, the handshake now has a pairing phase between Connecting
    // and the audio Setup/Record chain.
    enum class State { Idle, Connecting, Pairing, Handshake, Streaming };

    // A QTimer-shaped deadline: arm()/disarm() re-arm from "now" exactly
    // like start()/stop() did; tick() fires the due ones.
    struct Timer_ {
        std::chrono::milliseconds interval{0};
        bool              repeating = false;
        bool              active    = false;
        Clock::time_point due{};
    };
    Clock::time_point now_() const { return clock_(); }
    void arm_(Timer_& t) { t.due = now_() + t.interval; t.active = true; }
    static void disarm_(Timer_& t) { t.active = false; }
    void stopTimers_();
    void releaseSockets_();   // everything but the control socket

    // Timer handlers (the old QTimer lambdas).
    void onHandshakeTimeout_();
    void onPinTimeout_();
    void onFeedbackTimer_();

    // RTSP plumbing (plain-text request/response over one TCP socket;
    // requests are answered in order, so a method FIFO routes replies).
    void sendRequest_(const std::string& method, const std::string& uri,
                      const std::string& contentType, const std::string& body,
                      const Extra& extra = {});
    std::string rtspUri_() const;
    // Write to the RTSP socket, ChaCha20-Poly1305-framing the bytes when the
    // AP2 control channel is encrypted (post pair-verify); plaintext otherwise.
    void writeRtsp_(const std::string& data);
    void onEventReadyRead_(std::span<const uint8_t> bytes);   // #90/#109 decrypt + 200-OK the event channel
    void onRtspReadyRead_(std::span<const uint8_t> bytes);
    void handleResponse_(const std::string& method, int code, const Headers& headers);
    void fail_(const std::string& why);

    // Handshake steps
    void sendOptions_();
    void sendAnnounce_();
    void sendSetup_();
    void sendRecord_();
    void startStreaming_();

    // -- v0.66.x Phase 2/3, auth + AP2 --------------------------------
    // After TCP connect, run the auth/pairing chain; on success continue
    // to the audio Setup/Record (AP1) or the AP2 bplist SETUP path.
    void beginAuthChain_();
    void onPairingResponse_(int code, const Headers& headers, const std::string& body);
    void afterAuthOk_();          // -> AP1 ANNOUNCE or AP2 SETUP
    // auth-setup (MFiSAP), one POST, response ignored.
    void sendAuthSetup_();
    // HAP transient / PIN pair-setup state machine (M1..M6) + pair-verify.
    // v0.66.x, POST /pair-pin-start (header X-Apple-HKP: 3) BEFORE M1 on the
    // on-screen-PIN path. This is the request that makes a tvOS Apple TV
    // render its 4-digit code (owntone payload_make_pin_start / pyatv
    // start_pairing both do this). Without it the device silently returns
    // M2 (salt+B) and the user waits for a code that never appears.
    void sendPairPinStart_();
    void sendPairSetupM1_();
    void sendPairSetupM3_(const std::string& pin);
    void sendPairSetupM5_();
    void sendPairVerifyM1_();
    void handlePairSetupM2_(const std::string& body);
    void handlePairSetupM4_(const std::string& body);
    void handlePairSetupM6_(const std::string& body);
    void handlePairVerifyM2_(const std::string& body);
    // AP2 binary-plist SETUP (session + stream) and RECORD.
    void sendAp2Info_();
    void handleAp2Info_(const std::string& body);
    // AP2 SETUP/RECORD etc. are RTSP methods on the rtsp://host/sessionId URI
    // (NOT a POST /setup path, that 404s), but their replies carry a
    // binary-plist body, so they route through the body-capturing pairing
    // dispatcher (pendingIsHttp_=true) just like the pairing POSTs.
    void sendAp2Rtsp_(const std::string& method, const std::string& uri,
                      const std::string& contentType, const std::string& body);
    void sendAp2SetupSession_();
    void handleAp2SetupSession_(const std::string& body);
    void sendAp2Record_();   // #90 RECORD between session + stream SETUP
    void sendAp2SetupStream_();
    void handleAp2SetupStream_(const std::string& body);
    // Generic HTTP POST over the RTSP socket (pairing + AP2 plists). The
    // reply is routed to onPairingResponse_ via the pending-method FIFO.
    void httpPost_(const std::string& uri, const std::string& contentType,
                   const std::string& body);
    // The per-session audio encryptor (AP2 ChaCha20-Poly1305; identity for
    // AP1). Hooked into sendAudioPacket_.
    // Streaming
    void onPacerTick_();
    void startAudioClock_();
    void scheduleAudio_();
    void sendAudioPacket_();
    static void writePcm_(const int16_t* frames, size_t sampleCount, uint8_t* out);
    void encodeAlacFrameInto_(const int16_t* frames, int nFrames, std::string& out); // #90 ALAC
    size_t fillFrames_(int16_t* dst, size_t want); // ring -> 44.1 kHz frames
    void sendSyncPacket_(bool first);
    void onControlDatagram_(std::span<const uint8_t> dg, const RaopEndpoint& from);  // retransmit requests
    void onTimingDatagram_(std::span<const uint8_t> dg, const RaopEndpoint& from);   // timing requests
    uint32_t rtptime32_() const;                   // current RTP timestamp
    // Push DMAP now-playing metadata + cover via SET_PARAMETER (AP1+AP2).
    void sendMetadata_();

    static uint64_t ntpNow_();                     // 64-bit NTP wall time

    template <class... A> void info_(std::string_view fmt, const A&... a) const {
        if (log_) log_(RaopLogLevel::Info, raopFormat(fmt, a...));
    }
    template <class... A> void warn_(std::string_view fmt, const A&... a) const {
        if (log_) log_(RaopLogLevel::Warn, raopFormat(fmt, a...));
    }

    // -- collaborators ------------------------------------------------
    RaopIo&      io_;
    RaopEvents   events_;
    RaopLogSink  log_;
    std::function<Clock::time_point()> clock_;
    RaopIdentity identity_;
    bool         strictAuth_ = false;
    bool         streamBeforeRecord_ = false;
    double       initialVolumePct_ = -1;
    double       maximumVolumePct_ = 100;
    bool         waitingInitialVolume_ = false;
    std::unique_ptr<LosslessAlacEncoder> alacEncoder_;
    bool preferRawPcm_ = true;
    bool nonMediaLowLatency_ = false;
    uint64_t rawAudioBytes_ = 0, encodedAudioBytes_ = 0, maximumEncodeMicros_ = 0;

    // -- RTSP session -------------------------------------------------
    bool        rtspConnected_ = false;  // the control socket is up
    bool        udpBound_ = false;       // the udp trio is bound
    std::string localIp_;                // our address as the receiver sees it
    std::string hostIp_;                 // the receiver's resolved ipv4
    uint16_t    localControlPort_ = 0;   // our bound udp ports (advertised)
    uint16_t    localAudioPort_ = 0;
    uint16_t    localTimingPort_  = 0;
    std::string rxBuf_;
    // AirPlay 2 encrypted control channel (#90). After HAP pair-verify the
    // RTSP/HTTP control connection is ChaCha20-Poly1305 framed: every write is
    // [2-byte LE len][cipher][16-byte tag] chunked at 1024 B, keyed with the
    // Control-Write key + an 8-byte LE per-frame counter; reads use the
    // Control-Read key + an independent counter. rtspEncBuf_ accumulates raw
    // (still-encrypted) bytes until a whole frame is present to decrypt.
    bool        controlEncrypted_ = false;
    uint64_t    ctrlSendCtr_ = 0;
    uint64_t    ctrlRecvCtr_ = 0;
    std::string rtspEncBuf_;
    // #90/#109, AP2 event channel (encrypted, same HomeKit frame format as the
    // control channel but keyed with the Events keys + its own counters). The
    // receiver pushes RTSP requests we must decrypt and answer "200 OK" or it
    // tears down the session at ~25 s.
    uint64_t    eventSendCtr_ = 0;
    uint64_t    eventRecvCtr_ = 0;
    std::string eventEncBuf_;     // raw (still-encrypted) bytes from the receiver
    std::string eventPlainBuf_;   // decrypted RTSP request stream
    std::deque<std::string> pendingMethods_;   // FIFO: request -> response routing
    int         cseq_ = 0;
    uint32_t    sessionId_ = 0;          // RTSP URI id; doubles as RTP SSRC
    std::string dacpId_;                 // DACP-ID / Client-Instance header
    uint32_t    activeRemote_ = 0;
    std::string rtspSession_;            // Session: header from SETUP
    std::string host_, name_;
    State       state_ = State::Idle;

    // -- receiver ports (from SETUP) ----------------------------------
    uint16_t   serverPort_  = 0;
    uint16_t   controlPort_ = 0;
    uint16_t   timingPort_  = 0;

    // -- stream clock / RTP state -------------------------------------
    Timer_   pacer_;         // one-shot deadline derived from framesSent_
    Timer_   syncTimer_;     // 1 Hz sync packets
    Timer_   timeout_;       // handshake watchdog
    Timer_   pinTimeout_;    // on-screen-PIN wait watchdog (user-driven)
    Timer_   feedbackTimer_; // 25 s /feedback keep-alive (if supported)
    Clock::time_point clockStart_{};     // monotonic pacing reference
    uint64_t startTs_ = 0;       // NTP-derived start timestamp (pyatv model)
    uint64_t framesSent_ = 0;    // 44.1 kHz frames put on the wire
    uint64_t requestedResendPackets_=0,servedResendPackets_=0,missingResendPackets_=0;
    uint32_t requestedLatency_ = 66150, latency_ = 66150;
    bool shortAudioPackets_ = false;
    bool deferInput_=false,inputReady_=true;
    uint32_t shortPacketFrames_ = 88;
    uint32_t packetFrames_ = 352;
    uint32_t requestedReceiverMinimum_ = 0, requestedReceiverMaximum_ = 66150;
    bool independentReceiverTiming_ = false;
    int32_t receiverMaximumLatency_ = -1;
    int32_t receiverMinimumLatency_ = -1; // unknown when the receiver omits its bounds
    bool latencyCompatibilityFallback_ = false;
    uint16_t seq_ = 0;           // RTP sequence number
    bool     firstAudio_ = true; // marker bit on the first audio packet
    double   pendingVolumeDb_ = kNoVolume;   // setVolume before RECORD

    // -- input conditioning (device rate -> 44.1 kHz) -----------------
    RingBuffer<int16_t>* ring_ = nullptr;
    uint32_t inputRate_ = 44100;
    size_t inputBufferFrames_ = 0;
    bool adaptiveInputBuffer_ = false;
    uint64_t silentInputFrames_ = 0, adaptiveBufferChanges_ = 0, trimmedSilentFrames_ = 0;
    bool inputPrimed_ = false;
    uint64_t inputUnderrunFrames_ = 0;
    uint64_t bufferingFrames_ = 0;
    uint64_t rebufferCount_ = 0;
    int64_t minimumHandoffLeadMicros_ = 0, lastHandoffLeadMicros_ = 0;
    uint64_t lateHandoffPackets_ = 0, measuredHandoffPackets_ = 0;
    std::vector<int16_t> inBuf_;   // unconsumed input samples (interleaved)
    size_t   inReadFrames_ = 0;    // consumed frames at inBuf_'s front
    double   srcPhase_ = 0.0;      // fractional input-frame position

    // -- retransmit backlog (last 1024 packets, slot = seq & 0x3FF) ---
    std::vector<std::string> backlog_;
    std::vector<int32_t>     backlogSeq_;
    // ホットパスでの毎パケットヒープ確保を排除するための再利用バッファ
    std::string txPayloadBuf_;
    std::string txPacketBuf_;
    std::string txRetransmitBuf_;

    uint64_t metadataResponses_ = 0;
    int metadataResponseCode_ = 0;
    bool npKnown_ = false, npCoverPublished_ = false;
    std::string npTitle_, npArtist_, npAlbum_;   // now-playing metadata
    std::string npCover_, npCoverMime_;          // cover art bytes + MIME

    // -- v0.66.x Phase 2/3, auth + AP2 state --------------------------
    // The pairing sub-state machine: which reply the next HTTP POST's
    // response corresponds to (the wire has no method tag we can rely on).
    enum class PairStage {
        None, AuthSetup,
        // v0.66.x, /pair-pin-start (HKP mode 3) precedes M1 on the on-screen
        // PIN path; it is what makes the Apple TV DISPLAY its 4-digit code.
        PinStart,
        SetupM2, SetupM4, SetupM6,
        VerifyM2, VerifyDone,
        Ap2Info, Ap2Session, Ap2Record, Ap2Stream,
        Done,
    };
    PairStage  pairStage_ = PairStage::None;
    RaopDeviceInfo::Auth authMethod_ = RaopDeviceInfo::Auth::None;
    bool        airplay2_   = false;
    std::string deviceId_;       // mDNS instance id (creds key)
    std::string credsJson_;      // stored long-term creds (empty = first pair)
    std::string digestPassword_; // pw=true RTSP digest password
    bool        waitingForPin_ = false;
    // One-shot: a Mac-style receiver 403s /pair-pin-start (Macs don't show an
    // on-screen AirPlay PIN), we then try PIN-less transient pairing once.
    bool        triedTransientAfterPin403_ = false;
    // SRP exchange scratch (server salt + B captured at M2 for M3).
    std::string srpSalt_, srpServerB_;
    // The HKDF(Pair-Setup-Encrypt) key, stashed at M5 to decrypt M6.
    std::vector<uint8_t> pairSetupSessionKey_;

    // The pairing/crypto state (SrpClient, ChaCha ciphers, X25519/Ed25519
    // keys, the derived control + shared keys). Heap-held so the header
    // never pulls in airplay_crypto.h.
    std::unique_ptr<RaopAp2State> ap2_;

    // HTTP-over-RTSP-socket reply routing (pairing + AP2 plists). When a
    // POST is in flight we capture its body and dispatch to the pairing
    // handlers instead of the RTSP handlers.
    std::deque<bool> pendingIsHttp_;     // parallel to pendingMethods_

    // RTSP digest-auth retry state (pw=true): on a 401 we capture the
    // realm+nonce and re-send the failed request with an Authorization
    // header exactly once.
    std::string digestRealm_, digestNonce_;
    std::string pendingDigestMethod_, pendingDigestUri_;
    bool        digestRetried_ = false;

    static constexpr double kNoVolume = -1000.0;
};

} // namespace fxchain
