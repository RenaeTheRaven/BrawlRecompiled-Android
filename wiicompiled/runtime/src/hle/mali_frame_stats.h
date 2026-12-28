#pragma once

#include <algorithm>
#include <cstdint>
#include <vector>

// Only used by the Android performance diagnostic. Preserve cumulative
// counter baselines between the two-second VI reporting windows.
struct MaliFrameStats {
    std::vector<double> intervals;
    uint64_t prevCpu = 0;
    uint32_t prevCreated = 0, peak = 0, queued = 0, created = 0;
    bool havePipelines = false;
    double cpuMs = 0, presentMs = 0;

    void sampleCpu(uint64_t nanos) {
        if (prevCpu && nanos >= prevCpu) cpuMs += (nanos - prevCpu) / 1e6;
        prevCpu = nanos;
    }
    void samplePipelines(uint32_t pending, uint32_t count) {
        if (havePipelines) {
            peak = std::max(peak, pending);
            queued += pending != 0;
            if (count >= prevCreated) created += count - prevCreated;
        }
        prevCreated = count;
        havePipelines = true;
    }
    void record(double frame, double present) {
        intervals.push_back(frame);
        presentMs += present;
    }
    double percentile(unsigned percent) const {
        if (intervals.empty()) return 0;
        auto sorted = intervals;
        std::sort(sorted.begin(), sorted.end());
        return sorted[(std::clamp(percent, 1u, 100u) * sorted.size() - 1) / 100];
    }
    void resetWindow() {
        intervals.clear();
        peak = queued = created = 0;
        cpuMs = presentMs = 0;
    }
};
