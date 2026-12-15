package com.voicetxt.reader;

import android.content.Context;
import android.os.*;
import androidx.annotation.NonNull;
import androidx.room.*;
import java.util.*;
import java.util.concurrent.*;

@Database(
    entities = {LibraryDb.Mark.class, LibraryDb.Shelf.class},
    version = 1,
    exportSchema = false)
abstract class LibraryDb extends RoomDatabase {
  @Entity(tableName = "marks", indices = @Index(value = {"book", "kind", "id"}))
  static class Mark {
    @PrimaryKey(autoGenerate = true)
    public long id;

    public String book, kind, note;
    public int offset;
    public long time;
  }

  @Entity(tableName = "library")
  static class Shelf {
    @PrimaryKey @NonNull public String id = "";
    public String name, source;
    public int rank;
    public long size, date;
  }

  @Dao
  interface Queries {
    @Insert
    void add(Mark mark);

    @Query("DELETE FROM marks WHERE id=:id")
    void remove(long id);

    @Query("DELETE FROM marks WHERE book=:book")
    void erase(String book);

    @Query(
        "DELETE FROM marks WHERE book=:book AND kind='history' AND id NOT IN (SELECT id FROM marks"
            + " WHERE book=:book AND kind='history' ORDER BY id DESC LIMIT 100)")
    void trim(String book);

    @Query("SELECT * FROM marks WHERE book=:book AND kind=:kind ORDER BY id DESC")
    List<Mark> list(String book, String kind);

    @Query("SELECT * FROM marks WHERE book=:book ORDER BY id")
    List<Mark> all(String book);

    @Query("SELECT * FROM library ORDER BY rank")
    List<Shelf> books();

    @Query("DELETE FROM library")
    void clearShelf();

    @Query("DELETE FROM library WHERE id=:id")
    void removeShelfRow(String id);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertShelf(List<Shelf> entries);
  }

  abstract Queries query();

  static final ExecutorService io = Executors.newSingleThreadExecutor();
  private static LibraryDb instance;

  static synchronized LibraryDb get(Context context) {
    if (instance == null)
      instance =
          Room.databaseBuilder(
                  context.getApplicationContext(), LibraryDb.class, "reader-library-v1")
              .build();
    return instance;
  }

  static void record(MainActivity a, String kind, int at, String note) {
    if (a.text.isEmpty()) return;
    Mark entry = new Mark();
    entry.book = a.bookFile;
    entry.time = System.currentTimeMillis();
    entry.kind = kind;
    entry.offset = Math.max(0, Math.min(at, a.text.length() - 1));
    entry.note =
        note.isEmpty()
            ? a.text
                .substring(entry.offset, Math.min(entry.offset + 38, a.text.length()))
                .replace('\n', ' ')
            : note;
    Context app = a.getApplicationContext();
    io.execute(
        () -> {
          Queries q = get(app).query();
          q.add(entry);
          if (kind.equals("history")) q.trim(entry.book);
        });
  }

  static void sync(Context c, List<ShelfActivity.Book> books) {
    Context app = c.getApplicationContext();
    List<Shelf> rows = new ArrayList<>();
    for (ShelfActivity.Book b : books) {
      Shelf r = new Shelf();
      r.id = b.id;
      r.name = b.name;
      r.source = b.source;
      r.size = b.size;
      r.date = b.date;
      r.rank = rows.size();
      rows.add(r);
    }
    io.execute(
        () -> {
          LibraryDb db = get(app);
          db.runInTransaction(
              () -> {
                Queries q = db.query();
                Map<String, Shelf> previous = new HashMap<>();
                for (Shelf old : q.books()) previous.put(old.id, old);
                ArrayList<Shelf> changed = new ArrayList<>();
                for (Shelf row : rows) {
                  Shelf old = previous.remove(row.id);
                  if (old == null || row.rank != old.rank || row.date != old.date
                      || row.size != old.size || !Objects.equals(old.source, row.source)
                      || !Objects.equals(old.name, row.name)) changed.add(row);
                }
                for (String id : previous.keySet()) q.removeShelfRow(id);
                if (!changed.isEmpty()) q.insertShelf(changed);
              });
        });
  }
}
