package com.wither.nsmbw.build;

/** Only restrict the configured worker count. Never interrupt a compiler writing an object. */
final class CompileLimit {
    private int maximum = 1, limit = 1, active, healthy;

    static boolean lowMemory(long totalBytes) {
        return totalBytes <= (8L << 30);
    }

    synchronized void reset(int workers) {
        maximum = limit = workers;
        healthy = 0;
    }

    synchronized int sample(long availableMiB, boolean pressure, boolean hot) {
        // Reserve space for a large clang job and Android. Require three healthy
        // readings before admitting another worker to avoid rapid oscillation.
        if (pressure || hot || availableMiB < 2048) {
            limit = 1;
            healthy = 0;
        } else if (availableMiB >= 3584 && limit < maximum) {
            if (++healthy >= 3) {
                limit++;
                healthy = 0;
                notifyAll();
            }
        } else {
            healthy = 0;
        }
        return limit;
    }

    synchronized void acquire() throws InterruptedException {
        while (active >= limit) wait();
        active++;
    }

    synchronized void release() {
        active--;
        notifyAll();
    }
}
