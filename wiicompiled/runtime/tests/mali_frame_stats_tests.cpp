#include "hle/mali_frame_stats.h"
#include <cassert>

int main() {
    MaliFrameStats stats;
    assert(stats.percentile(95) == 0);
    for (int i = 20; i > 0; --i) stats.record(i, 0.5);
    assert(stats.percentile(50) == 10 && stats.percentile(95) == 19);
    assert(stats.presentMs == 10);
    stats.sampleCpu(1000000);
    stats.sampleCpu(4000000);
    stats.samplePipelines(0, 10);
    stats.samplePipelines(3, 12);
    assert(stats.cpuMs == 3 && stats.created == 2 && stats.peak == 3 && stats.queued == 1);
    stats.resetWindow();
    assert(stats.intervals.empty() && stats.presentMs == 0 && stats.peak == 0);
    stats.sampleCpu(5000000);
    stats.samplePipelines(0, 13);
    stats.samplePipelines(0, 0);
    assert(stats.cpuMs == 1 && stats.created == 1 && stats.queued == 0);
}
