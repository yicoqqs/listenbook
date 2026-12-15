package com.voicetxt.reader;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

// Minimal platform boundary. Exercise the actual session queue and callbacks.
final class DlnaCast {
    boolean video = true;
    void playSequence(DlnaSpeech speech) {}
}

final class DlnaReadingVideo {
    static final class Page { final int at; Page(int at) {this.at = at;} }
    static final class Segment {
        final short[] pcm;
        final int sampleRate, index;
        final Page page;
        Segment(int index, short[] pcm, int sampleRate, Page page) {
            this.index = index;
            this.pcm = pcm;
            this.sampleRate = sampleRate;
            this.page = page;
        }
    }
}

public final class DlnaPrebufferTest {
    static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
    static DlnaSpeech session() {
        return new DlnaSpeech(new DlnaCast(), () -> true, e -> {throw new AssertionError(e);});
    }
    static void targets() {
        check(DlnaPrebuffer.synthesisThreads(1) == 2 && DlnaPrebuffer.synthesisThreads(4) == 2
                && DlnaPrebuffer.synthesisThreads(6) == 3 && DlnaPrebuffer.synthesisThreads(12) == 4,
                "bound cast inference workers");
        DlnaPrebuffer reserve = new DlnaPrebuffer(false);
        check(!reserve.ready(99_000, true), "empty stream");
        reserve.add(6000, 220000, false);
        check(!reserve.ready(8000, false) && reserve.ready(8000, true), "start now");
        reserve.add(9000, 350000, false);
        check(reserve.targetMs(20000) == 30000 && !reserve.ready(20000, false), "slow");
        check(reserve.ready(35000, false), "auto time budget");
        check(reserve.ready(12000, false), "fast audio");
        DlnaPrebuffer smooth = new DlnaPrebuffer(true);
        smooth.add(8000, 400000, false);
        smooth.add(7000, 400000, false);
        check(smooth.targetMs(20000) == 75000 && !smooth.ready(20000, false), "0.75x deficit");
        check(smooth.targetMs(90000) == 90000 && smooth.ready(120000, false), "upper limits");
        smooth.add(2000, 8 * 1024 * 1024, false);
        check(smooth.ready(30000, false), "memory bound");
        DlnaPrebuffer cached = new DlnaPrebuffer(false);
        cached.add(19846, 12345, true);
        check(!cached.ready(64, false), "cached prefix must not mask a cold second sentence");
        cached.add(12000, 12345, true);
        check(cached.ready(124, false) && cached.cachedMs() == 31846, "cached startup");
        DlnaPrebuffer mixed = new DlnaPrebuffer(true);
        mixed.add(19000, 12345, true);
        mixed.add(15000, 12345, false);
        check(mixed.targetMs(20000) == 75000, "exclude cache from generation speed");
    }
    static void queue() throws Exception {
        DlnaSpeech session = session();
        List<Integer> started = new ArrayList<>();
        CastPcm clip = new CastPcm(new short[8000], 8000);
        int hits = session.cachedPrefix(5, i -> {
            check(i <= 2, "cache lookup must stop at first miss");
            return i == 2 ? null : clip;
        }, i -> new DlnaReadingVideo.Page(10 + i), started::add);
        check(hits == 2 && started.isEmpty(), "do not advance while preparing");
        session.add(new DlnaReadingVideo.Segment(0, clip.samples, clip.rate, new DlnaReadingVideo.Page(12)),
                    () -> started.add(2), session::current, false);
        check(session.cachedPrefix(1, i -> clip, i -> new DlnaReadingVideo.Page(13),
                    i -> started.add(3)) == 1, "fully cached next voice");
        session.completed = () -> {};
        DlnaPrebuffer reserve = new DlnaPrebuffer(true);
        while (!session.producedAll()) check(session.stage(reserve), "missing pre-roll");
        check(!session.ended() && reserve.mediaMs() == 4000 && reserve.cachedMs() == 3000,
                "staged audio must still play");
        for (int i = 0; i < 4; i++) {
            DlnaSpeech.Entry item = session.poll(0);
            check(item.segment.page.at == 10 + i && item.cached == (i != 2), "cue or cache order");
            item.started.run();
        }
        check(session.ended() && started.equals(List.of(0, 1, 2, 3)), "cues exactly once");
        DlnaSpeech stopped = session();
        stopped.cachedPrefix(8, i -> clip, DlnaReadingVideo.Page::new, started::add);
        AtomicBoolean cancelled = new AtomicBoolean();
        Thread blocked = new Thread(() -> {
            try {
                stopped.cachedPrefix(2, i -> clip, DlnaReadingVideo.Page::new, started::add);
            } catch (CancellationException expected) {
                cancelled.set(true);
            } catch (InterruptedException error) {
                throw new AssertionError(error);
            }
        });
        blocked.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (blocked.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline)
            Thread.sleep(1);
        stopped.cancel();
        blocked.join(2000);
        check(!blocked.isAlive() && cancelled.get() && !stopped.current() && stopped.poll(0) == null,
                "cancel blocked cache reader without stale entries");
    }
    static void boundaries() {
        String text = "这是一段比较长的开头，第一部分有很多内容，第二部分也有很多内容，我们会接着往下读。\n"
                + "李明说：“我准备好了！”\n王海说道：“好，出发。”\n";
        SpeechRules rules = new SpeechRules("", "", false);
        PlaybackWindow full = PlaybackWindow.make(text, 0, text.length(), false, false, true, rules);
        PlaybackWindow cast = PlaybackWindow.cast(text, 0, 0, text.length(), false, true, rules);
        check(full.lines.equals(cast.lines) && full.roles.equals(cast.roles) && full.starts.equals(cast.starts),
                "casting and whole chapter caching must agree");
        int at = 7;
        PlaybackWindow seek = PlaybackWindow.cast(text, 0, at, text.length(), false, true, rules);
        check(seek.starts.get(0) == at && seek.ends.equals(full.ends) && seek.roles.equals(full.roles),
                "partial first sentence");
        int next = full.starts.get(1);
        PlaybackWindow rest = PlaybackWindow.cast(text, 0, next, text.length(), false, true, rules);
        check(rest.lines.equals(full.lines.subList(1, full.lines.size())), "reuse later cached clips");
        check(PlaybackWindow.cast(text, 0, text.length(), text.length(), false, true, rules).lines.isEmpty(),
                "do not repeat finished chapter");
    }
    public static void main(String[] args) throws Exception {
        targets();
        queue();
        boundaries();
        System.out.println("PASS: HLS reserve, cached prefix, cancellation, timed cues and chapter alignment");
    }
}
