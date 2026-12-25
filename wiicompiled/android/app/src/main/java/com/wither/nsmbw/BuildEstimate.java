package com.wither.nsmbw;

/** Initial Thor timings, then measured throughput for the current import or compile. */
final class BuildEstimate {
    private int step, jobs;
    private long started, first, windowStart, windowDone;
    private double msPerFile;
    private boolean building, relink;

    synchronized void reset(boolean building, int jobs, long now) {
        this.building = building;
        this.jobs = Math.max(1, jobs);
        relink = false;
        begin(0, now);
    }

    synchronized void startBuild(boolean relink) { this.relink = relink; }

    synchronized void begin(int step, long now) {
        this.step = step;
        started = now;
        first = -1;
        msPerFile = 0;
    }

    synchronized void progress(long done, long now) {
        if (first < 0) {
            first = windowDone = done;
            started = windowStart = now;
        } else if (step == 4 && done - windowDone >= 5 && now - windowStart >= 30000) {
            double recent = (double) (now - windowStart) / (done - windowDone);
            msPerFile = msPerFile == 0 ? recent : (msPerFile + recent) / 2;
            windowStart = now;
            windowDone = done;
        }
    }

    synchronized String remaining(long now, long done, long total) {
        if (jobs == 0) return "Estimating time…";
        long elapsed = Math.max(0, now - started);
        long compile = 32 * 60000L * 3 / jobs;
        long translate = 18 * 60000L * 3 / jobs;
        long finish = 60000L;
        long full = relink ? finish : translate + compile + finish;
        long left;
        if (step == 0 || step == 4) {
            long completed = done - first;
            long pending = Math.max(0, total - done);
            long measured = 0;
            if (total > 0 && first >= 0 && completed >= 5 && elapsed >= 5000) {
                measured = msPerFile > 0 ? Math.round(msPerFile * pending) : elapsed * pending / completed;
            } else if (step == 4) {
                measured = total > 0 ? compile * pending / total : compile;
            } else if (!building) {
                return "Estimating time…";
            }
            left = measured + (step == 4 ? finish : building ? full : 0);
        } else if (step <= 3) {
            left = Math.max(relink ? 0 : compile + finish, full - elapsed);
        } else {
            left = Math.max(0, finish - elapsed);
        }
        return left < 60000 ? "Under 1 min left (est.)" : "About " + Math.round(left / 60000.0) + " min left";
    }
}
