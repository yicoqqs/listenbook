package com.voicetxt.reader;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** The playlist consumes encoded fragments. This fixture keeps the Android codec out of the JVM. */
final class DlnaTransportStream {
    static final class Fragment {
        final long endMs;
        final byte[] bytes = new byte[188];

        Fragment(long endMs) { this.endMs = endMs; }
    }
}

public final class DlnaHlsTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static String playlist(DlnaHlsMedia media) {
        return new String(media.playlist(), StandardCharsets.US_ASCII);
    }

    private static Thread reload(DlnaHlsMedia media) throws Exception {
        Thread worker = new Thread(media::awaitUpdateIfDrained);
        worker.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (worker.getState() != Thread.State.TIMED_WAITING && worker.isAlive()
                && System.nanoTime() < deadline) Thread.sleep(1);
        check(worker.getState() == Thread.State.TIMED_WAITING, "reload did not wait");
        return worker;
    }

    private static void checkRangeCoverage() throws Exception {
        DlnaHlsMedia box = new DlnaHlsMedia(true);
        box.append(List.of(new DlnaTransportStream.Fragment(2000),
                new DlnaTransportStream.Fragment(4000), new DlnaTransportStream.Fragment(6000),
                new DlnaTransportStream.Fragment(8000), new DlnaTransportStream.Fragment(10000)));
        DlnaHlsMedia.Part first = box.part("part-0.ts"), second = box.part("part-1.ts");
        box.delivered(second, 94, 188);
        box.delivered(second, 0, 94);
        box.delivered(first, 140, 188);
        box.delivered(first, 42, 119);
        box.delivered(first, 70, 139);
        box.delivered(first, 0, 42);
        box.delivered(first, 140, 188);
        check(box.deliveredMs() == 0 && !playlist(box).contains("part-3.ts"),
                "overlapping ranges masked a one-byte gap");
        box.delivered(first, 139, 140);
        check(box.deliveredMs() == 4000 && playlist(box).contains("part-4.ts"),
                "out-of-order ranges did not release consecutive parts");
        box.delivered(first, 0, 188);
        check(box.deliveredMs() == 4000, "duplicate GET counted twice");
    }

    private static void checkDrainedEncoder() throws Exception {
        DlnaHlsMedia box = new DlnaHlsMedia(true);
        DlnaTransportStream.Fragment first = new DlnaTransportStream.Fragment(2000);
        box.append(List.of(first));
        check(box.part("part-0.ts").bytes == first.bytes, "single fragment was copied");
        box.delivered(box.part("part-0.ts"), 0, 188);
        Thread pending = reload(box);
        box.beginBatch();
        pending.join(650);
        check(pending.isAlive(), "M13 reload missed an in-flight encode");
        DlnaTransportStream.Fragment a = new DlnaTransportStream.Fragment(2800);
        DlnaTransportStream.Fragment b = new DlnaTransportStream.Fragment(4104);
        a.bytes[187] = 9;
        b.bytes[0] = 7;
        box.append(List.of(a, b));
        pending.join(300);
        byte[] joined = box.part("part-1.ts").bytes;
        check(!pending.isAlive() && joined.length == 376 && joined[187] == 9 && joined[188] == 7,
                "combined segment was incomplete");
        check(playlist(box).contains("#EXTINF:2.104,\npart-1.ts\n"), "playlist entry changed");
        String status = box.deliveryStatus();
        check(status.contains("reloadUpdates=1/1") && status.contains("encoding=false")
                        && status.contains("lastListedPart=1"), "reload diagnostics: " + status);
        box.delivered(box.part("part-1.ts"), 0, 376);
        box.beginBatch();
        pending = reload(box);
        box.finish();
        pending.join(300);
        check(!pending.isAlive() && box.deliveryStatus().contains("encoding=false"),
                "finish left a drained request waiting for encoding");
    }

    public static void main(String[] args) throws Exception {
        String standard = DlnaHlsPolicy.STANDARD, legacy = DlnaHlsPolicy.LEGACY;
        Set<String> n7 = Set.of("video/m3u8", "video/mpeg", "audio/x-mpeg-url");
        check(standard.equals(DlnaHlsPolicy.playlistMime(n7, false, true)), "N7 video alias");
        check(DlnaHlsPolicy.playlistMime(n7, false, false) == null, "changed N7 audio");
        check(DlnaHlsPolicy.playlistMime(Set.of("video/mpeg"), false, true) == null, "TS only");
        check(legacy.equals(DlnaHlsPolicy.playlistMime(Set.of("video/m3u8", legacy), false, true)),
                "alias took precedence over explicit legacy playlist");
        check(standard.equals(DlnaHlsPolicy.playlistMime(Set.of(standard, legacy), false, true)),
                "standard HLS precedence");
        for (boolean video : new boolean[]{true, false}) {
            check(standard.equals(DlnaHlsPolicy.playlistMime(Set.of(), true, video)), "M13");
        }
        DlnaHlsPolicy audio = new DlnaHlsPolicy(false);
        audio.observe("TRANSITIONING", true, false);
        check(audio.startupLimitMs() == 12000 && audio.stallLimitMs() == 30000, "audio limits");
        DlnaHlsPolicy policy = new DlnaHlsPolicy(true);
        policy.observe("TRANSITIONING", false, false);
        check(policy.startupLimitMs() == 12000, "TV never fetched a segment");
        policy.observe("TRANSITIONING", true, false);
        policy.observe("", true, false);
        check(policy.startupLimitMs() == 40000, "M13 buffered startup");
        policy.observe("STOPPED", true, false);
        check(policy.startupLimitMs() == 12000, "extended startup for a stopped TV");
        policy.observe("TRANSITIONING", true, false);
        policy.observe("PLAYING", true, true);
        check(policy.stallLimitMs() == 30000, "normal stall");
        DlnaPlaybackClock clock = new DlnaPlaybackClock();
        clock.update(0, true, -1, 11072);
        long last = clock.update(1000, true, -1, 11072);
        clock.update(1100, false, -1, 11072);
        policy.observe("TRANSITIONING", true, false);
        long resumed = clock.update(36100, true, -1, 17856);
        policy.observe("PLAYING", true, resumed > last);
        check(resumed == last && policy.stallLimitMs() == 45000, "timeout on first resumed frame");
        long next = clock.update(36300, true, -1, 17856);
        policy.observe("PLAYING", true, next > resumed);
        check(next > resumed && policy.stallLimitMs() == 30000, "recovery not confirmed");
        check(!policy.stalled(55000, 0, 17856, 17856, false), "counted speech generation as a stalled TV");
        check(!policy.stalled(56000, 0, 17856, 31856, false), "timed out on a newly published batch");
        check(policy.stalled(85000, 0, 17856, 31856, false), "TV ignored available data");
        check(policy.stalled(90000, 0, 17856, 17856, false), "producer wait became unbounded");
        check(audio.stalled(30000, 0, 17856, 17856, false), "audio timeout changed");
        policy = new DlnaHlsPolicy(true);
        policy.observe("TRANSITIONING", true, false);
        check(policy.stalled(45000, 0, 1000, 2000, false), "receiver stopped fetching");
        check(policy.stalled(45000, 0, 1000, 1000, true), "waiting for production after ENDLIST");

        List<DlnaTransportStream.Fragment> backlog = List.of(new DlnaTransportStream.Fragment(2000),
                new DlnaTransportStream.Fragment(4000), new DlnaTransportStream.Fragment(6000),
                new DlnaTransportStream.Fragment(8000));
        DlnaHlsMedia box = new DlnaHlsMedia(true);
        box.append(backlog);
        check(playlist(box).contains("part-2.ts") && !playlist(box).contains("part-3.ts"),
                "initial live edge skipped first segment");
        box.playlistSent();
        box.delivered(box.part("part-0.ts"), 0, 188);
        check(box.firstPartSent() == 0 && playlist(box).contains("part-3.ts"), "backlog not released");
        box = new DlnaHlsMedia(true);
        box.append(backlog);
        box.playlistSent();
        box.playlistSent();
        check(!playlist(box).contains("part-3.ts"), "a reload jumped over the next segment");
        box.delivered(box.part("part-0.ts"), 0, 188);
        box.append(List.of(new DlnaTransportStream.Fragment(10000),
                new DlnaTransportStream.Fragment(12000)));
        check(playlist(box).contains("part-3.ts") && !playlist(box).contains("part-4.ts"),
                "new batch pushed the receiver past an unplayed sentence");
        box.delivered(box.part("part-1.ts"), 0, 188);
        check(playlist(box).contains("part-4.ts"), "receiver could not access the next part");
        box = new DlnaHlsMedia(true);
        box.append(backlog);
        box.finish();
        check(playlist(box).contains("part-3.ts"), "finite playlist truncated");

        DlnaHlsPolicy.Resume resume = new DlnaHlsPolicy.Resume();
        List<String> retry = new java.util.ArrayList<>(List.of("first", "second", "third", "in flight"));
        resume.append(0, new long[]{0, 3000}, 8000);
        resume.append(8000, new long[]{0}, 12000);
        resume.discardPlayed(retry, 4000);
        check(retry.equals(List.of("second", "third", "in flight")), "current cue lost");
        resume.discardPlayed(retry, 8000);
        check(retry.equals(List.of("third", "in flight")), "batch boundary replay");
        resume.discardPlayed(retry, 12000);
        check(retry.equals(List.of("in flight")), "unpublished cue lost");

        DlnaHlsMedia media = new DlnaHlsMedia();
        media.append(List.of(new DlnaTransportStream.Fragment(2000),
                new DlnaTransportStream.Fragment(3072)));
        DlnaHlsMedia.Part first = media.part("part-0.ts"), second = media.part("part-1.ts");
        media.delivered(second, 0, second.bytes.length);
        check(media.deliveredMs() == 0, "missed first segment");
        media.delivered(first, 0, first.bytes.length);
        check(media.deliveredMs() == 3072, "initial video coverage");
        Thread pending = reload(media);
        Thread other = new Thread(media::awaitUpdateIfDrained);
        other.start();
        other.join(200);
        check(!other.isAlive(), "blocked the second HTTP worker");
        media.append(List.of(new DlnaTransportStream.Fragment(5072)));
        pending.join(250);
        check(!pending.isAlive() && playlist(media).contains("part-2.ts"), "reload missed update");
        DlnaHlsMedia.Part third = media.part("part-2.ts");
        media.delivered(third, 0, third.bytes.length);
        pending = reload(media);
        media.finish();
        pending.join(300);
        check(!pending.isAlive() && playlist(media).endsWith("#EXT-X-ENDLIST\n"), "end missing");
        checkRangeCoverage();
        checkDrainedEncoder();
        System.out.println("PASS: HLS video negotiation, audio compatibility, buffering, ranges, reload and end");
    }
}
