package com.voicetxt.reader;

/** Detects a decoder restart when the same file is fetched again from byte zero. */
final class DlnaFileResume {
    private long furthestMs;
    private long expectRestartUntil;
    private long retryAfter;
    private int starts;
    private int rewindSamples;

    long observe(long now, long positionMs, long durationMs, int requestsFromStart) {
        if (requestsFromStart != starts) {
            starts = requestsFromStart;
            if (furthestMs >= 2000 && now >= retryAfter) expectRestartUntil = now + 6000;
        }
        if (positionMs >= furthestMs) {
            furthestMs = positionMs;
        } else if (positionMs >= 0 && positionMs + 1500 <= furthestMs && furthestMs + 2500 < durationMs
                && expectRestartUntil > now && now >= retryAfter) {
            if (++rewindSamples < 2) return -1;
            rewindSamples = 0;
            expectRestartUntil = 0;
            retryAfter = now + 8000;
            return furthestMs;
        }
        rewindSamples = 0;
        return -1;
    }
}
