package com.voicetxt.reader;

import android.content.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** The existing JSON shelf remains authoritative. Room is a derived index. */
final class ShelfStore {
  private ShelfStore() {}

  private static SharedPreferences shelf(Context c) {
    return c.getSharedPreferences("shelf", Context.MODE_PRIVATE);
  }

  static String snapshot(Context c) {
    return shelf(c).getString("books", "[]");
  }

  static ArrayList<ShelfActivity.Book> read(String snapshot) throws JSONException {
    return read(new JSONArray(snapshot));
  }

  static ArrayList<ShelfActivity.Book> read(JSONArray rows) throws JSONException {
    ArrayList<ShelfActivity.Book> books = new ArrayList<>(rows.length());
    for (int i = 0; i < rows.length(); i++) {
      JSONObject row = rows.getJSONObject(i);
      ShelfActivity.Book book = new ShelfActivity.Book(row.getString("id"), row.getString("name"),
          row.optString("source"), row.optLong("size"), row.optLong("date"));
      if (row.opt("group") instanceof String) book.group = row.getString("group");
      if (row.opt("archived") instanceof Boolean) book.archived = row.getBoolean("archived");
      books.add(book);
    }
    return books;
  }

  static synchronized boolean save(Context c, String expected, List<ShelfActivity.Book> books)
      throws JSONException {
    return save(c, expected, books, shelf(c).edit());
  }

  private static boolean save(Context c, String expected, List<ShelfActivity.Book> books,
      SharedPreferences.Editor edit) throws JSONException {
    if (!snapshot(c).equals(expected)) return false;
    JSONArray rows = new JSONArray();
    for (ShelfActivity.Book b : books)
      rows.put(new JSONObject().put("id", b.id).put("name", b.name).put("source", b.source)
          .put("size", b.size).put("date", b.date)
          .put("group", b.group).put("archived", b.archived));
    String next = rows.toString();
    if (!expected.equals(next)) {
      LibraryDb.sync(c, books);
      edit.putString("books", next).apply();
    }
    return true;
  }

  private static final String PURGING = "purging";
  private static String key(String id) { return "removed:" + id; }

  static boolean recoverable(Context c, String id) {
    String stamp = shelf(c).getString(key(id), "");
    // Older versions left unlisted UUID-named copies without a removal record.
    return !PURGING.equals(stamp) && (!stamp.isEmpty() || id.matches("[0-9a-fA-F-]{36}"));
  }

  static final class Removal {
    final String stamp = System.currentTimeMillis() + ":" + UUID.randomUUID();
    final List<ShelfActivity.Book> before;
    final Set<String> selected;
    long expires;

    Removal(List<ShelfActivity.Book> books, Set<String> ids) {
      before = new ArrayList<>(books);
      selected = new HashSet<>(ids);
    }
  }

  static synchronized boolean remove(Context c, String expected, Removal action, boolean purge)
      throws JSONException {
    List<ShelfActivity.Book> after = new ArrayList<>(action.before);
    after.removeIf(b -> action.selected.contains(b.id));
    SharedPreferences.Editor edit = shelf(c).edit();
    for (String id : action.selected) edit.putString(key(id), purge ? PURGING : action.stamp);
    return save(c, expected, after, edit);
  }

  // Restore only the removed rows. Existing rows may have been edited, reordered or imported.
  static synchronized int undo(Context c, Removal action) throws JSONException {
    String current = snapshot(c);
    List<ShelfActivity.Book> books = read(current);
    Set<String> ids = new HashSet<>(), sources = new HashSet<>();
    for (ShelfActivity.Book b : books) {
      ids.add(b.id);
      sources.add(b.source);
    }
    Map<String,List<ShelfActivity.Book>> preceding = new HashMap<>();
    List<ShelfActivity.Book> pending = new ArrayList<>();
    int count = 0;
    SharedPreferences.Editor edit = shelf(c).edit();
    for (ShelfActivity.Book old : action.before) {
      if (ids.contains(old.id)) {
        if (!pending.isEmpty()) {
          preceding.put(old.id, pending);
          pending = new ArrayList<>();
        }
      } else if (action.selected.contains(old.id)
          && action.stamp.equals(shelf(c).getString(key(old.id), ""))
          && c.getFileStreamPath(LibraryFiles.book(old.id)).isFile()
          && (old.source.isEmpty() || !sources.contains(old.source))) {
        pending.add(old);
        edit.remove(key(old.id));
        count++;
      }
    }
    if (count == 0) return 0;
    List<ShelfActivity.Book> result = new ArrayList<>(books.size() + count);
    for (ShelfActivity.Book b : books) {
      if (preceding.containsKey(b.id)) result.addAll(preceding.get(b.id));
      result.add(b);
    }
    result.addAll(pending);
    return save(c, current, result, edit) ? count : 0;
  }

  // Claim under the same lock as undo and merge, then do file and Room IO outside the lock.
  static synchronized List<String> claimUnused(Context c, List<String> candidates, String active)
      throws JSONException {
    Set<String> live = ids(c);
    List<String> result = new ArrayList<>();
    SharedPreferences.Editor edit = shelf(c).edit();
    for (String id : candidates) {
      if (live.contains(id) || LibraryFiles.book(id).equals(active)) continue;
      edit.putString(key(id), PURGING);
      result.add(id);
    }
    edit.apply();
    return result;
  }

  static void erased(Context c, String id) {
    if (!c.getFileStreamPath(LibraryFiles.book(id)).exists())
      shelf(c).edit().remove(key(id)).apply();
  }

  // Only the library worker calls this. Force a write after apply(), so a failed shelf save
  // cannot leave a live row on disk pointing to a permanently deleted file.
  static List<String> confirmPurge(Context c, Collection<String> candidates) throws JSONException {
    if (candidates.isEmpty()) return Collections.emptyList();
    SharedPreferences prefs = shelf(c);
    if (!prefs.edit().putString("purgeBarrier", UUID.randomUUID().toString()).commit())
      throw new JSONException("Could not persist shelf changes");
    synchronized (ShelfStore.class) {
      Set<String> current = ids(c);
      List<String> claimed = new ArrayList<>();
      for (String id : candidates)
        if (!current.contains(id) && PURGING.equals(prefs.getString(key(id), ""))) claimed.add(id);
      return claimed;
    }
  }

  static File staged(Context c, String id) {
    return new File(c.getCacheDir(), "import-" + id + ".part");
  }

  static final class ImportResult {
    int added, recovered, skipped;
  }

  // All import publications, storage cleanup and backup restores share LibraryDb.io. Do expensive
  // reads before taking the shelf lock, then recheck membership and removal stamps at publication.
  static ImportResult merge(Context c, List<ShelfActivity.Book> incoming)
      throws JSONException, IOException {
    if (incoming.isEmpty()) return new ImportResult();
    BookContent content = new BookContent(c, ids(c), true);
    Map<String,List<String>> matches = new LinkedHashMap<>();
    List<ShelfActivity.Book> unique = new ArrayList<>();
    HashSet<String> hashes = new HashSet<>();
    for (ShelfActivity.Book b : incoming) {
      File part = staged(c, b.id);
      String digest = content.digest(part);
      if (hashes.add(digest)) {
        matches.put(b.id, content.matches(part.length(), digest));
        unique.add(b);
      }
    }
    ImportResult result = publish(c, unique, matches);
    result.skipped = incoming.size() - result.added;
    return result;
  }

  private static synchronized ImportResult publish(Context c, List<ShelfActivity.Book> incoming,
      Map<String,List<String>> matches) throws JSONException, IOException {
    ImportResult result = new ImportResult();
    String current = snapshot(c);
    ArrayList<ShelfActivity.Book> books = read(current);
    HashSet<String> sources = new HashSet<>();
    HashSet<String> ids = new HashSet<>();
    for (ShelfActivity.Book b : books) {
      sources.add(b.source);
      ids.add(b.id);
    }
    ArrayList<ShelfActivity.Book> added = new ArrayList<>();
    Set<String> recovered = new HashSet<>();
    SharedPreferences.Editor edit = shelf(c).edit();
    for (ShelfActivity.Book b : incoming) {
      List<String> same = matches.get(b.id);
      if (ids.contains(b.id) || !Collections.disjoint(ids, same) || !sources.add(b.source)) continue;
      String previous = null, newest = "";
      for (String id : same) {
        if (!recoverable(c, id)) continue;
        String stamp = shelf(c).getString(key(id), "");
        if (previous == null || stamp.compareTo(newest) > 0) {
          previous = id;
          newest = stamp;
        }
      }
      if (previous != null) {
        recovered.add(previous);
        edit.remove(key(previous));
        b = new ShelfActivity.Book(previous, b.name, b.source, b.size, b.date);
      }
      b.group = previous == null ? "" :
          c.getSharedPreferences("reader_" + previous, 0).getString("group", "");
      b.archived = false;
      ids.add(b.id);
      added.add(b);
    }
    if (!added.isEmpty()) {
      ArrayList<File> published = new ArrayList<>();
      try {
        for (ShelfActivity.Book b : added) {
          if (recovered.contains(b.id)) continue;
          File dest = c.getFileStreamPath(LibraryFiles.book(b.id));
          if (dest.exists() || !staged(c, b.id).renameTo(dest))
            throw new IOException("Could not publish imported book");
          published.add(dest);
        }
        books.addAll(0, added);
        if (!save(c, current, books, edit)) throw new IOException("Shelf changed");
      } catch (IOException | JSONException error) {
        for (File file : published) file.delete();
        throw error;
      }
    }
    // Reimport returns to the main shelf. Undo, in contrast, keeps the original archive flag.
    for (String id : recovered)
      c.getSharedPreferences("reader_" + id, 0).edit().remove("archived").apply();
    result.added = added.size();
    result.recovered = recovered.size();
    return result;
  }

  static synchronized Set<String> ids(Context c) throws JSONException {
    HashSet<String> ids = new HashSet<>();
    JSONArray rows = new JSONArray(snapshot(c));
    for (int i = 0; i < rows.length(); i++) ids.add(rows.getJSONObject(i).getString("id"));
    return ids;
  }

  static synchronized boolean restore(Context c, String expected, JSONArray copies, String last)
      throws JSONException {
    if (!snapshot(c).equals(expected)) return false;
    if (copies.length() == 0) return true;
    JSONArray rows = new JSONArray(expected);
    boolean empty = rows.length() == 0;
    for (int i = 0; i < copies.length(); i++) rows.put(copies.get(i));
    String next = rows.toString();
    ArrayList<ShelfActivity.Book> books = read(rows);
    SharedPreferences.Editor edit = shelf(c).edit().putString("books", next);
    if (empty && !last.isEmpty()) edit.putString("lastBook", last);
    String previous = shelf(c).getString("lastBook", "");
    if (!edit.commit()) {
      // commit() also updates the in-memory preferences when writing to disk fails.
      shelf(c).edit().putString("books", expected).putString("lastBook", previous).apply();
      return false;
    }
    LibraryDb.sync(c, books);
    return true;
  }
}
