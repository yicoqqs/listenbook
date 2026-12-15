package com.voicetxt.reader;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Collects speech from any sequence of voices for a single playback request. */
final class DlnaSpeech {
    static final class Entry {
        final DlnaReadingVideo.Segment segment;
        final Runnable started;
        final boolean cached;

        Entry(DlnaReadingVideo.Segment segment, Runnable started, boolean cached) {
            this.segment = segment;
            this.started = started;
            this.cached = cached;
        }

        long durationMs() { return Math.max(1, segment.pcm.length * 1000L / segment.sampleRate); }
    }

    final DlnaCast cast;
    final boolean video;
    int modelThreads;
    private int coldClips;
    private long coldSynthesisMs, coldAudioMs;
    private final BooleanSupplier active;
    private final Consumer<Throwable> failed;
    private final ArrayBlockingQueue<Entry> queue = new ArrayBlockingQueue<>(8);
    private final ConcurrentLinkedQueue<Entry> staged = new ConcurrentLinkedQueue<>();
    volatile boolean preparingVideo, startNow;
    volatile Runnable completed;
    private volatile boolean cancelled;

    DlnaSpeech(DlnaCast cast, BooleanSupplier active, Consumer<Throwable> failed) {
        this.cast = cast;
        this.video = cast.video;
        this.modelThreads = video ? DlnaPrebuffer.synthesisThreads(Runtime.getRuntime().availableProcessors()) : 2;
        this.active = active;
        this.failed = failed;
    }

    boolean current() { return !cancelled && active.getAsBoolean(); }

    synchronized String measureSynthesis(long millis, long audioMs) {
        coldClips++;
        coldSynthesisMs += millis;
        coldAudioMs += audioMs;
        if (coldClips != 5 && coldClips % 20 != 0) return null;
        return "HLS uncached speech, clips=" + coldClips + ", synthesisMs=" + coldSynthesisMs
                + ", audioMs=" + coldAudioMs;
    }

    void add(DlnaReadingVideo.Segment segment, Runnable started, BooleanSupplier producing, boolean cached)
            throws InterruptedException {
        Entry entry = new Entry(segment, started, cached);
        while (current() && producing.getAsBoolean()) {
            if (queue.offer(entry, 200, TimeUnit.MILLISECONDS)) {
                // cancel() clears the queue and may wake a blocked offer.
                if (current()) return;
                queue.remove(entry);
                break;
            }
        }
        throw new CancellationException();
    }

    // Stop at the first miss. The normal synthesizer owns that sentence and
    // the rest of the role, including any subsequent cached sentences.
    int cachedPrefix(int size, IntFunction<CastPcm> read, IntFunction<DlnaReadingVideo.Page> pages,
                     IntConsumer started) throws InterruptedException {
        int i = 0;
        while (i < size && current()) {
            CastPcm clip = read.apply(i);
            if (clip == null) break;
            int index = i++;
            add(new DlnaReadingVideo.Segment(index, clip.samples, clip.rate, pages.apply(index)),
                    () -> started.accept(index), this::current, true);
        }
        return i;
    }

    // Only the playback worker stages audio. Afterwards poll() drains it in
    // order, including on an HLS-to-file fallback. Keep the producer bounded.
    boolean stage(DlnaPrebuffer reserve) throws InterruptedException {
        Entry entry = queue.poll(150, TimeUnit.MILLISECONDS);
        if (entry == null) return false;
        staged.add(entry);
        if (!current()) {
            staged.remove(entry);
            return false;
        }
        reserve.add(entry.durationMs(), 2L * entry.segment.pcm.length, entry.cached);
        return true;
    }

    boolean producedAll() { return completed != null && queue.isEmpty(); }
    Entry poll(long millis) throws InterruptedException {
        Entry next = staged.poll();
        return next != null ? next : queue.poll(millis, TimeUnit.MILLISECONDS);
    }
    boolean ended() { return producedAll() && staged.isEmpty(); }

    void cancel() {
        cancelled = true;
        queue.clear();
        staged.clear();
    }

    void play() {
        try {
            cast.playSequence(this);
            Runnable done = completed;
            if (current() && done != null) done.run();
        } catch (Exception error) {
            if (current()) {
                cancel();
                failed.accept(error);
            }
        }
    }
}
