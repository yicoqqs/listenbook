package com.voicetxt.reader;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.media.session.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

public class HonorFlowTest extends Instrumentation {
  String mode;
  Context app;
  Bundle results = new Bundle();
  ShelfActivity shelf;
  ShelfActivity.Book book;
  MainActivity reader;
  SharedPreferences prefs;
  final String id = "honor_book_210";
  final String title = "山间的风";
  final StringBuilder sample = new StringBuilder();
  int cue;

  void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  void ui(Runnable r) {
    AtomicReference<Throwable> e = new AtomicReference<>();
    runOnMainSync(
        () -> {
          try {
            r.run();
          } catch (Throwable t) {
            e.set(t);
          }
        });
    if (e.get() != null) throw new AssertionError(e.get());
  }

  void await(String name, BooleanSupplier f, int timeout) throws Exception {
    long until = SystemClock.elapsedRealtime() + timeout;
    while (SystemClock.elapsedRealtime() < until) {
      AtomicBoolean done = new AtomicBoolean();
      ui(() -> done.set(f.getAsBoolean()));
      if (done.get()) return;
      Thread.sleep(70);
    }
    throw new AssertionError("Timeout: " + name);
  }

  void pass(String name, String value) {
    results.putString(name, value);
    Bundle b = new Bundle();
    b.putString("checkpoint", name + " " + value);
    sendStatus(1, b);
  }

  void snap(Activity a, String name) throws Exception {
    waitForIdleSync();
    Thread.sleep(200);
    Bitmap[] bitmap = {null};
    ui(
        () -> {
          View v = a.getWindow().getDecorView();
          check(v.getWidth() > 0 && v.getHeight() > 0, "root not laid out");
          bitmap[0] = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
          v.draw(new Canvas(bitmap[0]));
        });
    try (FileOutputStream out = app.openFileOutput("qa-" + name + ".png", 0)) {
      bitmap[0].compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    bitmap[0].recycle();
  }

  public void onCreate(Bundle b) {
    super.onCreate(b);
    mode = b.getString("mode", "reader");
    start();
  }

  void seed() throws Exception {
    sample.append("第一章 清晨的山路\n");
    String[] sentences = {"阳光落在小路上。", "远处传来了鸟鸣。", "微风轻轻吹过。", "我们走过了小桥。", "山间的小路很安静。", "河边的树叶绿了。"};
    for (int i = 0; i < 120; i++) sample.append(sentences[i % 6]).append('\n');
    sample.append("第二章 湖边的午后\n");
    for (int i = 0; i < 80; i++) sample.append("湖面映着蓝天，风吹过水面。\n");
    prefs = app.getSharedPreferences("reader_" + id, 0);
    prefs.edit().clear().commit();
    try (OutputStream out = app.openFileOutput(LibraryFiles.book(id), 0)) {
      out.write(sample.toString().getBytes(StandardCharsets.UTF_8));
    }
    shelf =
        (ShelfActivity)
            startActivitySync(
                new Intent(app, ShelfActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    await("shelf focus", () -> shelf.hasWindowFocus() && shelf.grid != null, 8000);
    ui(
        () -> {
          shelf.books.clear();
          book = new ShelfActivity.Book(id, title, "content://honor-qa/210", sample.length(), 1);
          shelf.books.add(book);
          check(shelf.saveBooks(), "book setup");
          shelf.renderShelf();
        });
  }

  void open(int route) throws Exception {
    ActivityMonitor mon = addMonitor(MainActivity.class.getName(), null, false);
    ui(
        () -> {
          if (route == 0) shelf.open(book);
          if (route == 1) check(shelf.recentRead.performClick(), "read button");
          if (route == 2) check(shelf.recentLabel.performClick(), "listen button");
        });
    reader = (MainActivity) waitForMonitorWithTimeout(mon, 9000);
    removeMonitor(mon);
    check(reader != null, "reader not opened");
    await(
        "loaded two chapters",
        () -> reader.chapters.size() == 2 && reader.hasWindowFocus() && reader.renderedChapter >= 0,
        9500);
    await("OEM initialized", () -> reader.system != null && reader.system.initialized, 15000);
    waitForIdleSync();
  }

  boolean active() {
    PlaybackService s = PlaybackService.active;
    return reader.playing
        && s != null
        && s.session != null
        && s.session.isActive()
        && s.foreground
        && s.session.getController().getPlaybackState() != null
        && s.session.getController().getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
  }

  void begin() throws Exception {
    ui(
        () -> {
          check(!reader.playing, "opening to read auto-played");
          check(reader.system.offlineVoice("zh", "") != null, "No Chinese system voice");
          check(reader.play.performClick(), "play not clickable");
        });
    await(
        "Honor system reading",
        () -> active() && reader.latestHighlightEnd > 0 && reader.usesSystem(),
        18000);
    boolean sound = false;
    AudioManager audio = app.getSystemService(AudioManager.class);
    for (int i = 0; i < 20; i++) {
      if (audio.isMusicActive() || !audio.getActivePlaybackConfigurations().isEmpty()) {
        sound = true;
        break;
      }
      Thread.sleep(45);
    }
    pass(
        "audioOutput",
        sound ? "Android reports active audio during TTS" : "no OS audio confirmation");
    int p = reader.position;
    await("audio progress", () -> reader.position > p, 9000);
    pass(
        "tts",
        "PASS start="
            + p
            + " advanced="
            + reader.position
            + " highlightEnd="
            + reader.latestHighlightEnd
            + " foreground=true startupWake="
            + PlaybackService.active.wake.isHeld());
  }

  void pause() throws Exception {
    ui(() -> check(reader.play.performClick(), "pause control"));
    await(
        "paused",
        () ->
            !reader.playing
                && PlaybackService.active != null
                && !PlaybackService.active.foreground
                && !PlaybackService.active.wake.isHeld(),
        5000);
    ui(
        () -> {
          check(
              reader.getString(R.string.ui_67).contentEquals(reader.status.getText()),
              "pause text: " + reader.status.getText());
          check(
              reader.getString(R.string.ui_26).contentEquals(reader.play.getContentDescription()),
              "play label");
          check(!PlaybackService.host.state().playing, "host playing");
          check(
              PlaybackService.active.session.getController().getPlaybackState().getState()
                  == PlaybackState.STATE_PAUSED,
              "media not paused");
          cue = reader.position;
        });
    Thread.sleep(800);
    check(cue == reader.position, "advanced while paused");
    pass("pause", "PASS cue=" + cue + " media=paused wake=false");
  }

  void back(boolean toolbar) throws Exception {
    ui(
        () -> {
          if (toolbar) check(reader.top.getChildAt(0).performClick(), "toolbar back");
          else reader.onBackPressed();
        });
    await(
        "shelf returned",
        () ->
            shelf.hasWindowFocus()
                && reader.isFinishing()
                && PlaybackService.active == null
                && PlaybackService.owner == null
                && PlaybackService.host == null,
        7000);
    await(
        "notifications gone",
        () -> app.getSystemService(NotificationManager.class).getActiveNotifications().length == 0,
        4000);
    check(!reader.tools.timer.active(), "timer retained");
    check(app.getFileStreamPath(LibraryFiles.book(id)).exists(), "missing book");
    pass(
        toolbar ? "toolbarBack" : "back",
        "PASS session released timer cleared active notifications=0");
  }

  void testReader() throws Exception {
    begin();
    ui(() -> reader.tools.timer.minutes(SystemClock.elapsedRealtime(), 10));
    pause();
    snap(reader, "pause");
    ui(
        () -> {
          check(reader.modeBar.performClick() && reader.readingMode, "focus mode");
          check(reader.nextPage.isShown() && reader.nextPage.performClick(), "next chapter");
        });
    await(
        "manual chapter",
        () ->
            reader.renderedChapter == 1
                && reader.position == cue
                && reader.chapter == 0
                && reader.manualView,
        4000);
    snap(reader, "focus");
    ui(() -> check(reader.modeBar.performClick() && !reader.readingMode, "show controls"));
    back(true);
    int manual = prefs.getInt("readingAnchor", -1);
    int audio = prefs.getInt("position", -1);
    int percent = prefs.getInt("percent", -1), ap = prefs.getInt("audioPercent", -1);
    check(
        manual >= sample.indexOf("第二章") && cue == audio && percent > ap,
        "separate progress: " + manual + " " + audio + " " + percent + " " + ap);
    ui(
        () -> {
          check(shelf.recentLabel.isShown() && shelf.recentRead.isShown(), "two entry points");
          check(shelf.recentLabel.getText().toString().contains(ap + "%"), "label progress");
        });
    pass(
        "progress",
        "PASS reading=" + percent + "% audio=" + ap + "% anchor=" + manual + " cue=" + audio);
    snap(shelf, "shelf");
    open(1);
    ui(
        () ->
            check(
                reader.manualView
                    && reader.renderedChapter == 1
                    && !reader.playing
                    && reader.position == cue,
                "read resume"));
    pass("resumeReading", "PASS chapter=2 silent");
    back(false);
    open(2);
    await(
        "continue listening",
        () -> active() && reader.latestHighlightEnd > 0 && reader.chapter == 0,
        15000);
    check(
        Math.abs(reader.position - audio) < 25,
        "resume offset " + reader.position + " expected " + audio);
    pass("resumeAudio", "PASS chapter=1 position=" + reader.position + " expected=" + audio);
    pause();
    back(false);
    ui(
        () -> {
          shelf.setManage(true);
          shelf.toggleBook(shelf.books.get(0));
          shelf.confirmRemove();
          check(shelf.removeDialog != null, "missing confirm");
          shelf.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
    await("removal", () -> shelf.books.isEmpty(), 4000);
    ui(
        () -> {
          shelf.loadBooks();
          check(shelf.books.isEmpty(), "book resurrected");
        });
    check(
        app.getFileStreamPath(LibraryFiles.book(id)).exists() && prefs.contains("position"),
        "non-purge lost progress");
    pass("remove", "PASS shelf empty copy+progress retained");
  }

  void confirmCurrent() throws Exception {
    ui(
        () -> {
          if (!shelf.manage) shelf.setManage(true);
          if (!shelf.selectedBooks.contains(id)) shelf.toggleBook(shelf.books.get(0));
          check(shelf.removeSelected.performClick(), "missing remove control");
        });
    waitForIdleSync();
    ui(
        () -> {
          check(
              shelf.removeDialog != null && shelf.removeDialog.isShowing(), "missing confirmation");
          shelf.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
    await(
        "dialog dismissed", () -> !shelf.removeDialog.isShowing() && shelf.hasWindowFocus(), 3000);
  }

  void test211() throws Exception {
    begin();
    ui(() -> reader.top.getChildAt(0).performClick());
    await("playing on shelf", () -> shelf.hasWindowFocus() && active(), 6500);
    confirmCurrent();
    ui(
        () -> {
          check(active(), "audio not active after confirmation");
          check(
              shelf.books.size() == 1 && shelf.books.get(0).id.equals(id), "playing book removed");
          check(!shelf.undoRemove.isShown(), "undo visible during playback");
          pass(
              "visibility",
              "shelfCount="
                  + shelf.books.size()
                  + " child="
                  + shelf.undoRemove.getVisibility()
                  + " parent="
                  + ((View) shelf.undoRemove.getParent()).getVisibility()
                  + " shown="
                  + shelf.undoRemove.isShown());
        });
    pass("protected", "PASS playing book retained on shelf, audio remains active");
    PlaybackService.active.session.getController().getTransportControls().pause();
    await("media pause", () -> !reader.playing && !PlaybackService.active.foreground, 5000);
    int saved = reader.position;
    java.util.List<LibraryDb.Mark> existing =
        LibraryDb.io
            .submit(() -> LibraryDb.get(app).query().list(LibraryFiles.book(id), "bookmark"))
            .get();
    pass("initialMarks", "prior bookmarks=" + existing.size());
    String note = "真机样本 " + SystemClock.elapsedRealtime();
    ui(() -> LibraryDb.record(reader, "bookmark", saved, note));
    confirmCurrent();
    await(
        "remove",
        () -> shelf.books.isEmpty() && shelf.undoRemove.isShown() && PlaybackService.host == null,
        5000);
    snap(shelf, "undo211");
    ui(() -> check(shelf.undoRemove.performClick(), "undo button"));
    await(
        "restored",
        () ->
            shelf.books.size() == 1
                && shelf.books.get(0).id.equals(id)
                && !shelf.undoRemove.isShown(),
        3000);
    check(prefs.getInt("position", -1) == saved, "undo lost progress");
    pass("undo", "PASS paused removal closed session, undo restored original ID and cue " + saved);
    confirmCurrent();
    await("removed again", () -> shelf.books.size() == 0, 3000);
    File source = new File(app.getCacheDir(), "moved211.txt");
    try (FileOutputStream out = new FileOutputStream(source)) {
      out.write(sample.toString().getBytes(StandardCharsets.UTF_8));
    }
    ShelfActivity.Entry moved =
        new ShelfActivity.Entry(android.net.Uri.fromFile(source), "改名后的书.txt", source.length(), 1);
    ui(
        () -> {
          shelf.importPage();
          shelf.addEntry(moved);
          moved.selected = true;
          shelf.renderFiles();
          check(shelf.commit.performClick(), "commit");
        });
    await("imported", () -> !shelf.importing && !shelf.busy && shelf.books.size() == 1, 12000);
    ui(
        () ->
            check(
                shelf.books.get(0).id.equals(id)
                    && shelf.books.get(0).source.equals(moved.uri.toString()),
                "reimport ID or URI"));
    check(prefs.getInt("position", -1) == saved, "restored wrong position");
    java.util.List<LibraryDb.Mark> after =
        LibraryDb.io
            .submit(() -> LibraryDb.get(app).query().list(LibraryFiles.book(id), "bookmark"))
            .get();
    int marks = after.size();
    check(marks == existing.size() + 1, "bookmark count " + existing.size() + " -> " + marks);
    check(after.get(0).note.equals(note) && after.get(0).offset == saved, "new bookmark missing");
    for (int i = 0; i < existing.size(); i++) {
      LibraryDb.Mark old = existing.get(i), kept = after.get(i + 1);
      check(
          kept.id == old.id && kept.offset == old.offset && kept.note.equals(old.note),
          "existing bookmark lost");
    }
    pass("reimport", "PASS renamed source ID retained cue=" + saved + " bookmarks=" + marks);
    snap(shelf, "recovered211");
    android.net.Uri zip = android.net.Uri.fromFile(new File(app.getCacheDir(), "sample211.zip"));
    LibraryDb.io
        .submit(
            () -> {
              LibraryFiles.backup(app, zip);
              LibraryFiles.RestoreResult r1 = LibraryFiles.restore(app, zip);
              LibraryFiles.RestoreResult r2 = LibraryFiles.restore(app, zip);
              check(
                  r1.skipped == 1
                      && r1.added == 0
                      && r2.skipped == 1
                      && r2.added == 0
                      && LibraryFiles.books(app).length() == 1,
                  "backup duplicates");
              check(prefs.getInt("position", -1) == saved, "merge overwrote progress");
              LibraryFiles.RestoreResult r3 = LibraryFiles.restore(app, zip, true);
              check(
                  r3.added == 1 && r3.skipped == 0 && LibraryFiles.books(app).length() == 2,
                  "independent copy");
              return null;
            })
        .get(25, java.util.concurrent.TimeUnit.SECONDS);
    pass("backup", "PASS two merges kept one record, explicit restore-as-copy added one");
  }

  void testImport() throws Exception {
    File a = new File(app.getCacheDir(), "honor-good.txt"),
        b = new File(app.getCacheDir(), "honor-retry.txt");
    try (FileOutputStream out = new FileOutputStream(a)) {
      out.write(("另一部书\n" + sample).getBytes(StandardCharsets.UTF_8));
    }
    try (FileOutputStream out = new FileOutputStream(b)) {
      out.write("  \n".getBytes(StandardCharsets.UTF_8));
    }
    ShelfActivity.Entry good =
        new ShelfActivity.Entry(android.net.Uri.fromFile(a), "山中小河.txt", a.length(), 1);
    ShelfActivity.Entry empty =
        new ShelfActivity.Entry(android.net.Uri.fromFile(b), "午后的湖畔.txt", b.length(), 2);
    ui(
        () -> {
          shelf.importPage();
          shelf.addEntry(good);
          shelf.addEntry(empty);
          good.selected = empty.selected = true;
          shelf.renderFiles();
          check(shelf.commit.performClick(), "import button");
        });
    await(
        "partial import",
        () -> !shelf.busy && shelf.books.size() == 2 && !good.selected && empty.selected,
        9000);
    waitForIdleSync();
    String[] first = {""};
    ui(
        () -> {
          for (ShelfActivity.Book item : shelf.books)
            if (item.source.equals(good.uri.toString())) first[0] = item.id;
        });
    check(!first[0].isEmpty(), "missing first import");
    try (FileOutputStream out = new FileOutputStream(b)) {
      out.write("第一章 湖边\n这是一部用于测试的小说。\n".getBytes(StandardCharsets.UTF_8));
    }
    ui(
        () -> {
          for (View w : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            View retry = w.findViewById(android.R.id.button1);
            if (retry != null
                && retry.isShown()
                && retry instanceof TextView
                && ((TextView) retry).getText().toString().contains("重试")) {
              check(retry.performClick(), "retry button");
              return;
            }
          }
          throw new AssertionError("missing retry in QA dialog");
        });
    await("retry", () -> !shelf.busy && !shelf.importing && shelf.books.size() == 3, 8000);
    ui(
        () -> {
          shelf.loadBooks();
          check(shelf.books.size() == 3, "unexpected import count");
          boolean same = false;
          for (ShelfActivity.Book item : shelf.books) if (item.id.equals(first[0])) same = true;
          check(same, "original replaced");
        });
    pass(
        "retry",
        "PASS one valid + one blank, retry only failed, 3 shelf records, first ID unchanged");
    snap(shelf, "import");
    ui(
        () -> {
          shelf.setManage(true);
          shelf.toggleBook(book);
          shelf.search.setText("山中小河");
          check(shelf.selectedBooks.isEmpty(), "hidden checked");
          shelf.selectAll.performClick();
          check(
              shelf.selectedBooks.size() == 1 && shelf.selectedBooks.contains(first[0]),
              "visible selection");
          shelf.confirmRemove();
        });
    waitForIdleSync();
    ui(
        () -> {
          ViewGroup root = (ViewGroup) shelf.removeDialog.getWindow().getDecorView();
          CheckBox box = box(root);
          check(box != null && !box.isChecked(), "unexpected purge default");
          box.performClick();
          shelf.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
    await(
        "purge",
        () ->
            shelf.books.size() == 2 && !app.getFileStreamPath(LibraryFiles.book(first[0])).exists(),
        6000);
    check(
        a.exists() && b.exists() && app.getFileStreamPath(LibraryFiles.book(id)).exists(),
        "purge affected originals or hidden");
    pass("purge", "PASS only visible QA copy removed; both sources and hidden sample retained");
  }

  CheckBox box(View v) {
    if (v instanceof CheckBox) return (CheckBox) v;
    if (v instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
        CheckBox child = box(((ViewGroup) v).getChildAt(i));
        if (child != null) return child;
      }
    return null;
  }

  void testKey() throws Exception {
    ui(() -> reader.goTo(230, false));
    begin();
    pause();
    check(reader.hasWindowFocus(), "unexpected window");
    sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
    await(
        "real key returned shelf",
        () ->
            shelf.hasWindowFocus()
                && reader.isFinishing()
                && PlaybackService.host == null
                && PlaybackService.active == null,
        6500);
    pass("androidBack", "PASS KEYCODE_BACK ended session");
    snap(shelf, "cue");
    open(2);
    await("audio from later position", () -> active() && reader.latestHighlightEnd > 0, 12000);
    check(Math.abs(reader.position - cue) < 25, "cue changed");
    pass(
        "laterAudio",
        "PASS resumed="
            + reader.position
            + " expected="
            + cue
            + " percent="
            + prefs.getInt("audioPercent", -1));
    pause();
    back(true);
  }

  void powerKey(int code) throws Exception {
    try (InputStream out =
        new ParcelFileDescriptor.AutoCloseInputStream(
            getUiAutomation().executeShellCommand("input keyevent " + code))) {
      while (out.read() != -1) {}
    }
  }

  void testScreen() throws Exception {
    begin();
    ui(() -> reader.top.getChildAt(0).performClick());
    await("background audio", () -> shelf.hasWindowFocus() && active(), 5000);
    int p = reader.position;
    await("shelf background progress", () -> active() && reader.position > p, 10000);
    pass("shelfPlayback", "PASS " + p + " to " + reader.position);
    PowerManager pm = app.getSystemService(PowerManager.class);
    check(shelf.hasWindowFocus(), "not QA in foreground");
    boolean sent = false;
    try {
      sent = true;
      powerKey(223);
      await("screen off", () -> !pm.isInteractive(), 4500);
      int prev = reader.position;
      String positions = "" + prev;
      long start = SystemClock.elapsedRealtime();
      for (int i = 0; i < 6; i++) {
        Thread.sleep(6000);
        check(!pm.isInteractive(), "screen turned on");
        ui(() -> check(active(), "playback, foreground service or media state lost"));
        pass(
            "sample" + (i + 1),
            "elapsed="
                + (SystemClock.elapsedRealtime() - start)
                + "ms keyguard="
                + app.getSystemService(KeyguardManager.class).isKeyguardLocked()
                + " interactive="
                + pm.isInteractive()
                + " position="
                + reader.position
                + " startupWake="
                + PlaybackService.active.wake.isHeld()
                + " activeAudio="
                + app.getSystemService(AudioManager.class).isMusicActive());
        int next = reader.position;
        check(next > prev, "stalled at " + prev);
        prev = next;
        positions += " > " + prev;
      }
      pass("off", "PASS " + (SystemClock.elapsedRealtime() - start) + "ms positions " + positions);
      android.media.session.MediaController.TransportControls media =
          PlaybackService.active.session.getController().getTransportControls();
      media.pause();
      await(
          "lock pause",
          () ->
              !reader.playing
                  && !PlaybackService.active.foreground
                  && !PlaybackService.active.wake.isHeld(),
          5000);
      int at = reader.position;
      Thread.sleep(1400);
      check(reader.position == at && !pm.isInteractive(), "did not hold pause");
      pass("mediaPause", "PASS cue=" + at + " wake=false");
      media.play();
      await(
          "screen off resume",
          () -> active() && reader.position > at && !pm.isInteractive(),
          12000);
      pass(
          "mediaPlay",
          "PASS cue=" + reader.position + " wake=" + PlaybackService.active.wake.isHeld());
      media.stop();
      await(
          "media stop",
          () -> !reader.playing && PlaybackService.host == null && PlaybackService.active == null,
          6000);
      pass("mediaStop", "PASS service closed");
    } finally {
      ui(
          () -> {
            if (reader != null && !reader.isDestroyed() && reader.playing) reader.stop();
          });
      if (sent && !pm.isInteractive()) powerKey(224);
    }
  }

  ListView visibleList(View v) {
    if (v instanceof ListView && v.isShown()) return (ListView) v;
    if (v instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
        ListView found = visibleList(((ViewGroup) v).getChildAt(i));
        if (found != null) return found;
      }
    return null;
  }

  ListView currentList() {
    for (View v : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
      ListView list = visibleList(v);
      if (list != null) return list;
    }
    return null;
  }

  long down;

  void drag(int action, float fraction) {
    SeekBar slider = reader.seek;
    if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis();
    float x =
        slider.getPaddingLeft()
            + fraction * (slider.getWidth() - slider.getPaddingLeft() - slider.getPaddingRight());
    MotionEvent event =
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, slider.getHeight() / 2f, 0);
    try {
      slider.dispatchTouchEvent(event);
    } finally {
      event.recycle();
    }
  }

  void test220() throws Exception {
    ui(
        () -> {
          reader.goTo(300, false);
          reader.readingAnchor = reader.chapters.get(1).start + 10;
          reader.save(true);
        });
    begin();
    pause();
    int before = cue;
    int anchor = reader.readingAnchor;
    check(prefs.getInt("pausedPosition", -1) == before, "missing pause record");
    prefs.edit().putLong("pausedAt", System.currentTimeMillis() - 360000).commit();
    ui(
        () -> {
          reader.play.performClick();
          check(
              reader.position < before && reader.chapter == 0 && reader.position > before - 85,
              "rewind failed " + reader.position);
          check(reader.readingAnchor == anchor, "lost reading anchor");
          pass(
              "smart",
              "PASS simulated pause 6min, cue "
                  + before
                  + " to "
                  + reader.position
                  + " anchor="
                  + anchor);
        });
    await("audio resumed", () -> active() && reader.latestHighlightEnd > 0, 13000);
    pause();
    int shortAt = cue;
    ui(
        () -> {
          reader.play.performClick();
          check(reader.position == shortAt, "short rewind");
        });
    await("quick play", () -> active() && reader.latestHighlightEnd > 0, 13000);
    pause();
    pass("quick", "PASS short pause unchanged " + shortAt);
    ui(
        () -> {
          reader.tools.setTimer(17, 0);
          reader.tools.setTimer(0, 0);
          check(!reader.tools.timer.active(), "cancel");
          reader.timerButton.performClick();
        });
    await("timer menu", () -> currentList() != null && currentList().getChildCount() > 0, 4000);
    ui(
        () -> {
          ListView list = currentList();
          check(list.getAdapter().getItem(0).toString().contains("17"), "repeat option");
          list.performItemClick(list.getChildAt(0), 0, 0);
        });
    await("timer selected", () -> reader.tools.timer.active() && reader.hasWindowFocus(), 4000);
    check(
        Math.abs(reader.tools.timer.deadline - SystemClock.elapsedRealtime() - 1020000) < 4000,
        "wrong timer");
    pass("timer", "PASS 17 minute preset restarted from menu, not automatic");
    ui(
        () -> {
          reader.tools.setTimer(0, 0);
          reader.night = true;
          reader.theme();
          reader.highlight(reader.position, reader.position + 5);
        });
    snap(reader, "night");
    int start = reader.position;
    ui(
        () -> {
          drag(MotionEvent.ACTION_DOWN, .2f);
          drag(MotionEvent.ACTION_MOVE, .77f);
        });
    await("preview", () -> reader.seeking && reader.seekPreview.isShown(), 3000);
    snap(reader, "preview");
    ui(
        () -> {
          String preview = reader.seekPreview.getText().toString();
          check(
              preview.contains("77%") && preview.contains("清晨") && reader.position == start,
              "preview " + preview);
          drag(MotionEvent.ACTION_CANCEL, .77f);
          check(
              !reader.seeking && reader.position == start && reader.readingAnchor == anchor,
              "cancel");
          drag(MotionEvent.ACTION_DOWN, .2f);
          drag(MotionEvent.ACTION_MOVE, .77f);
          drag(MotionEvent.ACTION_UP, .77f);
          check(
              reader.position > start
                  && !reader.seeking
                  && !reader.playing
                  && reader.readingAnchor == anchor,
              "seek");
          pass(
              "seek", "PASS preview=" + preview + " cancel=" + start + " final=" + reader.position);
          reader.directory();
        });
    await(
        "chapter list",
        () -> reader.chapterPicker != null && reader.chapterPicker.list.getChildCount() > 0,
        4000);
    ui(
        () -> {
          reader.chapterPicker.search.setText("湖边");
          check(reader.chapterPicker.visible.size() == 1, "filter");
          TextView locate = locateButton(reader.chapterPicker.panel);
          check(locate != null && locate.performClick(), "locate button");
          check(reader.chapterPicker.visible.size() == 2, "restore list");
          reader.chapterPicker.dismiss();
        });
    await("reader again", () -> reader.hasWindowFocus(), 3000);
    pass("directory", "PASS filter reset by locate action");
    ui(() -> reader.tools.marks("history"));
    await("history", () -> currentList() != null && currentList().getChildCount() > 0, 5000);
    ui(
        () -> {
          ListView list = currentList();
          list.performItemClick(list.getChildAt(0), 0, 0);
        });
    await("history resumes", () -> active() && reader.hasWindowFocus(), 11000);
    ui(
        () -> {
          check(reader.readingAnchor == anchor, "history changed reading position");
          reader.top.getChildAt(0).performClick();
        });
    await(
        "playing card",
        () -> shelf.hasWindowFocus() && shelf.recentLabel.getText().toString().contains("正在朗读"),
        5000);
    snap(shelf, "playing");
    PlaybackService.active.session.getController().getTransportControls().pause();
    await(
        "card paused",
        () -> !reader.playing && !shelf.recentLabel.getText().toString().contains("正在朗读"),
        5000);
    pass(
        "history",
        "PASS actual speech, shelf shows active then paused, second chapter anchor retained");
  }

  TextView locateButton(View view) {
    if (view instanceof TextView && "定位当前章".contentEquals(((TextView) view).getText()))
      return (TextView) view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        TextView found = locateButton(((ViewGroup) view).getChildAt(i));
        if (found != null) return found;
      }
    return null;
  }

  void bench(int count) throws Exception {
    org.json.JSONArray rows = new org.json.JSONArray();
    for (int i = 0; i < count; i++) {
      String key = new java.util.UUID(20261214L, i).toString();
      rows.put(
          new org.json.JSONObject()
              .put("id", key)
              .put("name", "听书 Book " + i + " 风吹过山林")
              .put("source", "content://honor-qa/library/" + key)
              .put("size", 314159)
              .put("date", count - i));
    }
    SharedPreferences lib = app.getSharedPreferences("shelf", 0);
    String json = rows.toString();
    if (!mode.startsWith("repeat") && !json.equals(lib.getString("books", ""))) {
      check(
          lib.edit().clear().putString("books", json).putString("lastBook", "").commit(),
          "seed failed");
    }
    long start = SystemClock.elapsedRealtimeNanos();
    shelf =
        (ShelfActivity)
            startActivitySync(
                new Intent(app, ShelfActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    await(
        "shelf ready",
        () -> shelf.hasWindowFocus() && shelf.grid != null && shelf.grid.books.size() == count,
        10000);
    waitForIdleSync();
    double launch = (SystemClock.elapsedRealtimeNanos() - start) / 1e6;
    LibraryDb.io.submit(() -> {}).get();
    waitForIdleSync();
    long[] render = new long[25], filter = new long[25], select = new long[25];
    String[] terms = {"Bo", "Book 2", "Book 23", "Book 23999", ""};
    for (int i = -5; i < 25; i++) {
      int j = Math.max(0, i);
      String term = terms[(i + 5) % 5];
      ui(
          () -> {
            long a = System.nanoTime();
            shelf.renderShelf();
            long b = System.nanoTime();
            shelf.search.setText(term);
            long c = System.nanoTime();
            render[j] = b - a;
            filter[j] = c - b;
            check(!term.isEmpty() || shelf.grid.books.size() == count, "reset");
            check(!term.endsWith("23999") || shelf.grid.books.isEmpty(), "no result");
          });
    }
    ui(
        () -> {
          shelf.importPage();
          for (int i = 0; i < count; i++) {
            ShelfActivity.Book b = shelf.books.get(i);
            shelf.files.add(
                new ShelfActivity.Entry(android.net.Uri.parse(b.source), b.name, b.size, b.date));
          }
        });
    for (int i = -5; i < 25; i++) {
      int j = Math.max(0, i);
      ui(
          () -> {
            long a = System.nanoTime();
            shelf.search.setText(terms[j % 5]);
            select[j] = System.nanoTime() - a;
          });
    }
    waitForIdleSync();
    Runtime.getRuntime().gc();
    Thread.sleep(180);
    Runtime rt = Runtime.getRuntime();
    pass(
        "bench" + count,
        String.format(
            java.util.Locale.US,
            "launch=%.1fms render=%s edit=%s importSearch=%s heap=%.1fMiB",
            launch,
            stats(render),
            stats(filter),
            stats(select),
            (rt.totalMemory() - rt.freeMemory()) / 1048576.));
  }

  String stats(long[] v) {
    java.util.Arrays.sort(v);
    return String.format(java.util.Locale.US, "%.3f/%.3fms", v[12] / 1e6, v[23] / 1e6);
  }

  void covers() throws Exception {
    org.json.JSONArray rows = new org.json.JSONArray();
    Bitmap sample = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888);
    for (int i = 0; i < 20; i++) {
      String id = "art" + i;
      rows.put(
          new org.json.JSONObject()
              .put("id", id)
              .put("name", "封面" + i)
              .put("source", "content://honor-qa/" + i));
      sample.eraseColor(Color.rgb(20, 10 * i, 90));
      try (FileOutputStream out = app.openFileOutput("cover_" + id + ".jpg", 0)) {
        sample.compress(Bitmap.CompressFormat.JPEG, 90, out);
      }
    }
    sample.recycle();
    check(
        app.getSharedPreferences("shelf", 0)
            .edit()
            .putString("books", rows.toString())
            .putString("lastBook", "")
            .commit(),
        "seed failed");
    shelf =
        (ShelfActivity)
            startActivitySync(
                new Intent(app, ShelfActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    await(
        "covers ready",
        () -> shelf.hasWindowFocus() && shelf.grid != null && shelf.grid.books.size() == 20,
        8000);
    ShelfGrid.Cell[] holders = new ShelfGrid.Cell[20];
    ui(
        () -> {
          for (int i = 0; i < holders.length; i++) {
            holders[i] = shelf.grid.onCreateViewHolder(shelf.area, 0);
            shelf.grid.onBindViewHolder(holders[i], i + 1);
          }
        });
    await(
        "all decoded",
        () -> {
          for (ShelfGrid.Cell holder : holders) if (holder.art.getDrawable() == null) return false;
          return true;
        },
        10000);
    ui(
        () -> {
          try {
            Object cache = ShelfGrid.class.getDeclaredField("covers").get(shelf.grid);
            boolean legacy = cache instanceof android.util.LruCache;
            if (!legacy) cache = cache.getClass().getDeclaredField("images").get(cache);
            android.util.LruCache<?, ?> lru = (android.util.LruCache<?, ?>) cache;
            long bytes = 0;
            for (Object image : lru.snapshot().values())
              bytes += ((Bitmap) image).getAllocationByteCount();
            if (!legacy) check(bytes <= 8388608 && bytes > 0, "LRU budget");
            pass(
                "covers",
                "20 images 640x640 cacheBytes=" + bytes + " entries=" + lru.snapshot().size());
            if (!legacy) {
              for (ShelfGrid.Cell h : holders) shelf.grid.onViewRecycled(h);
              for (ShelfGrid.Cell h : holders) check(h.art.getDrawable() == null, "recycled art");
              shelf.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
              check(lru.size() == 0, "trim did not clear cache");
              pass("trim", "recycle and trim PASS");
            }
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        });
  }

  TextView findLabel(View view, String label) {
    if (view instanceof TextView
        && label.contentEquals(((TextView) view).getText())
        && view.isShown()) return (TextView) view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        TextView item = findLabel(((ViewGroup) view).getChildAt(i), label);
        if (item != null) return item;
      }
    return null;
  }

  TextView speedDone() {
    for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
      if (root == reader.getWindow().getDecorView() || !root.hasWindowFocus()) continue;
      TextView btn = findLabel(root, reader.getString(R.string.ui_11));
      if (btn != null) return btn;
    }
    return null;
  }

  void timedPause() throws Exception {
    begin();
    ui(
        () -> {
          reader.tools.setTimer(1, 0);
          reader.tools.timer.deadline = SystemClock.elapsedRealtime() + 1750;
          reader.chooseSpeed();
        });
    await("speed open", () -> speedDone() != null && !reader.playing, 4000);
    await("speed timer elapsed", () -> !reader.tools.timer.active(), 4600);
    ui(() -> check(speedDone().performClick(), "dismiss speed"));
    await("dialog closed", () -> reader.hasWindowFocus(), 4000);
    Thread.sleep(700);
    ui(
        () ->
            check(
                !reader.playing && !active() && PlaybackService.reader() == null,
                "speed automatically resumed"));
    pass("speedDeadline", "PASS 1.75s test deadline elapsed while adjusting speed; still paused");
    begin();
    ui(
        () -> {
          reader.readingPrefs.edit().putBoolean("fade", true).apply();
          reader.tools.setTimer(1, 0);
          reader.tools.timer.deadline = SystemClock.elapsedRealtime() + 12000;
        });
    await("fade active", () -> reader.system.gain < 0.5f && reader.system.gain > 0f, 2000);
    ui(() -> reader.tools.setTimer(0, 0));
    await("gain reset", () -> reader.system.gain == 1f && active(), 2000);
    pass("fadeCancel", "PASS manual play and cancel fade restored gain");
    ui(
        () -> {
          reader.tools.setTimer(1, 0);
          reader.tools.timer.deadline = SystemClock.elapsedRealtime() + 4200;
          reader.onBackPressed();
        });
    await(
        "playing on shelf",
        () ->
            shelf.hasWindowFocus()
                && active()
                && PlaybackBubble.instance.view != null
                && PlaybackBubble.instance.view.playing,
        3000);
    long deadline = reader.tools.timer.deadline;
    await(
        "background timed pause",
        () ->
            !reader.playing
                && !reader.tools.timer.active()
                && reader.system.gain == 1f
                && !PlaybackService.active.foreground
                && !PlaybackBubble.instance.view.playing
                && !shelf.grid.isPlaying(book),
        6500);
    long late = SystemClock.elapsedRealtime() - deadline;
    check(late >= 0 && late < 1400, "timing " + late);
    pass(
        "backgroundDeadline",
        "PASS hidden reader, 4.2s deadline, observed after "
            + late
            + "ms, service parked, gain reset, badge paused");
  }

  public void onStart() {
    boolean ok = false;
    try {
      app = getTargetContext();
      check("com.voicetxt.reader.qa230".equals(app.getPackageName()), "isolated package required");
      check(!app.getSystemService(KeyguardManager.class).isKeyguardLocked(), "unlock phone first");
      if (mode.startsWith("bench")) bench(Integer.parseInt(mode.substring(5)));
      else if (mode.startsWith("repeat")) bench(Integer.parseInt(mode.substring(6)));
      else if (mode.equals("covers")) covers();
      else {
        seed();
        if ("import".equals(mode)) testImport();
        else {
          open(0);
          if ("experience".equals(mode)) test220();
          else if ("timer230".equals(mode)) timedPause();
          else if ("guard".equals(mode)) test211();
          else if ("screen".equals(mode)) testScreen();
          else if ("key".equals(mode)) testKey();
          else testReader();
        }
      }
      ok = true;
      results.putString("result", "PASS " + mode);
    } catch (Throwable t) {
      results.putString("failure", android.util.Log.getStackTraceString(t));
      if (reader != null)
        results.putString(
            "state",
            "status="
                + reader.latestStatus
                + " position="
                + reader.position
                + " manual="
                + reader.manualView
                + " playing="
                + reader.playing
                + " chapter="
                + reader.chapter
                + " rendered="
                + reader.renderedChapter);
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
