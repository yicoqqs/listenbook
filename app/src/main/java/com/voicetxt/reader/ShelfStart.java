package com.voicetxt.reader;

import android.content.*;
import android.os.*;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import org.json.*;

/** Prepare a consistent first screen. Old shelves stored groups only in individual reader files. */
final class ShelfStart {
  String snapshot;
  ArrayList<ShelfActivity.Book> books;

  static void load(ShelfActivity activity, String source, boolean async) {
    Context app = activity.getApplicationContext();
    WeakReference<ShelfActivity> target = new WeakReference<>(activity);
    Runnable prepare = () -> {
      ShelfStart result = new ShelfStart();
      try {
        result.read(app, source);
      } catch (JSONException malformed) {
        // Let the normal load path report the invalid data without changing the original.
      }
      Runnable deliver = () -> {
        ShelfActivity screen = target.get();
        if (screen != null && !screen.dead && !screen.isFinishing()) screen.ready(result);
      };
      if (async) new Handler(Looper.getMainLooper()).post(deliver);
      else deliver.run();
    };
    if (async) new Thread(prepare, "Shelf-start").start();
    else prepare.run();
  }

  private void read(Context app, String source) throws JSONException {
    JSONArray rows = new JSONArray(source);
    books = ShelfStore.read(rows);
    SharedPreferences shelf = app.getSharedPreferences("shelf", 0);
    boolean findLast = !shelf.contains("lastBook"), changed = false;
    String last = "";
    for (int i = 0; i < books.size(); i++) {
      ShelfActivity.Book b = books.get(i);
      if (b.group != null && b.archived != null && (!findLast || !last.isEmpty())) continue;
      SharedPreferences details = app.getSharedPreferences("reader_" + b.id, 0);
      if (findLast && last.isEmpty() && details.contains("position")) last = b.id;
      if (b.group != null && b.archived != null) continue;
      if (b.group == null) b.group = details.getString("group", "");
      if (b.archived == null) b.archived = details.getBoolean("archived", false);
      rows.getJSONObject(i).put("group", b.group).put("archived", b.archived);
      changed = true;
    }
    String next = changed ? rows.toString() : source;
    synchronized (ShelfStore.class) {
      // An import, undo or another activity may have published a more recent shelf.
      if (!ShelfStore.snapshot(app).equals(source)) return;
      if (changed || findLast) {
        SharedPreferences.Editor edit = shelf.edit();
        if (changed) edit.putString("books", next);
        if (findLast && !shelf.contains("lastBook")) edit.putString("lastBook", last);
        edit.apply();
      }
      snapshot = next;
    }
  }
}
