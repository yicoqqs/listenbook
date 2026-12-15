package com.voicetxt.reader;

/** Feed simulated receiver timestamps into the real playback clock and restart detector. */
public final class DlnaStateTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
    public static void main(String[] args) {
        DlnaPlaybackClock clock = new DlnaPlaybackClock();
        check(clock.update(0, false, -1, 0) == 0, "position advanced before playing");
        check(clock.update(500, true, 0, 5_000) == 0, "no grace period");
        long last = 0;
        for (int t = 500; t <= 5_500; t += 100) {
            long pos = clock.update(t, true, 0, 5_000);
            check(last <= pos && pos <= 5_000, "clock exceeded buffer");
            last = pos;
        }
        check(last == 4_500, "fallback clock drift");
        check(clock.update(9_000, false, 1_000, 10_000) == last, "pause advanced progress");
        check(clock.update(39_000, false, 0, 10_000) == last, "paused clock drift");
        check(clock.update(39_500, true, 0, 10_000) == last, "resume skipped paused interval");
        check(clock.update(40_000, true, 0, 10_000) == 5_000, "resume stalled");

        clock = new DlnaPlaybackClock();
        clock.update(100, true, 1_000, 12_000);
        check(clock.update(1_100, true, 2_000, 12_000) == 2_000, "receiver clock ignored");
        check(clock.update(2_500, true, 2_000, 12_000) == 2_999, "coarse timestamp interpolation");
        check(clock.update(3_500, true, 0, 12_000) == 2_999, "rewound on stale receiver");
        check(clock.update(5_500, true, 0, 12_000) > 2_999, "clock did not recover after outage");
        check(clock.update(20_000, true, 100_000, 12_000) <= 12_000, "invalid timestamp accepted");

        DlnaFileResume resume = new DlnaFileResume();
        check(resume.observe(1, 0, 30_000, 1) == -1, "false initial reset");
        check(resume.observe(5_000, 5_000, 30_000, 1) == -1, "false reset");
        check(resume.observe(5_200, 0, 30_000, 2) == -1, "single stale sample caused seek");
        check(resume.observe(5_400, 200, 30_000, 2) == 5_000, "restart not restored");
        check(resume.observe(5_600, 400, 30_000, 3) == -1
                && resume.observe(5_800, 600, 30_000, 3) == -1, "duplicate resume request");
        System.out.println("PASS: cast progress, pause/resume, stale positions, buffer bounds, restart recovery");
    }
}
