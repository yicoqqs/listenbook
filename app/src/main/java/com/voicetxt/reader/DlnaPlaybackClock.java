package com.voicetxt.reader;

/** Maps the receiver's media time to the monotonically increasing cue position. */
final class DlnaPlaybackClock {
    private static final long POSITION_GRACE_MS = 500;
    private static final long POSITION_UNAVAILABLE_MS = 4000;

    private long lastUpdate = -1;
    private long estimateAfter;
    private boolean started;
    private boolean wasPlaying;
    private long reported;
    private boolean receiverClock;
    private long estimated;
    private long position;
    private long lastReceiverResponse = -1;

    long update(long now, boolean playing, long receiverPosition, long available) {
        if (playing && !started) {
            started = true;
            estimateAfter = now + POSITION_GRACE_MS;
        }
        long step = wasPlaying ? Math.max(0, now - Math.max(lastUpdate, estimateAfter)) : 0;
        wasPlaying = playing;
        lastUpdate = now;
        if (!playing) return position;

        if (receiverPosition > reported && receiverPosition <= available + 1000) {
            // Some receivers briefly report one second, then return zero for the rest of the stream.
            if (reported > 0) receiverClock = true;
            reported = receiverPosition;
            if (receiverClock) {
                lastReceiverResponse = now;
                estimated = receiverPosition;
                step = 0;
            }
        } else if (!receiverClock && receiverPosition == 0) {
            reported = 0;
        }
        if (!receiverClock || now - lastReceiverResponse >= POSITION_UNAVAILABLE_MS) {
            estimated = Math.min(available, estimated + step);
        } else {
            // Whole-second DLNA positions are coarse. Estimate only within the confirmed second.
            estimated = Math.min(reported + 999, estimated + step);
        }
        position = Math.max(position, Math.min(available, estimated));
        return position;
    }
}
