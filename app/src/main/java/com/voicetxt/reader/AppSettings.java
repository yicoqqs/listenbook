package com.voicetxt.reader;

import static com.voicetxt.reader.Ui.t;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;

final class AppSettings {
  static SharedPreferences settings(Activity a) {
    return a.getSharedPreferences("reading_settings", 0);
  }

  static void row(ModelManagerActivity a, LinearLayout box, String label, Runnable run) {
    TextView item = a.text(label + "  ›", 16, a.INK);
    item.setMinHeight(a.dp(52));
    item.setOnClickListener(v -> run.run());
    box.addView(item);
  }

  static void home(ModelManagerActivity a) {
    SharedPreferences p = settings(a);
    LinearLayout read = a.card();
    a.title(read, t(a, "阅读与播放", "Reading and audio"), 18);
    Switch resume = new Switch(a);
    resume.setText(R.string.smart_resume);
    resume.setTextColor(a.INK);
    resume.setTextSize(16);
    resume.setMinHeight(a.dp(48));
    resume.setSwitchPadding(a.dp(12));
    resume.setChecked(p.getBoolean("smartResume", true));
    resume.setOnCheckedChangeListener((view, enabled) ->
        p.edit().putBoolean("smartResume", enabled).apply());
    read.addView(resume, new LinearLayout.LayoutParams(-1, -2));
    TextView hint = a.text(a.getString(R.string.smart_resume_hint), 13, 0xff60646c);
    hint.setPadding(0, 0, 0, a.dp(6));
    read.addView(hint);
    row(
        a,
        read,
        a.getString(R.string.timer_title),
        () -> {
          MainActivity reader = PlaybackService.reader();
          if (reader != null) reader.tools.timerMenu(a);
          else Ui.toast(a, t(a, "请在阅读页点击顶部的定时按钮", "Open Timer in the reader"));
        });
    row(a, read, t(a, "排版和主题", "Appearance"), () -> style(a, () -> {}));
    row(
        a,
        read,
        t(a, "朗读过滤与发音词典", "Filters and pronunciation"),
        () ->
            rules(
                a,
                () -> {
                  MainActivity r = PlaybackService.reader();
                  if (r != null) r.tools.restart();
                }));
    row(a, read, t(a, "电视显示设置", "TV display"), () -> tv(a, () -> {}));
    LinearLayout data = a.card();
    a.title(data, t(a, "数据与存储", "Library and storage"), 18);
    row(a, data, t(a, "存储空间管理", "Storage"), () -> LibraryFiles.storage(a));
    row(
        a,
        data,
        t(a, "备份与恢复", "Backup and restore"),
        () ->
            Ui.menu(
                a,
                t(a, "书籍、书签、历史、进度及偏好", "Books, bookmarks, history, progress and settings"),
                new String[] {
                  t(a, "导出本地备份", "Export backup"), a.getString(R.string.merge_backup),
                  t(a, "恢复为独立副本", "Restore as copies")
                },
                i -> {
                  if (i == 0)
                    Ui.confirm(
                        a,
                        t(a, "备份包含书籍正文", "Backup includes book text"),
                        t(
                            a,
                            "保存到你信任的位置。音色模型和翻译模型需单独保管。",
                            "Use a trusted location. Voice and translation models are separate."),
                        () ->
                            a.startActivityForResult(
                                new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                    .setType("application/zip")
                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                    .putExtra(Intent.EXTRA_TITLE, "我爱听书.zip"),
                                85));
                  else
                    Ui.confirm(
                        a,
                        i == 1 ? a.getString(R.string.merge_backup) : t(a, "恢复为独立副本", "Restore as copies"),
                        i == 1 ? a.getString(R.string.merge_backup_note) : t(
                            a,
                            "以副本添加书籍。只补充尚未设置的全局偏好，不会删除现有书籍。",
                            "Adds copies and fills unset preferences. Existing books stay intact."),
                        () ->
                            a.startActivityForResult(
                                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                    .setType("*/*")
                                    .addCategory(Intent.CATEGORY_OPENABLE),
                                i == 1 ? 86 : 87));
                }));
    row(
        a,
        data,
        t(a, "听书统计", "Listening time") + "   " + Ui.duration(p.getLong("listened", 0)),
        () -> LibraryFiles.stats(a));
    row(
        a,
        data,
        t(a, "通用设置", "Preferences"),
        () ->
            Ui.menu(
                a,
                t(a, "音频缓存上限", "Audio cache size"),
                new String[] {"128 MiB", "256 MiB", "512 MiB", "1024 MiB"},
                i -> {
                  p.edit().putInt("audioLimit", 128 << i).apply();
                  LibraryDb.io.execute(() -> AudioCache.trim(a));
                }));
    row(
        a,
        data,
        t(a, "关于我爱听书", "About 我爱听书"),
        () ->
            new AlertDialog.Builder(a)
                .setTitle("我爱听书")
                .setMessage(
                    BookIO.FORMATS
                        + "\n\n"
                        + t(
                            a,
                            "书籍和听书记录保存在本机。导出和备份前请确认保存位置。",
                            "Books and listening history are local. Choose a trusted location for"
                                + " backups and audio."))
                .setPositiveButton(android.R.string.ok, null)
                .show());
  }

  static void rules(Activity a, Runnable change) {
    SharedPreferences p = settings(a);
    Ui.menu(
        a,
        t(a, "仅影响朗读，保留原文", "Speech only, text stays intact"),
        new String[] {
          t(a, "过滤网址、求票与章节结束语", "Filter URLs and promotions")
              + (p.getBoolean("smart", false) ? " ✓" : ""),
          t(a, "过滤关键词", "Blocked phrases"),
          t(a, "发音词典", "Pronunciation dictionary")
        },
        i -> {
          if (i == 0) {
            p.edit().putBoolean("smart", !p.getBoolean("smart", false)).apply();
            change.run();
            rules(a, change);
            return;
          }
          String key = i == 1 ? "filter" : "dictionary";
          Ui.input(
              a,
              i == 1
                  ? t(a, "每行一个关键词", "One phrase per line")
                  : t(a, "每行填写 原词=同音字", "One word=replacement per line"),
              p.getString(key, ""),
              i == 1 ? t(a, "请收藏本站", "Subscribe") : t(a, "单雄信=善雄信", "Dr.=Doctor"),
              true,
              x -> {
                p.edit().putString(key, x).apply();
                change.run();
              });
        });
  }

  static void style(Activity a, Runnable apply) {
    SharedPreferences p = settings(a);
    String[] names = {
      t(a, "行间距", "Line spacing"),
      t(a, "段间距", "Paragraph gap"),
      t(a, "左右边距", "Margins"),
      t(a, "字体", "Font"),
      t(a, "纸张颜色", "Page color"),
      t(a, "高亮颜色", "Highlight"),
      t(a, "跟随系统深色模式", "System dark mode"),
      t(a, "阅读页保持常亮", "Keep screen on")
    };
    String[] keys = {
      "spacing", "paragraph", "margin", "typeface", "paper", "highlight", "autoDark", "keep"
    };
    for (int i = 6; i < 8; i++) if (p.getBoolean(keys[i], false)) names[i] += "  ✓";
    Ui.menu(
        a,
        t(a, "阅读设置", "Appearance"),
        names,
        i -> {
          if (i >= 6) {
            p.edit().putBoolean(keys[i], !p.getBoolean(keys[i], false)).apply();
            apply.run();
            return;
          }
          int[][] values = {
            {4, 8, 12, 16, 20},
            {0, 4, 8, 12, 18},
            {10, 16, 22, 28, 36},
            {0, 1, 2},
            {Color.WHITE, 0xfff7ecd4, 0xffdcecdc, 0xffe5ebf3},
            {0xff1aa7d0, 0xffdf382c, 0xff238a62, 0xff9e65cd}
          };
          String[][] labels = {
            {"4", "8", "12", "16", "20"},
            {"0", "4", "8", "12", "18"},
            {"10", "16", "22", "28", "36"},
            {t(a, "系统", "System"), t(a, "衬线", "Serif"), t(a, "等宽", "Monospace")},
            {t(a, "白纸", "White"), t(a, "暖黄", "Cream"), t(a, "浅绿", "Sage"), t(a, "雾蓝", "Mist")},
            {t(a, "蓝色", "Blue"), t(a, "红色", "Red"), t(a, "绿色", "Green"), t(a, "紫色", "Purple")}
          };
          Ui.menu(
              a,
              names[i],
              labels[i],
              j -> {
                p.edit().putInt(keys[i], values[i][j]).apply();
                apply.run();
              });
        });
  }

  static void tv(Activity a, Runnable apply) {
    SharedPreferences p = settings(a);
    Ui.menu(
        a,
        t(a, "电视字号和配色", "TV text and color"),
        new String[] {
          "32 px",
          "39 px",
          "46 px",
          "52 px",
          t(a, "日间", "Light"),
          t(a, "夜间", "Dark"),
          t(a, "暖色夜间", "Amber on dark")
        },
        i -> {
          if (i < 4) p.edit().putInt("tvFont", new int[] {32, 39, 46, 52}[i]).apply();
          else
            p.edit()
                .putBoolean("tvDark", i != 4)
                .putInt("tvColor", i == 6 ? 0xffffdfad : 0)
                .apply();
          apply.run();
        });
  }
}
