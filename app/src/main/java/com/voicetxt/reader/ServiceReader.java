package com.voicetxt.reader;

import android.content.*;
import android.os.*;
import java.util.*;

/**
 * Continues a local book when Android disposes of the hidden Activity. Owns no Views, Activity
 * callbacks or activity context. Each restart begins at the last source cue.
 */
final class ServiceReader implements PlaybackService.Host, AutoCloseable {
  final PlaybackService service;
  final SharedPreferences prefs, settings;
  final String book, file, source, target;
  final List<MainActivity.Chapter> chapters;
  final PlaybackQueue queue;
  final Handler handler = new Handler(Looper.getMainLooper());
  final SleepPlan timer;
  final boolean loop;
  final float rate;
  String language, preferred;
  int chapter, position;
  private int beforeFocus = -1;
  volatile int generation;
  boolean playing = true, closed, finished;
  long lastSaved, heard;
  SystemSpeaker system;
  PackageSpeaker model;
  OfflineTranslation translation;
  OriginalVoicePlanner planner;
  OfflineTranslation.Session translated;

  ServiceReader(PlaybackService service, MainActivity a) {
    this.service = service;
    book = a.book;
    file = a.bookFile;
    source = a.text;
    target = a.readingLanguage;
    prefs = a.prefs;
    settings = a.readingPrefs;
    chapter = a.chapter;
    position = a.position;
    chapters = a.chapters;
    language = a.voiceLanguage();
    preferred = a.systemVoiceKey;
    timer = a.tools.timer;
    loop = a.loopPlayback;
    rate = a.rate;
    queue = new PlaybackQueue(a);
  }

  static boolean handoff(MainActivity a) {
    PlaybackService s = PlaybackService.active;
    if (s == null
        || !s.foreground
        || PlaybackService.owner != a
        || !a.playing
        || a.isFinishing()
        || a.chapters.isEmpty()
        || (a.cast != null && a.cast.device != null)) return false;
    ServiceReader runner = new ServiceReader(s, a);
    PlaybackService.owner = null;
    PlaybackService.host = runner;
    s.queue = runner.queue;
    runner.handler.post(runner::init);
    return true;
  }

  static void attach(MainActivity a) {
    if (!(PlaybackService.host instanceof ServiceReader)) return;
    ServiceReader r = (ServiceReader) PlaybackService.host;
    if (a.bookFile.equals(r.file)) {
      a.returningPlayback = r.playing;
      a.autoPlay |= r.playing;
      a.tools.timer.deadline = r.timer.deadline;
      a.tools.timer.stopBefore = r.timer.stopBefore;
    }
    r.stop();
  }

  void init() {
    if (closed || system != null) return;
    translation = new OfflineTranslation(service);
    translation.available();
    planner = new OriginalVoicePlanner(translation.identifier);
    system = new SystemSpeaker(service);
    system.init(
        () -> {
          if (!closed && system.initialized && playing) focusReady();
        });
  }

  boolean current(int token) {
    return token == generation && playing && !closed;
  }

  public void focusReady() {
    if (!playing || closed) return;
    beforeFocus = -1;
    if (system == null) {
      init();
      return;
    }
    if (!system.initialized) return;
    next(++generation);
  }

  void next(int token) {
    if (!current(token)) return;
    if (timer.expired(SystemClock.elapsedRealtime(), chapter)) {
      expire();
      return;
    }
    if (translated != null) {
      translated.cancel();
      translated = null;
    }
    handler.removeCallbacks(clock);
    handler.post(clock);
    queue.take(
        chapter,
        position,
        window -> {
          if (!current(token)) return;
          if (target.isEmpty()) batch(token, window, window.lines, 0);
          else {
            translated = translation.session(window.lines, target, source, window.starts);
            translation.inspect(
                translated,
                new OfflineTranslation.Inspection() {
                  public void ready() {
                    handler.post(
                        () -> {
                          if (current(token)) batch(token, window, translated, 0);
                        });
                  }

                  public void failed(Throwable e) {
                    handler.post(() -> failure(token));
                  }
                });
          }
        },
        () -> failure(token));
  }

  void batch(int token, PlaybackWindow window, List<String> speech, int offset) {
    if (!current(token)) return;
    if (offset == speech.size()) {
      if (loop) {
        if (timer.stopBefore >= 0 && --timer.stopBefore <= chapter) {
          position = chapters.get(chapter).start;
          expire();
          return;
        }
        if (speech.isEmpty()) {
          failure(token);
          return;
        }
      } else if (chapter + 1 >= chapters.size()) {
        position = chapters.get(chapter).end - 1;
        finished = true;
        stop();
        return;
      } else chapter++;
      position = chapters.get(chapter).start;
      save(true);
      next(token);
      return;
    }
    if (!target.isEmpty()) {
      speak(token, window, speech, offset, speech.size());
      return;
    }
    String previous = language;
    translation.analysis.execute(
        () -> {
          try {
            OriginalVoicePlanner.Batch plan =
                planner.plan(window.lines, offset, previous, () -> current(token));
            handler.post(
                () -> {
                  if (current(token)) {
                    if (!language.equals(plan.language)) {
                      language = plan.language;
                      preferred = settings.getString(VoiceLanguages.preference(language), "");
                    }
                    speak(token, window, speech, offset, plan.end);
                  }
                });
          } catch (Exception e) {
            handler.post(() -> failure(token));
          }
        });
  }

  void speak(int token, PlaybackWindow w, List<String> speech, int from, int limit) {
    int end = w.roleEnd(from, limit);
    List<String> lines = speech.subList(from, end);
    String role = queue.voice(w.roles.get(from));
    VoicePackages vp = VoicePackages.get(service);
    VoicePackages.Selection selected = null;
    SystemSpeaker.Option systemVoice = null;
    for (String key :
        new String[] {
          role,
          preferred,
          settings.getString(VoiceLanguages.preference(language), ""),
          settings.getString("fallback", "")
        }) {
      if (key.isEmpty()) continue;
      selected = vp.resolve(key, language);
      if (selected != null) break;
      SystemSpeaker.Option o = system.find(key);
      if (o != null
          && SystemSpeaker.offlineUsable(o.voice)
          && (VoiceLanguages.matches(language, o.voice.getLocale())
              || key.equals(settings.getString("fallback", "")))) {
        systemVoice = o;
        break;
      }
    }
    if (selected == null && systemVoice == null)
      systemVoice = system.offlineVoice(language, preferred);
    if (selected == null && systemVoice == null) selected = vp.preferred(language, "");
    if (selected == null && systemVoice == null) {
      failure(token);
      return;
    }
    class Listener implements SystemSpeaker.Listener, OfflineSpeaker.SequenceListener {
      public void sentence(int i) {
        if (!current(token)) return;
        if (heard == 0) heard = SystemClock.elapsedRealtime();
        position = w.starts.get(from + i);
        save(false);
        service.refresh(false);
      }

      public void range(int i, int start, int end) {}

      public void buffering(int ready) {}

      public void skipped() {
        failure(token);
      }

      public void done() {
        if (current(token)) batch(token, w, speech, end);
      }

      public void failed() {
        failure(token);
      }

      public void failed(Throwable error) {
        failure(token);
      }
    }
    Listener listener = new Listener();
    if (systemVoice != null) {
      system.speak(lines, systemVoice, rate, listener);
      return;
    }
    String key = selected.pack.key(selected.speaker);
    if (model == null || !key.equals(model.key) || !model.language.equals(language)) {
      if (model != null) model.close();
      model = new PackageSpeaker(service, selected, language);
      model.detailedUpdates = false;
    }
    model.init(
        error -> {
          if (!current(token)) return;
          if (error != null) failure(token);
          else model.speakSequence(lines, 0, rate, listener);
        });
  }

  final Runnable clock =
      new Runnable() {
        public void run() {
          if (closed || !playing) return;
          long now = SystemClock.elapsedRealtime();
          if (timer.expired(now, chapter)) {
            expire();
            return;
          }
          if (timer.deadline == 0) return;
          boolean fade = settings.getBoolean("fade", true);
          ReaderTools.setGain(system, model, timer.gain(now, fade));
          handler.postDelayed(this, timer.nextCheck(now, false, fade));
        }
      };

  void expire() {
    timer.clear();
    halt();
    service.parkPaused();
  }

  void failure(int token) {
    if (current(token)) {
      halt();
      service.parkPaused();
    }
  }

  void save(boolean force) {
    long now = SystemClock.elapsedRealtime();
    if (!force && now - lastSaved < 5000) return;
    lastSaved = now;
    if (heard > 0) {
      long delta = now - heard;
      heard = now;
      prefs
          .edit()
          .putLong("listened", prefs.getLong("listened", 0) + delta)
          .putLong("lastTime", System.currentTimeMillis())
          .apply();
      settings.edit().putLong("listened", settings.getLong("listened", 0) + delta).apply();
    }
    long version = Math.max(prefs.getLong("checkpointVersion", 0) + 1, System.currentTimeMillis());
    int audioPercent = ReadingProgress.percent(position, source.length(), finished);
    int anchor = prefs.getInt("readingAnchor", -1);
    prefs
        .edit()
        .putInt("position", position)
        .putInt("audioPercent", audioPercent)
        .putInt("audioChapter", chapter + 1)
        .putInt("percent", anchor < 0 ? audioPercent
            : ReadingProgress.percent(anchor, source.length(), false))
        .putLong("checkpointVersion", version)
        .putBoolean("finished", finished)
        .apply();
  }

  public void interrupted(String reason) {
    if (beforeFocus >= 0) position = beforeFocus;
    pause();
  }

  public void play() {
    if (closed || playing) return;
    playing = true;
    try {
      service.startForegroundService(
          new Intent(service, PlaybackService.class)
              .putExtra("playback_version", PlaybackService.hostVersion));
      timer.clearElapsedDeadline(SystemClock.elapsedRealtime());
      int original = position;
      position = ListeningResume.consume(prefs, settings, source, chapters.get(chapter), position, rate);
      if (position != original) beforeFocus = original;
    } catch (RuntimeException error) {
      halt();
    }
  }

  public void pause() {
    if (playing) ListeningResume.mark(prefs, position);
    halt();
  }

  private void halt() {
    beforeFocus = -1;
    generation++;
    playing = false;
    handler.removeCallbacksAndMessages(null);
    if (system != null) {
      system.gain = 1f;
      system.stop();
    }
    if (model != null) {
      model.close();
      model = null;
    }
    if (translated != null) {
      translated.cancel();
      translated = null;
    }
    save(true);
    heard = 0;
  }

  public void stop() {
    close();
    PlaybackService.end(service);
  }

  public void close() {
    if (closed) return;
    closed = true;
    halt();
    queue.close();
    if (system != null) system.close();
    if (translation != null) translation.close();
  }

  void skip(int delta) {
    int index = chapter;
    ReadingMediaState state = state();
    long time = state.positionMs() + delta;
    long length = state.durationMs;
    while (time < 0 && index > 0) {
      MainActivity.Chapter c = chapters.get(--index);
      length = ReadingMediaState.estimateDuration(source, c.start, c.end, rate);
      time += length;
    }
    while (time >= length && index + 1 < chapters.size()) {
      time -= length;
      MainActivity.Chapter c = chapters.get(++index);
      length = ReadingMediaState.estimateDuration(source, c.start, c.end, rate);
    }
    MainActivity.Chapter c = chapters.get(index);
    int wanted = ChapterProgress.position((float) time / length, c.start, c.end);
    moveTo(index, ChapterProgress.skipOffset(source, position, wanted, c.start, c.end, delta > 0));
  }

  public void previous() {
    jump(chapter - 1, 0);
  }

  public void next() {
    jump(chapter + 1, 0);
  }

  public void seek(float fraction) {
    jump(chapter, fraction);
  }

  void jump(int index, float fraction) {
    if (index < 0 || index >= chapters.size() || closed) return;
    moveTo(index, ListeningSeek.offset(source, chapters.get(index), fraction));
  }

  private void moveTo(int index, int offset) {
    if (closed) return;
    boolean resume = playing;
    ListeningResume.clear(prefs);
    halt();
    chapter = index;
    position = offset;
    save(true);
    if (resume) {
      playing = true;
      focusReady();
    }
    service.refresh(true);
  }

  public ReadingMediaState state() {
    MainActivity.Chapter c = chapters.get(chapter);
    return new ReadingMediaState(
        book,
        c.name,
        chapter,
        ChapterProgress.fraction(position, c.start, c.end),
        ReadingMediaState.estimateDuration(source, c.start, c.end, rate),
        playing,
        chapter > 0,
        chapter + 1 < chapters.size());
  }
}
