#pragma once
#include "fmq_zero_transfer.h"
#include "zero_pcm_pipe.h"
#if defined(__linux__)
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <sched.h>
#include <sys/prctl.h>
#include <time.h>
#endif

struct hp_live_result {
    int error=0;int64_t captured=0,sent=0,idle=0,cycles=0,elapsed=0,maximum=0;
    int64_t status_queries=0,total_input_us=0;
    int64_t max_pending=0,min_pending=INT64_MAX,sum_pending=0,observations=0;
};

#if defined(__linux__)
// ルート権限のネイティブHALキャプチャ中のみ、自スレッドと検証済みピアの純粋C++送信スレッド("HomePod-TxRT")へ
// SCHED_FIFO と PR_SET_TIMERSLACK=1 を適用し、JNIへ戻る前に必ず元のスケジューリングへ復元する。
class hp_realtime_scope {
public:
    hp_realtime_scope(pid_t peer_pid,uid_t peer_uid)
        : peer_pid_(peer_pid),peer_uid_(peer_uid) {
        if(getuid()!=0) return;
        orig_slack_=prctl(PR_GET_TIMERSLACK,0,0,0,0);
        if(prctl(PR_SET_TIMERSLACK,1,0,0,0)==0) slack_changed_=true;
        orig_policy_=sched_getscheduler(0);
        if(orig_policy_>=0 && sched_getparam(0,&orig_param_)==0) {
            sched_param rt{};
            rt.sched_priority=3;
            if(sched_setscheduler(0,SCHED_FIFO,&rt)==0) self_boosted_=true;
        }
        try_boost_peer();
    }

    void maybe_boost_peer() {
        if(!peer_boosted_ && getuid()==0) try_boost_peer();
    }

    ~hp_realtime_scope() {
        if(peer_boosted_ && peer_tid_>0 && peer_matches(peer_tid_)) {
            sched_param normal{};
            normal.sched_priority=0;
            sched_setscheduler(peer_tid_,SCHED_OTHER,&normal);
        }
        if(self_boosted_ && orig_policy_>=0) {
            sched_setscheduler(0,orig_policy_,&orig_param_);
        }
        if(slack_changed_ && orig_slack_>0) {
            prctl(PR_SET_TIMERSLACK,orig_slack_,0,0,0);
        }
    }

private:
    bool peer_uid_matches() const {
        if(peer_pid_<=1 || peer_uid_<10000) return false;
        char path[64],buf[4096],needle[64];
        std::snprintf(path,sizeof(path),"/proc/%d/status",int(peer_pid_));
        FILE* f=std::fopen(path,"re");
        if(!f) return false;
        const size_t n=std::fread(buf,1,sizeof(buf)-1,f);
        std::fclose(f);
        buf[n]=0;
        std::snprintf(needle,sizeof(needle),"\nUid:\t%u\t%u\t%u\t%u\n",
                      unsigned(peer_uid_),unsigned(peer_uid_),unsigned(peer_uid_),unsigned(peer_uid_));
        return std::strstr(buf,needle)!=nullptr;
    }

    bool peer_matches(pid_t tid) const {
        if(tid<=1 || peer_pid_<=1) return false;
        char path[96],comm[32]={};
        std::snprintf(path,sizeof(path),"/proc/%d/task/%d/comm",int(peer_pid_),int(tid));
        FILE* f=std::fopen(path,"re");
        if(!f) return false;
        const size_t n=std::fread(comm,1,sizeof(comm)-1,f);
        std::fclose(f);
        comm[n]=0;
        return std::strcmp(comm,"HomePod-TxRT\n")==0 || std::strcmp(comm,"HomePod-TxRT")==0;
    }

    void try_boost_peer() {
        if(!peer_uid_matches()) return;
        char dir_path[64];
        std::snprintf(dir_path,sizeof(dir_path),"/proc/%d/task",int(peer_pid_));
        DIR* dir=opendir(dir_path);
        if(!dir) return;
        dirent* e=nullptr;
        while((e=readdir(dir))!=nullptr) {
            char* end=nullptr;
            const long tid=std::strtol(e->d_name,&end,10);
            if(!end || *end || tid<=1) continue;
            if(!peer_matches(pid_t(tid))) continue;
            sched_param rt{};
            rt.sched_priority=2;
            if(sched_setscheduler(pid_t(tid),SCHED_FIFO,&rt)==0) {
                peer_tid_=pid_t(tid);
                peer_boosted_=true;
            }
            break;
        }
        closedir(dir);
    }

    pid_t peer_pid_=-1;
    uid_t peer_uid_=0;
    pid_t peer_tid_=-1;
    bool peer_boosted_=false;
    bool self_boosted_=false;
    bool slack_changed_=false;
    long orig_slack_=0;
    int orig_policy_=-1;
    sched_param orig_param_{};
};

inline void hp_sleep_abs_mono(int64_t target_ns) {
    timespec ts{};
    ts.tv_sec=time_t(target_ns/1000000000LL);
    ts.tv_nsec=long(target_ns%1000000000LL);
    while(clock_nanosleep(CLOCK_MONOTONIC,TIMER_ABSTIME,&ts,nullptr)==EINTR) {}
}

inline void hp_sleep_rel_us(int64_t micros) {
    timespec req{};
    req.tv_sec=time_t(micros/1000000LL);
    req.tv_nsec=long((micros%1000000LL)*1000LL);
    while(clock_nanosleep(CLOCK_MONOTONIC,0,&req,&req)==EINTR) {}
}
#endif

// One output clock, including silence while no playback exists. Idle never consumes/pads HAL input.
inline hp_live_result hp_live_capture(std::array<hp_mapped_queue,3>& q,bool zero_only,
                                     int output=STDOUT_FILENO,int owner_control=-1,
                                     pid_t peer_pid=-1,uid_t peer_uid=0) {
#if defined(__linux__)
    hp_realtime_scope rt_scope(peer_pid,peer_uid);
#else
    (void)peer_pid;(void)peer_uid;
#endif
    hp_live_result r{};hp_status_reply reply{};int64_t duration=0;
    if(!hp_stream_once(q[0],q[1],2,0,2,&reply,&duration)) {r.error=1;return r;}
    constexpr int frames=22;
    std::array<uint8_t,frames*4> pcm{};
    auto begin=std::chrono::steady_clock::now();
#if defined(__linux__)
    timespec begin_ts{};
    const bool use_abs_mono=(clock_gettime(CLOCK_MONOTONIC,&begin_ts)==0);
    const int64_t begin_mono_ns=int64_t(begin_ts.tv_sec)*1000000000LL+begin_ts.tv_nsec;
#endif
    // Bounded owned producer periods use two-quantum tolerance. Legacy 928 keeps its clock.
    const int producer_frames=(int)(q[2].view.capacity/4);
    const bool short_period=producer_frames>=48 && producer_frames<928;
    const auto producer_quantum=std::chrono::microseconds((producer_frames*1000000LL+44099)/44100);
    // A smaller mixer quantum must not shrink the legacy short-path scheduling tolerance.
    // This is a wait for recent production only, never an extra PCM reserve.
    const auto recent_production=std::max(producer_quantum*3,std::chrono::microseconds(6750));
    const auto production_grace=std::max(producer_quantum*2,std::chrono::microseconds(4500));
    int64_t last_produced=reply.observable.frames;
    auto last_production=begin;
    auto note_production=[&] {
        if(reply.observable.frames>last_produced) {
            last_produced=reply.observable.frames;last_production=std::chrono::steady_clock::now();
        }
    };
    while(true) {
        // 毎0.5msサイクルでpoll()を叩かず16サイクル(約8ms)ごとに間引いてシステムコール負荷を約94%削減する。
        if((r.cycles & 15)==0 && !hp_capture_owner_alive(owner_control)) {r.error=11;break;}
#if defined(__linux__)
        if(r.cycles==32) rt_scope.maybe_boost_peer();
        const int64_t offset_ns=(r.sent/44100)*1000000000LL+((r.sent%44100)*1000000000LL)/44100;
        if(use_abs_mono) {
            hp_sleep_abs_mono(begin_mono_ns+offset_ns);
        } else {
            std::this_thread::sleep_until(begin+std::chrono::nanoseconds(offset_ns));
        }
#else
        auto offset=std::chrono::seconds(r.sent/44100)
            +std::chrono::nanoseconds((r.sent%44100)*1000000000/44100);
        std::this_thread::sleep_until(begin+offset);
#endif
        if(reply.observable.frames-r.captured<frames) {
            ++r.status_queries;
            if(!hp_input_position(q[0],q[1],&reply)) {r.error=7;break;}
            note_production();
        }
        if(short_period && last_produced>0 && reply.observable.frames-r.captured<frames
            && std::chrono::steady_clock::now()-last_production<recent_production) {
            auto grace=std::chrono::steady_clock::now()+production_grace;
            uint32_t grace_polls=0;
            while(reply.observable.frames-r.captured<frames && std::chrono::steady_clock::now()<grace) {
                if((grace_polls++ & 7)==0 && !hp_capture_owner_alive(owner_control)){r.error=11;break;}
#if defined(__linux__)
                // PR_SET_TIMERSLACK=1 下で30us間隔に詰めてAudioFlingerの1ms生成直後を即座に回収する。
                hp_sleep_rel_us(30);
#else
                std::this_thread::sleep_for(std::chrono::microseconds(100));
#endif
                ++r.status_queries;
                if(!hp_input_position(q[0],q[1],&reply)){r.error=7;break;}
                note_production();
            }
            if(r.error)break;
        }
        int64_t pending=-1;
        if(reply.observable.frames-r.captured>=frames) {
            if(!hp_empty(q[2]) || !hp_stream_once(q[0],q[1],3,frames*4,3,&reply,&duration)) {r.error=2;break;}
            note_production();
            r.maximum=std::max(r.maximum,duration);r.total_input_us+=duration;
            if(!q[2].view.transfer(pcm.data(),pcm.size(),false)) {r.error=3;break;}
            r.captured+=frames;pending=reply.observable.frames-r.captured;
            if(pending<0 || pending>4096) {r.error=5;break;}
            if(r.cycles>100) {++r.observations;r.sum_pending+=pending;
                r.max_pending=std::max(r.max_pending,pending);r.min_pending=std::min(r.min_pending,pending);}
        } else {
            pcm.fill(0);r.idle+=frames;
        }
        timespec now{};
        if(clock_gettime(CLOCK_MONOTONIC,&now)!=0 || !hp_write_pcm_packet(output,
            int64_t(now.tv_sec)*1000000000+now.tv_nsec,pending,pcm.data(),true,zero_only,frames,owner_control>=0)) {r.error=10;break;}
        r.sent+=frames;++r.cycles;
    }
    r.elapsed=std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-begin).count();
    return r;
}
