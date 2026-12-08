package com.voicetxt.reader;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Collects speech from any sequence of voices for a single playback request. */
final class DlnaSpeech {
    static final class Entry {
        final DlnaReadingVideo.Segment segment;
        final Runnable started;

        Entry(DlnaReadingVideo.Segment segment, Runnable started) {
            this.segment = segment;
            this.started = started;
        }

        long durationMs() { return Math.max(1, segment.pcm.length * 1000L / segment.sampleRate); }
    }

    final DlnaCast cast;
    final boolean video;
    private final BooleanSupplier active;
    private final Consumer<Throwable> failed;
    private final ArrayBlockingQueue<Entry> queue = new ArrayBlockingQueue<>(8);
    volatile Runnable completed;
    private volatile boolean cancelled;

    DlnaSpeech(DlnaCast cast, BooleanSupplier active, Consumer<Throwable> failed) {
        this.cast = cast;
        this.video = cast.video;
        this.active = active;
        this.failed = failed;
    }

    boolean current() { return !cancelled && active.getAsBoolean(); }

    void add(DlnaReadingVideo.Segment segment, Runnable started, BooleanSupplier producing)
            throws InterruptedException {
        Entry entry = new Entry(segment, started);
        while (current() && producing.getAsBoolean()) {
            if (queue.offer(entry, 200, TimeUnit.MILLISECONDS)) return;
        }
        throw new CancellationException();
    }

    Entry poll(long millis) throws InterruptedException { return queue.poll(millis, TimeUnit.MILLISECONDS); }
    boolean ended() { return completed != null && queue.isEmpty(); }

    void cancel() {
        cancelled = true;
        queue.clear();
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
