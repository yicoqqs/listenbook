package com.voicetxt.reader;

import android.content.*;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** One producer per playback session. Keep at most one future chapter ahead. */
final class PlaybackQueue implements AutoCloseable {
  final ExecutorService producer = Executors.newSingleThreadExecutor();
  final Handler main = new Handler(Looper.getMainLooper());
  final String source;
  final List<MainActivity.Chapter> chapters;
  final SpeechRules rules;
  final boolean multiple, translated, shortStart, videoCast;
  final int limit;
  final SharedPreferences settings;
  final Map<String, String> voices = new HashMap<>();
  private Future<PlaybackWindow> next;
  private int prepared = -1;
  volatile boolean closed;

  PlaybackQueue(MainActivity a) {
    this(a, false);
  }

  PlaybackQueue(MainActivity a, boolean videoCast) {
    this.videoCast = videoCast;
    source = a.text;
    chapters = a.chapters;
    settings = a.readingPrefs;
    rules =
        new SpeechRules(
            settings.getString("filter", ""),
            settings.getString("dictionary", ""),
            settings.getBoolean("smart", false));
    multiple = settings.getBoolean("roles", false);
    for (Map.Entry<String, ?> e : settings.getAll().entrySet())
      if (e.getKey().startsWith("character:") && e.getValue() instanceof String)
        voices.put(e.getKey().substring(10), (String) e.getValue());
    translated = !a.readingLanguage.isEmpty();
    shortStart = !a.usesSystem();
    int end = a.loopPlayback ? a.chapter + 1 : chapters.size();
    limit = a.tools.timer.stopBefore < 0 ? end : Math.min(end, a.tools.timer.stopBefore);
  }

  String voice(String role) {
    if (!multiple) return "";
    String value = voices.get(role.isEmpty() ? "旁白" : role);
    if (value == null && !role.isEmpty()) value = voices.get("对话");
    return value == null ? "" : value;
  }

  private Future<PlaybackWindow> prepare(int index, int at, boolean first) {
    MainActivity.Chapter c = chapters.get(index);
    return producer.submit(
        () -> videoCast && first
            ? PlaybackWindow.cast(source, c.start, at, c.end, translated, multiple, rules)
            : PlaybackWindow.make(
                source,
                Math.max(at, c.start),
                c.end,
                translated,
                first && shortStart,
                multiple,
                rules));
  }

  void take(int index, int at, Consumer<PlaybackWindow> done, Runnable failed) {
    if (closed) return;
    boolean reusable = prepared == index && at <= chapters.get(index).start;
    Future<PlaybackWindow> current = reusable ? next : prepare(index, at, true);
    prepared = -1;
    next = null;
    producer.execute(
        () -> {
          try {
            PlaybackWindow window = current.get();
            main.post(
                () -> {
                  if (closed) return;
                  if (index + 1 < limit) {
                    prepared = index + 1;
                    next = prepare(prepared, 0, false);
                  }
                  done.accept(window);
                });
          } catch (Exception e) {
            if (!closed)
              main.post(
                  () -> {
                    if (!closed) failed.run();
                  });
          }
        });
  }

  @Override
  public void close() {
    closed = true;
    producer.shutdownNow();
    main.removeCallbacksAndMessages(null);
  }
}
