package com.voicetxt.reader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONException;

/** A document import can outlive the screen that launched the picker. */
final class BookImportTask implements Runnable {
  private final Context app;
  private final WeakReference<ShelfActivity> screen;
  private final List<ShelfActivity.Entry> selected;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ArrayList<ShelfActivity.Book> added = new ArrayList<>();
  private final Map<ShelfActivity.Entry, String> failures = new LinkedHashMap<>();

  BookImportTask(ShelfActivity activity, List<ShelfActivity.Entry> selected) {
    this.app = activity.getApplicationContext();
    this.screen = new WeakReference<>(activity);
    this.selected = selected;
  }

  @Override public void run() {
    for (ShelfActivity.Entry entry : selected) {
      int current = added.size() + failures.size() + 1;
      main.post(() -> {
        ShelfActivity a = screen.get();
        if (a != null && !a.dead && a.importing)
          a.notice.setText(a.t("正在导入 ", "Importing ") + current + " / " + selected.size()
              + "\n" + entry.name);
      });
      String id = UUID.randomUUID().toString();
      try {
        if (entry.size > BookIO.SOURCE_LIMIT) throw new IOException("File exceeds 64 MiB");
        String text;
        try (InputStream in = app.getContentResolver().openInputStream(entry.uri)) {
          if (in == null) throw new FileNotFoundException();
          text = DocumentImport.read(app, in, entry.name);
        }
        if (text.trim().isEmpty()) throw new IOException("Empty book");
        try (Writer out = new BufferedWriter(new OutputStreamWriter(
            new FileOutputStream(ShelfStore.staged(app, id)), StandardCharsets.UTF_8))) {
          out.write(text);
        }
        added.add(new ShelfActivity.Book(id, entry.name.replaceFirst("\\.[^.]+$", ""),
            entry.uri.toString(), entry.size, System.currentTimeMillis()));
      } catch (Exception error) {
        ShelfStore.staged(app, id).delete();
        String reason = error instanceof SecurityException || error instanceof FileNotFoundException
            ? Ui.t(app, "无法读取，请重新选择文件", "No access. Select the file again.")
            : "Empty book".equals(error.getMessage())
                ? Ui.t(app, "没有可读正文", "No readable text")
                : entry.size > BookIO.SOURCE_LIMIT || String.valueOf(error.getMessage()).contains("64 MiB")
                    ? Ui.t(app, "文件超过 64 MiB", "File exceeds 64 MiB")
                    : Ui.t(app, "检查文件格式、完整性或剩余空间", "Check format, file integrity and free space");
        failures.put(entry, reason);
      }
    }
    LibraryDb.io.execute(this::publish);
  }

  private void publish() {
    ShelfStore.ImportResult result;
    try {
      result = ShelfStore.merge(app, added);
    } catch (JSONException | IOException error) {
      result = new ShelfStore.ImportResult();
      for (ShelfActivity.Entry entry : selected)
        failures.putIfAbsent(entry, Ui.t(app, "无法更新书架", "Could not update library"));
    } finally {
      for (ShelfActivity.Book b : added) ShelfStore.staged(app, b.id).delete();
    }
    ShelfStore.ImportResult completed = result;
    main.post(() -> finish(completed));
  }

  private void finish(ShelfStore.ImportResult result) {
    ShelfActivity a = screen.get();
    if (a == null) return;
    a.busy = false;
    if (a.dead) return;
    for (ShelfActivity.Entry e : selected) e.selected = failures.containsKey(e);
    a.importComplete(result, failures);
  }
}
