#pragma once

#include "abi_bridge.h"
#include "runtime_log.h"
#include <android/thermal.h>
#include <atomic>
#include <cstdio>
#include <dlfcn.h>
#include <sched.h>
#include <signal.h>
#include <sys/ucontext.h>
#include <time.h>
#include <unistd.h>
#include <algorithm>
#include <unordered_map>
#include <vector>

namespace MaliCpu {
// The timer only interrupts the presenting thread. Never allocate, unwind,
// resolve symbols or log in the signal handler.
inline std::atomic<uintptr_t> pcs[512]{};
inline std::atomic<unsigned> count{};
static_assert(std::atomic<uintptr_t>::is_always_lock_free && std::atomic<unsigned>::is_always_lock_free);
inline timer_t timer{};
inline pid_t owner = 0;

inline void Capture(int, siginfo_t* info, void* context) {
    if (info->si_code != SI_TIMER || info->si_value.sival_ptr != &timer) return;
    const unsigned i = count.load(std::memory_order_relaxed);
    if (i >= 512) return;
    pcs[i].store(static_cast<ucontext_t*>(context)->uc_mcontext.pc, std::memory_order_relaxed);
    count.store(i + 1, std::memory_order_release);
}

inline bool Start() {
    struct sigaction previous{}, action{};
    sigset_t mask{};
    if (sigprocmask(SIG_BLOCK, nullptr, &mask) || sigismember(&mask, SIGPROF) ||
        sigaction(SIGPROF, nullptr, &previous) || previous.sa_handler != SIG_DFL) {
        RT_LOGF(RT_TAG_VI, "[mali-cpu] SIGPROF unavailable, skipping samples\n");
        return false;
    }
    owner = gettid();
    sigevent event{};
    event.sigev_notify = SIGEV_THREAD_ID;
    event.sigev_notify_thread_id = owner;
    event.sigev_signo = SIGPROF;
    event.sigev_value.sival_ptr = &timer;
    if (timer_create(CLOCK_THREAD_CPUTIME_ID, &event, &timer)) {
        RT_LOGF(RT_TAG_VI, "[mali-cpu] CPU timer unavailable errno=%d\n", errno);
        return false;
    }
    action.sa_flags = SA_SIGINFO | SA_RESTART | SA_ONSTACK;
    action.sa_sigaction = Capture;
    sigemptyset(&action.sa_mask);
    const itimerspec period{{0, 5000000}, {0, 5000000}};
    if (!sigaction(SIGPROF, &action, nullptr)) {
        if (!timer_settime(timer, 0, &period, nullptr)) return true;
        sigaction(SIGPROF, &previous, nullptr);
    }
    timer_delete(timer);
    RT_LOGF(RT_TAG_VI, "[mali-cpu] CPU sampling disabled\n");
    return false;
}

inline int Frequency(int core) {
    if (core < 0) return -1;
    char path[128];
    std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", core);
    FILE* f = std::fopen(path, "r");
    if (!f) return -1;
    int khz = -1;
    if (std::fscanf(f, "%d", &khz) != 1) khz = -1;
    std::fclose(f);
    return khz;
}

inline void Report(bool sampling) {
    static auto* thermal = AThermal_acquireManager();
    const int core = sched_getcpu();
    const int khz = Frequency(core);
    const int status = thermal ? static_cast<int>(AThermal_getCurrentThermalStatus(thermal)) : -1;
    const bool active = sampling && gettid() == owner;
    const unsigned n = active ? count.load(std::memory_order_acquire) : 0;
    std::unordered_map<uint32_t, unsigned> hits;
    unsigned matched = 0;
    for (unsigned i = 0; i < n; ++i) {
        const auto pc = pcs[i].load(std::memory_order_relaxed);
        // Registry has entry points, not function sizes. Reject large gaps
        // and label nearest-entry matches as estimates.
        auto entry = TranslatedFunctionRegistry::FindByHostAddress(pc);
        if (!entry || pc - reinterpret_cast<uintptr_t>(entry->entryPoint) >= 8192) continue;
        ++hits[entry->address];
        ++matched;
    }
    if (active) count.store(0, std::memory_order_release);
    std::vector<std::pair<uint32_t, unsigned>> top(hits.begin(), hits.end());
    const size_t limit = std::min<size_t>(8, top.size());
    std::partial_sort(top.begin(), top.begin() + limit, top.end(),
                      [](auto a, auto b) { return a.second > b.second; });
    std::string line;
    for (size_t i = 0; i < limit; ++i) {
        char item[40];
        std::snprintf(item, sizeof(item), " %08x=%u", top[i].first, top[i].second);
        line += item;
    }
    RT_LOGF(RT_TAG_VI, "[mali-cpu] core=%d khz=%d thermal=%d active=%d samples=%u matched=%u nearest_guest%s\n",
            core, khz, status, active, n, matched, line.c_str());
}
} // namespace MaliCpu
