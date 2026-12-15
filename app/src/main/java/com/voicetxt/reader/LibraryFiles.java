package com.voicetxt.reader;

import static com.voicetxt.reader.Ui.t;
import static java.nio.charset.StandardCharsets.UTF_8;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.StatFs;
import android.text.format.Formatter;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

final class LibraryFiles {
  static String book(String id) {
    return "book_" + id + ".txt";
  }

  static boolean valid(String id) {
    return id.matches("[A-Za-z0-9_-]{1,100}");
  }

  static void erase(Context c, String id) {
    if (!valid(id)) return;
    String file = book(id);
    for (String n :
        new String[] {
          file,
          file + ".position",
          file + ".position.bak",
          file + ".position.new",
          "cover_" + id + ".jpg"
        }) c.deleteFile(n);
    String prefs = "reader_" + id;
    // Erase runs on the library worker. Drain pending apply() writes before deleting the file.
    c.getSharedPreferences(prefs, 0).edit().clear().commit();
    c.deleteSharedPreferences(prefs);
    LibraryDb.get(c).query().erase(file);
    ShelfStore.erased(c, id);
  }

  static void purge(Context c, Collection<String> ids) {
    Context app = c.getApplicationContext();
    LibraryDb.io.execute(() -> {
      try {
        for (String id : ShelfStore.confirmPurge(app, ids)) erase(app, id);
      } catch (JSONException error) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
            Ui.toast(app, t(app, "书架保存失败，已保留副本", "Shelf save failed. Copies kept.")));
      }
    });
  }

  static File[] files(File dir) {
    File[] list = dir.listFiles();
    return list == null ? new File[0] : list;
  }

  static long size(File dir) {
    long bytes = 0;
    for (File f : files(dir)) if (f.isFile()) bytes += f.length();
    return bytes;
  }

  static void clear(File dir) {
    for (File f : files(dir)) if (f.isFile() && !f.getName().endsWith(".part")) f.delete();
  }

  static void storage(Activity a) {
    LibraryDb.io.execute(
        () -> {
          try {
            Set<String> shelf = new HashSet<>();
            JSONArray rows = books(a);
            for (int i = 0; i < rows.length(); i++)
              shelf.add(rows.getJSONObject(i).getString("id"));
            List<String> unused = new ArrayList<>();
            long used = 0, extra = 0;
            for (File f : files(a.getFilesDir())) {
              String name = f.getName();
              if (!name.matches("book_[0-9a-fA-F-]{36}\\.txt")) continue;
              String id = name.substring(5, name.length() - 4);
              if (shelf.contains(id)) used += f.length();
              else {
                unused.add(id);
                extra += f.length();
              }
            }
            File audio = AudioCache.dir(a),
                translations = new File(a.getCacheDir(), "translations-hymt15-stq1-v1");
            String[] labels = {
              t(a, "清理音频缓存", "Clear audio cache")
                  + " · "
                  + Formatter.formatFileSize(a, size(audio)),
              t(a, "清理译文缓存", "Clear translations")
                  + " · "
                  + Formatter.formatFileSize(a, size(translations)),
              t(a, "清理已移除的副本", "Clear removed copies") + " · " + Formatter.formatFileSize(a, extra)
            };
            String title = t(a, "书架正文", "Library text") + " · " + Formatter.formatFileSize(a, used);
            a.runOnUiThread(
                () ->
                    Ui.menu(
                        a,
                        title,
                        labels,
                        i ->
                            Ui.confirm(
                                a,
                                labels[i],
                                t(
                                    a,
                                    "只清理应用内数据，不改动手机原文件。副本清理也会移除对应书签与历史。",
                                    "Only local copies are affected. Removing copies clears their"
                                        + " bookmarks and history."),
                                () -> {
                                  String active =
                                      i == 2 && !PlaybackService.prepareBookRemoval(unused)
                                          ? PlaybackService.activeBook()
                                          : "";
                                  LibraryDb.io.execute(
                                      () -> {
                                        if (i == 0) clear(audio);
                                        else if (i == 1) {
                                          synchronized (OfflineTranslation.CACHE_LOCK) {
                                            clear(translations);
                                          }
                                        } else {
                                          try {
                                            List<String> claimed = ShelfStore.claimUnused(a, unused, active);
                                            for (String id : ShelfStore.confirmPurge(a, claimed))
                                              erase(a, id);
                                          } catch (JSONException error) {
                                            a.runOnUiThread(() -> Ui.toast(a, t(a, "书架读取失败，未清理", "Library unavailable. Nothing removed.")));
                                            return;
                                          }
                                        }
                                        a.runOnUiThread(
                                            () ->
                                                Ui.toast(
                                                    a,
                                                    t(
                                                        a,
                                                        "已清理，使用中的书籍会保留",
                                                        "Cleaned. Active books are kept.")));
                                      });
                                })));
          } catch (Exception e) {
            a.runOnUiThread(() -> Ui.toast(a, t(a, "读取失败", "Read failed")));
          }
        });
  }

  static JSONArray books(Context c) throws Exception {
    return new JSONArray(ShelfStore.snapshot(c));
  }

  static int audioPercent(SharedPreferences pref) {
    return pref.getInt("audioPercent",
        pref.getInt("readingAnchor", -1) >= 0 ? -1 : pref.getInt("percent", -1));
  }

  static void stats(Activity a) {
    LibraryDb.io.execute(
        () -> {
          List<String> items = new ArrayList<>();
          try {
            JSONArray rows = books(a);
            for (int i = 0; i < rows.length(); i++) {
              JSONObject o = rows.getJSONObject(i);
              SharedPreferences pref = a.getSharedPreferences("reader_" + o.getString("id"), 0);
              long ms = pref.getLong("listened", 0);
              if (ms == 0) continue;
              items.add(
                  o.getString("name")
                      + " · "
                      + Ui.duration(ms)
                      + "\n"
                    + (audioPercent(pref) < 0 ? "" : audioPercent(pref) + "%   ")
                      + android.text.format.DateFormat.format(
                          "yyyy-MM-dd HH:mm", pref.getLong("lastTime", 0)));
            }
          } catch (Exception ignored) {
          }
          a.runOnUiThread(
              () ->
                  Ui.menu(
                      a,
                      t(a, "累计收听", "Listening time")
                          + " · "
                          + Ui.duration(AppSettings.settings(a).getLong("listened", 0)),
                      items.toArray(new String[0]),
                      i -> {}));
        });
  }

  static void transfer(Activity a, Uri uri, boolean save, boolean independent) {
    ProgressDialog dialog =
        ProgressDialog.show(a, "", t(a, "正在处理书架…", "Processing library…"), true, false);
    LibraryDb.io.execute(
        () -> {
          String note;
          try {
            if (save) {
              backup(a, uri);
              note = t(a, "备份完成", "Backup complete");
            } else {
              RestoreResult result = restore(a, uri, independent);
              note = a.getString(R.string.restore_result, result.added, result.skipped);
            }
          } catch (Exception e) {
            note = t(a, "操作失败，请检查备份文件、权限及剩余空间", "Check file, permissions and available space");
          }
          final String message = note;
          a.runOnUiThread(
              () -> {
                if (!a.isDestroyed()) {
                  dialog.dismiss();
                  Ui.toast(a, message);
                }
              });
        });
  }

  static void pack(ZipOutputStream z, String name, File file) throws IOException {
    z.putNextEntry(new ZipEntry(name));
    try (InputStream in = new FileInputStream(file)) {
      BookIO.copy(in, z, 128 << 20);
    }
    z.closeEntry();
  }

  static void backup(Context c, Uri uri) throws Exception {
    JSONArray rows = books(c);
    JSONObject root =
        new JSONObject()
            .put("schema", 1)
            .put("lastBook", c.getSharedPreferences("shelf", 0).getString("lastBook", ""))
            .put("books", rows)
            .put(
                "settings", new JSONObject(c.getSharedPreferences("reading_settings", 0).getAll()));
    try (ZipOutputStream zip =
        new ZipOutputStream(
            new BufferedOutputStream(c.getContentResolver().openOutputStream(uri, "wt")))) {
      for (int i = 0; i < rows.length(); i++) {
        JSONObject row = rows.getJSONObject(i);
        String id = row.getString("id");
        if (!valid(id)) throw new IOException();
        String file = book(id);
        pack(zip, file, new File(c.getFilesDir(), file));
        File cover = new File(c.getFilesDir(), "cover_" + id + ".jpg");
        if (cover.isFile()) pack(zip, cover.getName(), cover);
        row.remove("source");
        JSONObject bookPrefs = new JSONObject(c.getSharedPreferences("reader_" + id, 0).getAll());
        // Older clients restore these two fields from prefs only.
        for (String key : new String[]{"group", "archived"})
          if (row.has(key)) bookPrefs.put(key, row.get(key));
        bookPrefs.remove("pausedAt");
        bookPrefs.remove("pausedPosition");
        row.put("prefs", bookPrefs);
        JSONArray marks = new JSONArray();
        for (LibraryDb.Mark m : LibraryDb.get(c).query().all(file))
          marks.put(
              new JSONObject()
                  .put("kind", m.kind)
                  .put("note", m.note)
                  .put("at", m.offset)
                  .put("time", m.time));
        row.put("marks", marks);
      }
      byte[] data = root.toString().getBytes(UTF_8);
      if (data.length > 16 << 20) throw new IOException();
      zip.putNextEntry(new ZipEntry("library.json"));
      zip.write(data);
      zip.closeEntry();
    }
  }

  static void prefs(SharedPreferences pref, JSONObject o, boolean global) throws Exception {
    if (o == null) return;
    SharedPreferences.Editor edit = pref.edit();
    for (Iterator<String> it = o.keys(); it.hasNext(); ) {
      String key = it.next();
      if (global && pref.contains(key)) continue;
      Object value = o.get(key);
      if (key.equals("rate"))
        edit.putFloat(key, (float) Math.max(.5, Math.min(3, o.getDouble(key))));
      else if (global && key.equals("lastTimer")) {
        int choice = o.getInt(key);
        if (SleepPlan.validChoice(choice)) edit.putInt(key, choice);
      } else if (global && key.equals("smartResume")) edit.putBoolean(key, o.getBoolean(key));
      else if (key.matches("listened|lastTime|voice_selection_revision|checkpointVersion"))
        edit.putLong(key, Math.max(0, o.getLong(key)));
      else if (key.matches(
          "position|readingAnchor|percent|audioPercent|audioChapter|font|spacing|paragraph|margin|typeface|tvFont|paper|highlight|tvColor|offlineVoice|audioLimit|pack_speaker_.*")) {
        int v = o.getInt(key);
        if (key.matches("font|spacing|paragraph|margin|tvFont") && (v < 0 || v > 100)) continue;
        edit.putInt(key, v);
      } else if (key.matches(
          "night|finished|readingMode|archived|smart|roles|fade|keep|autoDark|tvDark|loopPlayback|flowVoiceDefaultV1|chargeOnly"))
        edit.putBoolean(key, o.getBoolean(key));
      else if (key.matches(
              "book|group|lastVoice|systemVoiceKey|chineseVoiceKey|englishVoiceKey|japaneseVoiceKey|voice_.*|readingLanguage|character:.*|filter|dictionary|fallback")
          && value instanceof String
          && value.toString().length() <= 4096) edit.putString(key, (String) value);
    }
    if (!edit.commit()) throw new IOException();
  }

  static final class RestoreResult {
    int added, skipped;
  }

  static RestoreResult restore(Context c, Uri uri) throws Exception {
    return restore(c, uri, false);
  }

  static RestoreResult restore(Context c, Uri uri, boolean independent) throws Exception {
    File tmp = File.createTempFile("library-", ".zip", c.getCacheDir());
    ArrayList<String> added = new ArrayList<>();
    RestoreResult result = new RestoreResult();
    boolean complete = false;
    try {
      try (InputStream in = c.getContentResolver().openInputStream(uri);
          OutputStream out = new FileOutputStream(tmp)) {
        BookIO.copy(in, out, Integer.MAX_VALUE);
      }
      try (ZipFile z = new ZipFile(tmp)) {
        JSONObject root = new JSONObject(BookIO.part(z, "library.json", new int[] {16 << 20}));
        if (root.getInt("schema") != 1) throw new IOException();
        JSONArray rows = root.getJSONArray("books");
        if (rows.length() > 3000) throw new IOException();
        String expected = ShelfStore.snapshot(c);
        Set<String> current = new HashSet<>();
        for (ShelfActivity.Book b : ShelfStore.read(expected)) current.add(b.id);
        BookContent content = independent ? null : new BookContent(c, current, false);
        Map<String,String> imported = new HashMap<>();
        long budget = 2L << 30;
        String last = "";
        JSONArray copies = new JSONArray();
        long available =
            Math.min(
                2L << 30, new StatFs(c.getFilesDir().getPath()).getAvailableBytes() - (64 << 20));
        for (int i = 0; i < rows.length(); i++) {
          JSONObject row = rows.getJSONObject(i);
          String old = row.getString("id");
          if (!valid(old)) throw new IOException();
          String name = row.getString("name");
          ZipEntry entry = z.getEntry(book(old));
          if (entry == null
              || entry.getSize() < 1
              || entry.getSize() > (96 << 20)
              || (budget -= entry.getSize()) < 0) throw new IOException();
          String id = UUID.randomUUID().toString();
          if (content != null) {
            String digest;
            try (InputStream in = z.getInputStream(entry)) {
              digest = content.digest(in, entry.getSize());
            }
            List<String> existing = content.matches(entry.getSize(), digest);
            if (!existing.isEmpty() || imported.containsKey(digest)) {
              result.skipped++;
              if (old.equals(root.optString("lastBook")))
                last = existing.isEmpty() ? imported.get(digest) : existing.get(0);
              continue;
            }
            imported.put(digest, id);
          }
          if ((available -= entry.getSize()) < 0) throw new IOException();
          if (old.equals(root.optString("lastBook"))) last = id;
          added.add(id);
          try (InputStream in = z.getInputStream(entry);
              OutputStream out = c.openFileOutput(book(id), 0)) {
            BookIO.copy(in, out, (int) entry.getSize());
          }
          try (InputStream in = c.openFileInput(book(id))) {
            if (BookIO.readStored(in).trim().isEmpty()) throw new IOException();
          }
          ZipEntry cover = z.getEntry("cover_" + old + ".jpg");
          if (cover != null) {
            if (cover.getSize() < 0 || cover.getSize() > (2 << 20)
                || (budget -= cover.getSize()) < 0) throw new IOException();
            android.graphics.BitmapFactory.Options opt =
                new android.graphics.BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            try (InputStream in = z.getInputStream(cover)) {
              android.graphics.BitmapFactory.decodeStream(in, null, opt);
            }
            if (opt.outWidth > 0
                && opt.outWidth <= 640
                && opt.outHeight > 0
                && opt.outHeight <= 640) {
              if ((available -= cover.getSize()) < 0) throw new IOException();
              try (InputStream in = z.getInputStream(cover);
                  OutputStream out = c.openFileOutput("cover_" + id + ".jpg", 0)) {
                BookIO.copy(in, out, (int) cover.getSize());
              }
            }
          }
          JSONObject saved = row.optJSONObject("prefs");
          if (saved == null) saved = new JSONObject();
          Object group = row.opt("group");
          if (group instanceof String && ((String) group).length() <= 4096)
            saved.put("group", group);
          if (row.opt("archived") instanceof Boolean) saved.put("archived", row.getBoolean("archived"));
          SharedPreferences restored = c.getSharedPreferences("reader_" + id, 0);
          prefs(restored, saved, false);
          JSONArray marks = row.optJSONArray("marks");
          if (marks != null)
            for (int j = 0; j < marks.length(); j++) {
              JSONObject value = marks.getJSONObject(j);
              LibraryDb.Mark m = new LibraryDb.Mark();
              m.book = book(id);
              m.kind = value.getString("kind");
              m.note = value.getString("note");
              m.time = value.getLong("time");
              m.offset = value.getInt("at");
              LibraryDb.get(c).query().add(m);
            }
          copies.put(
              new JSONObject()
                  .put("id", id)
                  .put("name", name)
                  .put("source", "backup:" + id)
                  .put("group", restored.getString("group", ""))
                  .put("archived", restored.getBoolean("archived", false))
                  .put("size", entry.getSize())
                  .put("date", System.currentTimeMillis()));
        }
        synchronized (ShelfStore.class) {
          if (!expected.equals(ShelfStore.snapshot(c))) throw new IOException("Shelf changed");
          SharedPreferences settings = c.getSharedPreferences("reading_settings", 0);
          JSONObject defaults = root.optJSONObject("settings");
          Set<String> before = settings.getAll().keySet();
          try {
            prefs(settings, defaults, true);
            complete = ShelfStore.restore(c, expected, copies, last);
            if (!complete) throw new IOException("Could not save restored shelf");
          } finally {
            if (!complete && defaults != null) {
              SharedPreferences.Editor rollback = settings.edit();
              for (Iterator<String> keys = defaults.keys(); keys.hasNext();) {
                String key = keys.next();
                if (!before.contains(key)) rollback.remove(key);
              }
              rollback.apply();
            }
          }
        }
        result.added = copies.length();
        return result;
      }
    } finally {
      tmp.delete();
      if (!complete) for (String id : added) erase(c, id);
    }
  }
}
