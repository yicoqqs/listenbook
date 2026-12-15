package com.voicetxt.reader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Real queue producer and worker thread. Only UI callbacks and preferences are substituted. */
public final class QueueHostTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
    private static PlaybackWindow take(PlaybackQueue q, int chapter, int at) throws Exception {
        AtomicReference<PlaybackWindow> current = new AtomicReference<>();
        q.take(chapter, at, current::set, () -> { throw new AssertionError("queue failed"); });
        q.main.dispatchOne();
        check(current.get() != null, "no window");
        return current.get();
    }
    public static void main(String[] args) throws Exception {
        MainActivity reader = new MainActivity();
        reader.chapter("开场。李明低声说：“你好！”\n");
        reader.chapter("后续情节。李明轻声问：“再见？”\n");
        reader.chapter("结束。\n");
        reader.preferences.put("roles", true);
        reader.preferences.put("character:李明", "li");
        reader.preferences.put("character:旁白", "narration");
        reader.preferences.put("character:对话", "other");
        reader.tools.timer.chapters(0, 2);
        try (PlaybackQueue queue = new PlaybackQueue(reader)) {
            check(queue.limit == 2, "chapter timer limit");
            check(queue.voice("李明").equals("li") && queue.voice("").equals("narration")
                    && queue.voice("另一个人").equals("other"), "character selection");
            int resume = reader.text.indexOf('李');
            PlaybackWindow a = take(queue, 0, resume);
            PlaybackWindow b = take(queue, 1, reader.chapters.get(1).start);
            check(a.starts.get(0) == resume, "resuming inside chapter");
            check(a.ends.get(a.ends.size() - 1) <= reader.chapters.get(0).end, "spilled into next chapter");
            check(b.starts.get(0) == reader.chapters.get(1).start && b.roles.contains("李明"),
                    "prefetched chapter has wrong offset/voice");
        }
        try (PlaybackQueue queue = new PlaybackQueue(reader)) {
            take(queue, 0, 0);
            int target = reader.text.lastIndexOf("李明");
            PlaybackWindow seeked = take(queue, 1, target);
            check(seeked.starts.get(0) == target, "prefetch ignored seek: expected " + target
                    + " but got " + seeked.starts.get(0));
        }
        try (PlaybackQueue queue = new PlaybackQueue(reader)) {
            take(queue, 0, 0);
            take(queue, 1, reader.chapters.get(1).start);
            int target = reader.text.lastIndexOf("李明");
            PlaybackWindow resumed = take(queue, 1, target);
            check(resumed.starts.get(0) == target, "prefetch replayed last chapter on resume");
        }
        reader.tools.timer.clear();
        reader.loopPlayback = true;
        reader.chapter = 1;
        try (PlaybackQueue queue = new PlaybackQueue(reader)) {
            check(queue.limit == 2, "loop should stop after current chapter");
        }
        reader.loopPlayback = false;
        reader.preferences.put("roles", false);
        PlaybackQueue queue = new PlaybackQueue(reader);
        AtomicBoolean delivered = new AtomicBoolean();
        try {
            check(queue.limit == 3 && queue.voice("李明").isEmpty(), "old settings leaked");
            queue.take(0, 0, w -> delivered.set(true), () -> delivered.set(true));
        } finally {
            queue.close();
        }
        check(queue.producer.awaitTermination(4, TimeUnit.SECONDS), "producer did not shut down");
        queue.main.dispatchRemaining();
        check(!delivered.get(), "closed queue leaked stale callback");
        System.out.println("PASS: real queue worker, chapter prefetch, resume, timer limit, role mapping, cancellation (host UI stubs)");
    }
}
