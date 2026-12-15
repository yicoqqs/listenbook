package com.voicetxt.reader;

import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import java.util.*;

final class ShelfGrid extends RecyclerView.Adapter<ShelfGrid.Cell> {
  final ShelfActivity a;
  final boolean files;
  final List<ShelfActivity.Book> books = new ArrayList<>();
  final List<ShelfActivity.Book> ordered = new ArrayList<>();
  final List<ShelfActivity.Entry> entries = new ArrayList<>();
  private final List<ShelfActivity.Entry> orderedEntries = new ArrayList<>();
  final Set<String> imported = new HashSet<>();
  private String playingFile = "";
  final ShelfCovers covers = new ShelfCovers();
  static final int[][] palette = {
    {0xfff1e0c6, 0xff744c2c},
    {0xffcbe2dd, 0xff29554e},
    {0xffdadff3, 0xff404871},
    {0xfff4d9d1, 0xff804237},
    {0xffe3e8ca, 0xff465529}
  };

  ShelfGrid(ShelfActivity a, boolean files) {
    this.a = a;
    this.files = files;
  }

  void refresh() {
    refresh(false);
  }

  void refresh(boolean filtering) {
    if (!files) playingFile = currentAudio();
    String needle = a.query.toLowerCase(Locale.ROOT);
    if (files) {
      if (!filtering || orderedEntries.size() != a.files.size()) {
        imported.clear();
        for (ShelfActivity.Book b : a.books) imported.add(b.source);
        orderedEntries.clear();
        orderedEntries.addAll(a.files);
        orderedEntries.sort(
            a.newest
                ? (x, y) -> Long.compare(y.date, x.date)
                : (x, y) -> x.name.compareToIgnoreCase(y.name));
      }
      entries.clear();
      if (needle.isEmpty()) entries.addAll(orderedEntries);
      else for (ShelfActivity.Entry e : orderedEntries)
        if (e.searchName.contains(needle)) entries.add(e);
    } else {
      if (!filtering) {
        ordered.clear();
        ordered.addAll(a.sortedBooks(""));
      }
      books.clear();
      if (needle.isEmpty()) books.addAll(ordered);
      else for (ShelfActivity.Book book : ordered) if (book.matches(needle)) books.add(book);
    }
    notifyDataSetChanged();
  }

  private static String currentAudio() {
    MainActivity reader = PlaybackService.reader();
    if (reader != null && reader.playing) return reader.bookFile;
    if (PlaybackService.host instanceof ServiceReader) {
      ServiceReader background = (ServiceReader) PlaybackService.host;
      if (background.playing) return background.file;
    }
    return "";
  }

  // Media progress updates can arrive several times per second. Only rebind affected covers
  // when a book actually starts or stops, without re-sorting or resetting the user's selection.
  void playbackChanged() {
    if (files || a.dead || a.grid != this) return;
    String next = currentAudio();
    if (next.equals(playingFile)) return;
    String old = playingFile;
    playingFile = next;
    for (int i = 0; i < books.size(); i++) {
      String file = LibraryFiles.book(books.get(i).id);
      if (file.equals(old) || file.equals(next)) notifyItemChanged(i + (a.manage ? 0 : 1));
    }
    ShelfActivity.Book recent = a.recent();
    if (recent != null) a.recentLabel.setText(a.listeningLabel(recent));
  }

  boolean isPlaying(ShelfActivity.Book book) {
    return LibraryFiles.book(book.id).equals(playingFile);
  }

  public int getItemCount() {
    return files ? Math.max(1, entries.size()) : books.size() + (a.manage ? 0 : 1);
  }

  final class Cell extends RecyclerView.ViewHolder {
    final LinearLayout row;
    final TextView name, info, tag;
    final CheckBox check;
    final FrameLayout cover;
    final ImageView art;

    Cell(LinearLayout l) {
      super(l);
      row = l;
      row.setOrientation(files ? 0 : 1);
      row.setPadding(a.dp(7), a.dp(8), a.dp(7), a.dp(12));
      cover = new FrameLayout(a);
      name = a.label("", 16, a.INK);
      info = a.label("", 13, a.GRAY);
      tag = a.label("", 14, a.RED);
      check = new CheckBox(a);
      check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      check.setFocusable(false);
      check.setClickable(false);
      check.setButtonTintList(android.content.res.ColorStateList.valueOf(a.RED));
      art = new ImageView(a);
      art.setScaleType(ImageView.ScaleType.CENTER_CROP);
      if (files) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(1);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        col.addView(name);
        col.addView(info);
        row.addView(tag);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(a.dp(76));
      } else {
        boolean large = a.getResources().getConfiguration().fontScale >= 1.3f;
        row.addView(cover, new LinearLayout.LayoutParams(-1, a.dp(large ? 164 : 136)));
        cover.setClipToOutline(true);
        cover.addView(art, new FrameLayout.LayoutParams(-1, -1));
        cover.addView(name, new FrameLayout.LayoutParams(-1, -1));
        name.setGravity(Gravity.CENTER);
        name.setPadding(a.dp(9), a.dp(12), a.dp(7), a.dp(12));
        name.setTypeface(Typeface.SERIF, Typeface.BOLD);
        check.setBackground(a.bg(Color.WHITE, 6));
        cover.addView(check, new FrameLayout.LayoutParams(a.dp(32), a.dp(32), Gravity.TOP | Gravity.END));
        tag.setPadding(0, a.dp(6), 0, 0);
        tag.setMaxLines(2);
        tag.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tag);
        info.setPadding(0, a.dp(5), 0, 0);
        info.setMaxLines(1);
        info.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(info);
      }
      name.setMaxLines(files ? 2 : 4);
      name.setEllipsize(TextUtils.TruncateAt.END);
    }
  }

  public Cell onCreateViewHolder(ViewGroup parent, int type) {
    LinearLayout l = new LinearLayout(a);
    l.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
    return new Cell(l);
  }

  public void onBindViewHolder(Cell h, int i) {
    h.row.setOnLongClickListener(null);
    h.row.setOnClickListener(null);
    h.row.setSelected(false);
    h.row.setBackground(null);
    ShelfCovers.cancel(h);
    h.name.setVisibility(View.VISIBLE);
    h.tag.setVisibility(View.VISIBLE);
    h.check.setVisibility(View.GONE);
    h.row.setContentDescription(null);
    h.info.setTextColor(a.GRAY);
    h.info.setTypeface(Typeface.DEFAULT);
    if (files) {
      if (entries.isEmpty()) {
        h.name.setText(a.files.isEmpty() ? BookIO.FORMATS : a.getString(R.string.ui_181));
        h.info.setText("");
        h.tag.setText("");
        return;
      }
      ShelfActivity.Entry e = entries.get(i);
      boolean added = imported.contains(e.uri.toString());
      h.name.setText(e.name);
      h.info.setText(
          a.size(e.size)
              + (e.date == 0
                  ? ""
                  : "  ·  " + java.text.DateFormat.getDateInstance().format(new Date(e.date))));
      h.tag.setText(added ? a.getString(R.string.ui_177) : e.selected ? "●" : "○");
      h.tag.setTextSize(added ? 13 : 24);
      h.row.setSelected(e.selected);
      h.row.setOnClickListener(
          v -> {
            if (!a.busy && !added) {
              e.selected = !e.selected;
              a.countFiles();
              int p = h.getBindingAdapterPosition();
              if (p >= 0) notifyItemChanged(p);
            }
          });
      return;
    }
    if (!a.manage && i == 0) {
      h.row.setGravity(Gravity.CENTER_HORIZONTAL);
      h.cover.getLayoutParams().width = a.books.isEmpty() ? a.dp(122) : ViewGroup.LayoutParams.MATCH_PARENT;
      h.cover.setBackground(a.bg(Color.WHITE, 6));
      h.name.setPadding(0, 0, 0, 0);
      h.name.setText("＋");
      h.name.setTextSize(42);
      h.name.setTextColor(a.RED);
      h.info.setVisibility(View.GONE);
      h.tag.setText(R.string.ui_166);
      h.tag.setTextColor(a.INK);
      h.tag.setGravity(Gravity.CENTER);
      h.row.setContentDescription(a.getString(R.string.ui_166));
      h.row.setOnClickListener(v -> a.importPage());
      return;
    }
    ShelfActivity.Book b = books.get(i - (a.manage ? 0 : 1));
    h.row.setGravity(Gravity.START);
    h.cover.getLayoutParams().width = ViewGroup.LayoutParams.MATCH_PARENT;
    int[] theme = palette[Math.floorMod(b.name.hashCode(), palette.length)];
    GradientDrawable jacket = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
        new int[] {shade(theme[0], .87f), theme[0], shade(theme[0], .95f)});
    jacket.setCornerRadius(a.dp(8));
    h.cover.setBackground(jacket);
    h.check.setVisibility(a.manage ? View.VISIBLE : View.GONE);
    h.name.setPadding(a.dp(8), a.dp(a.manage ? 32 : 8), a.dp(8), a.dp(8));
    h.name.setTextSize(16);
    h.name.setTextColor(theme[1]);
    h.name.setText(b.name);
    boolean selected = a.selectedBooks.contains(b.id);
    h.check.setChecked(selected);
    h.row.setSelected(selected);
    h.tag.setText(b.name);
    h.tag.setGravity(Gravity.START);
    h.tag.setVisibility(View.GONE);
    h.tag.setTextColor(selected ? a.RED : a.INK);
    if (selected) h.row.setBackground(a.bg(0xffffede9, 8));
    h.info.setVisibility(View.VISIBLE);
    int progress = a.details(b).getInt("percent", 0);
    if (isPlaying(b)) {
      h.info.setTextColor(a.RED);
      h.info.setTypeface(Typeface.DEFAULT_BOLD);
      h.info.setText("▶  " + a.getString(R.string.now_playing));
    } else h.info.setText(progress == 100 ? Ui.t(a, "已读完", "Finished")
        : progress <= 0 ? a.getString(R.string.shelf_unread)
        : a.getString(R.string.read_percent, progress));
    h.row.setContentDescription(b.name + " · " + h.info.getText());
    h.row.setOnClickListener(
        v -> {
          if (a.manage) a.toggleBook(b);
          else a.open(b);
        });
    h.row.setOnLongClickListener(
        v -> {
          if (!a.manage) a.setManage(true);
          a.toggleBook(b);
          return true;
        });
    covers.bind(h, b.id, a.getFilesDir());
  }

  @Override public void onViewRecycled(Cell cell) {
    ShelfCovers.cancel(cell);
    super.onViewRecycled(cell);
  }

  private static int shade(int color, float amount) {
    return Color.rgb(Math.round(Color.red(color) * amount), Math.round(Color.green(color) * amount),
        Math.round(Color.blue(color) * amount));
  }
}
