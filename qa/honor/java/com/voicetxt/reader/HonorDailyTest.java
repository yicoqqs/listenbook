package com.voicetxt.reader;

import static java.util.concurrent.TimeUnit.SECONDS;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.os.*;
import android.widget.ListView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class HonorDailyTest extends HonorFlowTest {
  static final String QA = "com.voicetxt.reader.qa230";
  static final String NEEDLE = "青石桥上第七盏风灯";
  static final int COUNT = 5000;
  SharedPreferences facts;

  void showShelf() throws Exception {
    shelf =
        (ShelfActivity)
            startActivitySync(
                new Intent(app, ShelfActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    await("shelf ready", () -> shelf.hasWindowFocus() && shelf.grid != null, 14000);
  }

  void showBook(int chapters, int route) throws Exception {
    ActivityMonitor mon = addMonitor(MainActivity.class.getName(), null, false);
    ui(
        () -> {
          if (route == 0) shelf.open(book);
          if (route == 1) check(shelf.recentRead.performClick(), "read button");
          if (route == 2) check(shelf.recentLabel.performClick(), "listen button");
        });
    reader = (MainActivity) waitForMonitorWithTimeout(mon, 9000);
    removeMonitor(mon);
    check(reader != null, "reader launch");
    await(
        "parse " + chapters,
        () ->
            reader.chapters.size() == chapters
                && reader.hasWindowFocus()
                && reader.renderedChapter >= 0,
        35000);
    await("system voice", () -> reader.system != null && reader.system.initialized, 16000);
    waitForIdleSync();
  }

  void testFocus() throws Exception {
    seed();
    open(0);
    begin();
    AudioManager audio = app.getSystemService(AudioManager.class);
    AudioFocusRequest transientLoss =
        new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
            .setOnAudioFocusChangeListener(change -> {}, new Handler(Looper.getMainLooper()))
            .build();
    check(
        audio.requestAudioFocus(transientLoss) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
        "transient focus refused");
    int at;
    try {
      await(
          "focus paused",
          () ->
              !reader.playing
                  && PlaybackService.active != null
                  && !PlaybackService.active.foreground
                  && !PlaybackService.active.audioGuard.held,
          5200);
      at = reader.position;
      Thread.sleep(1400);
      check(at == reader.position, "position drift");
      pass("focusPaused", "PASS Android transient focus, cue=" + at + " held 1400ms");
    } finally {
      audio.abandonAudioFocusRequest(transientLoss);
    }
    Thread.sleep(1500);
    ui(() -> check(!reader.playing && reader.position == at, "resumed without user"));
    ui(() -> reader.play.performClick());
    await("manual play", () -> active() && reader.position > at, 13000);
    pass(
        "focusRestore",
        "PASS stayed paused after focus release; manual play advanced to " + reader.position);
    pause();
    back(false);
  }

  void testLarge() throws Exception {
    File src = new File(app.getCacheDir(), "large-daily.txt");
    String sentence = "微风吹过山坡，云影铺满湖面。林中的石阶边开着小花，水边飘来一阵清香。沿着河岸向前走，山谷里传来了鸟鸣。\n";
    try (BufferedWriter out =
        new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(src), StandardCharsets.UTF_8))) {
      for (int i = 1; i <= COUNT; i++) {
        out.write("第" + i + "章 清晨的山路\n");
        for (int j = 0; j < 22; j++) out.write(sentence);
        if (i == 4888) out.write(NEEDLE + "亮了起来。\n");
      }
    }
    showShelf();
    ShelfActivity.Entry item =
        new ShelfActivity.Entry(android.net.Uri.fromFile(src), "长篇朗读测试.txt", src.length(), 2);
    long start = SystemClock.elapsedRealtime();
    ui(
        () -> {
          shelf.importPage();
          shelf.addEntry(item);
          item.selected = true;
          shelf.renderFiles();
          check(shelf.commit.performClick(), "import");
        });
    await(
        "large imported",
        () ->
            !shelf.busy
                && !shelf.importing
                && shelf.books.stream().anyMatch(b -> b.source.equals(item.uri.toString())),
        60000);
    book = shelf.books.stream().filter(b -> b.source.equals(item.uri.toString())).findFirst().get();
    long imported = SystemClock.elapsedRealtime();
    showBook(COUNT, 0);
    long opened = SystemClock.elapsedRealtime();
    pass(
        "large",
        "PASS bytes="
            + src.length()
            + " chars="
            + reader.text.length()
            + " chapters="
            + reader.chapters.size()
            + " importMs="
            + (imported - start)
            + " readerAndVoiceMs="
            + (opened - imported));
    ui(
        () -> {
          reader.jump(2499);
          check(reader.chapter == 2499, "middle jump");
          reader.jump(COUNT - 1);
          check(reader.chapter == COUNT - 1, "end jump");
          reader.jump(0);
        });
    int target = reader.text.indexOf(NEEDLE);
    check(target > reader.text.length() * 0.95, "marker position");
    long searchStart = SystemClock.elapsedRealtime();
    ui(() -> reader.tools.find(NEEDLE));
    await(
        "search result", () -> currentList() != null && currentList().getChildCount() == 1, 10000);
    long shown = SystemClock.elapsedRealtime() - searchStart;
    ui(
        () -> {
          ListView v = currentList();
          check(v.getCount() == 1, "unexpected count");
          check(v.getAdapter().getItem(0).toString().contains(NEEDLE), "snippet");
          check(v.performItemClick(v.getChildAt(0), 0, 0), "select hit");
        });
    await(
        "search jump",
        () ->
            reader.chapter == 4887
                && reader.renderedChapter == 4887
                && reader.position == target
                && reader.hasWindowFocus(),
        5200);
    pass(
        "search",
        "PASS 1 hit, chapter 4888, offset="
            + target
            + " resultsMs="
            + shown
            + " jumped to 2500/5000/1/4888");
    ui(
        () -> {
          reader.goTo(reader.chapters.get(2050).start + 24, false);
        });
    begin();
    pause();
    int saved = reader.position;
    ui(
        () -> {
          LibraryDb.record(reader, "bookmark", saved, "长篇书签");
          reader.browseChapter(1);
        });
    await(
        "read next",
        () -> reader.manualView && reader.renderedChapter == 2051 && !reader.playing,
        4000);
    ui(() -> reader.onBackPressed());
    await(
        "shelf return",
        () -> shelf.hasWindowFocus() && reader.isFinishing() && PlaybackService.host == null,
        6000);
    LibraryDb.io.submit(() -> {}).get(10, SECONDS);
    SharedPreferences details = shelf.details(book);
    int anchor = details.getInt("readingAnchor", -1);
    check(anchor > saved && details.getInt("position", -1) == saved, "dual progress");
    check(
        facts
            .edit()
            .putString("id", book.id)
            .putInt("at", saved)
            .putInt("anchor", anchor)
            .putInt("pid", android.os.Process.myPid())
            .commit(),
        "record");
    pass("save", "PASS audio=" + saved + " read=" + anchor + " bookmark stored, session released");
  }

  void testReopen() throws Exception {
    check(
        facts.contains("id") && facts.getInt("pid", -1) != android.os.Process.myPid(),
        "expected separate process");
    String savedId = facts.getString("id", "");
    int at = facts.getInt("at", -1), anchor = facts.getInt("anchor", -1);
    showShelf();
    book = shelf.recent();
    check(book != null && book.id.equals(savedId), "recent wrong");
    int marks =
        LibraryDb.io
            .submit(
                () -> {
                  int n = 0;
                  for (LibraryDb.Mark mark :
                      LibraryDb.get(app).query().list(LibraryFiles.book(savedId), "bookmark"))
                    if (mark.offset == at && mark.note.equals("长篇书签")) n++;
                  return n;
                })
            .get(10, SECONDS);
    check(marks > 0, "bookmark missing");
    showBook(COUNT, 1);
    ui(
        () ->
            check(
                !reader.playing
                    && reader.manualView
                    && reader.position == at
                    && reader.readingAnchor == anchor
                    && reader.chapter == 2050
                    && reader.renderedChapter == 2051,
                "restored read=" + reader.readingAnchor + " audio=" + reader.position));
    pass(
        "reopen",
        "PASS new process, chapter 2052 silent, audio at "
            + at
            + " read="
            + anchor
            + " mark="
            + marks);
    ui(() -> reader.onBackPressed());
    await("shelf return", () -> shelf.hasWindowFocus() && reader.isFinishing(), 6000);
    showBook(COUNT, 2);
    await("audio auto resume", () -> active() && reader.latestHighlightEnd > 0, 12000);
    check(
        reader.chapter == 2050 && Math.abs(reader.position - at) < 64,
        "audio drift to " + reader.position);
    pass("relisten", "PASS chapter 2051 observed=" + reader.position + " expected=" + at);
    await("speaking", () -> reader.position > at, 9000);
    pause();
    ui(() -> reader.onBackPressed());
    await(
        "released",
        () ->
            PlaybackService.active == null
                && PlaybackService.host == null
                && shelf.hasWindowFocus(),
        6200);
    pass("stopped", "PASS quit after pause");
  }

  String energy() {
    Intent battery = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    Runtime rt = Runtime.getRuntime();
    return " temperatureTenths="
        + battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
        + " battery="
        + battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        + " plugged="
        + battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        + " heapMiB="
        + ((rt.totalMemory() - rt.freeMemory()) >> 20)
        + " pssKiB="
        + Debug.getPss();
  }

  void session(int seconds, boolean quiet) throws Exception {
    String sessionId = "endurance" + SystemClock.elapsedRealtime();
    String line = "沿着山间的小路，穿过清晨的薄雾。几只麻雀飞向屋檐。微风吹过水面，林间的落叶轻轻飘起。我们继续向前，远处的山峦慢慢清晰。\n";
    int chapters = 450;
    try (Writer out =
        new OutputStreamWriter(
            app.openFileOutput(LibraryFiles.book(sessionId), 0), StandardCharsets.UTF_8)) {
      for (int i = 1; i <= chapters; i++) {
        out.write("第" + i + "章 山间的早晨\n");
        for (int j = 0; j < (seconds < 600 ? 2 : 8); j++) out.write(line);
      }
    }
    showShelf();
    book =
        new ShelfActivity.Book(
            sessionId,
            "山间的早晨",
            "content://honor-qa/soak/" + sessionId,
            app.getFileStreamPath(LibraryFiles.book(sessionId)).length(),
            1);
    ui(
        () -> {
          shelf.books.add(0, book);
          check(shelf.saveBooks(), "session seed");
          shelf.renderShelf();
        });
    showBook(chapters, 0);
    if (quiet) ui(() -> reader.system.gain = 0f);
    begin();
    ui(
        () -> {
          check(!quiet || reader.system.gain == 0f, "app TTS gain changed");
          reader.onBackPressed();
        });
    await("shelf playing", () -> shelf.hasWindowFocus() && !reader.readerVisible && active(), 6000);
    PowerManager pm = app.getSystemService(PowerManager.class);
    KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
    AudioManager am = app.getSystemService(AudioManager.class);
    int first = reader.position;
    long previousHighlights = reader.highlightUpdates, previousProgress = reader.progressUpdates;
    pass(
        "initial",
        "seconds="
            + seconds
            + " quiet="
            + quiet
            + " audio="
            + am.isMusicActive()
            + " first="
            + first
            + energy());
    check(shelf.hasWindowFocus(), "not QA in front");
    powerKey(223);
    await("screen off", () -> !pm.isInteractive(), 5500);
    long started = SystemClock.elapsedRealtime(),
        until = started + seconds * 1000L,
        lastMove = started,
        longest = 0;
    int prev = first, checks = 0, activeSamples = 0, screenOff = 0, locked = 0, maxTemp = 0;
    int interval = seconds >= 600 ? 10000 : 5000;
    while (SystemClock.elapsedRealtime() < until) {
      Thread.sleep(Math.min(interval, Math.max(1L, until - SystemClock.elapsedRealtime())));
      ui(
          () -> {
            check(active(), "playback stopped, status=" + reader.latestStatus);
            check(!quiet || reader.system.gain == 0f, "TTS gain no longer zero");
          });
      long now = SystemClock.elapsedRealtime();
      if (am.isMusicActive()) activeSamples++;
      if (!pm.isInteractive()) screenOff++;
      if (keyguard.isKeyguardLocked()) locked++;
      int next = reader.position;
      check(next >= prev, "position went backwards");
      check(now - lastMove < 31000, "no progress for 30 seconds, cue=" + next);
      if (next > prev) {
        longest = Math.max(longest, now - lastMove);
        prev = next;
        lastMove = now;
      }
      checks++;
      if (checks == 1 || checks % (seconds >= 600 ? 6 : 3) == 0 || now >= until) {
        int temp =
            app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                .getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
        maxTemp = Math.max(maxTemp, temp);
        check(temp < 430, "battery temperature reached test cutoff");
        Bundle msg = new Bundle();
        msg.putString(
            "tick",
            "elapsedMs="
                + (now - started)
                + " checks="
                + checks
                + " off="
                + screenOff
                + " locked="
                + locked
                + " audio="
                + activeSamples
                + " chapter="
                + (reader.chapter + 1)
                + " at="
                + next
                + " wake="
                + PlaybackService.active.wake.isHeld()
                + " gain="
                + reader.system.gain
                + energy());
        sendStatus(1, msg);
      }
    }
    int ch = reader.chapter;
    long elapsed = SystemClock.elapsedRealtime() - started;
    pass(
        "soak",
        "durationMs="
            + elapsed
            + " checks="
            + checks
            + " off="
            + screenOff
            + " locked="
            + locked
            + " activeAudio="
            + activeSamples
            + " chaptersReached="
            + (ch + 1)
            + " cue="
            + reader.position
            + " maxSampleGapMs="
            + longest
            + " maxTempTenths="
            + maxTemp
            + " UIHighlightDelta="
            + (reader.highlightUpdates - previousHighlights)
            + " UIProgressDelta="
            + (reader.progressUpdates - previousProgress));
    check(ch > 0, "did not cross chapter");
    check(activeSamples > 0, "no sampled audio");
    check(screenOff > 0 && locked > 0, "no locked samples");
    MediaController.TransportControls transport =
        PlaybackService.active.session.getController().getTransportControls();
    transport.pause();
    await(
        "media pause",
        () ->
            !reader.playing
                && !PlaybackService.active.foreground
                && !PlaybackService.active.wake.isHeld(),
        5500);
    int held = reader.position;
    Thread.sleep(1500);
    check(reader.position == held, "paused position drift");
    pass(
        "lockPause",
        "PASS cue="
            + held
            + " locked="
            + keyguard.isKeyguardLocked()
            + " listenedMs="
            + reader.prefs.getLong("listened", 0L));
    if (quiet) ui(() -> reader.system.gain = 0f);
    transport.play();
    await("media resume", () -> active() && reader.position > held, 14000);
    pass("lockResume", "PASS advanced=" + reader.position + " interactive=" + pm.isInteractive());
    transport.stop();
    await(
        "media stop",
        () -> !reader.playing && PlaybackService.host == null && PlaybackService.active == null,
        7000);
    pass("lockStop", "PASS service released");
  }

  @Override
  public void onStart() {
    boolean ok = false;
    try {
      app = getTargetContext();
      check(QA.equals(app.getPackageName()), "QA only");
      check(!app.getSystemService(KeyguardManager.class).isKeyguardLocked(), "unlock phone first");
      facts = app.getSharedPreferences("daily_facts", 0);
      switch (mode) {
        case "focus":
          testFocus();
          break;
        case "large":
          testLarge();
          break;
        case "reopen":
          testReopen();
          break;
        case "short":
          session(155, false);
          break;
        case "quiet":
          session(3600, true);
          break;
        case "normal":
          session(3600, false);
          break;
        default:
          throw new AssertionError("unknown test");
      }
      ok = true;
      results.putString("result", "PASS " + mode);
    } catch (Throwable e) {
      results.putString("failure", android.util.Log.getStackTraceString(e));
      if (reader != null)
        results.putString(
            "state",
            "cue="
                + reader.position
                + " chapter="
                + reader.chapter
                + " status="
                + reader.latestStatus);
    } finally {
      ui(
          () -> {
            if (reader != null && !reader.isDestroyed()) reader.closeReader();
            if (shelf != null && !shelf.isDestroyed()) shelf.finish();
          });
      waitForIdleSync();
    }
    finish(ok ? -1 : 0, results);
  }
}
