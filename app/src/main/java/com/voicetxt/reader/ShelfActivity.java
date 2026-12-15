package com.voicetxt.reader;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

public class ShelfActivity extends Activity {
  final int RED = 0xffbc3229, INK = 0xff23272e, GRAY = 0xff60646c;
  LinearLayout root, area, bottom;
  ShelfGrid grid;
  TextView recentLabel, recentRead, recentTitle, emptyLabel, heading, options;
  LinearLayout recentRow;
  TextView undoRemove, removalMessage;
  private LinearLayout undoBar;
  private ShelfStore.Removal removal;
  private final Handler undoHandler = new Handler(Looper.getMainLooper());
  private final Runnable expireUndo = this::clearUndo;
  private boolean writingBooks;
  private final SharedPreferences.OnSharedPreferenceChangeListener shelfObserver =
      (pref, key) -> {
        if (!this.dead && !writingBooks && "books".equals(key)
            && !ShelfStore.snapshot(this).equals(this.lastSnapshot)) {
          loadBooks();
          if (this.importing) renderFiles();
          else renderShelf();
        }
      };
  String group = "", coverTarget = "";
  int order;
  boolean archive;

  String t(String z, String e) {
    return Ui.t(this, z, e);
  }

  SharedPreferences settings() {
    return getSharedPreferences("shelf", 0);
  }

  SharedPreferences details(Book b) {
    return getSharedPreferences("reader_" + b.id, 0);
  }

  boolean archived(Book b) {
    return b.archived != null ? b.archived : details(b).getBoolean("archived", false);
  }

  String groupOf(Book b) {
    return b.group != null ? b.group : details(b).getString("group", "");
  }

  private void organizeBook(String id, String newGroup, Boolean newArchive) {
    for (Book current : books) {
      if (!current.id.equals(id)) continue;
      current.group = newGroup != null ? newGroup : groupOf(current);
      current.archived = newArchive != null ? newArchive : archived(current);
      if (saveBooks()) {
        details(current).edit().putString("group", current.group)
            .putBoolean("archived", current.archived).apply();
        setManage(false);
      }
      return;
    }
  }

  void list(boolean files, LinearLayout parent, int widthDp) {
    area = new LinearLayout(this);
    parent.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
    RecyclerView view = new RecyclerView(this);
    area.addView(view, new LinearLayout.LayoutParams(-1, -1));
    view.setPadding(dp(10), 0, dp(10), dp(12));
    view.setClipToPadding(false);
    android.content.res.Configuration config = getResources().getConfiguration();
    int minimum = config.fontScale >= 1.3f ? 146 : 112;
    int columns = Math.max(2, widthDp / minimum);
    GridLayoutManager layout = new GridLayoutManager(this, files ? 1 : columns);
    if (!files) layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
      @Override public int getSpanSize(int position) {
        return books.isEmpty() ? columns : 1;
      }
    });
    view.setLayoutManager(layout);
    view.setItemAnimator(null);
    grid = new ShelfGrid(this, files);
    view.setAdapter(grid);
  }

  Book recent() {
    MainActivity player = PlaybackService.reader();
    String id =
        player == null
            ? settings().getString("lastBook", "")
            : player.getIntent().getStringExtra("book_id");
    for (Book b : books) if (b.id.equals(id)) return b;
    return null;
  }

  void resumeBook(boolean play) {
    if (PlaybackService.reader() != null) {
      MainActivity r = PlaybackService.reader();
      openCurrentReader();
      if (play && !r.playing) r.resumeListening();
      return;
    }
    Book b = recent();
    if (b == null) {
      if (books.isEmpty()) importPage();
      else toast(t("请先选择一本书", "Choose a book first"));
      return;
    }
    open(b, play);
  }

  void organize() {
    ArrayList<String> choices =
        new ArrayList<>(
            Arrays.asList(
                t("最近阅读", "Recently opened"),
                t("导入时间", "Date added"),
                t("按书名", "Title"),
                t("已归档", "Archive"),
                t("全部书籍", "All books")));
    Set<String> groups = new LinkedHashSet<>();
    for (Book b : books) {
      String g = groupOf(b);
      if (!g.isEmpty()) groups.add(g);
    }
    for (String g : groups) choices.add("· " + g);
    Ui.menu(
        this,
        t("排序与分组", "Sort and groups"),
        choices.toArray(new String[0]),
        i -> {
          archive = i == 3;
          group = i > 4 ? choices.get(i).substring(2) : "";
          if (i <= 2) order = i;
          settings().edit().putInt("order", order).apply();
          setManage(false);
        });
  }

  void editOne() {
    if (selectedBooks.size() != 1) {
      toast(t("请选中一本书", "Select one book"));
      return;
    }
    for (Book b : books)
      if (selectedBooks.contains(b.id)) {
        SharedPreferences p = details(b);
        Ui.menu(
            this,
            b.name,
            new String[] {
              t("修改书名", "Rename"),
              t("设置分组", "Group"),
              t("自定义封面", "Choose cover"),
              t("恢复默认封面", "Reset cover"),
              archive ? t("取消归档", "Unarchive") : t("归档", "Archive")
            },
            i -> {
              if (i == 0)
                Ui.input(
                    this,
                    t("修改书名", "Rename"),
                    b.name,
                    "",
                    false,
                    value -> {
                      if (!value.isEmpty()) {
                        for (Book current : books) {
                          if (!current.id.equals(b.id)) continue;
                          current.name = value;
                          if (saveBooks()) p.edit().putString("book", value).apply();
                          renderShelf();
                          break;
                        }
                      }
                    });
              if (i == 1)
                Ui.input(
                    this,
                    t("分组名称", "Group"),
                    groupOf(b),
                    t("留空移除分组", "Blank to clear"),
                    false,
                    value -> organizeBook(b.id, value, null));
              if (i == 2) {
                coverTarget = b.id;
                startActivityForResult(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE),
                    13);
              }
              if (i == 3) {
                new File(getFilesDir(), "cover_" + b.id + ".jpg").delete();
                grid.covers.remove(b.id);
                renderShelf();
              }
              if (i == 4) organizeBook(b.id, null, !archive);
            });
        return;
      }
  }

  void setCover(Uri uri) {
    final String id = coverTarget;
    if (id.isEmpty()) return;
    LibraryDb.io.execute(
        () -> {
          try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
              BitmapFactory.decodeStream(in, null, options);
            }
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 640)
              options.inSampleSize *= 2;
            Bitmap image;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
              image = BitmapFactory.decodeStream(in, null, options);
            }
            if (image == null) throw new IOException();
            try (FileOutputStream out = openFileOutput("cover_" + id + ".jpg", MODE_PRIVATE)) {
              image.compress(Bitmap.CompressFormat.JPEG, 90, out);
            }
            image.recycle();
            runOnUiThread(
                () -> {
                  if (!dead) {
                    grid.covers.remove(id);
                    renderShelf();
                  }
                });
          } catch (Exception e) {
            runOnUiThread(() -> toast(t("无法读取封面", "Cannot read cover")));
          }
        });
  }

  EditText search;
  TextView notice, commit, sort, manager, selectAll, removeSelected;
  AlertDialog removeDialog;
  final HashSet<String> selectedBooks = new HashSet<>();
  final ArrayList<Entry> files = new ArrayList<>();
  final ArrayList<Book> books = new ArrayList<>();
  boolean importing = false, busy = false, newest = true, manage = false;
  volatile boolean dead = false;
  String query = "", uiLocale = "";

  static class Entry {
    Uri uri;
    final String name, searchName;
    long size, date;
    boolean selected;

    Entry(Uri u, String n, long s, long d) {
      uri = u;
      name = n == null ? "" : n;
      searchName = name.toLowerCase(Locale.ROOT);
      size = s;
      date = d;
    }
  }

  static class Book {
    String id, name, source;
    // Null indicates a pre-2.3 row whose original preferences still need to be read.
    String group;
    Boolean archived;
    private String indexedName, searchName;
    long size, date;

    boolean matches(String needle) {
      if (needle.isEmpty()) return true;
      if (indexedName != name) {
        indexedName = name;
        searchName = name.toLowerCase(Locale.ROOT);
      }
      return searchName.contains(needle);
    }

    Book(String i, String n, String u, long s, long d) {
      id = i;
      name = n;
      source = u;
      size = s;
      date = d;
    }
  }

  int dp(float n) {
    return (int) (n * getResources().getDisplayMetrics().density + .5f);
  }

  TextView label(String s, int size, int color) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  LinearLayout row() {
    LinearLayout l = new LinearLayout(this);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }

  GradientDrawable bg(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  TextView button(String s, LinearLayout p, int color) {
    TextView t = label(s, 16, color);
    t.setGravity(Gravity.CENTER);
    t.setMaxLines(2);
    t.setEllipsize(TextUtils.TruncateAt.END);
    t.setTextSize(14);
    t.setPadding(dp(8), dp(8), dp(8), dp(8));
    t.setMinHeight(dp(50));
    p.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
    return t;
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    if (getLastNonConfigurationInstance() instanceof ShelfStore.Removal)
      removal = (ShelfStore.Removal) getLastNonConfigurationInstance();
    order = settings().getInt("order", 0);
    String source = ShelfStore.snapshot(this);
    // Restored picker activities must be ready for onActivityResult immediately.
    boolean async = state == null && source.length() >= 32 * 1024;
    if (async) {
      FrameLayout loading = new FrameLayout(this);
      loading.addView(new ProgressBar(this), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
      setContentView(loading);
    }
    ShelfStart.load(this, source, async);
  }

  void ready(ShelfStart initial) {
    settings().registerOnSharedPreferenceChangeListener(shelfObserver);
    synchronized (ShelfStore.class) {
      if (ShelfStore.snapshot(this).equals(initial.snapshot)) {
        books.addAll(initial.books);
        lastSnapshot = initial.snapshot;
        LibraryDb.sync(this, books);
      }
    }
    if (lastSnapshot == null) loadBooks();
    shelf();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (root != null) {
      if (!ShelfStore.snapshot(this).equals(lastSnapshot)) loadBooks();
      if (importing) renderFiles();
      else renderShelf();
    }
  }

  void base(boolean red) {
    if (grid != null) grid.covers.clear();
    uiLocale = AppLanguage.locale(this).toLanguageTag();
    root = new LinearLayout(this);
    root.setOrientation(1);
    root.setBackgroundColor(0xfff8f8f8);
    setContentView(root);
    getWindow().setStatusBarColor(red ? RED : Color.WHITE);
    getWindow().setNavigationBarColor(Color.WHITE);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR | (red ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          v.setPadding(
              insets.getSystemWindowInsetLeft(),
              insets.getSystemWindowInsetTop(),
              insets.getSystemWindowInsetRight(),
              insets.getSystemWindowInsetBottom());
          return insets;
        });
    root.requestApplyInsets();
  }

  void shelf() {
    importing = false;
    manage = false;
    selectedBooks.clear();
    query = "";
    base(true);
    android.content.res.Configuration config = getResources().getConfiguration();
    int widthDp = config.screenWidthDp;
    boolean wide = config.screenHeightDp < 500 && widthDp >= 560;
    LinearLayout library = root, summary = root;
    if (wide) {
      int sidebar = Math.min(324, Math.max(238, widthDp * 2 / 5));
      LinearLayout panes = new LinearLayout(this);
      root.addView(panes, new LinearLayout.LayoutParams(-1, 0, 1));
      ScrollView left = new ScrollView(this);
      panes.addView(left, new LinearLayout.LayoutParams(dp(sidebar), -1));
      summary = new LinearLayout(this);
      summary.setOrientation(LinearLayout.VERTICAL);
      left.addView(summary, new ScrollView.LayoutParams(-1, -2));
      library = new LinearLayout(this);
      library.setOrientation(LinearLayout.VERTICAL);
      panes.addView(library, new LinearLayout.LayoutParams(0, -1, 1));
      widthDp -= sidebar;
    }
    LinearLayout header = new LinearLayout(this);
    header.setOrientation(1);
    header.setPadding(dp(16), dp(12), dp(16), dp(14));
    header.setBackgroundColor(RED);
    summary.addView(header);
    TextView brand = label(getString(R.string.ui_13), 22, Color.WHITE);
    brand.setTypeface(null, Typeface.BOLD);
    header.addView(brand);
    search = new EditText(this);
    search.setSingleLine(true);
    search.setTextSize(15);
    search.setTextColor(Color.WHITE);
    search.setHintTextColor(0xffffeae6);
    search.setHint(getString(R.string.ui_146));
    search.setPadding(dp(16), 0, dp(16), 0);
    search.setBackground(bg(0xff982720, 12));
    search.setMinHeight(dp(48));
    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
    sp.topMargin = dp(9);
    header.addView(search, sp);
    search.addTextChangedListener(
        watcher(
            () -> {
              query = search.getText().toString();
              renderShelf(true);
            }));
    LinearLayout caption = row();
    caption.setPadding(dp(17), dp(4), dp(14), dp(4));
    library.addView(caption);
    heading = label(getString(R.string.ui_157), 18, INK);
    heading.setTypeface(null, Typeface.BOLD);
    heading.setMaxLines(1);
    heading.setEllipsize(TextUtils.TruncateAt.END);
    heading.setMinHeight(dp(48));
    caption.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    options = label(getString(R.string.shelf_organize), 14, RED);
    options.setMinHeight(dp(48));
    options.setPadding(dp(6), dp(10), dp(6), dp(10));
    caption.addView(options);
    options.setOnClickListener(v -> organize());
    manager = label(getString(R.string.ui_148), 15, GRAY);
    manager.setMinHeight(dp(48));
    manager.setPadding(dp(12), dp(10), dp(4), dp(10));
    manager.setContentDescription(getString(R.string.ui_149));
    caption.addView(manager);
    manager.setOnClickListener(v -> setManage(!manage));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(dp(16), wide ? dp(12) : 0, dp(16), dp(6));
    recentRow = new LinearLayout(this);
    recentRow.setOrientation(LinearLayout.VERTICAL);
    recentRow.setPadding(dp(12), dp(10), dp(12), dp(10));
    recentRow.setBackground(bg(Color.WHITE, 14));
    summary.addView(recentRow, lp);
    recentTitle = label("", 17, INK);
    recentTitle.setTypeface(null, Typeface.BOLD);
    recentTitle.setMaxLines(1);
    recentTitle.setEllipsize(TextUtils.TruncateAt.END);
    recentTitle.setPadding(dp(2), 0, dp(2), dp(8));
    recentRow.addView(recentTitle, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout actions = row();
    recentRow.addView(actions, new LinearLayout.LayoutParams(-1, -2));
    recentLabel = button("", actions, Color.WHITE);
    boolean large = getResources().getConfiguration().fontScale >= 1.3f;
    ((LinearLayout.LayoutParams) recentLabel.getLayoutParams()).weight = large ? 1.55f : 1.9f;
    recentLabel.setBackground(bg(RED, 10));
    recentLabel.setOnClickListener(v -> resumeBook(true));
    recentRead = button(getString(R.string.ui_158), actions, RED);
    if (large) recentRead.setPadding(dp(4), dp(8), dp(4), dp(8));
    ((LinearLayout.LayoutParams) recentRead.getLayoutParams()).setMarginStart(dp(8));
    recentRead.setBackground(bg(0xffffeeeb, 10));
    recentRead.setOnClickListener(v -> resumeBook(false));
    emptyLabel = label("", 16, GRAY);
    emptyLabel.setGravity(Gravity.CENTER);
    emptyLabel.setPadding(dp(18), dp(18), dp(18), dp(18));
    emptyLabel.setOnClickListener(v -> {
      if (!query.isEmpty()) search.setText("");
      else if (books.isEmpty()) importPage();
      else {
        archive = !archive && group.isEmpty();
        group = "";
        setManage(false);
      }
    });
    library.addView(emptyLabel, new LinearLayout.LayoutParams(-1, -2));
    list(false, library, widthDp);
    undoBar = row();
    undoBar.setPadding(dp(16), 0, dp(8), 0);
    undoBar.setBackground(bg(INK, 12));
    undoBar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    removalMessage = label("", 15, Color.WHITE);
    undoBar.addView(removalMessage, new LinearLayout.LayoutParams(0, -2, 1));
    undoRemove = button(getString(R.string.shelf_undo), undoBar, 0xffffc6b9);
    undoRemove.setTypeface(null, Typeface.BOLD);
    undoRemove.setMinWidth(dp(72));
    undoRemove.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
    undoRemove.setOnClickListener(v -> undoRemoval());
    LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(-1, -2);
    bar.setMargins(dp(12), dp(4), dp(12), dp(6));
    root.addView(undoBar, bar);
    updateUndo();
    bottom = row();
    bottom.setBackgroundColor(Color.WHITE);
    root.addView(bottom);
    renderShelf();
  }

  void setManage(boolean value) {
    manage = value;
    selectedBooks.clear();
    if (manager != null)
      manager.setText(manage ? getString(R.string.ui_150) : getString(R.string.ui_148));
    renderShelf();
  }

  ArrayList<Book> visibleBooks() {
    return sortedBooks(query);
  }

  ArrayList<Book> sortedBooks(String filter) {
    ArrayList<Book> result = new ArrayList<>();
    String needle = filter.toLowerCase(Locale.ROOT);
    for (Book b : books)
      if (b.matches(needle) && archived(b) == archive
          && (group.isEmpty() || group.equals(groupOf(b)))) result.add(b);
    if (order == 1) result.sort((x, y) -> Long.compare(y.date, x.date));
    if (order == 2) result.sort((x, y) -> x.name.compareToIgnoreCase(y.name));
    return result;
  }

  void toggleBook(Book book) {
    if (!manage) return;
    if (!selectedBooks.add(book.id)) selectedBooks.remove(book.id);
    int index = grid.books.indexOf(book);
    if (index >= 0) grid.notifyItemChanged(index);
    renderShelfBottom();
  }

  void renderShelfBottom() {
    bottom.removeAllViews();
    if (manage) {
      selectAll = button(getString(R.string.ui_151), bottom, INK);
      selectAll.setContentDescription(getString(R.string.ui_152));
      List<Book> visible = grid.books;
      boolean all = !visible.isEmpty();
      if (selectedBooks.size() != visible.size()) all = false;
      selectAll.setText(
          all
              ? getString(R.string.ui_153)
              : query.isEmpty() ? getString(R.string.ui_151) : getString(R.string.ui_154));
      selectAll.setOnClickListener(
          v -> {
            List<Book> current = grid.books;
            boolean selected = !current.isEmpty() && selectedBooks.size() == current.size();
            for (Book b : current)
              if (selected) selectedBooks.remove(b.id);
              else selectedBooks.add(b.id);
            grid.notifyItemRangeChanged(0, current.size());
            renderShelfBottom();
          });
      TextView edit = button(t("编辑", "Edit"), bottom, INK);
      edit.setEnabled(selectedBooks.size() == 1);
      edit.setAlpha(edit.isEnabled() ? 1f : .5f);
      edit.setOnClickListener(v -> editOne());
      removeSelected =
          button(getString(R.string.remove_count, selectedBooks.size()), bottom, Color.WHITE);
      removeSelected.setContentDescription(removeSelected.getText());
      removeSelected.setBackgroundColor(RED);
      removeSelected.setEnabled(!selectedBooks.isEmpty());
      removeSelected.setAlpha(selectedBooks.isEmpty() ? .45f : 1f);
      removeSelected.setOnClickListener(v -> confirmRemove());
      return;
    }
    TextView home = button(getString(R.string.ui_157), bottom, RED);
    TextView add = button(getString(R.string.ui_14), bottom, GRAY);
    TextView more = button(getString(R.string.models_my), bottom, GRAY);
    home.setOnClickListener(
        v -> {
          query = "";
          search.setText("");
        });
    add.setOnClickListener(v -> importPage());
    more.setOnClickListener(
        v -> startActivity(new Intent(this, ModelManagerActivity.class).putExtra("home", true)));
  }

  private void clearUndo() {
    undoHandler.removeCallbacks(expireUndo);
    removal = null;
    if (undoBar != null) undoBar.setVisibility(View.GONE);
  }

  private void updateUndo() {
    undoHandler.removeCallbacks(expireUndo);
    long left = removal == null ? 0 : removal.expires - SystemClock.elapsedRealtime();
    if (left <= 0) {
      clearUndo();
      return;
    }
    removalMessage.setText(getString(R.string.removed_count, removal.selected.size()));
    undoBar.setVisibility(View.VISIBLE);
    undoHandler.postDelayed(expireUndo, left);
  }

  private void undoRemoval() {
    ShelfStore.Removal action = removal;
    clearUndo();
    if (action == null || action.expires <= SystemClock.elapsedRealtime()) return;
    try {
      int count = ShelfStore.undo(this, action);
      if (count != action.selected.size()) toast(getString(R.string.shelf_changed));
    } catch (JSONException invalid) {
      toast(getString(R.string.shelf_changed));
    }
    loadBooks();
    renderShelf();
  }

  private void removeBooks(Set<String> pending, boolean purge) {
    ShelfStore.Removal action = new ShelfStore.Removal(books, pending);
    writingBooks = true;
    boolean saved;
    try {
      saved = ShelfStore.remove(this, lastSnapshot, action, purge);
    } catch (JSONException invalid) {
      saved = false;
    } finally {
      writingBooks = false;
    }
    loadBooks();
    renderShelf();
    if (!saved) {
      toast(getString(R.string.shelf_changed));
      return;
    }
    clearUndo();
    if (purge) {
      LibraryFiles.purge(this, pending);
      toast(getString(R.string.removed_count, pending.size()));
      return;
    }
    int timeout = 6000;
    if (Build.VERSION.SDK_INT >= 29) {
      android.view.accessibility.AccessibilityManager access =
          getSystemService(android.view.accessibility.AccessibilityManager.class);
      timeout = access.getRecommendedTimeoutMillis(timeout,
          android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT
              | android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
    }
    action.expires = SystemClock.elapsedRealtime() + timeout;
    removal = action;
    updateUndo();
  }

  void confirmRemove() {
    retainVisibleSelection(visibleBooks());
    if (selectedBooks.isEmpty()) return;
    final HashSet<String> pending = new HashSet<>(selectedBooks);
    ArrayList<String> titles = new ArrayList<>();
    for (Book b : books) if (pending.contains(b.id) && titles.size() < 3) titles.add(b.name);
    String title = pending.size() == 1
        ? t("移除《" + titles.get(0) + "》？", "Remove “" + titles.get(0) + "”?")
        : getString(R.string.remove_title, pending.size());
    String preview = pending.size() == 1 ? ""
        : TextUtils.join("、", titles) + (pending.size() > 3 ? "…" : "") + "\n\n";
    CheckBox purge = new CheckBox(this);
    purge.setText(t("同时清理应用内副本、进度、书签和封面", "Also clear app copies, progress, bookmarks and covers"));
    removeDialog =
        new AlertDialog.Builder(this)
            .setView(purge)
            .setTitle(title)
            .setMessage(preview + getString(R.string.ui_162))
            .setNegativeButton(getString(R.string.ui_94), null)
            .setPositiveButton(
                getString(R.string.ui_163),
                (d, w) -> {
                  retainVisibleSelection(visibleBooks());
                  if (!pending.equals(selectedBooks) || !ShelfStore.snapshot(this).equals(lastSnapshot)) {
                    loadBooks();
                    renderShelf();
                    toast(getString(R.string.shelf_changed));
                    return;
                  }
                  if (!PlaybackService.prepareBookRemoval(pending)) {
                    MainActivity reader = PlaybackService.reader();
                    if (reader != null && reader.manualExportRunning()) {
                      toast(t("请先完成或取消音频生成", "Finish or cancel audio generation first"));
                      return;
                    }
                    toast(getString(R.string.pause_before_removing));
                    return;
                  }
                  removeBooks(pending, purge.isChecked());
                })
            .show();
    purge.setOnCheckedChangeListener((button, checked) -> removeDialog.setMessage(
        preview + (checked
            ? t("将永久清除应用内副本、进度、书签、历史和封面。手机原文件会保留。",
                "Permanently clear app copies, progress, bookmarks, history and covers. Original files are kept.")
            : getString(R.string.ui_162))));
  }

  void retainVisibleSelection(List<Book> visible) {
    if (selectedBooks.isEmpty()) return;
    HashSet<String> ids = new HashSet<>();
    for (Book b : visible) ids.add(b.id);
    selectedBooks.retainAll(ids);
  }

  String listeningLabel(Book b) {
    if (grid != null && grid.isPlaying(b)) return getString(R.string.now_playing);
    SharedPreferences p = details(b);
    if (p.getBoolean("finished", false)) return t("重新听书", "Listen again");
    if (p.getInt("position", 0) == 0 && p.getLong("listened", 0) == 0)
      return getString(R.string.start_audio);
    // Older builds stored the browsing percentage when a manual anchor was present.
    int percent = LibraryFiles.audioPercent(p);
    return getString(R.string.resume_audio)
        + (percent < 0 ? "" : "  " + percent + "%");
  }

  void renderShelf() {
    renderShelf(false);
  }

  void renderShelf(boolean filtering) {
    if (importing || area == null) return;
    grid.refresh(filtering);
    retainVisibleSelection(grid.books);
    boolean empty = books.isEmpty();
    search.setVisibility(empty && query.isEmpty() ? View.GONE : View.VISIBLE);
    boolean noResults = grid.books.isEmpty() && !query.isEmpty();
    heading.setText(!group.isEmpty() ? group : archive ? t("已归档", "Archive")
        : getString(R.string.ui_157) + (empty ? "" : "  " + grid.books.size()));
    options.setVisibility(empty || manage ? View.GONE : View.VISIBLE);
    manager.setVisibility(empty && !manage ? View.GONE : View.VISIBLE);
    manager.setContentDescription(getString(manage ? R.string.ui_150 : R.string.ui_149));
    emptyLabel.setVisibility(grid.books.isEmpty() ? View.VISIBLE : View.GONE);
    emptyLabel.setText(noResults ? getString(R.string.shelf_no_results)
        : empty ? getString(R.string.shelf_first_book)
        : !archive && group.isEmpty() ? t("查看已归档书籍", "Show archived books")
        : getString(R.string.shelf_all_books));
    area.setVisibility(noResults || (grid.books.isEmpty() && !empty) ? View.INVISIBLE : View.VISIBLE);
    Book b = !manage && query.isEmpty() && !archive && group.isEmpty() ? recent() : null;
    recentRow.setVisibility(b != null && !archived(b) ? View.VISIBLE : View.GONE);
    if (b != null) {
      int ch = details(b).getInt("audioChapter", 0);
      recentTitle.setText(b.name + (ch > 0 ? "   ·   " + getString(R.string.audio_chapter, ch) : ""));
      recentLabel.setText(listeningLabel(b));
    }
    if (!filtering || manage) renderShelfBottom();
  }

  void open(Book b) {
    open(b, false);
  }

  void open(Book requested, boolean play) {
    int index = 0;
    while (index < books.size() && !books.get(index).id.equals(requested.id)) index++;
    if (index == books.size()) return;
    Book b = books.get(index);
    if (index != 0) {
      books.remove(index);
      books.add(0, b);
      if (!saveBooks()) return;
    }
    settings().edit().putString("lastBook", b.id).apply();
    MainActivity reader = PlaybackService.reader();
    Intent open =
        new Intent(this, MainActivity.class)
            .putExtra("book_id", b.id)
            .putExtra("book_name", b.name)
            .putExtra("autoPlay", play);
    if (reader != null) {
      if (reader.bookFile.equals("book_" + b.id + ".txt"))
        open.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
      else {
        reader.closeReader();
      }
    }
    startActivity(open);
  }

  void openCurrentReader() {
    MainActivity reader = PlaybackService.reader();
    if (reader != null) {
      if (!reader.playing && reader.readingAnchor >= 0
          && reader.readingAnchor < reader.text.length()) reader.manualView = true;
      startActivity(
          new Intent(reader.getIntent())
              .setClass(this, MainActivity.class)
              .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }
  }

  void importPage() {
    clearUndo();
    importing = true;
    query = "";
    base(false);
    LinearLayout top = row();
    top.setPadding(dp(6), dp(8), dp(6), dp(8));
    top.setBackgroundColor(Color.WHITE);
    root.addView(top);
    TextView back = label("‹", 32, GRAY);
    back.setContentDescription(getString(R.string.models_back));
    back.setGravity(Gravity.CENTER);
    top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(48)));
    back.setOnClickListener(
        v -> {
          if (!busy) shelf();
        });
    TextView pick = button(getString(R.string.ui_170), top, RED);
    TextView folder = button(getString(R.string.ui_171), top, RED);
    sort = button(newest ? getString(R.string.ui_172) : getString(R.string.ui_173), top, INK);
    if (getResources().getConfiguration().fontScale >= 1.3f) {
      for (TextView item : new TextView[] {pick, folder, sort}) {
        item.setTextSize(13);
        item.setPadding(dp(1), dp(6), dp(1), dp(6));
      }
    }
    pick.setOnClickListener(v -> pickFiles());
    folder.setOnClickListener(v -> pickFolder());
    sort.setOnClickListener(
        v -> {
          newest = !newest;
          sort.setText(newest ? getString(R.string.ui_172) : getString(R.string.ui_173));
          renderFiles();
        });
    LinearLayout sr = row();
    sr.setPadding(dp(16), dp(8), dp(16), dp(8));
    sr.setBackgroundColor(Color.WHITE);
    root.addView(sr);
    search = new EditText(this);
    search.setSingleLine(true);
    search.setTextSize(15);
    search.setHint(getString(R.string.ui_174));
    search.setPadding(dp(14), 0, dp(14), 0);
    search.setBackground(bg(0xfff4f4f4, 24));
    sr.addView(search, new LinearLayout.LayoutParams(-1, dp(42)));
    search.addTextChangedListener(
        watcher(
            () -> {
              query = search.getText().toString();
              grid.refresh(true);
              countFiles();
            }));
    notice = label(getString(R.string.ui_175), 14, GRAY);
    notice.setPadding(dp(16), dp(10), dp(16), dp(10));
    root.addView(notice);
    list(true, root, getResources().getConfiguration().screenWidthDp);
    bottom = row();
    bottom.setBackgroundColor(Color.WHITE);
    root.addView(bottom);
    TextView all = button(getString(R.string.ui_151), bottom, INK);
    commit = button(getString(R.string.add_count, 0), bottom, Color.WHITE);
    commit.setBackgroundColor(RED);
    all.setOnClickListener(
        v -> {
          if (busy) return;
          boolean allSelected = true;
          for (Entry e : grid.entries)
            if (!isImported(e) && !e.selected) allSelected = false;
          for (Entry e : grid.entries) if (!isImported(e)) e.selected = !allSelected;
          grid.notifyItemRangeChanged(0, grid.entries.size());
          countFiles();
        });
    commit.setOnClickListener(v -> importSelected());
    renderFiles();
  }

  TextWatcher watcher(Runnable r) {
    return new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int c, int f) {}

      public void onTextChanged(CharSequence s, int a, int b, int c) {
        r.run();
      }

      public void afterTextChanged(Editable e) {}
    };
  }

  void pickFiles() {
    if (busy) return;
    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    i.setType("*/*");
    i.addCategory(Intent.CATEGORY_OPENABLE);
    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    startActivityForResult(i, 11);
  }

  void pickFolder() {
    if (busy) return;
    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 12);
  }

  boolean isImported(Entry e) {
    return grid.imported.contains(e.uri.toString());
  }

  String size(long bytes) {
    return bytes >= 1048576
        ? String.format(AppLanguage.locale(this), "%.2f MB", bytes / 1048576f)
        : bytes >= 1024
            ? String.format(AppLanguage.locale(this), "%.1f KB", bytes / 1024f)
            : bytes + " B";
  }

  void countFiles() {
    int selected = 0;
    for (Entry e : files) if (e.selected && !grid.imported.contains(e.uri.toString())) selected++;
    commit.setEnabled(!busy && selected > 0);
    commit.setAlpha(commit.isEnabled() ? 1f : .45f);
    commit.setText(busy ? getString(R.string.ui_178) : getString(R.string.add_count, selected));
  }

  void renderFiles() {
    if (importing) {
      grid.refresh();
      countFiles();
    }
  }

  @Override
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (result != RESULT_OK || data == null) return;
    if ((req == 11 || req == 12) && !importing) importPage();
    if (req == 13) {
      setCover(data.getData());
      return;
    }
    if (req == 11) {
      ArrayList<Uri> uris = new ArrayList<>();
      if (data.getClipData() != null)
        for (int n = 0; n < data.getClipData().getItemCount(); n++)
          uris.add(data.getClipData().getItemAt(n).getUri());
      else if (data.getData() != null) uris.add(data.getData());
      busy = true;
      countFiles();
      notice.setText(getString(R.string.ui_178));
      new Thread(() -> {
        ArrayList<Entry> found = new ArrayList<>();
        ArrayList<String> errors = new ArrayList<>();
        for (Uri uri : uris) {
          if (dead) return;
          try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
          } catch (SecurityException | IllegalArgumentException temporaryGrant) {
            // A temporary read grant is sufficient for this import.
          }
          try {
            Entry entry = inspect(uri);
            if (BookIO.supports(entry.name)) found.add(entry);
            else errors.add(getString(R.string.ui_182) + entry.name);
          } catch (Exception e) {
            errors.add(getString(R.string.ui_183));
          }
        }
        runOnUiThread(() -> {
          if (dead) return;
          busy = false;
          for (Entry entry : found) addEntry(entry);
          renderFiles();
          notice.setText(getString(R.string.found_select, files.size()));
          if (!errors.isEmpty()) toast(TextUtils.join("\n", errors.subList(0, Math.min(3, errors.size()))));
        });
      }, "Book-inspection").start();
    } else if (req == 12 && data.getData() != null) {
      Uri tree = data.getData();
      try {
        getContentResolver()
            .takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
      } catch (Exception ignored) {
      }
      busy = true;
      countFiles();
      notice.setText(getString(R.string.ui_186));
      new Thread(
              () -> {
                ArrayList<Entry> found = new ArrayList<>();
                String error = null;
                try {
                  scan(tree, DocumentsContract.getTreeDocumentId(tree), found, 0);
                } catch (Exception e) {
                  error = getString(R.string.ui_187);
                }
                final String msg = error;
                runOnUiThread(
                    () -> {
                      if (dead) return;
                      busy = false;
                      for (Entry e : found) addEntry(e);
                      notice.setText(
                          msg != null ? msg : getString(R.string.found_files, files.size()));
                      renderFiles();
                    });
              })
          .start();
    }
  }

  Entry inspect(Uri uri) {
    String name = getString(R.string.ui_189);
    long bytes = 0, date = 0;
    try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
      if (c != null && c.moveToFirst()) {
        int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME),
            s = c.getColumnIndex(OpenableColumns.SIZE),
            d = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
        if (n >= 0) name = c.getString(n);
        if (s >= 0) bytes = c.getLong(s);
        if (d >= 0) date = c.getLong(d);
      }
    }
    return new Entry(uri, name, bytes, date);
  }

  final HashSet<Uri> knownFiles = new HashSet<>();

  void addEntry(Entry e) {
    if (knownFiles.add(e.uri)) files.add(e);
  }

  void scan(Uri tree, String id, ArrayList<Entry> found, int depth) throws Exception {
    if (depth > 20 || found.size() >= 3000) return;
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
    try (Cursor c =
        getContentResolver()
            .query(
                children,
                new String[] {
                  DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                  DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                  DocumentsContract.Document.COLUMN_MIME_TYPE,
                  DocumentsContract.Document.COLUMN_SIZE,
                  DocumentsContract.Document.COLUMN_LAST_MODIFIED
                },
                null,
                null,
                null)) {
      if (c == null) return;
      while (c.moveToNext()) {
        if (dead || found.size() >= 3000) return;
        String child = c.getString(0), name = c.getString(1), mime = c.getString(2);
        if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime))
          scan(tree, child, found, depth + 1);
        else if (name != null && BookIO.supports(name))
          found.add(
              new Entry(
                  DocumentsContract.buildDocumentUriUsingTree(tree, child),
                  name,
                  c.getLong(3),
                  c.getLong(4)));
      }
    }
  }

  void importSelected() {
    if (busy) return;
    ArrayList<Entry> selected = new ArrayList<>();
    for (Entry e : files) if (e.selected && !isImported(e)) selected.add(e);
    if (selected.isEmpty()) {
      toast(getString(R.string.ui_190));
      return;
    }
    busy = true;
    renderFiles();
    notice.setText(getString(R.string.ui_191));
    new Thread(new BookImportTask(this, selected), "Book-import").start();
  }

  void importComplete(ShelfStore.ImportResult result, Map<Entry, String> failures) {
    if (!ShelfStore.snapshot(this).equals(lastSnapshot)) loadBooks();
    String summary = getString(R.string.added_result, result.added, failures.size());
    if (result.recovered > 0) summary += "\n" + getString(R.string.books_recovered, result.recovered);
    if (result.skipped > 0) summary += "\n" + getString(R.string.books_skipped, result.skipped);
    if (!failures.isEmpty()) {
      StringBuilder message = new StringBuilder(summary);
      for (Map.Entry<Entry, String> failure : failures.entrySet())
        message.append("\n\n").append(failure.getKey().name).append("\n").append(failure.getValue());
      search.setText("");
      renderFiles();
      notice.setText(t("已选中失败项，可重试", "Failed items are selected for retry"));
      new AlertDialog.Builder(this)
          .setTitle(t("部分文档未导入", "Some documents could not be imported"))
          .setMessage(message)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(t("重试失败项", "Retry failed items"), (d, which) -> importSelected())
          .show();
      return;
    }
    toast(summary);
    group = "";
    archive = false;
    shelf();
  }

  String lastSnapshot;

  void loadBooks() {
    String snapshot = ShelfStore.snapshot(this);
    try {
      ArrayList<Book> loaded = ShelfStore.read(snapshot);
      books.clear();
      books.addAll(loaded);
      if (lastSnapshot == null) {
        synchronized (ShelfStore.class) {
          if (snapshot.equals(ShelfStore.snapshot(this))) LibraryDb.sync(this, books);
        }
      }
      lastSnapshot = snapshot;
    } catch (JSONException invalid) {
      toast(t("书架数据读取失败，已保留原记录", "Cannot read library. Existing records are retained."));
    }
  }

  boolean saveBooks() {
    writingBooks = true;
    try {
      synchronized (ShelfStore.class) {
        if (ShelfStore.save(this, lastSnapshot, books)) {
          lastSnapshot = ShelfStore.snapshot(this);
          return true;
        }
      }
    } catch (JSONException invalid) {
      android.util.Log.w("Shelf", "Could not save library", invalid);
    } finally {
      writingBooks = false;
    }
    loadBooks();
    renderShelf();
    toast(t("书架已更新，请重试", "Library changed. Try again."));
    return false;
  }

  void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }

  @Override
  public void onBackPressed() {
    if (manage && !importing) setManage(false);
    else if (importing && !busy) shelf();
    else if (!busy) {
      if (PlaybackService.reader() != null) moveTaskToBack(true);
      else super.onBackPressed();
    } else toast(getString(R.string.ui_196));
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration config) {
    super.onConfigurationChanged(config);
    if (root == null) return;
    if (uiLocale.equals(AppLanguage.locale(this).toLanguageTag())) return;
    boolean wasImporting = importing, wasManage = manage;
    String previousQuery = query;
    HashSet<String> selected = new HashSet<>(selectedBooks);
    if (removeDialog != null) removeDialog.dismiss();
    if (wasImporting) {
      importPage();
      if (busy) notice.setText(getString(R.string.ui_196));
    } else {
      shelf();
      manage = wasManage;
      selectedBooks.addAll(selected);
      manager.setText(getString(manage ? R.string.ui_150 : R.string.ui_148));
    }
    search.setText(previousQuery);
    if (wasImporting) renderFiles();
    else renderShelf();
  }

  @Override
  public Object onRetainNonConfigurationInstance() {
    return removal;
  }

  @Override
  public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    if (grid != null && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) grid.covers.clear();
  }

  @Override
  protected void onDestroy() {
    dead = true;
    if (grid != null) grid.covers.clear();
    undoHandler.removeCallbacks(expireUndo);
    settings().unregisterOnSharedPreferenceChangeListener(shelfObserver);
    if (removeDialog != null) removeDialog.dismiss();
    super.onDestroy();
  }
}
