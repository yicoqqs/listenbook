package com.voicetxt.reader;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.text.style.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

final class ReaderTools {
  final MainActivity a;
  final SleepPlan timer = new SleepPlan();
  long lastTick;
  final Handler handler = new Handler(Looper.getMainLooper());
  Future<?> search;
  AudioExport export;
  boolean sounding;
  private float lastGain = 1f;

  ReaderTools(MainActivity a) {
    this.a = a;
  }

  String t(String z, String e) {
    return Ui.t(a, z, e);
  }

  SharedPreferences prefs() {
    return a.readingPrefs;
  }

  int preparedChapter = -1;

  void autoCache() {
    if (!prefs().getBoolean("chargeOnly", false)
        || exporting()
        || a.playing
        || a.destroyed
        || !a.readerVisible
        || a.chapter + 1 >= a.chapters.size()
        || a.system == null
        || !a.system.initialized
        || preparedChapter == a.chapter
        || !a.getSystemService(BatteryManager.class).isCharging()) return;
    preparedChapter = a.chapter;
    export = new AudioExport(a);
    export.automatic = true;
    export.count = 1;
    export.write(null);
  }

  void started() {
    handler.removeCallbacks(pausedCountdown);
    sounding = false;
    lastTick = 0;
    handler.removeCallbacks(tick);
    handler.post(tick);
    LibraryDb.record(a, "history", a.position, "");
  }

  void count() {
    long now = SystemClock.elapsedRealtime();
    if (lastTick > 0 && sounding) {
      long elapsed = now - lastTick;
      a.prefs
          .edit()
          .putLong("listened", a.prefs.getLong("listened", 0) + elapsed)
          .putLong("lastTime", System.currentTimeMillis())
          .putString("lastVoice", a.voiceLanguage())
          .apply();
      prefs().edit().putLong("listened", prefs().getLong("listened", 0) + elapsed).apply();
    }
    lastTick = now;
  }

  void soundStarted() {
    if (!sounding) {
      lastTick = SystemClock.elapsedRealtime();
      sounding = true;
    }
  }

  void stopped() {
    count();
    sounding = false;
    handler.removeCallbacks(tick);
    if (a.system != null) a.system.gain = 1f;
    lastGain = 1f;
    updateLabel();
    if (timer.deadline > 0) {
      handler.removeCallbacks(pausedCountdown);
      handler.post(pausedCountdown);
    }
  }

  void destroy() {
    handler.removeCallbacksAndMessages(null);
    if (search != null) search.cancel(true);
    if (export != null) export.cancel();
  }

  boolean exporting() {
    return export != null && export.running;
  }

  void expire() {
    timer.clear();
    a.stop(false);
    if (PlaybackService.owner == a && PlaybackService.active != null) PlaybackService.active.parkPaused();
    a.setReaderStatus(t("定时结束，已保存进度", "Timer ended. Position saved."));
    updateLabel();
  }

  String timerLabel() {
    if (timer.deadline != 0)
      return Ui.duration(Math.max(0, timer.deadline - SystemClock.elapsedRealtime()));
    if (timer.stopBefore >= 0) return Math.max(1, timer.stopBefore - a.chapter) + t(" 章", " ch.");
    return t("定时", "Timer");
  }

  void updateLabel() {
    handler.removeCallbacks(pausedCountdown);
    if (a.readerVisible && !a.playing && !a.returningPlayback && !a.autoPlay
        && !a.destroyed && !a.readerClosed && timer.deadline > 0) {
      long now = SystemClock.elapsedRealtime();
      timer.clearElapsedDeadline(now);
      if (timer.deadline > 0) handler.postDelayed(pausedCountdown,
          Math.min(1000L, timer.deadline - now));
    }
    if (a.timerButton != null) {
      String label = timerLabel();
      if (!label.contentEquals(a.timerButton.getText())) a.timerButton.setText(label);
    }
  }

  void visibilityChanged() {
    if (!a.readerVisible) handler.removeCallbacks(pausedCountdown);
    if (a.playing && timer.deadline > 0) {
      handler.removeCallbacks(tick);
      handler.post(tick);
    }
  }

  static void setGain(SystemSpeaker system, OfflineSpeaker offline, float gain) {
    if (system != null) system.gain = gain;
    android.media.AudioTrack track = offline == null ? null : offline.track;
    if (track != null) {
      try {
        track.setVolume(gain);
      } catch (IllegalStateException released) {
        // The audio worker may have closed this track between lookup and setVolume.
      }
    }
  }

  private final Runnable pausedCountdown = this::updateLabel;

  final Runnable tick =
      new Runnable() {
        public void run() {
          if (!a.playing || a.destroyed) return;
          long now = SystemClock.elapsedRealtime();
          if (timer.expired(now, a.chapter)) {
            expire();
            return;
          }
          if (now - lastTick >= SleepPlan.COUNT_INTERVAL) count();
          if (a.readerVisible && timer.active()) updateLabel();
          boolean fade = timer.deadline > 0 && prefs().getBoolean("fade", true);
          float gain = timer.gain(now, fade);
          if (gain < 1f || lastGain < 1f) setGain(a.system, a.offline, gain);
          lastGain = gain;
          long delay = timer.nextCheck(now, a.readerVisible, fade);
          if (sounding) delay = Math.min(delay, Math.max(1L, lastTick + SleepPlan.COUNT_INTERVAL - now));
          handler.postDelayed(this, delay);
        }
      };

  void timerMenu() {
    timerMenu(a);
  }

  void timerMenu(Activity host) {
    updateLabel();
    int last = prefs().getInt("lastTimer", 0);
    List<String> labels = new ArrayList<>();
    List<Runnable> actions = new ArrayList<>();
    if (SleepPlan.validChoice(last)) {
      labels.add(host.getString(R.string.timer_again, timerChoice(last)));
      actions.add(() -> useTimer(last));
    }
    if (timer.active()) {
      labels.add(host.getString(R.string.timer_cancel));
      actions.add(() -> setTimer(0, 0));
    }
    for (int minutes : new int[] {10, 15, 30, 45, 60}) {
      if (minutes == last) continue;
      labels.add(timerChoice(minutes));
      actions.add(() -> useTimer(minutes));
    }
    labels.add(host.getString(R.string.timer_custom));
    actions.add(() -> Ui.input(host, host.getString(R.string.timer_custom),
        last > 0 && last <= 1440 ? String.valueOf(last) : "30", "1–1440", false, x -> {
          try {
            int n = Integer.parseInt(x.trim());
            if (n < 1 || n > 1440) throw new NumberFormatException();
            setTimer(n, 0);
          } catch (NumberFormatException e) {
            a.toast("1–1440 min");
          }
        }));
    for (int chapters : new int[] {1, 2, 3, 5}) {
      if (-chapters == last) continue;
      labels.add(timerChoice(-chapters));
      actions.add(() -> useTimer(-chapters));
    }
    labels.add(host.getString(R.string.timer_fade) + (prefs().getBoolean("fade", true) ? " ✓" : ""));
    actions.add(() -> {
      prefs().edit().putBoolean("fade", !prefs().getBoolean("fade", true)).apply();
      visibilityChanged();
      timerMenu(host);
    });
    Ui.menu(host, host.getString(R.string.timer_title) + (timer.active() ? " · " + timerLabel() : ""),
        labels.toArray(new String[0]), i -> actions.get(i).run());
  }

  private String timerChoice(int choice) {
    if (choice > 0) return a.getString(R.string.timer_minutes, choice);
    if (choice == -1) return a.getString(R.string.timer_chapter_end);
    return a.getString(R.string.timer_chapters, -choice);
  }

  private void useTimer(int choice) {
    setTimer(Math.max(0, choice), Math.max(0, -choice));
  }

  void setTimer(int minutes, int chapters) {
    if (a.destroyed || a.readerClosed) return;
    int choice = chapters > 0 ? -chapters : minutes;
    if (SleepPlan.validChoice(choice)) prefs().edit().putInt("lastTimer", choice).apply();
    boolean refresh = a.playing && (timer.stopBefore >= 0 || chapters > 0);
    timer.clear();
    if (minutes > 0) timer.minutes(SystemClock.elapsedRealtime(), minutes);
    if (chapters > 0) timer.chapters(a.chapter, chapters);
    if (refresh) {
      a.stop(false);
      a.startReading();
    }
    if (a.playing) {
      handler.removeCallbacks(tick);
      handler.post(tick);
    }
    updateLabel();
  }

  int visibleOffset() {
    if (a.renderedChapter < 0
        || a.renderedChapter >= a.chapters.size()
        || a.content.getLayout() == null) return a.readingAnchor >= 0 ? a.readingAnchor : a.position;
    Layout l = a.content.getLayout();
    int y = Math.max(0, a.scroll.getScrollY() - a.content.getTop() - a.content.getPaddingTop());
    return Math.min(
        a.text.length() - 1,
        a.chapters.get(a.renderedChapter).start + l.getLineStart(l.getLineForVertical(y)));
  }

  void restoreView() {
    a.content.post(
        () -> {
          if (a.destroyed
              || !a.manualView
              || a.playing
              || a.renderedChapter < 0
              || a.content.getLayout() == null) return;
          int at = a.readingAnchor - a.chapters.get(a.renderedChapter).start;
          if (at >= 0 && at < a.content.length()) {
            Layout l = a.content.getLayout();
            a.scroll.endManualMotion();
            a.scroll.scrollTo(
                0, a.content.getTop() + a.content.getPaddingTop() + l.getLineTop(l.getLineForOffset(at)));
          }
        });
  }

  void skip(int seconds) {
    if (a.chapters.isEmpty()) return;
    int ch = a.chapter;
    MainActivity.Chapter c = a.chapters.get(ch);
    long millis = ReadingMediaState.estimateDuration(a.text, c.start, c.end, a.rate);
    long target =
        Math.round(ChapterProgress.fraction(a.position, c.start, c.end) * millis) + seconds * 1000L;
    while (target < 0 && ch > 0) {
      c = a.chapters.get(--ch);
      millis = ReadingMediaState.estimateDuration(a.text, c.start, c.end, a.rate);
      target += millis;
    }
    while (target >= millis && ch + 1 < a.chapters.size()) {
      target -= millis;
      c = a.chapters.get(++ch);
      millis = ReadingMediaState.estimateDuration(a.text, c.start, c.end, a.rate);
    }
    int from = a.position;
    boolean playing = a.playing;
    int wanted = ChapterProgress.position((float) target / millis, c.start, c.end);
    int at = ChapterProgress.skipOffset(a.text, from, wanted, c.start, c.end, seconds > 0);
    a.goTo(at, playing, true);
  }

  private void groupedMenu(String[] labels, IntConsumer select) {
    ScrollView scroll = new ScrollView(a);
    LinearLayout panel = new LinearLayout(a);
    panel.setOrientation(LinearLayout.VERTICAL);
    panel.setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(8));
    scroll.addView(panel);
    AlertDialog dialog = new AlertDialog.Builder(a).setTitle(a.book)
        .setView(scroll).setNegativeButton(android.R.string.cancel, null).create();
    int[] sections = {R.string.menu_reading, R.string.menu_listening, R.string.menu_tools};
    int[][] groups = {{0, 1, 2, 5}, {3, 4, 6, 7}, {8, 9, 10, 11}};
    boolean large = a.getResources().getConfiguration().fontScale >= 1.3f;
    for (int g = 0; g < groups.length; g++) {
      TextView header = a.label(a.getString(sections[g]), 14, a.RED);
      header.setTypeface(null, Typeface.BOLD);
      header.setPadding(a.dp(6), a.dp(10), 0, a.dp(3));
      if (Build.VERSION.SDK_INT >= 28) header.setAccessibilityHeading(true);
      panel.addView(header);
      LinearLayout row = null;
      for (int j = 0; j < groups[g].length; j++) {
        if (large || j % 2 == 0) {
          row = a.row();
          panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        int key = groups[g][j];
        TextView action = a.action(labels[key], 15, a.INK, row);
        action.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        action.setMaxLines(4);
        action.setOnClickListener(v -> {
          dialog.dismiss();
          select.accept(key);
        });
      }
    }
    dialog.show();
  }

  void menu() {
    if (a.chapters.isEmpty() || a.isFinishing() || a.isDestroyed()) return;
    groupedMenu(
        new String[] {
          t("添加书签", "Add bookmark"),
          t("我的书签", "Bookmarks"),
          t("全文搜索", "Search in book"),
          t("听书历史", "History"),
          t("从屏幕首行朗读", "Listen from visible text"),
          t("排版和主题", "Appearance"),
          t("多角色朗读", "Character voices"),
          t("朗读过滤和读音", "Speech rules"),
          t("缓存与导出音频", "Prepare or export audio"),
          t("电视显示设置", "TV display"),
          t("回到开头", "Start over"),
          t("听书统计", "Listening time")
        },
        i -> {
          switch (i) {
            case 0:
              int offset = a.manualView ? visibleOffset() : a.position;
              Ui.input(
                  a,
                  t("书签备注", "Bookmark note"),
                  "",
                  t("留空使用原文", "Leave blank for excerpt"),
                  false,
                  x -> {
                    LibraryDb.record(a, "bookmark", offset, x);
                    a.toast(t("已添加书签", "Bookmark added"));
                  });
              break;
            case 1:
              marks("bookmark");
              break;
            case 2:
              Ui.input(
                  a, t("全文搜索", "Search in book"), "", t("输入关键词", "Keyword"), false, this::find);
              break;
            case 3:
              marks("history");
              break;
            case 4:
              a.goTo(visibleOffset(), true);
              break;
            case 5:
              AppSettings.style(a, this::applyStyle);
              break;
            case 6:
              roles();
              break;
            case 7:
              AppSettings.rules(a, this::restart);
              break;
            case 8:
              if (!exporting()) export = new AudioExport(a);
              export.menu();
              break;
            case 9:
              AppSettings.tv(a, this::restart);
              break;
            case 10:
              Ui.confirm(
                  a,
                  a.book,
                  t("回到第一章？当前位置会存入历史。", "Return to chapter one? Your place is saved in history."),
                  () -> a.jump(0));
              break;
            case 11:
              new AlertDialog.Builder(a)
                  .setTitle(a.book)
                  .setMessage(
                      t("累计收听  ", "Listened  ")
                          + Ui.duration(a.prefs.getLong("listened", 0))
                          + "\n"
                          + a.chapterName(a.chapters.get(a.chapter)))
                  .setPositiveButton(android.R.string.ok, null)
                  .show();
              break;
          }
        });
  }

  void marks(String kind) {
    boolean history = kind.equals("history");
    LibraryDb.io.execute(
        () -> {
          LibraryDb.Queries dao = LibraryDb.get(a).query();
          List<LibraryDb.Mark> entries = dao.list(a.bookFile, kind);
          a.runOnUiThread(
              () -> {
                if (a.destroyed || a.readerClosed) return;
                if (entries.isEmpty()) {
                  a.toast(t("暂无记录", "No entries"));
                  return;
                }
                if (history) showHistory(entries, dao);
                else Ui.menu(
                    a,
                    t("书签", "Bookmarks"),
                    markLabels(entries),
                    j -> {
                      LibraryDb.Mark entry = entries.get(j);
                      Ui.menu(
                          a,
                          entry.note,
                          new String[] {
                            t("跳转", "Go to"),
                            t("从这里听", "Listen from here"),
                            t("删除记录", "Remove entry")
                          },
                          k -> {
                            if (k == 2) LibraryDb.io.execute(() -> dao.remove(entry.id));
                            else a.goTo(entry.offset, k == 1 || a.playing);
                          });
                    });
              });
        });
  }

  private String[] markLabels(List<LibraryDb.Mark> entries) {
    String[] labels = new String[entries.size()];
    for (int i = 0; i < labels.length; i++) {
      LibraryDb.Mark entry = entries.get(i);
      int chapter = a.chapterAt(entry.offset);
      String section = a.chapters.isEmpty() ? "" : "  ·  " + a.chapterName(a.chapters.get(chapter));
      labels[i] = android.text.format.DateFormat.format("MM-dd HH:mm", entry.time)
          + "  ·  " + (100L * entry.offset / Math.max(1, a.text.length())) + "%" + section
          + "\n" + entry.note;
    }
    return labels;
  }

  private void showHistory(List<LibraryDb.Mark> entries, LibraryDb.Queries dao) {
    // Consecutive pause/start events often carry the same cue. Group them only for display.
    List<LibraryDb.Mark> rows = new ArrayList<>();
    for (LibraryDb.Mark item : entries) {
      if (rows.isEmpty() || rows.get(rows.size() - 1).offset != item.offset) rows.add(item);
    }
    AlertDialog history = new AlertDialog.Builder(a)
        .setTitle(a.getString(R.string.history_listen))
        .setItems(markLabels(rows), (d, i) -> a.goTo(rows.get(i).offset, true, true))
        .setNegativeButton(android.R.string.cancel, null)
        .create();
    history.getListView().setOnItemLongClickListener((parent, v, i, id) -> {
      LibraryDb.Mark entry = rows.get(i);
      history.dismiss();
      Ui.menu(a, entry.note, new String[] {t("跳转", "Go to"), t("删除记录", "Remove entry")}, k -> {
        if (k == 0) a.goTo(entry.offset, a.playing, true);
        else LibraryDb.io.execute(() -> dao.remove(entry.id));
      });
      return true;
    });
    history.show();
  }

  void find(String word) {
    if (word.isEmpty()) return;
    if (search != null) search.cancel(true);
    final String text = a.text;
    search =
        LibraryDb.io.submit(
            () -> {
              List<Integer> hits = BookSearch.offsets(text, word, 500);
              List<String> rows = new ArrayList<>();
              int ch = 0;
              for (int at : hits) {
                if (Thread.currentThread().isInterrupted()) return;
                while (ch + 1 < a.chapters.size() && a.chapters.get(ch + 1).start <= at) ch++;
                rows.add(
                    a.chapterName(a.chapters.get(ch))
                        + "\n…"
                        + text.substring(
                                Math.max(0, at - 16),
                                Math.min(text.length(), at + word.length() + 24))
                            .replace('\n', ' ')
                        + "…");
              }
              a.runOnUiThread(
                  () -> {
                    if (hits.isEmpty()) a.toast(t("未找到匹配文字", "Nothing found"));
                    else
                      Ui.menu(
                          a,
                          word + " · " + hits.size() + (hits.size() == 500 ? "+" : ""),
                          rows.toArray(new String[0]),
                          i -> {
                            int offset = hits.get(i);
                            a.goTo(offset, a.playing);
                            a.highlight(offset, offset + word.length());
                          });
                  });
            });
  }

  void restart() {
    if (a.playing) {
      a.stop(false);
      a.startReading();
    }
  }

  boolean usable(String key) {
    return a.system.find(key) != null && SystemSpeaker.offlineUsable(a.system.find(key).voice)
        || VoicePackages.get(a).resolve(key, a.voiceLanguage()) != null;
  }

  boolean compatible(String key, String lang) {
    SystemSpeaker.Option opt = a.system.find(key);
    return opt != null
        ? SystemSpeaker.offlineUsable(opt.voice)
            && VoiceLanguages.matches(lang, opt.voice.getLocale())
        : VoicePackages.get(a).resolve(key, lang) != null;
  }

  void roles() {
    List<String> names =
        new ArrayList<>(
            Arrays.asList(
                t("自动识别对话", "Detect dialogue") + (prefs().getBoolean("roles", false) ? " ✓" : ""),
                t("旁白", "Narrator"),
                t("对话默认音色", "Dialogue"),
                t("添加角色", "Add character"),
                t("备用音色", "Fallback voice")));
    List<String> keys =
        new ArrayList<>(Arrays.asList("", "character:旁白", "character:对话", "", "fallback"));
    for (String k : prefs().getAll().keySet())
      if (k.startsWith("character:") && !keys.contains(k)) {
        keys.add(k);
        names.add(k.substring(10));
      }
    Ui.menu(
        a,
        t("按引号和说话人提示识别", "Match quotes and speaker cues"),
        names.toArray(new String[0]),
        i -> {
          if (i == 0) {
            boolean enable = !prefs().getBoolean("roles", false);
            prefs().edit().putBoolean("roles", enable).apply();
            restart();
            if (enable && !prefs().contains("character:对话")) pickVoice("character:对话");
            else roles();
          } else if (i == 3)
            Ui.input(
                a,
                t("角色姓名", "Character name"),
                "",
                t("如 李明", "Name"),
                false,
                name -> {
                  if (!name.isEmpty()) pickVoice("character:" + name);
                });
          else pickVoice(keys.get(i));
        });
  }

  void pickVoice(String key) {
    List<String> labels = new ArrayList<>(), keys = new ArrayList<>();
    labels.add(t("使用默认音色", "Use default"));
    keys.add("");
    for (SystemSpeaker.Option o : a.system.options)
      if (SystemSpeaker.offlineUsable(o.voice)
          && (key.equals("fallback")
              || VoiceLanguages.matches(a.voiceLanguage(), o.voice.getLocale()))) {
        labels.add(o.label);
        keys.add(o.key);
      }
    for (VoiceModel pack : VoicePackages.get(a).list(a.voiceLanguage()))
      for (int j = 0; j < pack.speakers; j++) {
        labels.add(pack.name + " · " + (j + 1) + " " + pack.speakerName(j));
        keys.add(pack.key(j));
      }
    int current = keys.indexOf(prefs().getString(key, ""));
    if (current >= 0) labels.set(current, "✓  " + labels.get(current));
    Ui.menu(
        a,
        t("选择音色", "Choose voice"),
        labels.toArray(new String[0]),
        i -> {
          SharedPreferences.Editor editor = prefs().edit();
          if (i == 0) editor.remove(key);
          else {
            editor.putString(key, keys.get(i));
            if (!key.equals("fallback")) editor.putBoolean("roles", true);
          }
          editor.apply();
          restart();
        });
  }

  void applyStyle() {
    if (a.content == null) return;
    if (prefs().getBoolean("autoDark", false))
      a.night = (a.getResources().getConfiguration().uiMode & 48) == 32;
    a.theme();
    int margin = a.dp(prefs().getInt("margin", 22));
    a.body.setPadding(margin, a.dp(12), margin, a.dp(16));
    a.content.setLineSpacing(a.dp(prefs().getInt("spacing", 8)), 1.08f);
    a.content.setTypeface(
        new Typeface[] {Typeface.DEFAULT, Typeface.SERIF, Typeface.MONOSPACE}
            [Math.floorMod(prefs().getInt("typeface", 0), 3)]);
    if (!a.night) a.root.setBackgroundColor(prefs().getInt("paper", Color.WHITE));
    paragraphs();
    a.updateScreenAwake();
    updateLabel();
    if (a.latestHighlightStart >= 0) a.highlight(a.latestHighlightStart, a.latestHighlightEnd);
  }

  void paragraphs() {
    int add = a.dp(prefs().getInt("paragraph", 4));
    if (add == 0 && !(a.content.getText() instanceof Spannable)) return;
    if (!(a.content.getText() instanceof Spannable))
      a.content.setText(a.content.getText(), TextView.BufferType.SPANNABLE);
    Spannable s = (Spannable) a.content.getText();
    for (Gap gap : s.getSpans(0, s.length(), Gap.class)) s.removeSpan(gap);
    if (add > 0)
      for (int i = 0; i < s.length(); i++)
        if (s.charAt(i) == '\n')
          s.setSpan(new Gap(add), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }

  static final class Gap implements LineHeightSpan {
    int size;

    Gap(int size) {
      this.size = size;
    }

    public void chooseHeight(
        CharSequence text, int start, int end, int spanStart, int v, Paint.FontMetricsInt fm) {
      fm.descent += size;
      fm.bottom += size;
    }
  }
}
