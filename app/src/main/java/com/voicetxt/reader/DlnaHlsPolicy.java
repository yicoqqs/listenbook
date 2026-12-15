package com.voicetxt.reader;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;

/** Playlist negotiation and deadlines for the DLNA speech stream. */
final class DlnaHlsPolicy {
    static final String STANDARD = "application/vnd.apple.mpegurl";
    static final String LEGACY = "application/x-mpegurl";
    private final boolean video;
    private boolean bufferingWithData;
    private long lastDrainedAt = -1;

    DlnaHlsPolicy(boolean video) {
        this.video = video;
    }

    static String playlistMime(Set<String> types, boolean magicBoxM13, boolean video) {
        if (magicBoxM13 || types.contains(STANDARD)) return STANDARD;
        if (types.contains(LEGACY)) return LEGACY;
        // HappyCast advertises video/m3u8 but accepts the standard HLS content type.
        if (video && types.contains("video/m3u8")) return STANDARD;
        return null;
    }

    // The first PLAYING sample after buffering may have no clock advance yet.
    void observe(String state, boolean receivedData, boolean advanced) {
        if (advanced || "STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state))
            bufferingWithData = false;
        else if (receivedData && "TRANSITIONING".equals(state)) bufferingWithData = true;
    }

    // A short initial playlist can make a TV back off for 15 s between reloads.
    long startupLimitMs() {
        return video && bufferingWithData ? 40_000 : 12_000;
    }

    long stallLimitMs() {
        return video && bufferingWithData ? 45_000 : 30_000;
    }

    // The producer owns both queues. Retain the current sentence and any
    // unplayed speech so a stalled M13 can continue as a file without a gap.
    static final class Resume {
        private final ArrayDeque<Long> ends = new ArrayDeque<>();

        void append(long batchStart, long[] starts, long batchEnd) {
            for (int i = 1; i < starts.length; i++) ends.addLast(batchStart + starts[i]);
            ends.addLast(batchEnd);
        }

        void discardPlayed(List<?> entries, long position) {
            int count = 0;
            while (!ends.isEmpty() && ends.getFirst() <= position) {
                ends.removeFirst();
                count++;
            }
            if (count != 0) entries.subList(0, count).clear();
        }
    }

    boolean stalled(long now, long lastAdvance, long deliveredMs, long durationMs, boolean finished) {
        if (!video) return now - lastAdvance >= stallLimitMs();
        // Once the TV has fetched every segment, it cannot fetch again until
        // the phone produces more. Count receiver inactivity from that point.
        // Bound the whole wait even if the producer never returns.
        if (now - lastAdvance >= 90_000) return true;
        if (!finished && deliveredMs == durationMs) lastDrainedAt = now;
        return now - Math.max(lastAdvance, lastDrainedAt) >= stallLimitMs();
    }
}
