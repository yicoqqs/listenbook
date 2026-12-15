package com.voicetxt.reader;

import static org.junit.Assert.*;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.speech.tts.Voice;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.MotionEvent;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class ReaderIntegrationTest {
  Context app;
  private static boolean mlKitInitialized;

  @Before
  public void before() {
    app = RuntimeEnvironment.getApplication();
  }

  @After
  public void shutdown() throws Exception {
    LibraryDb.io.submit(() -> {}).get(30, TimeUnit.SECONDS);
    LibraryDb.get(app).close();
    java.lang.reflect.Field field = LibraryDb.class.getDeclaredField("instance");
    field.setAccessible(true);
    field.set(null, null);
  }

  @Test
  public void backgroundServiceTakesOverWithoutRetainingReader() {
    MainActivity reader = Robolectric.buildActivity(MainActivity.class).get();
    reader.prefs = app.getSharedPreferences("reader_handoff", 0);
    reader.readingPrefs = app.getSharedPreferences("reading_settings", 0);
    reader.text = "第一章 测试\n今天读书。\n第二章 结尾\n下一章。\n";
    reader.chapters = MainActivity.parse(reader.text);
    reader.book = "Test";
    reader.bookFile = "book_handoff.txt";
    reader.originalVoiceLanguage = "zh";
    reader.position = 6;
    reader.prefs.edit().putInt("readingAnchor", 2).apply();
    reader.playing = true;
    reader.tools.timer.chapters(0, 2);
    PlaybackService service = Robolectric.buildService(PlaybackService.class).get();
    service.foreground = true;
    PlaybackService.active = service;
    PlaybackService.owner = reader;
    try {
      assertTrue(ServiceReader.handoff(reader));
      assertNull(PlaybackService.owner);
      assertSame(reader.bookFile, PlaybackService.activeBook());
      ServiceReader detached = (ServiceReader) PlaybackService.host;
      assertTrue(detached.state().playing);
      assertEquals(2, detached.timer.stopBefore);
      detached.pause();
      assertFalse(detached.state().playing);
      detached.next();
      assertEquals(1, detached.chapter);
      assertEquals(reader.chapters.get(1).start, reader.prefs.getInt("position", -1));
      assertEquals(2, reader.prefs.getInt("readingAnchor", -1));
      assertEquals(2, reader.prefs.getInt("audioChapter", -1));
      assertEquals(
          Math.round(100f * detached.position / reader.text.length()),
          reader.prefs.getInt("audioPercent", -1));
      assertEquals(Math.round(200f / reader.text.length()), reader.prefs.getInt("percent", -1));
      detached.skip(-15000);
      assertEquals(0, detached.chapter);
      detached.close();
      assertTrue(detached.queue.closed);
    } finally {
      PlaybackService.active = null;
      PlaybackService.owner = null;
      PlaybackService.host = null;
    }
  }

  @Test
  public void shelfShowsLastReadAndDoesNotPurgeOnCancel() throws Exception {
    ShelfActivity a = Robolectric.buildActivity(ShelfActivity.class).setup().get();
    ShelfActivity.Book previous =
        new ShelfActivity.Book("old", "Story", "content://demo/old", 30, 1);
    a.books.add(previous);
    a.settings().edit().putString("lastBook", "old").apply();
    a.books.add(0, new ShelfActivity.Book("new", "Other", "content://demo/new", 10, 2));
    a.saveBooks();
    a.renderShelf();
    assertEquals("old", a.recent().id);
    assertEquals(3, a.grid.getItemCount());
    // A legacy manual bookmark can have a cover percentage but no saved audio percentage.
    a.details(previous)
        .edit()
        .putInt("position", 9)
        .putInt("readingAnchor", 21)
        .putInt("percent", 70)
        .apply();
    a.renderShelf();
    assertFalse(a.recentLabel.getText().toString().contains("70%"));
    a.setManage(true);
    a.toggleBook(previous);
    a.confirmRemove();
    a.removeDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    assertEquals(2, a.books.size());
    a.search.setText("Other");
    assertEquals(1, a.grid.getItemCount());
    a.search.setText("");
    a.selectAll.performClick();
    assertEquals(2, a.selectedBooks.size());
    a.confirmRemove();
    a.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertTrue(a.books.isEmpty());
    a.importPage();
    assertEquals(1, a.grid.getItemCount());
  }

  private void idleUi() {
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
  }

  private void awaitUi(String message, java.util.function.BooleanSupplier condition)
      throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    do {
      idleUi();
      if (condition.getAsBoolean()) return;
      Thread.sleep(15);
    } while (System.nanoTime() < deadline);
    fail(message);
  }

  private ShelfGrid.Cell shelfCell(ShelfActivity shelf, int index) {
    ShelfGrid.Cell cell = shelf.grid.onCreateViewHolder(shelf.area, 0);
    shelf.grid.onBindViewHolder(cell, index);
    return cell;
  }

  private void writeSampleBook(String id, String text) throws IOException {
    try (OutputStream out = app.openFileOutput(LibraryFiles.book(id), 0)) {
      out.write(text.getBytes(StandardCharsets.UTF_8));
    }
  }

  private androidx.recyclerview.widget.RecyclerView findGrid(android.view.View view) {
    if (view instanceof androidx.recyclerview.widget.RecyclerView)
      return (androidx.recyclerview.widget.RecyclerView) view;
    if (view instanceof android.view.ViewGroup) {
      android.view.ViewGroup parent = (android.view.ViewGroup) view;
      for (int i = 0; i < parent.getChildCount(); i++) {
        androidx.recyclerview.widget.RecyclerView child = findGrid(parent.getChildAt(i));
        if (child != null) return child;
      }
    }
    return null;
  }

  @Test
  @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void largeTextNarrowShelfUsesTwoColumnsAndEmptySearchCanBeCleared() {
    float scale = RuntimeEnvironment.getFontScale();
    try {
      RuntimeEnvironment.setFontScale(1.5f);
      ActivityController<ShelfActivity> controller =
          Robolectric.buildActivity(ShelfActivity.class).setup();
      ShelfActivity shelf = controller.get();
      shelf.books.add(new ShelfActivity.Book("lake", "湖边散步", "content://demo/lake", 30, 1));
      shelf.books.add(new ShelfActivity.Book("town", "小镇旧事", "content://demo/town", 40, 2));
      shelf.saveBooks();
      shelf.renderShelf();
      idleUi();
      assertEquals(320, shelf.getResources().getConfiguration().screenWidthDp);
      assertEquals(1.5f, shelf.getResources().getConfiguration().fontScale, .001f);
      androidx.recyclerview.widget.RecyclerView grid = findGrid(shelf.root);
      assertNotNull(grid);
      assertTrue(grid.getLayoutManager() instanceof androidx.recyclerview.widget.GridLayoutManager);
      assertEquals(
          2,
          ((androidx.recyclerview.widget.GridLayoutManager) grid.getLayoutManager())
              .getSpanCount());
      shelf.search.setText("不存在的书");
      idleUi();
      assertTrue(shelf.grid.books.isEmpty());
      assertTrue(shelf.emptyLabel.isShown());
      assertTrue(shelf.emptyLabel.performClick());
      idleUi();
      assertEquals("", shelf.search.getText().toString());
      assertFalse(shelf.emptyLabel.isShown());
      assertEquals(2, shelf.grid.books.size());
      controller.pause().stop().destroy();
    } finally {
      RuntimeEnvironment.setFontScale(scale);
    }
  }

  private void assertChapterText(MainActivity reader, int index) {
    assertEquals(index, reader.renderedChapter);
    MainActivity.Chapter chapter = reader.chapters.get(index);
    String exact = reader.text.substring(chapter.start, chapter.end);
    assertTrue(exact.startsWith(chapter.name));
    assertEquals(exact, reader.content.getText().toString());
    assertFalse(
        "Duplicate chapter title",
        reader.chapterTitle.isShown()
            && reader.chapterTitle.getText().toString().contains(chapter.name));
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void readingModeCanChangeChaptersWithoutMovingTheSavedAudioCue() throws Exception {
    ActivityController<MainActivity> controller = openSampleReader();
    MainActivity reader = controller.get();
    int audioAt = reader.text.indexOf("小草");
    assertTrue(audioAt > 0);
    reader.goTo(audioAt, false);
    assertChapterText(reader, 0);
    assertFalse(reader.readingMode);
    assertTrue(reader.modeBar.performClick());
    idleUi();
    assertTrue(reader.readingMode);
    assertTrue(reader.nextPage.isShown());
    assertTrue(reader.nextPage.performClick());
    idleUi();
    assertChapterText(reader, 1);
    assertFalse(reader.playing);
    assertEquals(audioAt, reader.position);
    assertEquals(0, reader.chapter);
    assertTrue(reader.modeBar.performClick());
    idleUi();
    assertFalse(reader.readingMode);
    assertChapterText(reader, 1);
    reader.closeReader();
    controller.pause().stop().destroy();
    assertEquals(audioAt, reader.prefs.getInt("position", -1));
    assertEquals(1, reader.prefs.getInt("audioChapter", -1));
    int manual = reader.prefs.getInt("readingAnchor", -1);
    assertTrue(manual >= reader.chapters.get(1).start);
    assertTrue(app.getFileStreamPath(reader.bookFile).isFile());
    ActivityController<MainActivity> reopened =
        Robolectric.buildActivity(MainActivity.class, new Intent(reader.getIntent())).setup();
    MainActivity current = reopened.get();
    awaitUi("Reader did not reopen the saved chapter", () -> current.chapters.size() == 2);
    assertTrue(current.manualView);
    assertChapterText(current, 1);
    assertEquals(audioAt, current.position);
    current.closeReader();
    reopened.pause().stop().destroy();
  }

  @Test
  @Config(qualifiers = "zh-rCN-w760dp-h360dp-land-mdpi")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void landscapeReaderLeavesSpaceForTextAndCanToggleReadingMode() throws Exception {
    ActivityController<MainActivity> controller = openSampleReader();
    MainActivity reader = controller.get();
    android.content.res.Configuration config = reader.getResources().getConfiguration();
    assertEquals(android.content.res.Configuration.ORIENTATION_LANDSCAPE, config.orientation);
    assertEquals(760, config.screenWidthDp);
    assertEquals(360, config.screenHeightDp);
    assertTrue(reader.scroll.isShown());
    assertTrue(
        "Reader height: " + reader.scroll.getHeight(), reader.scroll.getHeight() > reader.dp(100));
    assertTrue(reader.modeBar.performClick());
    idleUi();
    assertTrue(reader.readingMode);
    assertFalse(reader.footer.isShown());
    assertTrue(reader.scroll.getHeight() > reader.dp(100));
    assertTrue(reader.modeBar.performClick());
    idleUi();
    assertFalse(reader.readingMode);
    assertTrue(reader.footer.isShown());
    assertTrue(reader.scroll.getHeight() > reader.dp(100));
    controller.pause().stop().destroy();
  }

  @Test
  public void filteringShelfClearsHiddenChecksAndNamesOnlyTheVisibleBook() throws Exception {
    ShelfActivity shelf = Robolectric.buildActivity(ShelfActivity.class).setup().get();
    ShelfActivity.Book hidden =
        new ShelfActivity.Book("hidden", "桥边的小书店", "content://demo/hidden", 30, 1);
    ShelfActivity.Book visible =
        new ShelfActivity.Book("visible", "山间散步笔记", "content://demo/visible", 40, 2);
    for (ShelfActivity.Book b : Arrays.asList(hidden, visible)) {
      shelf.books.add(b);
      writeSampleBook(b.id, b.name);
    }
    shelf.saveBooks();
    shelf.renderShelf();
    shelf.manager.performClick();
    assertTrue(shelfCell(shelf, 0).row.performClick());
    assertEquals(Collections.singleton(hidden.id), shelf.selectedBooks);
    assertTrue(shelfCell(shelf, 0).check.isChecked());
    shelf.search.setText("山间");
    assertTrue(shelf.selectedBooks.isEmpty());
    assertFalse(shelf.removeSelected.isEnabled());
    assertEquals(1, shelf.grid.getItemCount());
    assertFalse(shelfCell(shelf, 0).row.isSelected());
    assertFalse(shelfCell(shelf, 0).check.isChecked());
    shelf.selectAll.performClick();
    assertEquals(Collections.singleton(visible.id), shelf.selectedBooks);
    assertTrue(shelfCell(shelf, 0).check.isChecked());
    shelf.removeSelected.performClick();
    org.robolectric.shadows.ShadowAlertDialog prompt = Shadows.shadowOf(shelf.removeDialog);
    String question = String.valueOf(prompt.getTitle());
    assertTrue(question, question.contains(visible.name));
    assertFalse(question, question.contains(hidden.name));
    ((CheckBox) prompt.getView()).performClick();
    shelf.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    idleUi();
    LibraryDb.io.submit(() -> {}).get(30, TimeUnit.SECONDS);
    shelf.search.setText("");
    assertTrue(shelf.selectedBooks.isEmpty());
    assertEquals(1, shelf.books.size());
    assertEquals(hidden.id, shelf.books.get(0).id);
    assertTrue(app.getFileStreamPath(LibraryFiles.book(hidden.id)).isFile());
    assertFalse(app.getFileStreamPath(LibraryFiles.book(visible.id)).exists());
  }

  @Test
  public void largeLegacyShelfPublishesOnlyVisibleBooksAndHonorsExplicitEmptyValuesOnReopen()
      throws Exception {
    JSONArray old = new JSONArray();
    String prefix = "content://demo/" + "path/".repeat(95);
    for (int i = 0; i < 72; i++) {
      String id = "story" + i;
      old.put(new JSONObject().put("id", id).put("name", id).put("source", prefix + id));
      SharedPreferences.Editor edit = app.getSharedPreferences("reader_" + id, 0).edit();
      if (i == 1) edit.putString("group", "远行");
      if (i >= 2) edit.putBoolean("archived", true);
      if (i == 2) edit.putInt("position", 23);
      edit.apply();
    }
    String source = old.toString();
    assertTrue(source.length() >= 32 * 1024);
    SharedPreferences prefs = app.getSharedPreferences("shelf", 0);
    prefs.edit().putString("books", source).apply();
    for (int pass = 0; pass < 2; pass++) {
      ActivityController<ShelfActivity> controller = Robolectric.buildActivity(ShelfActivity.class);
      ShelfActivity shelf = controller.get();
      // Hold publication, not the UI queue. A partial grid must never expose archived books.
      synchronized (ShelfStore.class) {
        controller.setup();
        assertNull(shelf.grid);
        assertNotNull(findControl(shelf.getWindow().getDecorView(), ProgressBar.class));
      }
      awaitUi("Large shelf did not finish loading", () -> shelf.grid != null);
      assertEquals(72, shelf.books.size());
      assertEquals(2, shelf.grid.books.size());
      assertEquals("story0", shelf.grid.books.get(0).id);
      assertEquals("story1", shelf.grid.books.get(1).id);
      assertEquals("story2", prefs.getString("lastBook", ""));
      assertFalse(shelf.recentRow.isShown());
      openShelfSection(shelf, "远行");
      assertOnlyBook(shelf, "story1");
      openShelfSection(shelf, shelf.t("已归档", "Archive"));
      assertEquals(70, shelf.grid.books.size());
      assertEquals("story2", shelf.grid.books.get(0).id);
      JSONArray saved = LibraryFiles.books(app);
      assertEquals("", saved.getJSONObject(0).getString("group"));
      assertFalse(saved.getJSONObject(0).getBoolean("archived"));
      assertEquals("远行", saved.getJSONObject(1).getString("group"));
      assertTrue(saved.getJSONObject(2).getBoolean("archived"));
      controller.pause().stop().destroy();
      if (pass == 0) {
        // Simulate stale per-book files after migration. An empty group and false are explicit.
        app.getSharedPreferences("reader_story0", 0)
            .edit()
            .putString("group", "远行")
            .putBoolean("archived", true)
            .apply();
        app.getSharedPreferences("reader_story2", 0).edit().putBoolean("archived", false).apply();
      }
    }
  }

  private <T extends android.view.View> T findControl(android.view.View root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof android.view.ViewGroup) {
      android.view.ViewGroup group = (android.view.ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        T match = findControl(group.getChildAt(i), type);
        if (match != null) return match;
      }
    }
    return null;
  }

  @Test
  public void legacyShelfReadsGroupsAndArchiveBeforeAnyEditAndSurvivesReopening() throws Exception {
    // The previous release stored these two attributes only in the per-book preferences.
    JSONArray old = new JSONArray();
    for (String id : Arrays.asList("river", "garden", "winter")) {
      old.put(
          new JSONObject()
              .put("id", id)
              .put("name", id)
              .put("source", "content://demo/" + id)
              .put("date", 1)
              .put("size", 12));
      app.getSharedPreferences("reader_" + id, 0)
          .edit()
          .putString("group", id.equals("garden") ? "随笔" : "游记")
          .putBoolean("archived", id.equals("winter"))
          .apply();
    }
    app.getSharedPreferences("shelf", 0)
        .edit()
        .putString("books", old.toString())
        .putString("lastBook", "winter")
        .apply();
    ActivityController<ShelfActivity> first =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = first.get();
    assertEquals(2, shelf.grid.books.size());
    assertFalse(shelf.recentRow.isShown());
    openShelfSection(shelf, "游记");
    assertOnlyBook(shelf, "river");
    editFirstBook(shelf, shelf.t("设置分组", "Group"));
    submitShelfText("游记", "散文");
    openShelfSection(shelf, "散文");
    assertOnlyBook(shelf, "river");
    editFirstBook(shelf, shelf.t("归档", "Archive"));
    assertTrue(shelf.grid.books.isEmpty());
    assertTrue(shelf.emptyLabel.performClick());
    assertOnlyBook(shelf, "garden");
    SharedPreferences details = app.getSharedPreferences("reader_river", 0);
    assertEquals("散文", details.getString("group", ""));
    assertTrue(details.getBoolean("archived", false));
    first.pause().stop().destroy();

    ActivityController<ShelfActivity> second =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity reopened = second.get();
    assertOnlyBook(reopened, "garden");
    openShelfSection(reopened, reopened.t("已归档", "Archive"));
    assertEquals(2, reopened.grid.books.size());
    reopened.search.setText("RIVER");
    assertOnlyBook(reopened, "river");
    editFirstBook(reopened, reopened.t("取消归档", "Unarchive"));
    reopened.search.setText("");
    assertOnlyBook(reopened, "winter");
    assertFalse(details.getBoolean("archived", false));
    openShelfSection(reopened, "散文");
    assertOnlyBook(reopened, "river");
    second.pause().stop().destroy();
  }

  private void assertOnlyBook(ShelfActivity shelf, String id) {
    assertEquals(1, shelf.grid.books.size());
    assertEquals(id, shelf.grid.books.get(0).id);
  }

  private void pickDialogEntry(String choice) {
    AlertDialog menu = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(menu.isShowing());
    ListView list = menu.getListView();
    for (int i = 0; i < list.getCount(); i++) {
      String label = list.getItemAtPosition(i).toString();
      if (!label.equals(choice) && !label.equals("· " + choice)) continue;
      Shadows.shadowOf(menu).clickOnItem(i);
      idleUi();
      return;
    }
    fail("Missing menu option: " + choice);
  }

  private void openShelfSection(ShelfActivity shelf, String section) {
    assertTrue(shelf.options.performClick());
    pickDialogEntry(section);
  }

  private TextView editButton(ShelfActivity shelf) {
    ArrayList<android.view.View> matches = new ArrayList<>();
    shelf.bottom.findViewsWithText(
        matches, shelf.t("编辑", "Edit"), android.view.View.FIND_VIEWS_WITH_TEXT);
    assertEquals(1, matches.size());
    return (TextView) matches.get(0);
  }

  private void editFirstBook(ShelfActivity shelf, String action) {
    assertTrue(shelfCell(shelf, 1).row.performLongClick());
    assertTrue(editButton(shelf).isEnabled());
    assertTrue(editButton(shelf).performClick());
    pickDialogEntry(action);
  }

  private void submitShelfText(String initial, String next) {
    AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(dialog.isShowing());
    FrameLayout box = (FrameLayout) Shadows.shadowOf(dialog).getView();
    EditText edit = (EditText) box.getChildAt(0);
    assertEquals(initial, edit.getText().toString());
    edit.setText(next);
    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
    idleUi();
  }

  @Test
  public void undoKeepsAnArchivedGroupButReimportShowsThatGroupOnTheMainShelf() throws Exception {
    String body = "第一章 山路\n山路沿河，远处有一座桥。";
    ActivityController<ShelfActivity> first =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = first.get();
    String id = importOneText(shelf, "content://demo/hill", "山路.txt", body).id;
    editFirstBook(shelf, shelf.t("设置分组", "Group"));
    submitShelfText("", "旅行");
    editFirstBook(shelf, shelf.t("归档", "Archive"));
    assertTrue(shelf.grid.books.isEmpty());
    assertTrue(shelf.emptyLabel.performClick());
    assertOnlyBook(shelf, id);
    shelf.manager.performClick();
    confirmRemoval(shelf, false, shelf.books.get(0));
    assertTrue(shelf.books.isEmpty());
    assertTrue(shelf.undoRemove.performClick());
    idleUi();
    assertOnlyBook(shelf, id);
    JSONObject restored = LibraryFiles.books(app).getJSONObject(0);
    assertEquals("旅行", restored.getString("group"));
    assertTrue(restored.getBoolean("archived"));
    if (!shelf.manage) shelf.manager.performClick();
    confirmRemoval(shelf, false, shelf.books.get(0));
    assertTrue(shelf.books.isEmpty());
    first.pause().stop().destroy();

    ActivityController<ShelfActivity> second =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity reopened = second.get();
    ShelfActivity.Book book = importOneText(reopened, "content://demo/moved-hill", "远山.txt", body);
    assertEquals(id, book.id);
    assertOnlyBook(reopened, id);
    JSONObject reimported = LibraryFiles.books(app).getJSONObject(0);
    assertEquals("旅行", reimported.getString("group"));
    assertFalse(reimported.optBoolean("archived", false));
    assertFalse(reopened.details(book).getBoolean("archived", false));
    openShelfSection(reopened, "旅行");
    assertOnlyBook(reopened, id);
    second.pause().stop().destroy();
  }

  @Test
  public void successiveShelfFiltersRefreshActionsAndRenamingInvalidatesSearch() throws Exception {
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    for (String title : Arrays.asList("Lake Walk", "Lake Wind", "Forest Walk")) {
      String id = title.replace(" ", "");
      shelf.books.add(new ShelfActivity.Book(id, title, "content://demo/" + id, 10, 1));
    }
    assertTrue(shelf.saveBooks());
    shelf.renderShelf();
    shelf.manager.performClick();
    shelf.search.setText("lake");
    assertEquals(shelf.getString(R.string.ui_154), shelf.selectAll.getText().toString());
    shelf.selectAll.performClick();
    assertEquals(2, shelf.selectedBooks.size());
    assertFalse(editButton(shelf).isEnabled());
    assertEquals(shelf.getString(R.string.ui_153), shelf.selectAll.getText().toString());
    shelf.search.setText("walk");
    assertEquals(Collections.singleton("LakeWalk"), shelf.selectedBooks);
    assertTrue(editButton(shelf).isEnabled());
    assertEquals(
        shelf.getString(R.string.remove_count, 1), shelf.removeSelected.getText().toString());
    assertEquals(shelf.getString(R.string.ui_154), shelf.selectAll.getText().toString());
    shelf.search.setText("WIND");
    assertTrue(shelf.selectedBooks.isEmpty());
    assertFalse(shelf.removeSelected.isEnabled());
    assertFalse(editButton(shelf).isEnabled());
    assertTrue(shelfCell(shelf, 0).row.performClick());
    assertTrue(editButton(shelf).performClick());
    pickDialogEntry(shelf.t("修改书名", "Rename"));
    submitShelfText("Lake Wind", "Sunset Echo");
    shelf.search.setText("wind");
    assertTrue(shelf.grid.books.isEmpty());
    assertTrue(shelf.selectedBooks.isEmpty());
    assertTrue(shelf.emptyLabel.isShown());
    assertTrue(shelf.emptyLabel.performClick());
    assertEquals(3, shelf.grid.books.size());
    shelf.search.setText("sUnSeT");
    assertOnlyBook(shelf, "LakeWind");
    assertEquals("Sunset Echo", shelf.grid.books.get(0).name);
    controller.pause().stop().destroy();
  }

  @Test
  public void fileFiltersToggleOnlyVisibleNewUrisAndSortingPreservesOtherSelections() {
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    String existing = "content://demo/old";
    shelf.books.add(new ShelfActivity.Book("old", "North Old", existing, 100, 1));
    assertTrue(shelf.saveBooks());
    shelf.importPage();
    ShelfActivity.Entry old = new ShelfActivity.Entry(Uri.parse(existing), "North Old.txt", 100, 1);
    ShelfActivity.Entry north =
        new ShelfActivity.Entry(Uri.parse("content://demo/north"), "North New.txt", 100, 2);
    ShelfActivity.Entry south =
        new ShelfActivity.Entry(Uri.parse("content://demo/south"), "South.txt", 100, 3);
    for (ShelfActivity.Entry entry : Arrays.asList(old, north, south)) shelf.addEntry(entry);
    shelf.addEntry(
        new ShelfActivity.Entry(Uri.parse(north.uri.toString()), "Duplicate.txt", 100, 4));
    shelf.renderFiles();
    assertEquals(3, shelf.grid.getItemCount());
    assertEquals(south.name, shelfCell(shelf, 0).name.getText().toString());
    assertTrue(shelfCell(shelf, 0).row.performClick());
    shelf.search.setText("nOrTh");
    assertEquals(2, shelf.grid.getItemCount());
    assertTrue(shelf.bottom.getChildAt(0).performClick());
    assertTrue(south.selected);
    assertTrue(north.selected);
    assertFalse(old.selected);
    assertEquals(shelf.getString(R.string.add_count, 2), shelf.commit.getText().toString());
    shelf.sort.performClick();
    shelf.bottom.getChildAt(0).performClick();
    assertFalse(north.selected);
    assertTrue(south.selected);
    assertEquals(shelf.getString(R.string.add_count, 1), shelf.commit.getText().toString());
    shelf.search.setText("missing");
    assertEquals(shelf.getString(R.string.ui_181), shelfCell(shelf, 0).name.getText().toString());
    assertTrue(shelf.commit.isEnabled());
    shelf.search.setText("");
    assertEquals(north.name, shelfCell(shelf, 0).name.getText().toString());
    assertEquals(old.name, shelfCell(shelf, 1).name.getText().toString());
    assertEquals(south.name, shelfCell(shelf, 2).name.getText().toString());
    assertTrue(shelfCell(shelf, 2).row.isSelected());
    shelfCell(shelf, 1).row.performClick();
    assertFalse(old.selected);
    shelfCell(shelf, 2).row.performClick();
    assertFalse(shelf.commit.isEnabled());
    assertEquals(shelf.getString(R.string.add_count, 0), shelf.commit.getText().toString());
    controller.pause().stop().destroy();
  }

  @Test
  public void partialImportRetriesOnlyFailuresAndSkipsExistingBooks() throws Exception {
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    ShelfActivity.Entry existing =
        new ShelfActivity.Entry(Uri.parse("content://demo/existing"), "已导入.txt", 30, 1);
    ShelfActivity.Entry success =
        new ShelfActivity.Entry(Uri.parse("content://demo/success"), "成功.txt", 30, 2);
    ShelfActivity.Entry retry =
        new ShelfActivity.Entry(Uri.parse("content://demo/retry"), "重试.txt", 30, 3);
    writeSampleBook("original", "原有正文");
    shelf.books.add(new ShelfActivity.Book("original", "已导入", existing.uri.toString(), 30, 1));
    shelf.saveBooks();
    shelf.renderShelf();
    AtomicInteger oldReads = new AtomicInteger(),
        goodReads = new AtomicInteger(),
        retries = new AtomicInteger();
    org.robolectric.shadows.ShadowContentResolver resolver =
        Shadows.shadowOf(app.getContentResolver());
    resolver.registerInputStreamSupplier(
        existing.uri,
        () -> {
          oldReads.incrementAndGet();
          return new ByteArrayInputStream("旧文件".getBytes(StandardCharsets.UTF_8));
        });
    resolver.registerInputStreamSupplier(
        success.uri,
        () -> {
          goodReads.incrementAndGet();
          return new ByteArrayInputStream("成功的正文".getBytes(StandardCharsets.UTF_8));
        });
    resolver.registerInputStreamSupplier(
        retry.uri,
        () -> {
          String text = retries.incrementAndGet() == 1 ? "   " : "恢复的正文";
          return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
        });
    assertTrue(shelfCell(shelf, 0).row.performClick());
    for (ShelfActivity.Entry entry : Arrays.asList(existing, success, retry)) shelf.addEntry(entry);
    shelf.renderFiles();
    assertTrue(shelf.bottom.getChildAt(0).performClick());
    assertFalse(existing.selected);
    assertTrue(success.selected);
    assertTrue(retry.selected);
    assertTrue(shelf.commit.performClick());
    awaitUi("First import did not finish", () -> !shelf.busy);
    assertTrue(shelf.importing);
    assertEquals(2, shelf.books.size());
    assertFalse(existing.selected);
    assertFalse(success.selected);
    assertTrue(retry.selected);
    assertEquals(0, oldReads.get());
    assertEquals(1, goodReads.get());
    assertEquals(1, retries.get());
    AlertDialog prompt = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertNotNull(prompt);
    assertTrue(prompt.isShowing());
    String message = Shadows.shadowOf(prompt).getMessage().toString();
    assertTrue(message.contains(retry.name));
    assertFalse(message.contains(success.name));
    prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    awaitUi("Retry did not return to the shelf", () -> !shelf.busy && !shelf.importing);
    assertEquals(0, oldReads.get());
    assertEquals(1, goodReads.get());
    assertEquals(2, retries.get());
    assertEquals(3, shelf.books.size());
    assertEquals(3, LibraryFiles.books(app).length());
    for (ShelfActivity.Entry entry : Arrays.asList(existing, success, retry)) {
      assertEquals(
          1, shelf.books.stream().filter(b -> b.source.equals(entry.uri.toString())).count());
    }
    try (InputStream in = app.openFileInput(LibraryFiles.book("original"))) {
      assertEquals("原有正文", BookIO.readStored(in));
    }
    controller.pause().stop().destroy();
  }

  @Test
  public void delayedImportMergesWithNewShelfAfterActivityDestruction() throws Exception {
    ActivityController<ShelfActivity> first =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity old = first.get();
    old.books.add(new ShelfActivity.Book("old", "旧书", "content://demo/old", 10, 1));
    old.books.add(new ShelfActivity.Book("keep", "保留", "content://demo/keep", 20, 2));
    old.saveBooks();
    old.renderShelf();
    Uri source = Uri.parse("content://demo/importing");
    String contents = "第一章 湖畔\n午后起了风，湖面上多了几只小船。";
    CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
    Shadows.shadowOf(app.getContentResolver())
        .registerInputStreamSupplier(
            source,
            () -> {
              started.countDown();
              try {
                if (!release.await(20, TimeUnit.SECONDS))
                  throw new AssertionError("Import timeout");
              } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
              }
              return new ByteArrayInputStream(contents.getBytes(StandardCharsets.UTF_8));
            });
    ShelfActivity current;
    try {
      assertTrue(shelfCell(old, 0).row.performClick());
      assertTrue(old.importing);
      assertFalse(old.commit.isEnabled());
      old.addEntry(new ShelfActivity.Entry(source, "新书.txt", 100, 3));
      old.renderFiles();
      assertFalse(old.commit.isEnabled());
      assertTrue(shelfCell(old, 0).row.performClick());
      assertTrue(old.commit.isEnabled());
      old.commit.performClick();
      assertFalse(old.commit.isEnabled());
      assertTrue("Import did not start", started.await(5, TimeUnit.SECONDS));
      first.pause().stop().destroy();
      assertTrue(old.isDestroyed());
      current = Robolectric.buildActivity(ShelfActivity.class).setup().get();
      current.manager.performClick();
      assertTrue(shelfCell(current, 0).row.performClick());
      current.removeSelected.performClick();
      current.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      idleUi();
      assertEquals(1, current.books.size());
      assertEquals("keep", current.books.get(0).id);
      current.books.get(0).name = "修改后的书名";
      current.saveBooks();
      current.setManage(false);
      assertEquals(1, LibraryFiles.books(app).length());
    } finally {
      release.countDown();
    }
    // Do not call loadBooks or renderShelf. The currently visible shelf must update itself.
    awaitUi(
        "New shelf did not show the completed import",
        () -> current.grid.books.stream().anyMatch(b -> source.toString().equals(b.source)));
    assertEquals(2, current.books.size());
    assertEquals(2, current.grid.books.size());
    assertTrue(current.books.stream().noneMatch(b -> b.id.equals("old")));
    assertTrue(
        current.books.stream().anyMatch(b -> b.id.equals("keep") && b.name.equals("修改后的书名")));
    ShelfActivity.Book added =
        current.books.stream().filter(b -> source.toString().equals(b.source)).findFirst().get();
    assertEquals("新书", added.name);
    try (InputStream in = app.openFileInput(LibraryFiles.book(added.id))) {
      assertEquals(contents, BookIO.readStored(in));
    }
    JSONArray saved = LibraryFiles.books(app);
    List<LibraryDb.Shelf> rows =
        LibraryDb.io.submit(() -> LibraryDb.get(app).query().books()).get(30, TimeUnit.SECONDS);
    assertEquals(2, saved.length());
    assertEquals(2, rows.size());
    for (int i = 0; i < current.books.size(); i++) {
      ShelfActivity.Book item = current.books.get(i);
      assertEquals(item.id, saved.getJSONObject(i).getString("id"));
      assertEquals(item.name, saved.getJSONObject(i).getString("name"));
      assertEquals(item.id, rows.get(i).id);
      assertEquals(item.name, rows.get(i).name);
    }
  }

  @Test
  public void playbackHistoryIsBoundedAndBookmarksSurvive() throws Exception {
    LibraryDb.io
        .submit(
            () -> {
              LibraryDb.Queries q = LibraryDb.get(app).query();
              for (int n = 0; n <= 107; n++) {
                LibraryDb.Mark item = new LibraryDb.Mark();
                item.book = "A";
                item.kind = n == 0 ? "bookmark" : "history";
                item.offset = n;
                q.add(item);
              }
              q.trim("A");
              assertEquals(100, q.list("A", "history").size());
              assertEquals(107, q.list("A", "history").get(0).offset);
              assertEquals(1, q.list("A", "bookmark").size());
              assertEquals(0, q.all("B").size());
            })
        .get(30, TimeUnit.SECONDS);
  }

  @Test
  public void backupMergesWithoutReusingIdsOrOverwritingSettings() throws Exception {
    String id = UUID.randomUUID().toString();
    String text = "第一章 天光\n这是一段模拟的小说正文。";
    try (OutputStream out = app.openFileOutput(LibraryFiles.book(id), 0)) {
      out.write(text.getBytes(StandardCharsets.UTF_8));
    }
    JSONArray entries =
        new JSONArray().put(new JSONObject().put("id", id).put("name", "Reading test"));
    app.getSharedPreferences("shelf", 0)
        .edit()
        .putString("books", entries.toString())
        .putString("lastBook", id)
        .commit();
    app.getSharedPreferences("reader_" + id, 0)
        .edit()
        .putInt("position", 7)
        .putInt("readingAnchor", 12)
        .putInt("audioChapter", 1)
        .putInt("audioPercent", 38)
        .putBoolean("finished", true)
        .commit();
    SharedPreferences settings = app.getSharedPreferences("reading_settings", 0);
    settings.edit().putString("chineseVoiceKey", "test-key").putFloat("rate", 1.25f).commit();
    File backup = new File(app.getCacheDir(), "sample.zip");
    LibraryDb.io
        .submit(
            () -> {
              LibraryDb.Mark b = new LibraryDb.Mark();
              b.book = LibraryFiles.book(id);
              b.kind = "bookmark";
              b.note = "Note";
              b.offset = 6;
              LibraryDb.get(app).query().add(b);
              LibraryFiles.backup(app, Uri.fromFile(backup));
              // The current book has the old ID and title, but a different body. The archive
              // therefore really does need space for a new copy and must not overwrite that ID.
              String replacement = text.replace("天光", "月光");
              writeSampleBook(id, replacement);
              settings.edit().clear().putFloat("rate", 1.5f).commit();
              org.robolectric.shadows.ShadowStatFs.registerStats(app.getFilesDir(), 1000, 100, 100);
              try {
                LibraryFiles.restore(app, Uri.fromFile(backup));
                fail("Expected storage limit");
              } catch (IOException expected) {
              }
              assertEquals(1, LibraryFiles.books(app).length());
              org.robolectric.shadows.ShadowStatFs.registerStats(
                  app.getFilesDir(), 500000, 300000, 300000);
              LibraryFiles.restore(app, Uri.fromFile(backup));
              JSONArray result = LibraryFiles.books(app);
              assertEquals(2, result.length());
              String copy = result.getJSONObject(1).getString("id");
              assertNotEquals(id, copy);
              assertEquals("test-key", settings.getString("chineseVoiceKey", ""));
              assertEquals(1.5f, settings.getFloat("rate", 0), 0.01f);
              assertEquals(7, app.getSharedPreferences("reader_" + copy, 0).getInt("position", 0));
              SharedPreferences restored = app.getSharedPreferences("reader_" + copy, 0);
              assertEquals(12, restored.getInt("readingAnchor", -1));
              assertEquals(1, restored.getInt("audioChapter", -1));
              assertEquals(38, restored.getInt("audioPercent", -1));
              assertEquals(1, LibraryDb.get(app).query().all(LibraryFiles.book(copy)).size());
              try (InputStream in = app.openFileInput(LibraryFiles.book(copy))) {
                assertEquals(text, BookIO.readStored(in));
              }
              try (InputStream in = app.openFileInput(LibraryFiles.book(id))) {
                assertEquals(replacement, BookIO.readStored(in));
              }
              LibraryFiles.restore(app, Uri.fromFile(backup));
              assertEquals(2, LibraryFiles.books(app).length());
              assertEquals(1, LibraryDb.get(app).query().all(LibraryFiles.book(copy)).size());
              LibraryFiles.erase(app, copy);
              assertTrue(app.getFileStreamPath(LibraryFiles.book(id)).isFile());
              return true;
            })
        .get(30, TimeUnit.SECONDS);
  }

  @Test
  public void restoringIdenticalTextTwiceRetainsCurrentProgressAndBookmarks() throws Exception {
    String id = UUID.randomUUID().toString();
    String body = "第一章 早春\n小草发芽了。\n第二章 夏天\n晚风吹来。";
    writeSampleBook(id, body);
    SharedPreferences shelf = app.getSharedPreferences("shelf", 0);
    JSONArray rows = new JSONArray().put(new JSONObject().put("id", id).put("name", "初版书名"));
    shelf.edit().putString("books", rows.toString()).putString("lastBook", id).commit();
    SharedPreferences prefs = app.getSharedPreferences("reader_" + id, 0);
    prefs.edit().putInt("position", 3).putInt("readingAnchor", 8).commit();
    Uri uri = Uri.fromFile(new File(app.getCacheDir(), "same-content.zip"));
    org.robolectric.shadows.ShadowStatFs.registerStats(app.getFilesDir(), 500000, 300000, 300000);
    LibraryDb.io
        .submit(
            () -> {
              LibraryDb.Queries q = LibraryDb.get(app).query();
              addBookmark(id, 3, "备份时的书签");
              LibraryFiles.backup(app, uri);
              // Simulate edits made since the backup, including deleting a bookmark.
              q.erase(LibraryFiles.book(id));
              addBookmark(id, 12, "本机的新书签");
              rows.getJSONObject(0).put("name", "本机新书名");
              shelf.edit().putString("books", rows.toString()).commit();
              prefs
                  .edit()
                  .putInt("position", 12)
                  .putInt("readingAnchor", 20)
                  .putInt("audioPercent", 44)
                  .putInt("percent", 74)
                  .commit();
              for (int n = 0; n < 2; n++) {
                LibraryFiles.RestoreResult skipped = LibraryFiles.restore(app, uri);
                assertEquals(0, skipped.added);
                assertEquals(1, skipped.skipped);
                JSONArray current = LibraryFiles.books(app);
                assertEquals(1, current.length());
                assertEquals(id, current.getJSONObject(0).getString("id"));
                assertEquals("本机新书名", current.getJSONObject(0).getString("name"));
                assertEquals(id, shelf.getString("lastBook", ""));
                assertEquals(12, prefs.getInt("position", -1));
                assertEquals(20, prefs.getInt("readingAnchor", -1));
                assertEquals(44, prefs.getInt("audioPercent", -1));
                assertEquals(74, prefs.getInt("percent", -1));
                List<LibraryDb.Mark> marks = q.list(LibraryFiles.book(id), "bookmark");
                assertEquals(1, marks.size());
                assertEquals("本机的新书签", marks.get(0).note);
                assertEquals(12, marks.get(0).offset);
                assertEquals(
                    1,
                    Arrays.stream(app.fileList())
                        .filter(f -> f.startsWith("book_") && f.endsWith(".txt"))
                        .count());
              }
              // Only an explicit request for an independent copy may bring back the old state.
              LibraryFiles.RestoreResult explicit = LibraryFiles.restore(app, uri, true);
              assertEquals(1, explicit.added);
              assertEquals(0, explicit.skipped);
              JSONArray both = LibraryFiles.books(app);
              assertEquals(2, both.length());
              String copy = both.getJSONObject(1).getString("id");
              assertNotEquals(id, copy);
              SharedPreferences copied = app.getSharedPreferences("reader_" + copy, 0);
              assertEquals(3, copied.getInt("position", -1));
              assertEquals(8, copied.getInt("readingAnchor", -1));
              assertEquals("备份时的书签", q.list(LibraryFiles.book(copy), "bookmark").get(0).note);
              assertEquals(12, prefs.getInt("position", -1));
              assertEquals("本机的新书签", q.list(LibraryFiles.book(id), "bookmark").get(0).note);
              return true;
            })
        .get(30, TimeUnit.SECONDS);
  }

  private void addBookmark(String id, int at, String note) {
    LibraryDb.Mark mark = new LibraryDb.Mark();
    mark.book = LibraryFiles.book(id);
    mark.kind = "bookmark";
    mark.offset = at;
    mark.note = note;
    LibraryDb.get(app).query().add(mark);
  }

  @Test
  public void malformedBackupKeepsExistingBooks() throws Exception {
    app.getSharedPreferences("shelf", 0)
        .edit()
        .putString("books", "[{\"id\":\"original\"}]")
        .commit();
    File f = new File(app.getCacheDir(), "bad.zip");
    try (OutputStream out = new FileOutputStream(f)) {
      out.write(1);
    }
    try {
      LibraryFiles.restore(app, Uri.fromFile(f));
      fail("Expected failure");
    } catch (IOException expected) {
    }
    assertEquals("original", LibraryFiles.books(app).getJSONObject(0).getString("id"));
  }

  @Test
  public void importAndReadingCheckpoints() throws Exception {
    String text = "第一章 开始\n正文。\n第二章 后续\n正文。";
    assertEquals(2, MainActivity.parse(text).size());
    File file = new File(app.getFilesDir(), "s.position");
    ReadingCheckpoint.write(file, "s", text, 3, 10);
    assertEquals(3, ReadingCheckpoint.restore(file, "s", text, 1, 8));
    assertEquals(1, ReadingCheckpoint.restore(file, "s", text, 1, 11));
    byte[] html = "<p>3 < 4, 5 > 1</p><p>&amp;#65;</p>".getBytes(StandardCharsets.UTF_8);
    assertEquals(
        "3 < 4, 5 > 1\n&#65;",
        DocumentImport.read(app, new ByteArrayInputStream(html), "test.html"));
  }

  @Test
  public void shelfCoverAndArchive() throws Exception {
    ShelfActivity a = Robolectric.buildActivity(ShelfActivity.class).setup().get();
    ShelfActivity.Book b = new ShelfActivity.Book("book", "Book", "content://test", 10, 0);
    a.books.add(b);
    a.renderShelf();
    assertEquals(2, a.grid.getItemCount());
    a.details(b).edit().putBoolean("archived", true).apply();
    a.renderShelf();
    assertEquals(1, a.grid.getItemCount());
    a.archive = true;
    a.renderShelf();
    assertEquals(2, a.grid.getItemCount());
    ShelfGrid.Cell holder = a.grid.onCreateViewHolder(a.area, 0);
    a.grid.onBindViewHolder(holder, 1);
    assertEquals("Book", holder.name.getText().toString());
  }

  private void initMlKit() {
    // The ML Kit singleton survives Robolectric's per-test Application resets.
    if (!mlKitInitialized) {
      Robolectric.setupContentProvider(com.google.mlkit.common.internal.MlKitInitProvider.class);
      mlKitInitialized = true;
    }
  }

  private ActivityController<MainActivity> openSampleReader() throws Exception {
    initMlKit();
    String id = "sample_ui";
    String sample = "第一章 春天\n小草发芽了。\n第二章 夏天\n晚风吹来。\n";
    writeSampleBook(id, sample);
    Intent intent =
        new Intent(app, MainActivity.class).putExtra("book_id", id).putExtra("book_name", "Demo");
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class, intent).setup();
    MainActivity a = controller.get();
    awaitUi("Sample reader did not load", () -> !a.chapters.isEmpty());
    assertEquals(2, a.chapters.size());
    assertEquals("Demo", a.title.getText().toString());
    return controller;
  }

  @Test
  public void realReaderCanNavigateAndSetSleepWithoutStartingSpeech() throws Exception {
    ActivityController<MainActivity> controller = openSampleReader();
    MainActivity a = controller.get();
    a.goTo(a.chapters.get(1).start, false);
    assertEquals(1, a.chapter);
    assertFalse(a.playing);
    a.timerButton.performClick();
    assertTrue(org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().isShowing());
    org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().dismiss();
    a.tools.setTimer(0, 1);
    assertEquals(2, a.tools.timer.stopBefore);
    a.tools.setTimer(0, 0);
    assertFalse(a.tools.timer.active());
    a.readingPrefs.edit().putInt("paragraph", 8).putInt("spacing", 12).apply();
    a.tools.applyStyle();
    a.tools.skip(-15);
    assertEquals(0, a.chapter);
    assertFalse(a.playing);
    controller.pause().stop().destroy();
  }

  // Supply only the installed-voice metadata. Robolectric queues the service intent without
  // starting the TTS engine, so the real playback controls can be exercised without audio.
  private void installSampleVoice(MainActivity a) {
    Voice voice = new Voice("sample", Locale.CHINA, 300, 300, false, Collections.emptySet());
    a.system.options.add(new SystemSpeaker.Option("test", "Test", voice, null, 1));
    a.system.initialized = true;
  }

  private ActivityController<MainActivity> openLongReader() throws Exception {
    return openLongReader(false);
  }

  private ActivityController<MainActivity> openLongReader(boolean unpunctuatedTail)
      throws Exception {
    initMlKit();
    String id = "resume_test";
    String line = "清晨沿着湖岸慢慢走。树梢有鸟鸣声。";
    writeSampleBook(
        id,
        "第一章 湖畔\n"
            + line.repeat(12)
            + "\n第二章 山路\n"
            + line.repeat(25)
            + "前面的小路向山顶延伸。"
            + (unpunctuatedTail ? "山路漫漫一直向前延伸".repeat(90) : line.repeat(25)));
    Intent intent =
        new Intent(app, MainActivity.class).putExtra("book_id", id).putExtra("book_name", "山路");
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class, intent).setup();
    MainActivity reader = controller.get();
    awaitUi("Long book did not open", () -> reader.chapters.size() == 2);
    installSampleVoice(reader);
    reader.goTo(reader.text.indexOf("前面的小路"), false);
    assertEquals(1, reader.chapter);
    return controller;
  }

  private void pauseForMinutes(MainActivity reader, int minutes) {
    if (System.currentTimeMillis() < TimeUnit.HOURS.toMillis(1))
      org.robolectric.shadows.ShadowSystemClock.advanceBy(1, TimeUnit.HOURS);
    if (!reader.playing) reader.play.performClick();
    assertTrue(reader.playing);
    reader.tools.soundStarted();
    int at = reader.position;
    reader.play.performClick();
    assertFalse(reader.playing);
    assertEquals(at, reader.position);
    assertTrue(reader.prefs.getLong("pausedAt", 0) > 0);
    assertEquals(at, reader.prefs.getInt("pausedPosition", -1));
    reader
        .prefs
        .edit()
        .putLong("pausedAt", System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(minutes))
        .apply();
  }

  private void assertResumeConsumed(MainActivity reader) {
    assertTrue(reader.playing);
    assertEquals(0, reader.prefs.getLong("pausedAt", 0));
    assertEquals(-1, reader.prefs.getInt("pausedPosition", -1));
  }

  @Test
  public void longPauseRewindsAudioOnceAndNeverMovesTheReadingAnchorOrCrossesAChapter()
      throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int at = reader.position;
    int anchor = reader.text.indexOf("树梢");
    reader.readingAnchor = anchor;
    pauseForMinutes(reader, 6);
    reader.resumeListening();
    assertResumeConsumed(reader);
    assertEquals(1, reader.chapter);
    assertTrue(reader.position < at);
    assertTrue(reader.position >= reader.chapters.get(1).start);
    long replayMs =
        ReadingMediaState.estimateDuration(reader.text, reader.position, at, reader.rate);
    assertTrue("Estimated rewind " + replayMs + " ms", replayMs >= 3500 && replayMs <= 8000);
    assertEquals(anchor, reader.readingAnchor);
    assertEquals(anchor, reader.prefs.getInt("readingAnchor", -1));
    int nearStart = reader.chapters.get(1).start + 2;
    reader.goTo(nearStart, false, true);
    pauseForMinutes(reader, 5);
    reader.resumeListening();
    assertResumeConsumed(reader);
    assertEquals(reader.chapters.get(1).start, reader.position);
    assertEquals(anchor, reader.readingAnchor);
    controller.pause().stop().destroy();
  }

  @Test
  public void serviceResumeRewindsOnlyUntilAnExplicitSeek() throws Exception {
    ActivityController<MainActivity> controller = openLongReader(true);
    MainActivity reader = controller.get();
    reader.play.performClick();
    int original = reader.position;
    ServiceController<PlaybackService> service =
        Robolectric.buildService(PlaybackService.class).create();
    try {
      controller.pause().stop().destroy();
      assertTrue(PlaybackService.host instanceof ServiceReader);
      ServiceReader detached = (ServiceReader) PlaybackService.host;
      detached.pause();
      assertEquals(original, detached.prefs.getInt("pausedPosition", -1));
      if (System.currentTimeMillis() < TimeUnit.HOURS.toMillis(1))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(1, TimeUnit.HOURS);
      long oldPause = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(6);
      detached.prefs.edit().putLong("pausedAt", oldPause).apply();
      detached.play();
      assertTrue(detached.state().playing);
      assertEquals(1, detached.chapter);
      assertTrue(detached.position < original);
      assertFalse(detached.prefs.contains("pausedAt"));
      // No focus acknowledgement has arrived. A denied request must preserve the original cue.
      detached.interrupted("Focus denied");
      assertFalse(detached.state().playing);
      assertEquals(original, detached.position);
      assertEquals(original, detached.prefs.getInt("position", -1));
      assertEquals(original, detached.prefs.getInt("pausedPosition", -1));
      detached.prefs.edit().putLong("pausedAt", oldPause).apply();
      detached.seek(.82f);
      int selected = detached.position;
      assertTrue(selected > original);
      assertFalse(detached.state().playing);
      assertFalse(detached.prefs.contains("pausedAt"));
      assertFalse(detached.prefs.contains("pausedPosition"));
      assertEquals(selected, detached.prefs.getInt("position", -1));
      detached.play();
      assertTrue(detached.state().playing);
      assertEquals(selected, detached.position);
      detached.pause();
      assertTrue(selected >= detached.source.indexOf("山路漫漫"));
      detached.skip(15000);
      assertTrue("Skip forward got stuck inside a long sentence", detached.position > selected);
      assertEquals(detached.position, detached.prefs.getInt("position", -1));
      assertFalse(detached.state().playing);
    } finally {
      if (PlaybackService.host instanceof ServiceReader)
        ((ServiceReader) PlaybackService.host).stop();
      service.destroy();
    }
  }

  @Test
  public void tappingAnAudioHistoryEntryStartsListeningWithoutMovingTheReadingAnchor()
      throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int anchor = reader.text.indexOf("树梢");
    int historyAt = reader.text.indexOf("树梢", reader.chapters.get(1).start);
    reader.readingAnchor = anchor;
    reader.save(true);
    LibraryDb.record(reader, "history", historyAt, "湖畔旧位置");
    reader.tools.marks("history");
    LibraryDb.io.submit(() -> {}).get(30, TimeUnit.SECONDS);
    idleUi();
    AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertNotNull(dialog);
    assertTrue(dialog.isShowing());
    ListView list = dialog.getListView();
    int selected = -1;
    for (int i = 0; i < list.getCount(); i++) {
      String row = list.getItemAtPosition(i).toString();
      if (row.contains("湖畔旧位置")) {
        assertTrue(row.contains(reader.chapterName(reader.chapters.get(1))));
        selected = i;
        break;
      }
    }
    assertTrue("Expected history cue was missing", selected >= 0);
    assertFalse(reader.playing);
    Shadows.shadowOf(dialog).clickOnItem(selected);
    idleUi();
    assertTrue(reader.playing);
    assertEquals(historyAt, reader.position);
    assertEquals(anchor, reader.readingAnchor);
    assertEquals(anchor, reader.prefs.getInt("readingAnchor", -1));
    controller.pause().stop().destroy();
  }

  @Test
  public void shelfShowsNowPlayingOnlyOnTheActiveBookAndClearsItOnPause() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    ShelfActivity shelf = openShelfWhilePlaying(controller);
    shelf.setManage(false);
    String label = shelf.getString(R.string.now_playing);
    assertTrue(shelf.recentLabel.getText().toString().contains(label));
    assertTrue(shelfCell(shelf, 1).info.getText().toString().contains(label));
    assertFalse(shelfCell(shelf, 2).info.getText().toString().contains(label));
    shelf.manager.performClick();
    shelfCell(shelf, 1).row.performClick();
    String selected = shelf.books.get(1).id;
    PlaybackService.host.pause();
    // The test Application has no global PlaybackBubble lifecycle callback.
    shelf.grid.playbackChanged();
    idleUi();
    assertEquals(Collections.singleton(selected), shelf.selectedBooks);
    assertFalse(shelfCell(shelf, 0).info.getText().toString().contains(label));
    assertFalse(shelf.recentLabel.getText().toString().contains(label));
    controller.destroy();
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void locateCurrentChapterClearsSearchAndFindsTheManuallyBrowsedChapter() throws Exception {
    initMlKit();
    String id = "chapter_finder";
    StringBuilder text = new StringBuilder();
    for (int n = 1; n <= 45; n++) text.append("第").append(n).append("章 山路\n沿着小路往前走。\n");
    writeSampleBook(id, text.toString());
    Intent open = new Intent(app, MainActivity.class).putExtra("book_id", id);
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class, open).setup();
    MainActivity reader = controller.get();
    awaitUi("Chapter list did not load", () -> reader.chapters.size() == 45);
    int audioAt = reader.chapters.get(4).start;
    reader.goTo(audioAt, false);
    reader.browseChapter(20);
    int target = reader.renderedChapter;
    assertNotEquals(reader.chapter, target);
    reader.directory();
    ChapterPicker picker = reader.chapterPicker;
    picker.search.setText("第1章");
    idleUi();
    assertEquals(1, picker.list.getCount());
    ArrayList<android.view.View> matches = new ArrayList<>();
    picker.panel.findViewsWithText(
        matches,
        reader.getString(R.string.find_current_chapter),
        android.view.View.FIND_VIEWS_WITH_TEXT);
    assertEquals(1, matches.size());
    assertTrue(matches.get(0).performClick());
    idleUi();
    assertEquals("", picker.search.getText().toString());
    assertEquals(reader.chapters.size(), picker.list.getCount());
    assertTrue(picker.list.getFirstVisiblePosition() <= target);
    assertTrue(picker.list.getLastVisiblePosition() >= target);
    assertEquals(audioAt, reader.position);
    assertFalse(reader.playing);
    picker.dismiss();
    controller.pause().stop().destroy();
  }

  @Test
  public void expiredTimerOnReturnFromServiceDoesNotAutoPlayAgain() throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int at = reader.position;
    reader.tools.setTimer(1, 0);
    org.robolectric.shadows.ShadowSystemClock.advanceBy(1, TimeUnit.MINUTES);
    reader.returningPlayback = true;
    reader.autoPlay = true;
    reader.maybeAutoPlay();
    reader.maybeAutoPlay();
    assertFalse(reader.autoPlay);
    assertFalse(reader.returningPlayback);
    assertFalse(reader.playing);
    assertFalse(reader.tools.timer.active());
    assertNull(PlaybackService.host);
    assertEquals(at, reader.position);
    assertEquals(at, reader.prefs.getInt("position", -1));
    reader.play.performClick();
    assertTrue(reader.playing);
    controller.pause().stop().destroy();
  }

  @Test
  public void loopAndEndOfChapterTimerStopAtTheRepeatedChapterInsteadOfAdvancing()
      throws Exception {
    ActivityController<MainActivity> controller = openSampleReader();
    MainActivity reader = controller.get();
    installSampleVoice(reader);
    reader.goTo(reader.text.indexOf("小草"), false);
    reader.loopPlayback = true;
    reader.tools.setTimer(0, 1);
    reader.play.performClick();
    assertTrue(reader.playing);
    assertEquals(0, reader.chapter);
    reader.queue = new PlaybackQueue(reader);
    assertEquals(1, reader.queue.limit);
    // Deliver the same completion signal as the last utterance of a loop, without synthesizing it.
    reader.activeUtterance = reader.generation + ":continuous";
    reader.spokeAny = true;
    reader.finishPlayback(reader.activeUtterance, reader.chapter);
    assertFalse(reader.playing);
    assertFalse(reader.tools.timer.active());
    assertFalse(reader.finishedBook);
    assertEquals(0, reader.chapter);
    assertEquals(reader.chapters.get(0).start, reader.position);
    assertEquals(reader.position, reader.prefs.getInt("position", -1));
    controller.pause().stop().destroy();
  }

  @Test
  public void shortPauseAndDisabledSmartResumeStartAtTheExactAudioCue() throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int at = reader.position;
    pauseForMinutes(reader, 4);
    reader.play.performClick();
    assertResumeConsumed(reader);
    assertEquals(at, reader.position);
    pauseForMinutes(reader, 30);
    reader.readingPrefs.edit().putBoolean("smartResume", false).apply();
    reader.resumeListening();
    assertResumeConsumed(reader);
    assertEquals(at, reader.position);
    controller.pause().stop().destroy();
  }

  @Test
  public void readingOnlyDoesNotRewindAndExplicitNavigationOverridesAnOldPause() throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int at = reader.position;
    pauseForMinutes(reader, 12);
    Intent reopen = new Intent(reader.getIntent()).putExtra("autoPlay", false);
    reader.onBackPressed();
    controller.pause().stop().destroy();
    ActivityController<MainActivity> second =
        Robolectric.buildActivity(MainActivity.class, reopen).setup();
    MainActivity reading = second.get();
    awaitUi("Reading-only open did not finish", () -> reading.chapters.size() == 2);
    assertFalse(reading.playing);
    assertEquals(at, reading.position);
    assertEquals(at, reading.prefs.getInt("position", -1));
    assertEquals(at, reading.prefs.getInt("pausedPosition", -1));
    int selected = reading.text.lastIndexOf("树梢");
    reading.goTo(selected, false);
    assertFalse(reading.prefs.contains("pausedAt"));
    assertFalse(reading.prefs.contains("pausedPosition"));
    installSampleVoice(reading);
    reading.resumeListening();
    assertResumeConsumed(reading);
    assertEquals(selected, reading.position);
    second.pause().stop().destroy();
  }

  private void repeatTimer(MainActivity reader, String choice) {
    reader.timerButton.performClick();
    AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(dialog.isShowing());
    assertEquals(
        reader.getString(R.string.timer_again, choice),
        dialog.getListView().getItemAtPosition(0).toString());
    Shadows.shadowOf(dialog).clickOnItem(0);
    idleUi();
    assertTrue(reader.tools.timer.active());
  }

  @Test
  public void disablingAndCancellingFadeBothRestoreFullGainDuringPlayback() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity reader = controller.get();
    int position = reader.position;
    reader.tools.setTimer(1, 0);
    idleUi();
    assertEquals(1f, reader.system.gain, .001f);
    org.robolectric.shadows.ShadowSystemClock.advanceBy(45, TimeUnit.SECONDS);
    idleUi();
    assertTrue(reader.system.gain > 0f && reader.system.gain < 1f);
    assertTrue(reader.timerButton.performClick());
    String fade = reader.getString(R.string.timer_fade);
    pickDialogEntry(fade + " ✓");
    assertFalse(reader.readingPrefs.getBoolean("fade", true));
    assertTrue(reader.tools.timer.active());
    assertEquals(1f, reader.system.gain, .001f);
    pickDialogEntry(fade);
    assertTrue(reader.system.gain > 0f && reader.system.gain < 1f);
    pickDialogEntry(reader.getString(R.string.timer_cancel));
    assertFalse(reader.tools.timer.active());
    assertEquals(1f, reader.system.gain, .001f);
    assertTrue(reader.playing);
    assertEquals(position, reader.position);
    controller.pause().stop().destroy();
  }

  private void clickPanelLabel(android.view.View root, String label) {
    ArrayList<android.view.View> matches = new ArrayList<>();
    root.findViewsWithText(matches, label, android.view.View.FIND_VIEWS_WITH_TEXT);
    for (android.view.View view : matches) {
      if (view instanceof TextView
          && label.contentEquals(((TextView) view).getText())
          && view.isShown()
          && view.performClick()) return;
    }
    fail("Missing visible action: " + label);
  }

  private Dialog adjustmentPanel() {
    idleUi();
    Dialog panel = org.robolectric.shadows.ShadowDialog.getLatestDialog();
    assertNotNull(panel);
    assertTrue(panel.isShowing());
    return panel;
  }

  private void dragAdjustment(Dialog panel, float target) {
    SeekBar bar = findControl(panel.getWindow().getDecorView(), SeekBar.class);
    assertNotNull(bar);
    assertTrue(bar.isShown() && bar.isEnabled() && bar.getWidth() > 0);
    long down = android.os.SystemClock.uptimeMillis();
    dragEvent(bar, down, MotionEvent.ACTION_DOWN, .10f);
    dragEvent(bar, down, MotionEvent.ACTION_MOVE, target);
    dragEvent(bar, down, MotionEvent.ACTION_UP, target);
    idleUi();
  }

  private void closeAdjustment(Dialog panel) {
    clickPanelLabel(panel.getWindow().getDecorView(), panel.getContext().getString(R.string.ui_11));
    idleUi();
    assertFalse(panel.isShowing());
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void draggingFontAndSpeedPanelsUpdatesTheReaderAndResumesOnlyExistingPlayback()
      throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int cue = reader.position;
    float originalSize = reader.content.getTextSize();
    clickPanelLabel(reader.getWindow().getDecorView(), reader.getString(R.string.ui_32));
    Dialog font = adjustmentPanel();
    dragAdjustment(font, .8f);
    assertTrue(reader.content.getTextSize() > originalSize);
    int size = reader.readingPrefs.getInt("font", -1);
    assertTrue(size >= 29 && size <= 31);
    assertEquals(size, reader.prefs.getInt("font", -1));
    closeAdjustment(font);
    assertFalse(reader.playing);
    reader.play.performClick();
    assertTrue(reader.playing);
    assertTrue(reader.speedButton.performClick());
    Dialog speed = adjustmentPanel();
    assertFalse(reader.playing);
    dragAdjustment(speed, .35f);
    assertTrue(reader.rate > 1.5f && reader.rate < 2f);
    assertEquals(reader.rate, reader.readingPrefs.getFloat("rate", -1f), .001f);
    closeAdjustment(speed);
    assertTrue(reader.playing);
    assertEquals(cue, reader.position);
    controller.pause().stop().destroy();
  }

  @Test
  public void closingSpeedPanelAfterSleepDeadlineDoesNotRestartUntilTheUserPressesPlay()
      throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity reader = controller.get();
    int cue = reader.position;
    reader.tools.setTimer(1, 0);
    org.robolectric.shadows.ShadowSystemClock.advanceBy(58, TimeUnit.SECONDS);
    idleUi();
    assertTrue(reader.playing);
    assertTrue(reader.tools.timer.active());
    reader.speedButton.performClick();
    Dialog panel = adjustmentPanel();
    assertFalse(reader.playing);
    org.robolectric.shadows.ShadowSystemClock.advanceBy(3, TimeUnit.SECONDS);
    idleUi();
    closeAdjustment(panel);
    assertFalse(reader.playing);
    assertFalse(reader.tools.timer.active());
    assertEquals(cue, reader.position);
    assertTrue(reader.play.performClick());
    assertTrue(reader.playing);
    assertEquals(cue, reader.position);
    controller.pause().stop().destroy();
  }

  @Test
  public void sleepMenuReusesLastDurationOrChapterCountAfterClearAndReopen() throws Exception {
    ActivityController<MainActivity> first = openSampleReader();
    MainActivity reader = first.get();
    reader.tools.setTimer(17, 0);
    reader.tools.setTimer(0, 0);
    assertFalse(reader.tools.timer.active());
    assertEquals(17, reader.readingPrefs.getInt("lastTimer", 0));
    first.pause().stop().destroy();
    ActivityController<MainActivity> second = openSampleReader();
    MainActivity again = second.get();
    assertFalse(again.tools.timer.active());
    long start = android.os.SystemClock.elapsedRealtime();
    repeatTimer(again, again.getString(R.string.timer_minutes, 17));
    long duration = TimeUnit.MINUTES.toMillis(17);
    assertTrue(again.tools.timer.deadline >= start + duration);
    assertTrue(again.tools.timer.deadline <= android.os.SystemClock.elapsedRealtime() + duration);
    again.tools.setTimer(0, 1);
    again.tools.setTimer(0, 0);
    assertEquals(-1, again.readingPrefs.getInt("lastTimer", 0));
    again.goTo(again.chapters.get(1).start, false);
    repeatTimer(again, again.getString(R.string.timer_chapter_end));
    assertEquals(0, again.tools.timer.deadline);
    assertEquals(2, again.tools.timer.stopBefore);
    second.pause().stop().destroy();
  }

  private void dragEvent(SeekBar bar, long down, int action, float fraction) {
    float x =
        bar.getPaddingLeft()
            + fraction * (bar.getWidth() - bar.getPaddingLeft() - bar.getPaddingRight());
    MotionEvent event =
        MotionEvent.obtain(
            down, android.os.SystemClock.uptimeMillis(), action, x, bar.getHeight() / 2f, 0);
    try {
      bar.dispatchTouchEvent(event);
    } finally {
      event.recycle();
    }
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void seekPreviewCommitsOnlyOnReleaseAndCancelPreservesBothPositions() throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int at = reader.position;
    int anchor = reader.text.indexOf("树梢");
    reader.readingAnchor = anchor;
    reader.save(true);
    MainActivity.Chapter chapter = reader.chapters.get(1);
    assertTrue(reader.seek.getWidth() > 0);
    for (int action : new int[] {MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP}) {
      long down = android.os.SystemClock.uptimeMillis();
      dragEvent(reader.seek, down, MotionEvent.ACTION_DOWN, .20f);
      dragEvent(reader.seek, down, MotionEvent.ACTION_MOVE, .80f);
      assertTrue(reader.seeking);
      assertTrue(reader.seekPreview.isShown());
      assertFalse(reader.status.isShown());
      assertFalse(reader.progress.isShown());
      String preview = reader.seekPreview.getText().toString();
      assertTrue(preview, preview.contains(reader.chapterName(chapter)));
      int slider = reader.seek.getProgress();
      assertTrue(preview, slider > 750 && slider < 850);
      assertTrue(preview, preview.contains(Math.round(slider / 10f) + "%"));
      assertTrue(preview, preview.contains("≈"));
      assertEquals(at, reader.position);
      assertEquals(at, reader.prefs.getInt("position", -1));
      dragEvent(reader.seek, down, action, .80f);
      assertFalse(reader.seeking);
      assertFalse(reader.seekPreview.isShown());
      assertTrue(reader.status.isShown());
      assertTrue(reader.progress.isShown());
      if (action == MotionEvent.ACTION_CANCEL) {
        assertEquals(at, reader.position);
      } else {
        int target = ChapterProgress.position(slider / 1000f, chapter.start, chapter.end);
        assertTrue(reader.position > at && reader.position <= target);
        assertTrue(MainActivity.nextSpeechEnd(reader.text, reader.position, chapter.end) > target);
      }
      assertFalse(reader.playing);
      assertEquals(reader.position, reader.prefs.getInt("position", -1));
      assertEquals(anchor, reader.prefs.getInt("readingAnchor", -1));
    }
    controller.pause().stop().destroy();
  }

  private int highlightColor(MainActivity reader, int start, int end) {
    Spanned text = (Spanned) reader.content.getText();
    ForegroundColorSpan[] spans = text.getSpans(0, text.length(), ForegroundColorSpan.class);
    assertEquals(1, spans.length);
    int base = reader.chapters.get(reader.renderedChapter).start;
    assertEquals(start - base, text.getSpanStart(spans[0]));
    assertEquals(end - base, text.getSpanEnd(spans[0]));
    return spans[0].getForegroundColor();
  }

  @Test
  public void pauseChangesHighlightColorWithoutMovingItsRangeOrPlaybackCue() throws Exception {
    ActivityController<MainActivity> controller = openLongReader();
    MainActivity reader = controller.get();
    int at = reader.position;
    reader.play.performClick();
    assertTrue(reader.playing);
    reader.highlight(at, at + 4);
    int active = highlightColor(reader, at, at + 4);
    reader.play.performClick();
    assertFalse(reader.playing);
    assertNotEquals(active, highlightColor(reader, at, at + 4));
    assertEquals(at, reader.position);
    controller.pause().stop().destroy();
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "zh-rCN-w360dp-h760dp-port-mdpi")
  public void manualScrollMovesBookCoverButResumeCardUsesAudioPosition() throws Exception {
    initMlKit();
    ActivityController<ShelfActivity> shelfController =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = shelfController.get();
    String id = "progress";
    String sample = "第一章 湖畔\n" + "午后起了风，湖面上多了几只小船。\n".repeat(72);
    writeSampleBook(id, sample);
    ShelfActivity.Book book =
        new ShelfActivity.Book(id, "湖畔小路", "content://demo/progress", sample.length(), 1);
    shelf.books.add(book);
    shelf.saveBooks();
    shelf.renderShelf();
    assertTrue(shelfCell(shelf, 1).row.performClick());
    Intent read = Shadows.shadowOf(shelf).getNextStartedActivity();
    assertFalse(read.getBooleanExtra("autoPlay", false));
    shelfController.pause().stop();
    ActivityController<MainActivity> first =
        Robolectric.buildActivity(MainActivity.class, read).setup();
    MainActivity reader = first.get();
    awaitUi("Reader did not render the chapter", () -> !reader.chapters.isEmpty());
    int audioAt = (sample.length() + 9) / 10;
    reader.goTo(audioAt, false);
    idleUi();
    reader.scroll.scrollTo(0, reader.content.getHeight() * 7 / 10);
    reader.manualReadingMovement();
    idleUi();
    assertTrue(reader.manualView);
    assertTrue("Manual scroll must move past audio", reader.readingAnchor > sample.length() / 2);
    assertEquals(audioAt, reader.position);
    int readingAt = reader.readingAnchor;
    reader.onBackPressed();
    first.pause().stop().destroy();
    shelfController.restart().start().resume();
    idleUi();
    int readingPercent = Math.round(100f * readingAt / sample.length());
    int audioPercent = Math.round(100f * audioAt / sample.length());
    SharedPreferences prefs = shelf.details(book);
    assertEquals(audioAt, prefs.getInt("position", -1));
    assertEquals(readingAt, prefs.getInt("readingAnchor", -1));
    assertEquals(readingPercent, prefs.getInt("percent", -1));
    assertEquals(audioPercent, prefs.getInt("audioPercent", -1));
    assertEquals(1, prefs.getInt("audioChapter", -1));
    ShelfGrid.Cell cover = shelfCell(shelf, 1);
    awaitUi(
        "Book cover did not show the manual position",
        () ->
            shelf
                .getString(R.string.read_percent, readingPercent)
                .contentEquals(cover.info.getText()));
    assertEquals(android.view.View.VISIBLE, shelf.recentRow.getVisibility());
    assertEquals(android.view.View.VISIBLE, shelf.recentLabel.getVisibility());
    assertEquals(android.view.View.VISIBLE, shelf.recentRead.getVisibility());
    String title = shelf.recentTitle.getText().toString();
    assertTrue(title, title.contains(book.name));
    assertTrue(title, title.contains(shelf.getString(R.string.audio_chapter, 1)));
    String card = shelf.recentLabel.getText().toString();
    assertTrue(card, card.contains(audioPercent + "%"));
    assertFalse(card, card.contains(readingPercent + "%"));
    shelf.recentLabel.performClick();
    Intent resume = Shadows.shadowOf(shelf).getNextStartedActivity();
    assertEquals(id, resume.getStringExtra("book_id"));
    assertTrue(resume.getBooleanExtra("autoPlay", false));
    ActivityController<MainActivity> second =
        Robolectric.buildActivity(MainActivity.class, resume).create();
    MainActivity again = second.get();
    again.system.initialized = false;
    second.start().resume().visible();
    awaitUi("Resume did not load the chapter", () -> !again.chapters.isEmpty());
    installSampleVoice(again);
    again.maybeAutoPlay();
    assertTrue(again.playing);
    assertFalse(again.manualView);
    assertEquals(audioAt, again.position);
    again.closeReader();
    second.pause().stop().destroy();
    assertEquals(readingAt, prefs.getInt("readingAnchor", -1));
    assertTrue(shelf.recentRead.performClick());
    Intent manual = Shadows.shadowOf(shelf).getNextStartedActivity();
    assertEquals(id, manual.getStringExtra("book_id"));
    assertFalse(manual.getBooleanExtra("autoPlay", false));
    ActivityController<MainActivity> reading =
        Robolectric.buildActivity(MainActivity.class, manual).setup();
    MainActivity restored = reading.get();
    awaitUi("Reading position was not restored", () -> !restored.chapters.isEmpty());
    assertFalse(restored.playing);
    assertTrue(restored.manualView);
    assertEquals(readingAt, restored.readingAnchor);
    assertEquals(audioAt, restored.position);
    restored.closeReader();
    reading.pause().stop().destroy();
    shelfController.destroy();
  }

  private ActivityController<MainActivity> startSampleReader() throws Exception {
    ActivityController<MainActivity> controller = openSampleReader();
    MainActivity a = controller.get();
    a.goTo(a.chapters.get(1).start, false);
    installSampleVoice(a);
    a.play.performClick();
    assertTrue("Play button should start the session", a.playing);
    assertSame(a, PlaybackService.reader());
    assertTrue(PlaybackService.host.state().playing);
    return controller;
  }

  @Test
  public void pauseThenToolbarBackEndsSessionAndKeepsPosition() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    int at = a.position;
    a.tools.timer.minutes(android.os.SystemClock.elapsedRealtime(), 10);
    a.setReaderStatus(a.getString(R.string.ui_74));
    a.play.performClick();
    assertFalse(a.playing);
    assertFalse(PlaybackService.host.state().playing);
    assertEquals(a.getString(R.string.ui_67), a.status.getText().toString());
    assertEquals(a.getString(R.string.ui_26), a.play.getContentDescription());
    assertTrue(a.tools.timer.active());
    NotificationManager manager = app.getSystemService(NotificationManager.class);
    manager.createNotificationChannel(
        new NotificationChannel(PlaybackService.CHANNEL, "QA", NotificationManager.IMPORTANCE_LOW));
    manager.notify(
        PlaybackService.NOTIFICATION_ID,
        new Notification.Builder(app, PlaybackService.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build());
    assertNotNull(Shadows.shadowOf(manager).getNotification(PlaybackService.NOTIFICATION_ID));
    assertTrue(a.top.getChildAt(0).performClick());
    assertTrue(a.isFinishing());
    assertFalse(a.tools.timer.active());
    assertNull(Shadows.shadowOf(manager).getNotification(PlaybackService.NOTIFICATION_ID));
    assertNull(PlaybackService.host);
    assertNull(PlaybackService.owner);
    controller.pause().stop().destroy();
    assertEquals(at, a.prefs.getInt("position", -1));
    assertTrue(app.getFileStreamPath(a.bookFile).isFile());
  }

  @Test
  public void delayedPlaybackServiceStartHonorsPauseAndCannotReviveClosedReader() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    Intent request =
        Shadows.shadowOf(a).getAllStartedServices().stream()
            .filter(i -> new ComponentName(a, PlaybackService.class).equals(i.getComponent()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("PlaybackService was not requested"));
    assertEquals(PlaybackService.hostVersion, request.getLongExtra("playback_version", -1));
    a.play.performClick();
    assertFalse(a.playing);
    ServiceController<PlaybackService> pending =
        Robolectric.buildService(PlaybackService.class).create();
    PlaybackService service = pending.get();
    NotificationManager notifications = app.getSystemService(NotificationManager.class);
    try {
      assertEquals(Service.START_NOT_STICKY, service.onStartCommand(request, 0, 1));
      assertSame(a, PlaybackService.reader());
      assertFalse(service.state.playing);
      assertFalse(service.foreground);
      assertFalse(service.wake.isHeld());
      assertFalse(service.audioGuard.held);
      assertNotNull(
          Shadows.shadowOf(notifications).getNotification(PlaybackService.NOTIFICATION_ID));
      a.onBackPressed();
      assertNull(PlaybackService.host);
      assertEquals(Service.START_NOT_STICKY, service.onStartCommand(request, 0, 2));
      assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
      assertEquals(2, Shadows.shadowOf(service).getStopSelfId());
      assertFalse(service.foreground);
      assertFalse(service.wake.isHeld());
      assertNull(PlaybackService.reader());
      assertNull(Shadows.shadowOf(notifications).getNotification(PlaybackService.NOTIFICATION_ID));
    } finally {
      pending.destroy();
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void backgroundingPausedReaderKeepsControlsUntilExplicitBack() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    a.play.performClick();
    PlaybackService.Host controls = PlaybackService.host;
    assertNotNull(controls);
    controller.pause().stop();
    assertSame(controls, PlaybackService.host);
    controller.restart().start().resume();
    assertEquals(a.getString(R.string.ui_67), a.status.getText().toString());
    a.onBackPressed();
    assertNull(PlaybackService.host);
    assertTrue(a.isFinishing());
    controller.pause().stop().destroy();
  }

  @Test
  public void backDuringManualExportAsksBeforeCancelling() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    a.play.performClick();
    PlaybackService.Host controls = PlaybackService.host;
    AudioExport job = a.tools.export = new AudioExport(a);
    job.running = true;
    a.onBackPressed();
    AlertDialog prompt = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(prompt.isShowing());
    prompt.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertFalse(job.cancelled);
    assertFalse(a.isFinishing());
    assertSame(controls, PlaybackService.host);
    a.onBackPressed();
    org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertTrue(job.cancelled);
    assertFalse(a.isFinishing());
    job.running = false;
    a.onBackPressed();
    assertTrue(a.isFinishing());
    assertNull(PlaybackService.host);
    controller.pause().stop().destroy();
  }

  private ShelfActivity openShelfWhilePlaying(ActivityController<MainActivity> controller)
      throws Exception {
    MainActivity a = controller.get();
    PlaybackService.Host controls = PlaybackService.host;
    a.onBackPressed();
    Intent open = Shadows.shadowOf(a).getNextStartedActivity();
    assertNotNull(open);
    assertEquals(ShelfActivity.class.getName(), open.getComponent().getClassName());
    controller.pause().stop();
    assertFalse(a.isFinishing());
    assertSame(a, PlaybackService.reader());
    assertSame(controls, PlaybackService.host);
    assertTrue(controls.state().playing);
    ShelfActivity shelf = Robolectric.buildActivity(ShelfActivity.class, open).setup().get();
    String id = a.getIntent().getStringExtra("book_id");
    shelf.books.add(new ShelfActivity.Book(id, a.book, "content://demo/current", 10, 1));
    shelf.books.add(new ShelfActivity.Book("other", "Other", "content://demo/other", 10, 2));
    try (OutputStream out = app.openFileOutput(LibraryFiles.book("other"), 0)) {
      out.write("Other".getBytes(StandardCharsets.UTF_8));
    }
    shelf.saveBooks();
    shelf.renderShelf();
    shelf.manager.performClick();
    return shelf;
  }

  private void confirmRemoval(ShelfActivity shelf, boolean purge, ShelfActivity.Book... books)
      throws Exception {
    for (ShelfActivity.Book b : books) shelf.toggleBook(b);
    shelf.removeSelected.performClick();
    CheckBox clear = (CheckBox) Shadows.shadowOf(shelf.removeDialog).getView();
    assertFalse(clear.isChecked());
    if (purge) clear.performClick();
    assertEquals(purge, clear.isChecked());
    shelf.removeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    LibraryDb.io.submit(() -> {}).get(30, TimeUnit.SECONDS);
  }

  @Test
  public void ordinaryRemovalBlocksTheEntireSelectionWhileItsBookIsPlaying() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity reader = controller.get();
    ShelfActivity shelf = openShelfWhilePlaying(controller);
    String id = shelf.books.get(0).id;
    String before = ShelfStore.snapshot(app);
    PlaybackService.Host host = PlaybackService.host;
    for (int count = 1; count <= 2; count++) {
      shelf.setManage(true);
      ShelfActivity.Book[] selected =
          shelf.books.subList(0, count).toArray(new ShelfActivity.Book[0]);
      confirmRemoval(shelf, false, selected);
      assertSame(host, PlaybackService.host);
      assertSame(reader, PlaybackService.reader());
      assertTrue(host.state().playing);
      assertEquals(2, shelf.books.size());
      assertEquals(before, ShelfStore.snapshot(app));
      assertFalse(shelf.undoRemove.isShown());
      shelf.setManage(false);
      assertEquals(id, shelf.recent().id);
      assertTrue(shelf.recentRow.isShown());
    }
    host.pause();
    shelf.setManage(true);
    confirmRemoval(shelf, false, shelf.books.get(0), shelf.books.get(1));
    assertTrue(shelf.books.isEmpty());
    assertNull(PlaybackService.host);
    assertTrue(reader.isFinishing());
    assertTrue(shelf.undoRemove.isShown());
    controller.destroy();
  }

  @Test
  public void backAndBatchPurgeDoNotInterruptPlayingBook() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    ShelfActivity shelf = openShelfWhilePlaying(controller);
    confirmRemoval(shelf, true, shelf.books.get(0), shelf.books.get(1));
    assertSame(a, PlaybackService.reader());
    assertTrue(PlaybackService.host.state().playing);
    assertEquals(2, shelf.books.size());
    assertTrue(app.getFileStreamPath(a.bookFile).isFile());
    assertTrue(app.getFileStreamPath(LibraryFiles.book("other")).isFile());
    controller.destroy();
  }

  @Test
  public void undoExpiresAfterSixSecondsAndCannotRestoreThroughAStaleClick() throws Exception {
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    ShelfActivity.Book book = new ShelfActivity.Book("timed", "倒计时", "content://demo/timed", 20, 1);
    shelf.books.add(book);
    writeSampleBook(book.id, "保留正文");
    shelf.saveBooks();
    shelf.renderShelf();
    shelf.manager.performClick();
    confirmRemoval(shelf, false, book);
    TextView undo = shelf.undoRemove;
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS);
    assertTrue(undo.isShown());
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
    assertFalse(undo.isShown());
    undo.performClick();
    idleUi();
    assertTrue(shelf.books.isEmpty());
    assertEquals(0, LibraryFiles.books(app).length());
    assertTrue(app.getFileStreamPath(LibraryFiles.book(book.id)).isFile());
    controller.pause().stop().destroy();
  }

  @Test
  public void cleanupClaimAndLaterReimportInvalidateTheOldUndo() throws Exception {
    String deleted = UUID.randomUUID().toString(), kept = UUID.randomUUID().toString();
    writeSampleBook(deleted, "等待清理的书");
    writeSampleBook(kept, "重新导入的书");
    List<ShelfActivity.Book> books =
        Arrays.asList(
            new ShelfActivity.Book(deleted, "甲", "content://demo/delete", 40, 1),
            new ShelfActivity.Book(kept, "乙", "content://demo/return", 40, 2));
    assertTrue(ShelfStore.save(app, ShelfStore.snapshot(app), books));
    ShelfStore.Removal original =
        new ShelfStore.Removal(books, new HashSet<>(Arrays.asList(deleted, kept)));
    assertTrue(ShelfStore.remove(app, ShelfStore.snapshot(app), original, false));
    assertEquals(
        Collections.singletonList(deleted),
        ShelfStore.claimUnused(app, Collections.singletonList(deleted), ""));
    assertFalse(ShelfStore.recoverable(app, deleted));
    // Reimport through the normal UI while cleanup has claimed the other row.
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    ShelfActivity.Book reimported =
        importOneText(shelf, "content://demo/moved", "新书名.txt", "重新导入的书");
    assertEquals(kept, reimported.id);
    assertEquals(0, ShelfStore.undo(app, original));
    assertEquals(Collections.singleton(kept), ShelfStore.ids(app));
    // A second removal of the same ID has its own undo. The first receipt is now stale.
    shelf.manager.performClick();
    confirmRemoval(shelf, false, reimported);
    assertEquals(0, ShelfStore.undo(app, original));
    assertTrue(ShelfStore.ids(app).isEmpty());
    assertTrue(shelf.undoRemove.performClick());
    assertEquals(Collections.singleton(kept), ShelfStore.ids(app));
    assertEquals("新书名", LibraryFiles.books(app).getJSONObject(0).getString("name"));
    LibraryDb.io.submit(() -> LibraryFiles.erase(app, deleted)).get(30, TimeUnit.SECONDS);
    assertFalse(app.getFileStreamPath(LibraryFiles.book(deleted)).exists());
    controller.pause().stop().destroy();
  }

  @Test
  public void legacyRemovedUuidCopyIsRecoveredOnceForTwoUrisWithIdenticalText() throws Exception {
    String id = UUID.randomUUID().toString();
    String body = "第一章 旧版记录\n这本书在旧版中已移除。";
    writeSampleBook(id, body);
    // A 2.1.0 removal left only the file, preferences and Room records behind.
    app.getSharedPreferences("reader_" + id, 0)
        .edit()
        .putInt("position", 7)
        .putInt("readingAnchor", 12)
        .commit();
    LibraryDb.io.submit(() -> addBookmark(id, 10, "旧版书签")).get(30, TimeUnit.SECONDS);
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    assertTrue(shelf.books.isEmpty());
    assertFalse(shelf.settings().contains("removed:" + id));
    shelf.importPage();
    for (String name : Arrays.asList("first", "second")) {
      Uri uri = Uri.parse("content://demo/" + name);
      Shadows.shadowOf(app.getContentResolver())
          .registerInputStreamSupplier(
              uri, () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
      shelf.addEntry(new ShelfActivity.Entry(uri, name + ".txt", 80, 1));
    }
    shelf.renderFiles();
    shelf.bottom.getChildAt(0).performClick();
    assertTrue(shelf.files.stream().allMatch(e -> e.selected));
    shelf.commit.performClick();
    awaitUi("Legacy reimport did not finish", () -> !shelf.busy && !shelf.importing);
    assertEquals(1, shelf.books.size());
    assertEquals(id, shelf.books.get(0).id);
    assertEquals(Collections.singleton(id), ShelfStore.ids(app));
    SharedPreferences restored = shelf.details(shelf.books.get(0));
    assertEquals(7, restored.getInt("position", -1));
    assertEquals(12, restored.getInt("readingAnchor", -1));
    List<LibraryDb.Mark> marks =
        LibraryDb.io
            .submit(() -> LibraryDb.get(app).query().list(LibraryFiles.book(id), "bookmark"))
            .get(30, TimeUnit.SECONDS);
    assertEquals(1, marks.size());
    assertEquals("旧版书签", marks.get(0).note);
    assertEquals(
        1,
        Arrays.stream(app.fileList())
            .filter(f -> f.startsWith("book_") && f.endsWith(".txt"))
            .count());
    assertFalse(Arrays.stream(app.getCacheDir().list()).anyMatch(f -> f.endsWith(".part")));
    controller.pause().stop().destroy();
  }

  @Test
  public void undoRestoresRemovedBooksInOrderWithoutRevertingNewerEdits() throws Exception {
    ActivityController<ShelfActivity> controller =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = controller.get();
    for (String id : Arrays.asList("a", "b", "c", "d", "e")) {
      shelf.books.add(new ShelfActivity.Book(id, id, "content://demo/" + id, 20, 1));
      writeSampleBook(id, "样本 " + id);
    }
    shelf.saveBooks();
    shelf.renderShelf();
    shelf.manager.performClick();
    confirmRemoval(shelf, false, shelf.books.get(1), shelf.books.get(3));
    assertTrue(shelf.undoRemove.isShown());
    assertEquals(3, shelf.books.size());
    // The user may add or rename another book during the undo window.
    shelf.books.get(1).name = "新的书名";
    shelf.books.add(0, new ShelfActivity.Book("fresh", "新书", "content://demo/fresh", 20, 2));
    writeSampleBook("fresh", "新的正文");
    shelf.saveBooks();
    shelf.renderShelf();
    assertTrue(shelf.undoRemove.performClick());
    idleUi();
    assertFalse(shelf.undoRemove.isShown());
    List<String> expected = Arrays.asList("fresh", "a", "b", "c", "d", "e");
    assertEquals(expected.size(), shelf.books.size());
    JSONArray persisted = LibraryFiles.books(app);
    assertEquals(expected.size(), persisted.length());
    for (int i = 0; i < expected.size(); i++) {
      assertEquals(expected.get(i), shelf.books.get(i).id);
      assertEquals(expected.get(i), persisted.getJSONObject(i).getString("id"));
    }
    assertEquals("新的书名", persisted.getJSONObject(3).getString("name"));
    shelf.setManage(true);
    confirmRemoval(shelf, true, shelf.books.get(2));
    assertFalse(shelf.undoRemove.isShown());
    assertFalse(app.getFileStreamPath(LibraryFiles.book("b")).exists());
    controller.pause().stop().destroy();
  }

  private ShelfActivity.Book importOneText(
      ShelfActivity shelf, String source, String name, String body) throws Exception {
    Uri uri = Uri.parse(source);
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    Shadows.shadowOf(app.getContentResolver())
        .registerInputStreamSupplier(uri, () -> new ByteArrayInputStream(bytes));
    shelf.importPage();
    shelf.addEntry(new ShelfActivity.Entry(uri, name, bytes.length, 1));
    shelf.renderFiles();
    assertTrue(shelfCell(shelf, 0).row.performClick());
    assertTrue(shelf.commit.isEnabled());
    shelf.commit.performClick();
    awaitUi("Import did not finish", () -> !shelf.busy && !shelf.importing);
    assertEquals(1, shelf.books.size());
    assertEquals(1, LibraryFiles.books(app).length());
    return shelf.books.get(0);
  }

  private void checkReimport(boolean purge, boolean renamed, boolean changedBody) throws Exception {
    String original = "第一章 初夏\n小草发芽了。\n第二章 夜晚\n晚风吹来。";
    String uri = "content://demo/story";
    String filename = "故事.txt";
    ActivityController<ShelfActivity> first =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity shelf = first.get();
    ShelfActivity.Book book = importOneText(shelf, uri, filename, original);
    String id = book.id;
    shelf
        .details(book)
        .edit()
        .putInt("position", 10)
        .putInt("readingAnchor", 19)
        .putInt("audioPercent", 37)
        .putInt("audioChapter", 1)
        .putInt("percent", 70)
        .commit();
    LibraryDb.io.submit(() -> addBookmark(id, 8, "保留的书签")).get(30, TimeUnit.SECONDS);
    shelf.manager.performClick();
    confirmRemoval(shelf, purge, book);
    assertTrue(shelf.books.isEmpty());
    assertEquals(!purge, shelf.undoRemove.isShown());
    assertEquals(!purge, app.getFileStreamPath(LibraryFiles.book(id)).isFile());
    first.pause().stop().destroy();
    // A new page cannot use the old page's undo buffer. Only the stored document can match.
    ActivityController<ShelfActivity> second =
        Robolectric.buildActivity(ShelfActivity.class).setup();
    ShelfActivity reopened = second.get();
    String incoming = changedBody ? original.replace("小草", "新芽") : original;
    ShelfActivity.Book found =
        importOneText(
            reopened,
            renamed ? "content://demo/moved" : uri,
            renamed ? "新书名.txt" : filename,
            incoming);
    SharedPreferences prefs = reopened.details(found);
    List<LibraryDb.Mark> marks =
        LibraryDb.io
            .submit(() -> LibraryDb.get(app).query().list(LibraryFiles.book(found.id), "bookmark"))
            .get(30, TimeUnit.SECONDS);
    if (purge || changedBody) {
      assertNotEquals(id, found.id);
      assertEquals(0, prefs.getInt("position", 0));
      assertEquals(-1, prefs.getInt("readingAnchor", -1));
      assertTrue(marks.isEmpty());
    } else {
      assertEquals(id, found.id);
      assertEquals(10, prefs.getInt("position", -1));
      assertEquals(19, prefs.getInt("readingAnchor", -1));
      assertEquals(37, prefs.getInt("audioPercent", -1));
      assertEquals(1, prefs.getInt("audioChapter", -1));
      assertEquals(70, prefs.getInt("percent", -1));
      assertEquals(1, marks.size());
      assertEquals(8, marks.get(0).offset);
      assertEquals("保留的书签", marks.get(0).note);
    }
    try (InputStream in = app.openFileInput(LibraryFiles.book(found.id))) {
      assertEquals(incoming, BookIO.readStored(in));
    }
    second.pause().stop().destroy();
  }

  @Test
  public void ordinaryRemovalThenReimportKeepsIdBothPositionsAndBookmark() throws Exception {
    checkReimport(false, false, false);
  }

  @Test
  public void movedAndRenamedFileStillMatchesItsOriginalText() throws Exception {
    checkReimport(false, true, false);
  }

  @Test
  public void sameUriNameAndByteCountCannotLinkDifferentText() throws Exception {
    checkReimport(false, false, true);
  }

  @Test
  public void reimportAfterExplicitPurgeStartsFresh() throws Exception {
    checkReimport(true, false, false);
  }

  @Test
  public void removingPausedBookWithoutPurgeKeepsProgressAndBookmarks() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    ShelfActivity shelf = openShelfWhilePlaying(controller);
    PlaybackService.host.pause();
    int at = a.position;
    String file = a.bookFile;
    LibraryDb.record(a, "bookmark", at, "sample");
    confirmRemoval(shelf, false, shelf.books.get(0));
    assertNull(PlaybackService.host);
    assertTrue(a.isFinishing());
    assertEquals(1, shelf.books.size());
    assertEquals("other", shelf.books.get(0).id);
    controller.destroy();
    assertEquals(
        1,
        LibraryDb.io
            .submit(() -> LibraryDb.get(app).query().list(file, "bookmark").size())
            .get(30, TimeUnit.SECONDS)
            .intValue());
    assertTrue(app.getFileStreamPath(file).isFile());
    assertTrue(app.getFileStreamPath(file + ".position").isFile());
    assertEquals(at, app.getSharedPreferences("reader_sample_ui", 0).getInt("position", -1));
  }

  @Test
  public void shelfPurgeEndsOnlyMatchingPausedReaderAndDoesNotRestoreDeletedProgress()
      throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    MainActivity a = controller.get();
    ShelfActivity shelf = openShelfWhilePlaying(controller);
    PlaybackService.Host controls = PlaybackService.host;
    controls.pause();
    LibraryDb.record(a, "bookmark", a.position, "sample");
    confirmRemoval(shelf, true, shelf.books.get(1));
    assertSame(controls, PlaybackService.host);
    assertFalse(controls.state().playing);
    assertFalse(a.isFinishing());
    assertFalse(app.getFileStreamPath(LibraryFiles.book("other")).exists());
    assertTrue(app.getFileStreamPath(a.bookFile + ".position").exists());
    assertEquals(1, shelf.books.size());
    confirmRemoval(shelf, true, shelf.books.get(0));
    assertTrue(shelf.books.isEmpty());
    assertNull(PlaybackService.host);
    assertNull(PlaybackService.owner);
    assertTrue(a.isFinishing());
    controller.destroy();
    // onDestroy is delivered *after* the purge, and must not recreate the deleted checkpoint.
    String file = a.bookFile;
    assertTrue(
        LibraryDb.io
            .submit(() -> LibraryDb.get(app).query().all(file).isEmpty())
            .get(30, TimeUnit.SECONDS));
    assertFalse(app.getFileStreamPath(file).exists());
    assertFalse(app.getFileStreamPath(file + ".position").exists());
    assertFalse(app.getSharedPreferences("reader_sample_ui", 0).contains("position"));
  }

  @Test
  public void shelfPurgeClosesPausedServiceAfterReaderHandoff() throws Exception {
    ActivityController<MainActivity> controller = startSampleReader();
    ShelfActivity shelf = openShelfWhilePlaying(controller);
    PlaybackService service = Robolectric.buildService(PlaybackService.class).get();
    service.foreground = true;
    PlaybackService.active = service;
    try {
      controller.destroy();
      assertNull(PlaybackService.owner);
      ServiceReader detached = (ServiceReader) PlaybackService.host;
      assertTrue(detached.state().playing);
      detached.timer.minutes(android.os.SystemClock.elapsedRealtime(), 10);
      detached.pause();
      confirmRemoval(shelf, true, shelf.books.get(0));
      assertTrue(detached.closed);
      assertTrue(detached.queue.closed);
      assertFalse(detached.timer.active());
      assertNull(PlaybackService.host);
      assertFalse(app.getFileStreamPath(detached.file).exists());
      assertEquals(1, shelf.books.size());
      assertEquals("other", shelf.books.get(0).id);
    } finally {
      if (PlaybackService.host instanceof ServiceReader)
        ((ServiceReader) PlaybackService.host).close();
      PlaybackService.active = null;
      PlaybackService.owner = null;
      PlaybackService.host = null;
    }
  }

  @Test
  public void audioRoundTripAndCacheKey() throws Exception {
    File file = AudioCache.file(app, "A", 1, "测试");
    assertNotEquals(file, AudioCache.file(app, "B", 1, "测试"));
    assertNotEquals(file, AudioCache.file(app, "A", 1.2f, "测试"));
    CastPcm original = new CastPcm(new short[] {0, 123, -321, 2048}, 24000);
    AudioCache.put(app, file, original);
    CastPcm cached = AudioCache.read(file);
    assertArrayEquals(original.samples, cached.samples);
    File resampled = new File(app.getCacheDir(), "samples.raw");
    try (RandomAccessFile out = new RandomAccessFile(resampled, "rw")) {
      AudioExport.append(out, new CastPcm(new short[] {100, 200, 300}, 12000));
    }
    assertEquals(12, resampled.length());
  }
}
