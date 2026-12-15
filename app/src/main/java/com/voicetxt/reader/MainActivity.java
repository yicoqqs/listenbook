package com.voicetxt.reader;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.function.IntFunction;
import java.util.regex.*;

public class MainActivity extends Activity {
  final int RED = 0xffbf3026, INK = 0xff292b30, GRAY = 0xff60646c;
  LinearLayout root, voiceBar, body, footer, top, modeBar;
  LinearLayout workspace, textPane;
  ScrollView controlsPane;
  TextView modeLabel, nextPage, previousPage;
  boolean readingMode = false;
  String activeUtterance = "";
  boolean readerVisible = false;
  boolean readerClosed;
  int latestHighlightStart = -1, latestHighlightEnd = -1;
  String latestStatus = "";
  long lastSaveAt = 0, highlightUpdates = 0, progressUpdates = 0;
  AudioGuard previewGuard;
  int focusGeneration = -1;
  long checkpointVersion = 0;
  int renderedChapter = -1, mediaDurationChapter = -1;
  float mediaDurationRate = -1;
  long mediaDuration = 1000;
  final ReaderTools tools = new ReaderTools(this);
  PlaybackQueue queue;
  PlaybackWindow window;
  int windowIndex;
  boolean autoPlay, finishedBook, skipReported, spokeAny, manualView;
  boolean returningPlayback;
  private int beforeFocus = -1;
  int readingAnchor = -1;
  int castRetry;
  final Handler retryHandler = new Handler(Looper.getMainLooper());
  boolean loopPlayback = false;
  TextView playbackMode;
  int completedBooks = 0;
  float touchX, touchY;
  float swipeX, swipeY;
  boolean swipeEligible, swiping, modeAnimating, swipeOriginalMode, swipeTargetMode;
  android.graphics.Bitmap swipeBitmap;
  ImageView swipePreview;
  android.animation.ValueAnimator modeAnimator;
  float swipeOffset;
  int swipeScroll;
  TextView title,
      status,
      content,
      chapterTitle,
      voiceButton,
      speedButton,
      play,
      progress,
      nightButton;
  TextView translationAttribution, timerButton;
  ReaderScrollView scroll;
  final ReadingFollowState readingFollow = new ReadingFollowState();
  final Handler followHandler = new Handler(Looper.getMainLooper());
  final Runnable followResume = this::resumeReadingFollow;
  ListeningSeek seek;
  TextView seekPreview;
  boolean seeking = false;
  int seekingChapter = -1;
  OfflineSpeaker offline;
  DlnaCast cast;
  DlnaSpeech castSpeech;
  SpeechStartupTiming startupTiming;
  static final long MODEL_IDLE_MS = 120000;
  final Handler modelHandler = new Handler(Looper.getMainLooper());
  final Runnable modelRelease = this::releaseIdleModel;
  SystemSpeaker system;
  final Runnable importedVoicesChanged = this::refreshImportedVoices;

  void refreshImportedVoices() {
    if (!destroyed && languagePicker != null && languagePicker.isShowing())
      languagePicker.refresh();
    if (!destroyed && voicePicker != null && voicePicker.isShowing()) voicePicker.refresh();
  }

  static final class VoiceChange {
    final String key, language, previous;
    final int requestedAt;
    PackageSpeaker prepared;
    boolean ready;

    VoiceChange(String key, String language, String previous, int at) {
      this.key = key;
      this.language = language;
      this.previous = previous;
      requestedAt = at;
    }
  }

  VoiceChange pendingVoiceChange;
  long voiceChangesApplied;
  int lastVoiceChangePosition = -1;
  VoicePicker voicePicker;
  ChapterPicker chapterPicker;
  ReadingLanguagePicker languagePicker;
  Set<String> pendingTranslationModels;
  AlertDialog translationModelsDialog;
  String previewKey = "";
  OfflineTranslation translation;
  OfflineTranslation.Session translatedSession;
  boolean voiceInstallRequested = false;
  String readingLanguage = "";
  int languageRequest = 0;
  ProgressDialog languageProgress;
  String systemVoiceKey = "", originalVoiceLanguage = "";
  OriginalVoicePlanner originalPlanner;
  boolean offlineReady = false;
  int offlineVoice = 1000;
  ArrayList<Chapter> chapters = new ArrayList<>();
  String text = "", book = "", bookFile = "book.txt";
  int position = 0, chapter = 0, generation = 0, loadGeneration = 0, spokenStart = 0;
  boolean ready = false, playing = false, night = false, destroyed = false;
  float rate = 1f;
  android.content.SharedPreferences prefs, readingPrefs;

  static class Chapter {
    String name;
    int generatedTitle = 0, part = 1;
    int start, end, bodyStart;

    Chapter(String n, int s, int e) {
      name = n;
      start = s;
      bodyStart = s;
      end = e;
    }
  }

  int dp(float n) {
    return (int) (getResources().getDisplayMetrics().density * n + .5f);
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
    LinearLayout v = new LinearLayout(this);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  GradientDrawable bg(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  TextView action(String s, int size, int color, LinearLayout parent) {
    TextView v = label(s, size, color);
    v.setGravity(Gravity.CENTER);
    v.setMaxLines(2);
    v.setEllipsize(TextUtils.TruncateAt.END);
    v.setPadding(dp(6), dp(2), dp(6), dp(2));
    v.setMinHeight(dp(48));
    parent.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
    return v;
  }

  long managedVoiceRevision;
  String uiLocale = "";

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    String id = getIntent().getStringExtra("book_id");
    autoPlay = getIntent().getBooleanExtra("autoPlay", false);
    getIntent().removeExtra("autoPlay");
    book = getIntent().getStringExtra("book_name");
    if (book == null) book = getString(R.string.ui_13);
    if (id != null) bookFile = "book_" + id + ".txt";
    ServiceReader.attach(this);
    prefs = getSharedPreferences(id == null ? "reader" : "reader_" + id, 0);
    readingPrefs = getSharedPreferences("reading_settings", 0);
    VoiceLanguages.migrate(readingPrefs);
    managedVoiceRevision = readingPrefs.getLong("voice_selection_revision", 0);
    rate = readingPrefs.getFloat("rate", prefs.getFloat("rate", 1f));
    night = prefs.getBoolean("night", false);
    offlineVoice = readingPrefs.getInt("offlineVoice", 1000);
    if (offlineVoice == 58) offlineVoice = 2010;
    else if (offlineVoice == 59) offlineVoice = 2015;
    else if (offlineVoice == 60) offlineVoice = 2021;
    else if (offlineVoice != 1000 && offlineVoice < 2000) offlineVoice = 1000;
    systemVoiceKey = readingPrefs.getString("systemVoiceKey", "");
    if (!readingPrefs.getBoolean("flowVoiceDefaultV1", false)) {
      offlineVoice = 1000;
      readingPrefs
          .edit()
          .putInt("offlineVoice", 1000)
          .putBoolean("flowVoiceDefaultV1", true)
          .apply();
    }
    readingLanguage = readingPrefs.getString("readingLanguage", "");
    systemVoiceKey =
        readingPrefs.getString(readingVoicePreference(voiceLanguage()), systemVoiceKey);
    loopPlayback = readingPrefs.getBoolean("loopPlayback", false);
    previewGuard =
        new AudioGuard(
            this,
            reason -> {
              stop();
              setReaderStatus(reason);
            });
    build();
    translation = new OfflineTranslation(this);
    translation.available();
    initTts();
    restore();
  }

  void build() {
    uiLocale = AppLanguage.locale(MainActivity.this).toLanguageTag();
    getWindow().setStatusBarColor(Color.WHITE);
    getWindow().setNavigationBarColor(Color.WHITE);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    root = new LinearLayout(this);
    root.setOrientation(1);
    root.setBackgroundColor(Color.WHITE);
    setContentView(root);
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
    top = row();
    top.setPadding(dp(12), 0, dp(12), 0);
    root.addView(top, new LinearLayout.LayoutParams(-1, dp(48)));
    TextView menu = label("☰", 25, INK);
    menu.setGravity(Gravity.CENTER);
    top.addView(menu, new LinearLayout.LayoutParams(dp(48), -1));
    menu.setContentDescription(getString(R.string.models_back));
    menu.setText("‹");
    menu.setOnClickListener(v -> onBackPressed());
    title = label(book, 18, INK);
    title.setGravity(Gravity.CENTER);
    title.setSingleLine(true);
    title.setEllipsize(TextUtils.TruncateAt.END);
    title.setTypeface(null, Typeface.BOLD);
    top.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
    timerButton = label(tools.timerLabel(), 13, RED);
    timerButton.setGravity(Gravity.CENTER);
    timerButton.setMinWidth(dp(52));
    timerButton.setOnClickListener(v -> tools.timerMenu());
    top.addView(timerButton, new LinearLayout.LayoutParams(-2, -1));
    ImageView add = new ImageView(this);
    add.setImageResource(R.drawable.reader_cast);
    add.setColorFilter(RED);
    add.setScaleType(ImageView.ScaleType.CENTER);
    top.addView(add, new LinearLayout.LayoutParams(dp(60), -1));
    add.setContentDescription(getString(R.string.cast_button));
    add.setOnClickListener(v -> CastMenu.show(this));
    voiceBar = new LinearLayout(this);
    voiceBar.setOrientation(1);
    voiceBar.setPadding(dp(14), 0, dp(14), 0);
    voiceBar.setBackgroundColor(0xfff7f7f8);
    root.addView(voiceBar);

    LinearLayout chips = row();
    voiceBar.addView(chips);
    voiceButton = action(getString(R.string.ui_15), 13, GRAY, chips);
    speedButton =
        action(
            String.format(AppLanguage.locale(MainActivity.this), getString(R.string.ui_16), rate),
            13,
            GRAY,
            chips);
    TextView settings = action(getString(R.string.ui_17), 13, GRAY, chips);
    if (getResources().getConfiguration().fontScale >= 1.3f) {
      for (TextView item : new TextView[] {voiceButton, speedButton, settings})
        item.setPadding(dp(1), dp(4), dp(1), dp(4));
    }
    voiceButton.setContentDescription(getString(R.string.ui_18));
    voiceButton.setOnClickListener(v -> chooseReadingLanguage());
    speedButton.setOnClickListener(v -> chooseSpeed());
    settings.setOnClickListener(v -> chooseVoice());
    translationAttribution = label("HY-MT1.5", 11, GRAY);
    translationAttribution.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams attributionParams = new LinearLayout.LayoutParams(dp(150), dp(22));
    attributionParams.gravity = Gravity.CENTER_HORIZONTAL;
    root.addView(translationAttribution, attributionParams);
    translationAttribution.setVisibility(readingLanguage.isEmpty() ? View.GONE : View.VISIBLE);
    scroll =
        new ReaderScrollView(
            this,
            new ReaderScrollView.Listener() {
              public void movement() {
                manualReadingMovement();
              }

              public void released() {
                scheduleReadingFollow();
              }
            });
    scroll.setFillViewport(true);
    workspace = new LinearLayout(this);
    root.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
    textPane = new LinearLayout(this);
    textPane.setOrientation(LinearLayout.VERTICAL);
    workspace.addView(textPane);
    textPane.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    body = new LinearLayout(this);
    body.setOrientation(1);
    body.setPadding(dp(22), dp(12), dp(22), dp(16));
    scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
    chapterTitle = label(getString(R.string.ui_19), 20, 0xff1ba6c8);
    chapterTitle.setTypeface(null, Typeface.BOLD);
    body.addView(chapterTitle);
    content = label(getString(R.string.ui_20), 21, INK);
    content.setGravity(Gravity.TOP);
    content.setLineSpacing(dp(8), 1.08f);
    content.setPadding(0, dp(10), 0, 0);
    content.setTextIsSelectable(false);
    content.setOnTouchListener(
        (v, event) -> {
          if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touchX = event.getX();
            touchY = event.getY();
            return true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            if (Math.abs(event.getY() - touchY)
                > android.view.ViewConfiguration.get(this).getScaledTouchSlop())
              v.getParent().requestDisallowInterceptTouchEvent(false);
            return true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            if (Math.abs(event.getX() - touchX) < dp(12)
                && Math.abs(event.getY() - touchY) < dp(12))
              readFromTouch(event.getX(), event.getY());
            return true;
          }
          return true;
        });
    body.addView(content, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout pages = row();
    previousPage = action(getString(R.string.ui_25), 15, RED, pages);
    nextPage = action(getString(R.string.ui_27), 15, RED, pages);
    previousPage.setOnClickListener(v -> browseChapter(-1));
    nextPage.setOnClickListener(v -> browseChapter(1));
    body.addView(pages);
    modeBar = row();
    modeBar.setGravity(Gravity.CENTER);
    modeBar.setMinimumHeight(dp(48));
    modeBar.setFocusable(true);
    modeBar.setOnClickListener(v -> setReadingMode(!readingMode));
    textPane.addView(modeBar, new LinearLayout.LayoutParams(-1, -2));
    modeLabel = label("", 13, GRAY);
    modeLabel.setPadding(dp(18), dp(5), dp(18), dp(5));
    modeLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    modeBar.addView(modeLabel);
    footer = new LinearLayout(this);
    footer.setOrientation(1);
    footer.setPadding(dp(14), 0, dp(14), 0);
    controlsPane = new ScrollView(this);
    controlsPane.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    controlsPane.addView(footer, new ScrollView.LayoutParams(-1, -2));
    workspace.addView(controlsPane);
    arrangeReader();
    status = label(getString(R.string.ui_23), 12, GRAY);
    status.setSingleLine(true);
    status.setEllipsize(TextUtils.TruncateAt.END);
    LinearLayout infoRow = row();
    infoRow.setMinimumHeight(dp(24));
    footer.addView(infoRow, new LinearLayout.LayoutParams(-1, -2));
    infoRow.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
    seekPreview = label("", 13, RED);
    seekPreview.setSingleLine(true);
    seekPreview.setEllipsize(TextUtils.TruncateAt.END);
    seekPreview.setVisibility(View.GONE);
    infoRow.addView(seekPreview, new LinearLayout.LayoutParams(0, -2, 1));
    seek = new ListeningSeek(this);
    seek.setProgressDrawable(getDrawable(R.drawable.player_seek_track));
    seek.setThumb(getDrawable(R.drawable.player_seek_thumb));
    seek.setSplitTrack(false);
    seek.setThumbOffset(dp(7));
    seek.setProgressTintList(android.content.res.ColorStateList.valueOf(RED));
    seek.setThumbTintList(android.content.res.ColorStateList.valueOf(RED));
    footer.addView(seek, new LinearLayout.LayoutParams(-1, dp(30)));
    progress = label(getString(R.string.ui_24), 11, GRAY);
    progress.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
    progress.setSingleLine(true);
    progress.setEllipsize(TextUtils.TruncateAt.END);
    infoRow.addView(progress, new LinearLayout.LayoutParams(0, -2, 1.35f));
    FrameLayout controls = new FrameLayout(this);
    footer.addView(controls, new LinearLayout.LayoutParams(-1, dp(96)));
    boolean narrow = getResources().getConfiguration().screenWidthDp < 344 || sideControls();
    LinearLayout transport = row();
    transport.setGravity(Gravity.CENTER);
    FrameLayout.LayoutParams transportLp =
        new FrameLayout.LayoutParams(dp(narrow ? 168 : 184), -1, Gravity.CENTER);
    controls.addView(transport, transportLp);
    ImageView prev = new ImageView(this);
    prev.setImageResource(R.drawable.player_previous);
    prev.setScaleType(ImageView.ScaleType.CENTER);
    prev.setContentDescription(getString(R.string.ui_25));
    transport.addView(prev, new LinearLayout.LayoutParams(dp(48), dp(56)));
    play = new PlayerToggle(this);
    play.setText("▶");
    play.setTextColor(RED);
    play.setGravity(Gravity.CENTER);
    play.setContentDescription(getString(R.string.ui_26));
    LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(64), dp(64));
    int playMargin = dp(narrow ? 4 : 12);
    playLp.setMargins(playMargin, 0, playMargin, 0);
    transport.addView(play, playLp);
    stylePlayButton();
    ImageView next = new ImageView(this);
    next.setImageResource(R.drawable.player_next);
    next.setScaleType(ImageView.ScaleType.CENTER);
    next.setContentDescription(getString(R.string.ui_27));
    transport.addView(next, new LinearLayout.LayoutParams(dp(48), dp(56)));
    LinearLayout seekSteps = row();
    controls.addView(
        seekSteps,
        new FrameLayout.LayoutParams(dp(narrow ? 56 : 64), -1, Gravity.START | Gravity.CENTER_VERTICAL));
    seekSteps.setOrientation(1);
    for (int seconds : new int[] {-15, 15}) {
      TextView step = label(seconds < 0 ? "−15 s" : "+15 s", 13, RED);
      step.setContentDescription(getString(seconds < 0 ? R.string.skip_backward : R.string.skip_forward));
      step.setGravity(Gravity.CENTER);
      step.setOnClickListener(v -> tools.skip(seconds));
      seekSteps.addView(step, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    playbackMode = label("", 11, GRAY);
    playbackMode.setGravity(Gravity.CENTER);
    playbackMode.setMaxLines(2);
    playbackMode.setTextSize(10);
    playbackMode.setCompoundDrawablePadding(dp(4));
    playbackMode.setContentDescription(getString(R.string.ui_28));
    controls.addView(
        playbackMode,
        new FrameLayout.LayoutParams(dp(60), dp(56), Gravity.END | Gravity.CENTER_VERTICAL));
    updatePlaybackMode();
    playbackMode.setOnClickListener(
        v -> {
          boolean resume = playing;
          stop(!resume);
          loopPlayback = !loopPlayback;
          updatePlaybackMode();
          readingPrefs.edit().putBoolean("loopPlayback", loopPlayback).apply();
          toast(loopPlayback ? getString(R.string.ui_29) : getString(R.string.ui_30));
          if (resume) startReading();
        });
    prev.setOnClickListener(v -> jump(chapter - 1));
    next.setOnClickListener(v -> jump(chapter + 1));
    play.setOnClickListener(v -> toggleReading());
    LinearLayout tools = row();
    footer.addView(tools);
    TextView dir = action(getString(R.string.ui_31), 14, GRAY, tools);
    TextView font = action(getString(R.string.ui_32), 14, GRAY, tools);
    nightButton =
        action(night ? getString(R.string.ui_33) : getString(R.string.ui_34), 14, GRAY, tools);
    TextView reset = action(this.tools.t("更多", "More"), 14, RED, tools);
    dir.setOnClickListener(v -> directory());
    font.setOnClickListener(v -> chooseFont());
    nightButton.setOnClickListener(
        v -> {
          night = !night;
          readingPrefs.edit().putBoolean("autoDark", false).apply();
          prefs.edit().putBoolean("night", night).apply();
          this.tools.applyStyle();
        });
    reset.setOnClickListener(v -> this.tools.menu());
    content.setTextSize(readingPrefs.getInt("font", prefs.getInt("font", 21)));
    theme();
    setReadingMode(prefs.getBoolean("readingMode", false));
  }

  boolean sideControls() {
    android.content.res.Configuration config = getResources().getConfiguration();
    return config.screenHeightDp < 500 && config.screenWidthDp >= 540;
  }

  void arrangeReader() {
    boolean side = sideControls();
    workspace.setOrientation(side ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    textPane.setLayoutParams(side ? new LinearLayout.LayoutParams(0, -1, 1)
        : new LinearLayout.LayoutParams(-1, 0, 1));
    controlsPane.setLayoutParams(side ? new LinearLayout.LayoutParams(dp(344), -1)
        : new LinearLayout.LayoutParams(-1, -2));
    controlsPane.setFillViewport(side);
    footer.setGravity(Gravity.CENTER_VERTICAL);
  }

  void theme() {
    stylePlayButton();
    int accent = night ? 0xffed978b : RED;
    android.content.res.ColorStateList tint = android.content.res.ColorStateList.valueOf(accent);
    seek.setProgressTintList(tint);
    seek.setThumbTintList(tint);
    playbackMode.setCompoundDrawableTintList(
        android.content.res.ColorStateList.valueOf(night ? 0xffb4b6c1 : GRAY));
    if (translationAttribution != null)
      translationAttribution.setTextColor(night ? 0xffaeb1bb : GRAY);
    updateModeIndicators();
    applyControlColors(top);
    applyControlColors(voiceBar);
    applyControlColors(footer);
    applyControlColors((ViewGroup) nextPage.getParent());
    int base = night ? 0xff191b20 : Color.WHITE;
    root.setBackgroundColor(base);
    voiceBar.setBackgroundColor(night ? 0xff24262d : 0xfff7f7f8);
    content.setTextColor(night ? 0xffd5d3cd : INK);
    title.setTextColor(night ? 0xffece8e2 : INK);
    nightButton.setText(night ? getString(R.string.ui_33) : getString(R.string.ui_34));
    getWindow().setStatusBarColor(base);
    getWindow().setNavigationBarColor(base);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            night
                ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
  }

  private void applyControlColors(ViewGroup parent) {
    for (int i = 0; i < parent.getChildCount(); i++) {
      View child = parent.getChildAt(i);
      if (child instanceof ViewGroup) applyControlColors((ViewGroup) child);
      if (child instanceof ImageView) ((ImageView) child).setColorFilter(night ? 0xffed978b : RED);
      if (!(child instanceof TextView) || child == play) continue;
      TextView label = (TextView) child;
      if (label.getTag() == null) label.setTag(label.getCurrentTextColor());
      if (!(label.getTag() instanceof Integer)) continue;
      int normal = (Integer) label.getTag();
      label.setTextColor(!night ? normal : normal == RED ? 0xffed978b : 0xffc3c5ce);
    }
  }

  void playerIcon(TextView button, int resource, int size) {
    android.graphics.drawable.Drawable icon = getDrawable(resource);
    icon.setBounds(0, 0, dp(size), dp(size));
    button.setCompoundDrawables(null, icon, null, null);
  }

  void stylePlayButton() {
    if (play == null) return;
    GradientDrawable circle = bg(night ? 0xff352c2a : 0xfff7ebe6, 32);
    int accent = night ? 0xffed978b : RED;
    circle.setStroke(dp(2), accent);
    play.setBackground(circle);
    play.setTextColor(accent);
  }

  void updatePlaybackMode() {
    if (playbackMode == null) return;
    playbackMode.setText(loopPlayback ? getString(R.string.ui_36) : getString(R.string.ui_37));
    playerIcon(playbackMode, loopPlayback ? R.drawable.player_loop : R.drawable.player_order, 26);
  }

  void importBook() {
    leaveReader();
  }

  @Override
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (req == 81) {
      if (result == RESULT_OK && data != null && tools.export != null)
        tools.export.write(data.getData());
      return;
    }
    if (req != 1 || result != RESULT_OK || data == null || data.getData() == null) return;
    stop();
    android.net.Uri uri = data.getData();
    int token = ++loadGeneration;
    setReaderStatus(getString(R.string.ui_38));
    new Thread(
            () -> {
              try {
                String name = getString(R.string.ui_39);
                try (Cursor c =
                    getContentResolver()
                        .query(
                            uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                  if (c != null && c.moveToFirst()) name = c.getString(0);
                }
                byte[] bytes;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                  bytes = readBytes(in);
                }
                String value =
                    decode(bytes)
                        .replace("\uFEFF", "")
                        .replace("\r\n", "\n")
                        .replace('\r', '\n')
                        .replace("\u0000", "");
                if (value.trim().isEmpty()) throw new IOException(getString(R.string.ui_40));
                ArrayList<Chapter> list = parse(value);
                final String finalName = name.replaceFirst("(?i)\\.txt$", "");
                try (FileOutputStream out = openFileOutput("book.txt", MODE_PRIVATE)) {
                  out.write(value.getBytes(StandardCharsets.UTF_8));
                }
                runOnUiThread(
                    () -> {
                      if (destroyed || token != loadGeneration) return;
                      text = value;
                      book = finalName;
                      chapters = list;
                      position = 0;
                      chapter = 0;
                      title.setText(book);
                      showPosition(true);
                      setReaderStatus(
                          getString(R.string.import_success, chapters.size(), text.length()));
                      save();
                    });
              } catch (Exception e) {
                runOnUiThread(
                    () -> {
                      if (!destroyed && token == loadGeneration) {
                        setReaderStatus(getString(R.string.ui_44) + e.getMessage());
                        toast(getString(R.string.ui_45));
                      }
                    });
              }
            })
        .start();
  }

  static byte[] readBytes(InputStream in) throws IOException {
    if (in == null) throw new IOException("Could not open file");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[8192];
    int n;
    while ((n = in.read(b)) != -1) {
      if (out.size() + n > BookIO.SOURCE_LIMIT) throw new IOException("File exceeds 64 MiB");
      out.write(b, 0, n);
    }
    return out.toByteArray();
  }

  static String decode(byte[] b) throws CharacterCodingException {
    if (b.length >= 2 && b[0] == (byte) 0xff && b[1] == (byte) 0xfe)
      return new String(b, StandardCharsets.UTF_16LE);
    if (b.length >= 2 && b[0] == (byte) 0xfe && b[1] == (byte) 0xff)
      return new String(b, StandardCharsets.UTF_16BE);
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(b))
          .toString();
    } catch (CharacterCodingException e) {
      return Charset.forName("GB18030")
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(b))
          .toString();
    }
  }

  static ArrayList<Chapter> parse(String value) {
    ArrayList<Chapter> list = new ArrayList<>();
    Pattern p =
        Pattern.compile(
            "(?im)^[\\t \\u3000]*(第[零〇一二两三四五六七八九十百千万0-9０-９]+[章节回卷部篇集][^\\n"
                + "]{0,65}|chapter\\s+\\d+[^\\n"
                + "]{0,65}|(?:序章|序言|楔子|前言|引子|尾声|后记|番外)[^\\n"
                + "]{0,40})[\\t \\u3000]*$");
    Matcher m = p.matcher(value);
    while (m.find()) {
      if (list.isEmpty() && m.start() > 0 && !value.substring(0, m.start()).trim().isEmpty())
        list.add(generatedChapter("序言", R.string.preface, 0, m.start()));
      if (!list.isEmpty()) list.get(list.size() - 1).end = m.start();
      Chapter detected = new Chapter(m.group(1).trim(), m.start(), value.length());
      detected.bodyStart = m.end();
      list.add(detected);
    }
    if (list.isEmpty()) list.add(generatedChapter("正文", R.string.body_text, 0, value.length()));
    ArrayList<Chapter> result = new ArrayList<>();
    for (Chapter c : list) {
      if (!hasChapterBody(value, c.bodyStart, c.end)) continue;
      for (int start = c.start, part = 1; start < c.end; part++) {
        int end = Math.min(c.end, start + 12000);
        if (end < c.end) {
          if (Character.isLowSurrogate(value.charAt(end))) end--;
          for (int br = end; br > start + 6000; br--) {
            if (value.charAt(br) == '\n') {
              end = br + 1;
              break;
            }
          }
        }
        if (hasChapterBody(value, Math.max(start, c.bodyStart), end))
          result.add(chapterSlice(c, part, start, end));
        start = end;
      }
    }
    return result;
  }

  static Chapter generatedChapter(String name, int resource, int start, int end) {
    Chapter c = new Chapter(name, start, end);
    c.generatedTitle = resource;
    return c;
  }

  static Chapter chapterSlice(Chapter source, int part, int start, int end) {
    Chapter c = new Chapter(source.name, start, end);
    c.bodyStart = Math.max(start, source.bodyStart);
    c.generatedTitle = source.generatedTitle;
    c.part = part;
    return c;
  }

  String chapterName(Chapter c) {
    String name = c.generatedTitle == 0 ? c.name : getString(c.generatedTitle);
    return c.part == 1 ? name : getString(R.string.continued, name, c.part);
  }

  static boolean hasChapterBody(String value, int start, int end) {
    for (int i = start; i < end; ) {
      int cp = value.codePointAt(i);
      if (!Character.isWhitespace(cp)
          && !Character.isSpaceChar(cp)
          && Character.getType(cp) != Character.FORMAT
          && "-_—–─━═=＝＊*~～·•●○◆◇■□+|｜#＃﹏＿－".indexOf(cp) < 0) return true;
      i += Character.charCount(cp);
    }
    return false;
  }

  void restore() {
    if (!new File(getFilesDir(), bookFile).exists()) return;
    setReaderStatus(getString(R.string.ui_52));
    new Thread(
            () -> {
              try {
                String v;
                try (InputStream in = openFileInput(bookFile)) {
                  v = BookIO.readStored(in);
                }
                ArrayList<Chapter> list = parse(v);
                runOnUiThread(
                    () -> {
                      if (destroyed || loadGeneration != 0) return;
                      text = v;
                      chapters = list;
                      if (!getIntent().hasExtra("book_name")) book = prefs.getString("book", book);
                      checkpointVersion = prefs.getLong("checkpointVersion", 0);
                      position =
                          ReadingCheckpoint.restore(
                              new File(getFilesDir(), bookFile + ".position"),
                              bookFile,
                              v,
                              prefs.getInt("position", 0),
                              checkpointVersion);
                      title.setText(book);
                      finishedBook = prefs.getBoolean("finished", false);
                      readingAnchor = prefs.getInt("readingAnchor", -1);
                      if (readingAnchor < 0 || readingAnchor >= text.length()) readingAnchor = -1;
                      manualView = readingAnchor >= 0 && !autoPlay;
                      showPosition(true);
                      if (manualView) tools.restoreView();
                      else if (position > 0)
                        highlight(position, Math.min(text.length(), position + 1));
                      setReaderStatus(
                          finishedBook
                              ? getString(R.string.ui_70)
                              : getString(R.string.restored, chapters.size()));
                      maybeAutoPlay();
                    });
              } catch (Exception e) {
                runOnUiThread(() -> setReaderStatus(getString(R.string.ui_54)));
              }
            })
        .start();
  }

  void save() {
    save(false);
  }

  void save(boolean force) {
    if (readerClosed || text.isEmpty()) return;
    long now = SystemClock.elapsedRealtime();
    if (!force && playing && now - lastSaveAt < 5000) return;
    lastSaveAt = now;
    checkpointVersion = Math.max(checkpointVersion + 1, System.currentTimeMillis());
    if (manualView && readerVisible && !playing) readingAnchor = tools.visibleOffset();
    final int at = position;
    final long stamp = checkpointVersion;
    final String name = bookFile;
    final File checkpoint = new File(getFilesDir(), name + ".position");
    int audioPercent = ReadingProgress.percent(at, text.length(), finishedBook);
    int percent = readingAnchor < 0
        ? audioPercent : ReadingProgress.percent(readingAnchor, text.length(), false);
    prefs
        .edit()
        .putString("book", book)
        .putInt("position", at)
        .putFloat("rate", rate)
        .putLong("checkpointVersion", stamp)
        .putBoolean("finished", finishedBook)
        .putInt("readingAnchor", readingAnchor)
        .putInt("audioPercent", audioPercent)
        .putInt("audioChapter", chapter + 1)
        .putInt("percent", percent)
        .apply();
    if (force) {
      int length = text.length();
      LibraryDb.io.execute(
          () -> ReadingCheckpoint.writeLength(checkpoint, name, length, at, stamp));
    }
  }

  void maybeAutoPlay() {
    if (!autoPlay) tools.autoCache();
    if (autoPlay
        && !text.isEmpty()
        && system != null
        && system.initialized
        && readerVisible
        && !destroyed) {
      autoPlay = false;
      if (returningPlayback) {
        returningPlayback = false;
        if (tools.timer.expired(SystemClock.elapsedRealtime(), chapter)) tools.expire();
        else startReading();
      } else resumeListening();
    }
  }

  void navigating() {
    navigating(false);
  }

  void navigating(boolean keepReadingPosition) {
    discardResume();
    if (!text.isEmpty()) LibraryDb.record(this, "history", position, "");
    manualView = false;
    finishedBook = false;
    latestHighlightStart = -1;
    if (!keepReadingPosition) readingAnchor = -1;
  }

  void goTo(int offset, boolean resume) {
    goTo(offset, resume, false);
  }

  void goTo(int offset, boolean resume, boolean keepReadingPosition) {
    if (text.isEmpty() || chapters.isEmpty()) return;
    navigating(keepReadingPosition);
    resetReadingFollow();
    stop(!resume && PlaybackService.active == null);
    position = Math.max(0, Math.min(text.length() - 1, offset));
    showPosition(true);
    highlight(position, Math.min(position + 1, text.length()));
    save(true);
    if (resume) startReading();
    else PlaybackService.refreshActive(true);
  }

  int chapterAt(int offset) {
    int index = 0, high = chapters.size();
    while (index + 1 < high) {
      int m = (index + high) >>> 1;
      if (chapters.get(m).start <= offset) index = m;
      else high = m;
    }
    return index;
  }

  void showPosition(boolean force) {
    if (chapters.isEmpty()) {
      chapterTitle.setText(getString(R.string.ui_55));
      content.setText(getString(R.string.ui_56));
      return;
    }
    int index = chapterAt(position);
    if (position < chapters.get(index).start) position = chapters.get(index).start;
    else if (position >= chapters.get(index).end) {
      if (index + 1 < chapters.size()) position = chapters.get(++index).start;
      else position = Math.max(chapters.get(index).start, chapters.get(index).end - 1);
    }
    boolean changed = index != chapter;
    chapter = index;
    if ((changed || force) && readerVisible && tools.timer.stopBefore >= 0) tools.updateLabel();
    PlaybackService.refreshActive(force || changed);
    if (!canDrawReader()) return;
    // A manually browsed chapter can differ from the saved audio cue.
    if (manualView && !playing && readingAnchor >= 0) index = chapterAt(readingAnchor);
    if (index != renderedChapter || force) {
      if (force || !readingFollowBlocked()) {
        // A programmatic chapter reset must not extend the manual-scroll timeout.
        resetReadingFollow();
        renderedChapter = index;
        Chapter c = chapters.get(renderedChapter);
        chapterTitle.setText(chapterName(c));
        CharSequence bodyText = text.substring(c.start, c.end);
        if (hasOriginalHeading(c)) {
          SpannableString styled = new SpannableString(bodyText);
          int end = TextUtils.indexOf(bodyText, '\n');
          if (end > 0)
            styled.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),
                0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
          bodyText = styled;
        }
        content.setText(bodyText);
        updateChapterControls();
        tools.paragraphs();
        scroll.scrollTo(0, 0);
      } else scheduleReadingFollow();
    }
    updateProgress();
    if (chapterPicker != null) chapterPicker.refreshCurrent();
  }

  void updateProgress() {
    if (text.isEmpty() || chapters.isEmpty() || !canDrawReader()) return;
    progressUpdates++;
    Chapter current = chapters.get(chapter);
    float fraction = ChapterProgress.fraction(position, current.start, current.end);
    if (!seeking) seek.setProgress(Math.round(1000 * fraction));
    progress.setText(
        getString(R.string.chapter_progress, chapter + 1, chapters.size(), 100 * fraction)
            + (mediaDurationChapter == chapter
                ? "  ≈" + Ui.duration(Math.round(mediaDuration * (1 - fraction)))
                : ""));
  }

  ReadingMediaState mediaState() {
    if (chapters.isEmpty() || chapter < 0 || chapter >= chapters.size()) return null;
    Chapter current = chapters.get(chapter);
    if (mediaDurationChapter != chapter || mediaDurationRate != rate) {
      mediaDuration = ReadingMediaState.estimateDuration(text, current.start, current.end, rate);
      mediaDurationChapter = chapter;
      mediaDurationRate = rate;
    }
    return new ReadingMediaState(
        book,
        chapterName(current),
        chapter,
        ChapterProgress.fraction(position, current.start, current.end),
        mediaDuration,
        playing,
        chapter > 0,
        chapter + 1 < chapters.size());
  }

  void mediaJump(int delta) {
    int target = chapter + delta;
    if (target < 0 || target >= chapters.size()) return;
    navigating(true);
    resetReadingFollow();
    boolean resume = playing;
    stop(false);
    position = chapters.get(target).start;
    showPosition(true);
    save(true);
    if (resume) startReading();
    else PlaybackService.refreshActive(true);
  }

  void mediaSeek(float fraction) {
    seekChapter(chapter, fraction);
  }

  void seekChapter(int index, float fraction) {
    if (index < 0 || index >= chapters.size()) return;
    navigating(true);
    resetReadingFollow();
    Chapter current = chapters.get(index);
    int at = ListeningSeek.offset(text, current, fraction);
    boolean resume = playing;
    stop(!resume && PlaybackService.active == null);
    position = at;
    showPosition(true);
    save(true);
    if (resume) startReading();
    else PlaybackService.refreshActive(true);
  }

  void directory() {
    if (chapters.isEmpty()) {
      toast(getString(R.string.ui_58));
      return;
    }
    if (chapterPicker != null && chapterPicker.isShowing()) return;
    ArrayList<String> names = new ArrayList<>();
    for (Chapter item : chapters) names.add(chapterName(item));
    chapterPicker =
        new ChapterPicker(
            this,
            names,
            night,
            new ChapterPicker.Host() {
              public int current() {
                return manualView && !playing && renderedChapter >= 0 ? renderedChapter : chapter;
              }

              public void open(int index) {
                goTo(chapters.get(index).start, playing);
              }
            });
    ChapterPicker opened = chapterPicker;
    opened.setOnDismissListener(
        d -> {
          if (chapterPicker == opened) chapterPicker = null;
        });
    opened.show();
  }

  void jump(int i) {
    if (chapters.isEmpty()) {
      toast(getString(R.string.ui_58));
      return;
    }
    if (i < 0 || i >= chapters.size()) {
      toast(getString(R.string.ui_59));
      return;
    }
    navigating(true);
    resetReadingFollow();
    boolean resume = playing;
    stop(!resume);
    position = chapters.get(i).start;
    showPosition(true);
    save();
    if (resume) startReading();
  }

  boolean usesSystem() {
    return !VoicePackages.isKey(systemVoiceKey);
  }

  void initSystemTts() {
    system = new SystemSpeaker(this);
    system.init(
        () -> {
          if (!destroyed) {
            if (system.initialized && !playing) {
              ensureReadingVoice();
              warmCurrentModel();
              maybeAutoPlay();
            }
            voiceButton.setText(getString(R.string.ui_15));
            if (languagePicker != null && languagePicker.isShowing()) languagePicker.refresh();
            if (voicePicker != null && voicePicker.isShowing()) voicePicker.refresh();
          }
        });
  }

  void initTts() {
    BundledVoiceCleanup.start(this);
    VoicePackages.get(this).add(importedVoicesChanged);
    initSystemTts();
  }

  boolean valid(String id) {
    return !destroyed
        && playing
        && id != null
        && id.equals(activeUtterance)
        && id.startsWith(generation + ":");
  }

  void setReadingMode(boolean reading) {
    if (seek != null) seek.cancelPreview();
    readingMode = reading;
    updateScreenAwake();
    top.setVisibility(reading ? View.GONE : View.VISIBLE);
    voiceBar.setVisibility(reading ? View.GONE : View.VISIBLE);
    footer.setVisibility(reading ? View.GONE : View.VISIBLE);
    controlsPane.setVisibility(reading ? View.GONE : View.VISIBLE);
    updateChapterControls();
    updateModeIndicators();
    prefs.edit().putBoolean("readingMode", reading).apply();
  }

  void updateModeIndicators() {
    modeLabel.setText(readingMode ? R.string.reader_controls : R.string.reader_focus);
    modeLabel.setTextColor(night ? 0xffd0d3dc : GRAY);
    modeLabel.setBackground(bg(night ? 0xff30343c : 0xfff1f2f4, 16));
    modeBar.setContentDescription(modeLabel.getText());
  }

  boolean hasOriginalHeading(Chapter c) {
    return c.generatedTitle == 0 && c.part == 1;
  }

  void updateChapterControls() {
    boolean shown = renderedChapter >= 0 && renderedChapter < chapters.size();
    chapterTitle.setVisibility(readingMode || shown && hasOriginalHeading(chapters.get(renderedChapter))
        ? View.GONE : View.VISIBLE);
    previousPage.setVisibility(shown && renderedChapter > 0 ? View.VISIBLE : View.GONE);
    nextPage.setVisibility(shown && renderedChapter + 1 < chapters.size() ? View.VISIBLE : View.GONE);
  }

  void browseChapter(int delta) {
    int target = renderedChapter + delta;
    if (target < 0 || target >= chapters.size()) return;
    if (playing) {
      jump(target);
      return;
    }
    manualView = true;
    readingAnchor = chapters.get(target).start;
    latestHighlightStart = -1;
    resetReadingFollow();
    showPosition(true);
    save(true);
  }

  void readFromTouch(float x, float y) {
    if (text.isEmpty() || chapters.isEmpty() || content.getLayout() == null) return;
    android.text.Layout layout = content.getLayout();
    int line =
        layout.getLineForVertical((int) y - content.getTotalPaddingTop() + content.getScrollY());
    int lineStart = layout.getLineStart(line), visibleEnd = layout.getLineVisibleEnd(line);
    if (visibleEnd <= lineStart) return;
    int offset =
        layout.getOffsetForHorizontal(
            line, x - content.getTotalPaddingLeft() + content.getScrollX());
    offset = Math.max(lineStart, Math.min(offset, visibleEnd - 1));
    int visible = renderedChapter >= 0 ? renderedChapter : chapter;
    Chapter c = chapters.get(visible);
    int absolute = Math.min(c.end - 1, c.start + offset);
    SentenceLocator.Range sentence = SentenceLocator.find(text, absolute, c.start, c.end);
    if (sentence.start >= sentence.end) return;
    navigating();
    resetReadingFollow();
    stop(!playing);
    position = sentence.start;
    showPosition(false);
    save(true);
    highlight(sentence.start, sentence.end);
    updateProgress();
    startReading();
  }

  boolean readingFollowBlocked() {
    return readingFollow.blocked(SystemClock.elapsedRealtime(), scroll != null && scroll.touching);
  }

  void manualReadingMovement() {
    if (!playing && !text.isEmpty()) {
      manualView = true;
      readingAnchor = tools.visibleOffset();
    }
    readingFollow.manualMovement(SystemClock.elapsedRealtime());
    scheduleReadingFollow();
  }

  void scheduleReadingFollow() {
    followHandler.removeCallbacks(followResume);
    if (destroyed
        || !playing
        || !canDrawReader()
        || scroll == null
        || scroll.touching
        || readingFollow.resumeAt == 0) return;
    followHandler.postDelayed(followResume, readingFollow.remaining(SystemClock.elapsedRealtime()));
  }

  void resetReadingFollow() {
    followHandler.removeCallbacks(followResume);
    readingFollow.clear();
    if (scroll != null) scroll.endManualMotion();
  }

  void resumeReadingFollow() {
    if (destroyed || !playing || !canDrawReader() || scroll == null) return;
    if (readingFollowBlocked()) {
      scheduleReadingFollow();
      return;
    }
    resetReadingFollow();
    showPosition(false);
    if (latestHighlightStart >= 0) highlight(latestHighlightStart, latestHighlightEnd);
    else content.post(this::followReadingPosition);
  }

  void followReadingPosition() {
    if (destroyed
        || manualView && !playing
        || !canDrawReader()
        || readingFollowBlocked()
        || content.getLayout() == null
        || renderedChapter < 0
        || renderedChapter >= chapters.size()) return;
    Chapter c = chapters.get(renderedChapter);
    int source =
        latestHighlightStart >= c.start && latestHighlightStart < c.end
            ? latestHighlightStart
            : position;
    if (source < c.start || source >= c.end) return;
    int offset = Math.max(0, Math.min(source - c.start, content.length()));
    int y =
        content.getLayout().getLineTop(content.getLayout().getLineForOffset(offset))
            + content.getTop();
    if (y < scroll.getScrollY() || y > scroll.getScrollY() + scroll.getHeight() - dp(90)) {
      scroll.endManualMotion();
      scroll.smoothScrollTo(0, Math.max(0, y - dp(60)));
    }
  }

  void highlight(int start, int end) {
    latestHighlightStart = start;
    latestHighlightEnd = end;
    drawHighlight(true);
  }

  private void drawHighlight(boolean follow) {
    int start = latestHighlightStart, end = latestHighlightEnd;
    if (start < 0 || end <= start) return;
    if (chapters.isEmpty()
        || !canDrawReader()
        || renderedChapter < 0
        || renderedChapter >= chapters.size()) return;
    highlightUpdates++;
    Chapter c = chapters.get(renderedChapter);
    int a = Math.max(0, start - c.start), b = Math.min(c.end, end) - c.start;
    if (a >= b) return;
    if (!(content.getText() instanceof Spannable))
      content.setText(content.getText(), TextView.BufferType.SPANNABLE);
    Spannable span = (Spannable) content.getText();
    for (ForegroundColorSpan old : span.getSpans(0, span.length(), ForegroundColorSpan.class))
      span.removeSpan(old);
    int active = readingPrefs.getInt("highlight", 0xff1aa7d0);
    if (night) active = androidx.core.graphics.ColorUtils.blendARGB(active, 0xffd5d3cd, .30f);
    int color = playing ? active
        : androidx.core.graphics.ColorUtils.blendARGB(active, content.getCurrentTextColor(), .58f);
    span.setSpan(
        new ForegroundColorSpan(color),
        a,
        b,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    if (follow) content.post(this::followReadingPosition);
  }

  void refreshManagedVoice() {
    long revision = readingPrefs.getLong("voice_selection_revision", 0);
    if (revision == managedVoiceRevision || playing) return;
    managedVoiceRevision = revision;
    systemVoiceKey = readingPrefs.getString(readingVoicePreference(voiceLanguage()), "");
  }

  void discardResume() {
    if (seek != null) seek.cancelPreview();
    ListeningResume.clear(prefs);
  }

  void resumeListening() {
    startReading(true);
  }

  void startReading() {
    startReading(false);
  }

  private void startReading(boolean userResume) {
    if (playing || readerClosed || destroyed) return;
    if (tools.exporting() && tools.export.automatic) tools.export.cancel();
    else if (tools.exporting()) {
      toast(tools.t("请先完成或取消音频生成", "Finish or cancel audio generation first"));
      return;
    }

    refreshManagedVoice();
    if (languageProgress != null && languageProgress.isShowing()) return;
    if (translationModelsDialog != null && translationModelsDialog.isShowing()) return;
    if (!readingLanguage.isEmpty() && !ensureReadingVoice()) {
      toast(getString(R.string.ui_63));
      return;
    }
    if (readingLanguage.isEmpty()
        && VoiceLanguages.available(system, VoicePackages.get(this)).isEmpty()) {
      toast(getString(R.string.ui_63));
      return;
    }
    if (!text.isEmpty() && chapters.isEmpty()) {
      toast(getString(R.string.ui_64));
      return;
    }
    if (text.isEmpty()) {
      toast(getString(R.string.ui_58));
      return;
    }
    if (!readingLanguage.isEmpty() && usesSystem()) {
      if (system == null || system.find(systemVoiceKey) == null) {
        toast(getString(R.string.ui_65));
        return;
      }
    }
    startupTiming = new SpeechStartupTiming();
    modelHandler.removeCallbacks(modelRelease);
    try {
      PlaybackService.begin(
          this,
          new PlaybackService.Host() {
            public boolean casting() {
              return cast != null && cast.device != null;
            }

            public void focusReady() {
              if (playing && focusGeneration != generation) {
                beforeFocus = -1;
                focusGeneration = generation;
                speakNext();
              }
            }

            public void interrupted(String reason) {
              if (beforeFocus >= 0) {
                position = beforeFocus;
                showPosition(true);
              }
              if (playing) ListeningResume.mark(prefs, position);
              MainActivity.this.stop(false);
              setReaderStatus(reason);
            }

            public void play() {
              if (!playing) resumeListening();
            }

            public void pause() {
              pauseReading();
            }

            public void stop() {
              MainActivity.this.stop();
            }

            public void previous() {
              mediaJump(-1);
            }

            public void next() {
              mediaJump(1);
            }

            public void seek(float fraction) {
              mediaSeek(fraction);
            }

            public ReadingMediaState state() {
              return mediaState();
            }
          });
    } catch (RuntimeException e) {
      setReaderStatus(getString(R.string.ui_68));
      return;
    }
    if (userResume) tools.timer.clearElapsedDeadline(SystemClock.elapsedRealtime());
    if (userResume && !finishedBook && !chapters.isEmpty()) {
      int target = ListeningResume.consume(prefs, readingPrefs, text, chapters.get(chapter), position, rate);
      if (position != target) {
        beforeFocus = position;
        position = target;
        latestHighlightStart = -1;
        manualView = false;
        showPosition(true);
      }
    } else discardResume();
    if (finishedBook && !chapters.isEmpty()) {
      finishedBook = false;
      position = chapters.get(0).start;
      latestHighlightStart = -1;
      showPosition(true);
    }
    manualView = false;
    resetReadingFollow();
    if (renderedChapter != chapter) showPosition(true);
    skipReported = false;
    spokeAny = false;
    playing = true;
    drawHighlight(false);
    tools.started();
    play.setText("Ⅱ");
    play.setContentDescription(getString(R.string.ui_69));
    updateScreenAwake();
    scheduleReadingFollow();
    PlaybackService.refreshActive(true);
  }

  void toggleReading() {
    if (playing) {
      pauseReading();
      if (PlaybackService.owner == this && PlaybackService.active != null)
        PlaybackService.active.parkPaused();
    } else resumeListening();
  }

  void pauseReading() {
    if (playing) ListeningResume.mark(prefs, position);
    stop(false);
    setReaderStatus(getString(R.string.ui_67));
  }

  void stop() {
    stop(true);
  }

  void stop(boolean releaseService) {
    beforeFocus = -1;
    if (seek != null) seek.cancelPreview();
    retryHandler.removeCallbacksAndMessages(null);
    if (playing) {
      tools.stopped();
      LibraryDb.record(this, "history", position, "");
    }
    if (queue != null) {
      queue.close();
      queue = null;
    }
    window = null;
    cancelVoiceChange();
    if (startupTiming != null && !startupTiming.completed) startupTiming.cancelled = true;
    followHandler.removeCallbacks(followResume);
    languageRequest++;
    if (languageProgress != null) {
      languageProgress.dismiss();
      languageProgress = null;
    }
    if (releaseService) PlaybackService.end(this);
    generation++;
    if (translatedSession != null) {
      translatedSession.cancel();
      translatedSession = null;
    }
    setPreviewKey("");
    playing = false;
    drawHighlight(false);
    stopCastSpeech();
    if (offline != null) offline.stop();
    if (system != null) system.stop();
    if (play != null) {
      play.setText("▶");
      play.setContentDescription(getString(R.string.ui_26));
    }
    updateScreenAwake();
    scheduleModelRelease();
    save(true);
  }

  static int nextSpeechEnd(String value, int start, int limit) {
    return SpeechSegmenter.end(value, start, limit);
  }

  void beginModeSwipe(boolean target) {
    swipeOriginalMode = readingMode;
    swipeTargetMode = target;
    swipeScroll = scroll.getScrollY();
    swipeBitmap =
        android.graphics.Bitmap.createBitmap(
            root.getWidth(), root.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
    root.draw(new android.graphics.Canvas(swipeBitmap));
    swipePreview = new ImageView(this);
    swipePreview.setImageBitmap(swipeBitmap);
    swipePreview.setScaleType(ImageView.ScaleType.FIT_XY);
    swipePreview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    FrameLayout parent = (FrameLayout) root.getParent();
    FrameLayout.LayoutParams params =
        new FrameLayout.LayoutParams(root.getWidth(), root.getHeight());
    params.leftMargin = root.getLeft();
    params.topMargin = root.getTop();
    parent.addView(swipePreview, params);
    setReadingMode(target);
    root.measure(
        View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(root.getHeight(), View.MeasureSpec.EXACTLY));
    root.layout(root.getLeft(), root.getTop(), root.getRight(), root.getBottom());
    scroll.scrollTo(0, swipeScroll);
    renderModeSwipe(0);
  }

  void renderModeSwipe(float offset) {
    float width = root.getWidth();
    swipeOffset =
        swipeTargetMode
            ? Math.max(-width, Math.min(0, offset))
            : Math.min(width, Math.max(0, offset));
    if (swipePreview != null) swipePreview.setTranslationX(swipeOffset);
    root.setTranslationX(swipeOffset + (swipeTargetMode ? width : -width));
  }

  void finishModeSwipe(boolean commit) {
    root.setTranslationX(0);
    if (!commit) {
      setReadingMode(swipeOriginalMode);
      scroll.scrollTo(0, swipeScroll);
    }
    if (swipePreview != null) {
      ((ViewGroup) swipePreview.getParent()).removeView(swipePreview);
      swipePreview.setImageDrawable(null);
      swipePreview = null;
    }
    if (swipeBitmap != null) {
      swipeBitmap.recycle();
      swipeBitmap = null;
    }
    modeAnimating = false;
    swiping = false;
  }

  void settleModeSwipe(boolean commit) {
    modeAnimating = true;
    float end = commit ? (swipeTargetMode ? -root.getWidth() : root.getWidth()) : 0;
    modeAnimator = android.animation.ValueAnimator.ofFloat(swipeOffset, end);
    modeAnimator.setDuration(260);
    modeAnimator.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
    modeAnimator.addUpdateListener(a -> renderModeSwipe((Float) a.getAnimatedValue()));
    modeAnimator.addListener(
        new android.animation.AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(android.animation.Animator a) {
            finishModeSwipe(commit);
          }
        });
    modeAnimator.start();
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    if (modeAnimating) return true;
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      swipeX = event.getX();
      swipeY = event.getY();
      swiping = false;
      int[] location = new int[2];
      scroll.getLocationInWindow(location);
      swipeEligible = swipeX >= location[0] && swipeX <= location[0] + scroll.getWidth()
          && swipeY >= location[1] && swipeY <= location[1] + scroll.getHeight() + modeBar.getHeight();
    }
    if (action == MotionEvent.ACTION_MOVE && swipeEligible) {
      float dx = event.getX() - swipeX, dy = event.getY() - swipeY;
      if (!swiping && Math.abs(dy) > dp(16) && Math.abs(dy) > Math.abs(dx)) swipeEligible = false;
      if (!swiping
          && swipeEligible
          && Math.abs(dx) > dp(16)
          && Math.abs(dx) > Math.abs(dy) * 1.5f
          && ((!readingMode && dx < 0) || (readingMode && dx > 0))) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
        beginModeSwipe(!readingMode);
        swiping = true;
      }
      if (swiping) {
        renderModeSwipe(dx);
        return true;
      }
    }
    if (action == MotionEvent.ACTION_UP && swiping) {
      renderModeSwipe(event.getX() - swipeX);
      boolean commit = Math.abs(swipeOffset) > Math.min(dp(100), root.getWidth() * .22f);
      swipeEligible = false;
      settleModeSwipe(commit);
      return true;
    }
    if (action == MotionEvent.ACTION_CANCEL) {
      swipeEligible = false;
      if (swiping) {
        settleModeSwipe(false);
        return true;
      }
    }
    return super.dispatchTouchEvent(event);
  }

  void speakNext() {
    if (!playing || chapters.isEmpty()) return;
    if (queue != null) queue.close();
    queue = new PlaybackQueue(this, cast != null && cast.device != null && cast.video);
    PlaybackService.ownQueue(this, queue);
    if (startupTiming == null || startupTiming.audioStartedAt != 0)
      startupTiming = new SpeechStartupTiming();
    activeUtterance = generation + ":continuous";
    windowIndex = chapter;
    startCastSpeech(activeUtterance);
    nextWindow(activeUtterance, position);
  }

  void nextWindow(String id, int at) {
    if (!valid(id) || queue == null) return;
    int repeat = loopPlayback ? chapter : -1;
    if (windowIndex >= queue.limit) {
      finishSpokenSequence(id, spokeAny ? repeat : -1);
      return;
    }
    long planningAt = SystemClock.elapsedRealtime();
    queue.take(
        windowIndex,
        at,
        part -> {
          if (!valid(id)) return;
          startupTiming.planningMs += SystemClock.elapsedRealtime() - planningAt;
          window = part;
          if (part.lines.isEmpty()) {
            advanceWindow(id);
            return;
          }
          if (readingLanguage.isEmpty()) {
            playOriginalSequence(
                id, part.lines, part.starts, part.ends, repeat, 0, false, new HashSet<>());
            return;
          }
          OfflineTranslation.Session session =
              translation.session(part.lines, readingLanguage, text, part.starts);
          translatedSession = session;
          setReaderStatus(getString(R.string.translation_identifying));
          long began = SystemClock.elapsedRealtime();
          translation.inspect(
              session,
              new OfflineTranslation.Inspection() {
                public void ready() {
                  runOnUiThread(
                      () -> {
                        if (valid(id) && translatedSession == session) {
                          startupTiming.translationMs += SystemClock.elapsedRealtime() - began;
                          playTranslated(id, session, 0);
                        }
                      });
                }

                public void failed(Throwable error) {
                  runOnUiThread(
                      () -> {
                        if (valid(id)) translationFailure(error);
                      });
                }
              });
        },
        () -> {
          if (valid(id)) {
            stop();
            setReaderStatus(getString(R.string.ui_80));
          }
        });
  }

  void playTranslated(String id, List<String> lines, int from) {
    if (!valid(id)) return;
    if (from >= lines.size()) {
      advanceWindow(id);
      return;
    }
    int end = window.roleEnd(from, lines.size());
    playRole(
        id,
        lines,
        window.starts,
        window.ends,
        from,
        end,
        played -> {
          spokeAny |= played;
          playTranslated(id, lines, end);
        },
        new HashSet<>());
  }

  void advanceWindow(String id) {
    if (!valid(id)) return;
    if (translatedSession != null) {
      translatedSession.cancel();
      translatedSession = null;
    }
    windowIndex++;
    nextWindow(id, 0);
  }

  void warnSkipped() {
    if (!skipReported) {
      skipReported = true;
      toast(
          tools.t(
              "部分文字缺少可用音色，已跳过。可在更多里设置备用音色",
              "Some text was skipped. Set a fallback voice in More."));
    }
  }

  void playRole(
      String id,
      List<String> lines,
      List<Integer> starts,
      List<Integer> ends,
      int from,
      int until,
      java.util.function.Consumer<Boolean> completed,
      Set<String> failed) {
    String prior = systemVoiceKey;
    String roleKey = queue == null ? "" : queue.voice(window.roles.get(from));
    if (!roleKey.isEmpty()
        && !failed.contains(roleKey)
        && tools.compatible(roleKey, voiceLanguage())) systemVoiceKey = roleKey;
    final String selected = systemVoiceKey;
    playSpokenSequence(
        id,
        lines.subList(from, until),
        starts.subList(from, until),
        ends.subList(from, until),
        played -> {
          if (!played) warnSkipped();
          completed.accept(played);
        },
        failed);
    if (valid(id) && systemVoiceKey.equals(selected)) systemVoiceKey = prior;
  }

  void startCastSpeech(String id) {
    DlnaCast receiver = cast;
    if (receiver == null || receiver.device == null) return;
    DlnaCast.Device target = receiver.device;
    DlnaSpeech speech =
        new DlnaSpeech(
            receiver,
            () -> !receiver.closed && receiver.device == target,
            error ->
                runOnUiThread(
                    () -> {
                      if (valid(id)) castReadingFailed(error, 0);
                    }));
    castSpeech = speech;
    receiver.playback.execute(speech::play);
  }

  void stopCastSpeech() {
    if (castSpeech == null) return;
    DlnaSpeech speech = castSpeech;
    castSpeech = null;
    speech.cancel();
    speech.cast.stop();
  }

  void castReadingFailed(Throwable error, int message) {
    boolean network = message == 0 && DlnaReconnect.networkFailure(error);
    String path = "";
    if (network && castSpeech != null) {
      castSpeech.cancel();
      path = castSpeech.cast.controlLost();
      castSpeech = null;
    }
    stop(false);
    if (PlaybackService.active != null) PlaybackService.active.parkPaused();
    if (cast == null) return;
    cast.playbackFailed(error);
    if (message != 0) cast.playbackMessage = getString(message);
    if (network && cast.device != null && !cast.device.udn.isEmpty()
        && castRetry < DlnaReconnect.MAX_ATTEMPTS) {
      retryCast(path);
      return;
    }
    if (network) cast.playbackMessage = getString(R.string.cast_network_error);
    setReaderStatus(cast.playbackMessage);
  }

  private void retryCast(String path) {
    DlnaCast receiver = cast;
    DlnaCast.Device previous = receiver.device;
    int ticket = generation, search = receiver.searchVersion.get();
    boolean video = receiver.video;
    java.util.function.BooleanSupplier current =
        () -> !destroyed && !readerClosed && !playing && generation == ticket
            && cast == receiver && !receiver.closed && receiver.device == previous
            && receiver.searchVersion.get() == search && receiver.video == video;
    receiver.playbackMessage =
        tools.t("连接中断，正在重新查找原设备", "Connection lost. Finding the same TV")
            + " " + (++castRetry) + "/" + DlnaReconnect.MAX_ATTEMPTS;
    setReaderStatus(receiver.playbackMessage);
    retryHandler.postDelayed(
        () -> {
          if (!current.getAsBoolean()) return;
          receiver.rediscover(
              previous,
              search,
              path,
              (found, retry) -> {
                if (!current.getAsBoolean()) return;
                if (found != null) {
                  receiver.device = found;
                  receiver.playbackMessage = "";
                  getSharedPreferences("dlna_receiver", MODE_PRIVATE)
                      .edit()
                      .putString("location", found.location.toExternalForm())
                      .putString("receiver", found.key)
                      .apply();
                  title.setText(book + " · " + found.name);
                  startReading();
                } else if (retry && castRetry < DlnaReconnect.MAX_ATTEMPTS) {
                  retryCast(path);
                } else {
                  receiver.playbackMessage =
                      getString(retry ? R.string.cast_network_error : R.string.ui_67);
                  setReaderStatus(receiver.playbackMessage);
                }
              });
        },
        castRetry * 3000L);
  }

  void finishSpokenSequence(String id, int repeatChapter) {
    if (!valid(id)) return;
    DlnaSpeech speech = castSpeech;
    if (speech == null) {
      finishPlayback(id, repeatChapter);
      return;
    }
    speech.completed =
        () ->
            runOnUiThread(
                () -> {
                  if (!valid(id) || castSpeech != speech) return;
                  castSpeech = null;
                  if (startupTiming != null) startupTiming.completed = true;
                  finishPlayback(id, repeatChapter);
                });
  }

  IntFunction<DlnaReadingVideo.Page> castPages(List<Integer> starts, List<Integer> ends) {
    if (cast == null || !cast.video || chapters.isEmpty()) return null;
    final List<Chapter> sourceChapters = chapters;
    final String source = text, bookTitle = book;
    final boolean nightPage = readingPrefs.getBoolean("tvDark", night);
    final int tvFont = readingPrefs.getInt("tvFont", 39);
    final int tvColor = readingPrefs.getInt("tvColor", 0);
    final Locale locale = AppLanguage.locale(this);
    return index -> {
      int start = starts.get(index);
      int low = 0, high = sourceChapters.size();
      while (low + 1 < high) {
        int middle = (low + high) >>> 1;
        if (sourceChapters.get(middle).start <= start) low = middle;
        else high = middle;
      }
      Chapter section = sourceChapters.get(low);
      return new DlnaReadingVideo.Page(
          bookTitle,
          chapterName(section),
          source,
          section.start,
          section.end,
          start,
          ends.get(index),
          nightPage,
          locale,
          tvFont,
          tvColor);
    };
  }

  void playSpokenSequence(
      String id, List<String> spoken, List<Integer> starts, List<Integer> ends, int repeatChapter) {
    playSpokenSequence(
        id,
        spoken,
        starts,
        ends,
        spoke -> finishSpokenSequence(id, spoke ? repeatChapter : -1),
        Collections.emptySet());
  }

  void playSpokenSequence(
      String id,
      List<String> spoken,
      List<Integer> starts,
      List<Integer> ends,
      java.util.function.Consumer<Boolean> completed,
      Set<String> failedPackages) {
    final SpeechStartupTiming timing =
        startupTiming == null ? new SpeechStartupTiming() : startupTiming;
    final DlnaSpeech remote = castSpeech;
    if (usesSystem()) {
      SystemSpeaker.Option option = system.find(systemVoiceKey);
      if (option == null) {
        stop();
        toast(getString(R.string.ui_73));
        return;
      }
      SystemSpeaker.Listener listener =
          new SystemSpeaker.Listener() {
            public void sentence(int index) {
              if (speechSentence(id, starts.get(index), ends.get(index))) {
                if (timing.audioStartedAt == 0)
                  timing.audioStartedAt = SystemClock.elapsedRealtime();
                setReaderStatus(readingStatus(getString(R.string.ui_74)));
              }
            }

            public void range(int index, int start, int end) {
              if (readingLanguage.isEmpty()
                  && valid(id)
                  && spoken.get(index).length() == ends.get(index) - starts.get(index)) {
                position = starts.get(index) + start;
                showPosition(false);
                highlight(position, starts.get(index) + end);
                updateProgress();
              }
            }

            public void skipped() {
              if (valid(id)) warnSkipped();
            }

            public void done() {
              if (valid(id)) completed.accept(true);
            }

            public void failed() {
              failed(new IOException(getString(R.string.ui_75)));
            }

            public void failed(Throwable error) {
              if (!valid(id)) return;
              if (remote != null) castReadingFailed(error, R.string.cast_system_voice_failed);
              else if (!readingLanguage.isEmpty()) translationFailure(error);
              else {
                stop();
                setReaderStatus(getString(R.string.ui_75));
              }
            }
          };
      if (remote == null) system.speak(spoken, option, rate, listener);
      else system.speakCast(spoken, option, rate, remote, castPages(starts, ends), listener);
      return;
    }
    final String key = systemVoiceKey;
    final String language = voiceLanguage();
    final float speed = rate;
    if (remote != null && remote.video) {
      // playRole restores the previous voice on return. Keep the resolved role,
      // language and speed for both the lookup and any later model load.
      VoicePackages.Selection selection = VoicePackages.get(this).resolve(key, language);
      IntFunction<DlnaReadingVideo.Page> pages = castPages(starts, ends);
      if (selection != null && pages != null) {
        String cacheVoice = key + "|" + selection.pack.digest;
        remote.cast.cacheReader.execute(
            () -> {
              try {
                int hits = remote.cachedPrefix(
                    spoken.size(),
                    i -> AudioCache.read(AudioCache.file(this, cacheVoice, speed, spoken.get(i))),
                    pages,
                    i -> runOnUiThread(() -> {
                      if (remote.current() && castSpeech == remote
                          && speechSentence(id, starts.get(i), ends.get(i))) {
                        if (timing.audioStartedAt == 0)
                          timing.audioStartedAt = SystemClock.elapsedRealtime();
                        setReaderStatus(readingStatus(getString(R.string.vp_reading)));
                      }
                    }));
                runOnUiThread(
                    () -> {
                      if (!valid(id) || castSpeech != remote || !remote.current()) return;
                      if (hits == spoken.size()) {
                        completed.accept(true);
                        return;
                      }
                      speakPackage(
                          id, key, language, speed, remote, timing,
                          spoken.subList(hits, spoken.size()), starts.subList(hits, starts.size()),
                          ends.subList(hits, ends.size()), played -> completed.accept(hits > 0 || played),
                          failedPackages);
                    });
              } catch (Exception error) {
                runOnUiThread(() -> {
                  if (valid(id) && castSpeech == remote && remote.current()) castReadingFailed(error, 0);
                });
              }
            });
        return;
      }
    }
    speakPackage(id, key, language, speed, remote, timing, spoken, starts, ends, completed, failedPackages);
  }

  private void speakPackage(
      String id, String key, String language, float speed, DlnaSpeech remote, SpeechStartupTiming timing,
      List<String> spoken, List<Integer> starts, List<Integer> ends,
      java.util.function.Consumer<Boolean> completed, Set<String> failedPackages) {
    final long waitingAt = SystemClock.elapsedRealtime();
    final int threads = readingThreads();
    final boolean warmed =
        offline instanceof PackageSpeaker
            && ((PackageSpeaker) offline).ready
            && ((PackageSpeaker) offline).threads == threads
            && ((PackageSpeaker) offline).key.equals(key)
            && ((PackageSpeaker) offline).language.equals(language);
    prepareImported(
        key,
        language,
        threads,
        () -> {
          if (!valid(id)) return;
          int preparedBefore = timing.preparedClips;
          if (remote != null && remote.video && !warmed) {
            android.util.Log.i("ReaderDlna", "HLS offline model, threads=" + threads
                + ", loadMs=" + (SystemClock.elapsedRealtime() - waitingAt));
          }
          timing.warmModel = warmed;
          timing.modelWaitMs = SystemClock.elapsedRealtime() - waitingAt;
          timing.modelInitMs = ((PackageSpeaker) offline).loadMillis;
          offline.speakSequence(
              spoken,
              0,
              speed,
              new OfflineSpeaker.SequenceListener() {
                public void skipped() {
                  if (valid(id)) warnSkipped();
                }

                public void buffering(int ready) {
                  if (valid(id)) setReaderStatus(getString(R.string.buffer_count, ready));
                }

                public void sentence(int index) {
                  if (speechSentence(id, starts.get(index), ends.get(index)))
                    setReaderStatus(readingStatus(getString(R.string.vp_reading)));
                }

                public void done() {
                  if (valid(id)) completed.accept(timing.preparedClips > preparedBefore);
                }

                public void failed(Throwable error) {
                  if (valid(id)) {
                    if (remote != null) castReadingFailed(error, 0);
                    else if (!readingLanguage.isEmpty()) translationFailure(error);
                    else {
                      stop();
                      setReaderStatus(getString(R.string.vp_error_invalid));
                    }
                  }
                }
              },
              timing,
              remote,
              remote == null ? null : castPages(starts, ends));
        },
        error -> {
          if (!valid(id)) return;
          if (threads > 2 && remote != null && remote.current() && castSpeech == remote) {
            remote.modelThreads = 2;
            speakPackage(id, key, language, speed, remote, timing, spoken, starts, ends, completed, failedPackages);
            return;
          }
          android.util.Log.w("VoiceTxtOffline", "Cannot load reading voice " + key, error);
          if (readingLanguage.isEmpty()) {
            failedPackages.add(key);
            completed.accept(false);
          } else {
            stop();
            setReaderStatus(getString(R.string.vp_error_invalid));
          }
        });
  }

  void playOriginalSequence(
      String id,
      List<String> lines,
      List<Integer> starts,
      List<Integer> ends,
      int repeatChapter,
      int from,
      boolean spoke,
      Set<String> failedPackages) {
    if (!valid(id)) return;
    if (from >= lines.size()) {
      spokeAny |= spoke;
      advanceWindow(id);
      return;
    }
    if (originalPlanner == null) originalPlanner = new OriginalVoicePlanner(translation.identifier);
    final OriginalVoicePlanner planner = originalPlanner;
    final String previous = voiceLanguage();
    if (castSpeech == null || !castSpeech.cast.remotePlaying)
      setReaderStatus(getString(R.string.translation_identifying));
    translation.analysis.execute(
        () -> {
          try {
            OriginalVoicePlanner.Batch batch = planner.plan(lines, from, previous, () -> valid(id));
            runOnUiThread(
                () -> {
                  if (!valid(id)) return;
                  if (castSpeech == null) position = starts.get(from);
                  if (!batch.language.equals(originalVoiceLanguage)) {
                    originalVoiceLanguage = batch.language;
                    systemVoiceKey =
                        readingPrefs.getString(readingVoicePreference(batch.language), "");
                  }
                  int end = window.roleEnd(from, batch.end);
                  if (!ensureReadingVoice() || failedPackages.contains(systemVoiceKey)) {
                    String backup = readingPrefs.getString("fallback", "");
                    if (backup.isEmpty()
                        || failedPackages.contains(backup)
                        || !tools.usable(backup)) {
                      warnSkipped();
                      playOriginalSequence(
                          id, lines, starts, ends, repeatChapter, end, spoke, failedPackages);
                      return;
                    }
                    systemVoiceKey = backup;
                  }
                  playRole(
                      id,
                      lines,
                      starts,
                      ends,
                      from,
                      end,
                      played ->
                          playOriginalSequence(
                              id,
                              lines,
                              starts,
                              ends,
                              repeatChapter,
                              end,
                              spoke || played,
                              failedPackages),
                      failedPackages);
                });
          } catch (java.util.concurrent.CancellationException ignored) {
          } catch (Throwable error) {
            runOnUiThread(
                () -> {
                  if (!valid(id)) return;
                  if (castSpeech == null) position = starts.get(from);
                  stop(false);
                  if (PlaybackService.active != null) PlaybackService.active.parkPaused();
                  showPosition(false);
                  setReaderStatus(getString(R.string.vp_original_unknown));
                });
          }
        });
  }

  boolean speechSentence(String id, int start, int end) {
    if (!valid(id)) return false;
    if (castSpeech != null && start != position) castRetry = 0;
    if (pendingVoiceChange != null
        && pendingVoiceChange.ready
        && pendingVoiceChange.language.equals(voiceLanguage())
        && start > pendingVoiceChange.requestedAt) {
      commitVoiceChange(start, true);
      return false;
    }
    tools.soundStarted();
    position = start;
    showPosition(false);
    highlight(start, end);
    save();
    return true;
  }

  void cancelVoiceChange() {
    VoiceChange pending = pendingVoiceChange;
    pendingVoiceChange = null;
    if (pending != null && pending.prepared != null && pending.prepared != offline)
      pending.prepared.close();
  }

  void persistVoiceChoice(String key, String language) {
    SharedPreferences.Editor edit =
        readingPrefs.edit().putString(readingVoicePreference(language), key);
    if (language.equals(voiceLanguage())) edit.putString("systemVoiceKey", key);
    managedVoiceRevision =
        Math.max(
            System.currentTimeMillis(), readingPrefs.getLong("voice_selection_revision", 0) + 1);
    edit.putLong("voice_selection_revision", managedVoiceRevision).apply();
  }

  void requestVoiceChange(String rawKey, String rawLanguage) {
    if (destroyed) return;
    String key = rawKey.startsWith("system:") ? rawKey.substring(7) : rawKey,
        language = VoiceLanguages.canonical(rawLanguage);
    cancelVoiceChange();
    VoicePackages.Selection imported = VoicePackages.get(this).resolve(key, language);
    SystemSpeaker.Option option = system == null ? null : system.find(key);
    if (imported == null
        && (option == null
            || !SystemSpeaker.offlineUsable(option.voice)
            || !VoiceLanguages.matches(language, option.voice.getLocale()))) {
      toast(getString(R.string.voice_switch_failed));
      return;
    }
    if (!playing) {
      stop();
      if (readingLanguage.isEmpty()) originalVoiceLanguage = language;
      systemVoiceKey = key;
      persistVoiceChoice(key, language);
      voiceButton.setText(getString(R.string.ui_15));
      setReaderStatus(getString(R.string.ui_119) + voiceName());
      warmCurrentModel();
      if (voicePicker != null) voicePicker.refresh();
      return;
    }
    if (playing && !language.equals(voiceLanguage())) {
      persistVoiceChoice(key, language);
      return;
    }
    if (key.equals(systemVoiceKey) && language.equals(voiceLanguage())) {
      persistVoiceChoice(key, language);
      return;
    }
    VoiceChange change = new VoiceChange(key, language, systemVoiceKey, position);
    pendingVoiceChange = change;
    setReaderStatus(getString(playing ? R.string.voice_switch_loading : R.string.ui_127));
    if (voicePicker != null) voicePicker.refresh();
    if (imported == null) {
      voiceChangeReady(change);
      return;
    }
    change.prepared = new PackageSpeaker(this, imported, language, readingThreads());
    change.prepared.init(
        error -> {
          if (destroyed || pendingVoiceChange != change) return;
          if (error != null) {
            pendingVoiceChange = null;
            change.prepared.close();
            if (readingPrefs.getString(readingVoicePreference(language), "").equals(key))
              persistVoiceChoice(change.previous, language);
            if (voicePicker != null) voicePicker.refresh();
            setReaderStatus(getString(R.string.voice_switch_failed));
            toast(getString(R.string.voice_switch_failed));
            VoicePackages.get(this).notifyChanged();
            return;
          }
          voiceChangeReady(change);
        });
  }

  void voiceChangeReady(VoiceChange change) {
    if (destroyed || pendingVoiceChange != change) return;
    change.ready = true;
    if (!playing) {
      commitVoiceChange(position, false);
      return;
    }
    if (!change.language.equals(voiceLanguage())) {
      persistVoiceChoice(change.key, change.language);
      cancelVoiceChange();
      return;
    }
    setReaderStatus(getString(R.string.voice_switch_ready));
  }

  void commitVoiceChange(int at, boolean resume) {
    VoiceChange change = pendingVoiceChange;
    if (change == null || !change.ready) return;
    pendingVoiceChange = null;
    OfflineSpeaker previous = offline;
    stop(false);
    if (readingLanguage.isEmpty()) originalVoiceLanguage = change.language;
    systemVoiceKey = change.key;
    offline = change.prepared;
    offlineReady = change.prepared != null && change.prepared.ready;
    if (previous != null && previous != offline) previous.close();
    persistVoiceChoice(change.key, change.language);
    VoicePackages.get(this).notifyChanged();
    voiceChangesApplied++;
    lastVoiceChangePosition = at;
    position = at;
    voiceButton.setText(getString(R.string.ui_15));
    if (voicePicker != null) voicePicker.refresh();
    setReaderStatus(getString(R.string.ui_119) + voiceName());
    if (resume) startReading();
    else {
      warmCurrentModel();
      if (PlaybackService.active != null) PlaybackService.active.parkPaused();
    }
  }

  void closeReader() {
    if (readerClosed) return;
    autoPlay = false;
    tools.timer.clear();
    stop();
    // stop() queues the final checkpoint before a possible shelf purge. Lifecycle callbacks
    // from this Activity must not write it back after the book has been removed.
    readerClosed = true;
    if (cast != null) {
      cast.close();
      cast = null;
    }
    finish();
  }

  void leaveReader() {
    if (readerClosed) return;
    if (playing || PlaybackService.reader() == this || isTaskRoot()) {
      if (playing) save(true);
      startActivity(
          new Intent(this, ShelfActivity.class)
              .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }
    if (!playing) closeReader();
  }

  boolean manualExportRunning() {
    return tools.exporting() && !tools.export.automatic;
  }

  @Override
  public void onBackPressed() {
    if (manualExportRunning()) tools.export.menu();
    else leaveReader();
  }

  void finishPlayback(String id, int repeatChapter) {
    if (!valid(id)) return;
    if (!spokeAny) {
      stop();
      setReaderStatus(
          skipReported
              ? getString(R.string.ui_63)
              : tools.t("没有可朗读的文字，请检查过滤设置", "No speech. Check your filters."));
      return;
    }
    if (repeatChapter < 0 && tools.timer.stopBefore >= 0
        && queue != null
        && queue.limit == tools.timer.stopBefore
        && queue.limit < chapters.size()) {
      position = chapters.get(queue.limit).start;
      latestHighlightStart = -1;
      showPosition(true);
      tools.expire();
      return;
    }
    completedBooks++;
    if (repeatChapter >= 0 && repeatChapter < chapters.size()) {
      if (tools.timer.stopBefore >= 0 && --tools.timer.stopBefore <= repeatChapter) {
        position = chapters.get(repeatChapter).start;
        latestHighlightStart = -1;
        showPosition(true);
        tools.expire();
        return;
      }
      generation++;
      position = chapters.get(repeatChapter).start;
      showPosition(true);
      save();
      setReaderStatus(getString(R.string.ui_82));
      speakNext();
    } else {
      position = Math.max(0, chapters.get(chapters.size() - 1).end - 1);
      finishedBook = true;
      tools.timer.clear();
      stop();
      showPosition(true);
      save();
      setReaderStatus(getString(R.string.ui_70));
    }
  }

  String readingStatus(String original) {
    return readingLanguage.isEmpty()
        ? original + " · " + chapterName(chapters.get(chapter))
        : getString(R.string.ui_83) + readingLanguageName(readingLanguage) + " · HY-MT1.5";
  }

  String voiceLanguage() {
    return readingLanguage.isEmpty()
        ? (originalVoiceLanguage.isEmpty()
            ? VoiceLanguages.systemLanguage(this)
            : originalVoiceLanguage)
        : readingLanguage;
  }

  boolean ensureReadingVoice() {
    String language = voiceLanguage();
    VoicePackages packages = VoicePackages.get(this);
    String preferred = readingPrefs.getString(readingVoicePreference(language), "");
    if (packages.resolve(systemVoiceKey, language) != null) return true;
    if (system != null && system.initialized) {
      SystemSpeaker.Option current = system.find(systemVoiceKey);
      if (current != null
          && SystemSpeaker.offlineUsable(current.voice)
          && VoiceLanguages.matches(language, current.voice.getLocale())) {
        systemVoiceKey = current.key;
        return true;
      }
    }
    if (packages.resolve(preferred, language) != null) {
      systemVoiceKey = preferred;
      return true;
    }
    // An engine still initializing is not a missing voice. Keep the saved key until discovery
    // finishes.
    if (system == null || !system.initialized) return false;
    SystemSpeaker.Option voice = system.offlineVoice(language, preferred);
    if (voice != null) {
      systemVoiceKey = voice.key;
      return true;
    }
    VoicePackages.Selection selected = packages.preferred(language, "");
    systemVoiceKey = selected == null ? "" : selected.pack.key(selected.speaker);
    return selected != null;
  }

  void applyReadingLanguage(String language, boolean resume) {
    readingPrefs.edit().putString(readingVoicePreference(voiceLanguage()), systemVoiceKey).apply();
    stop();
    readingLanguage = language;
    translationAttribution.setVisibility(language.isEmpty() ? View.GONE : View.VISIBLE);
    systemVoiceKey =
        readingPrefs.getString(
            readingVoicePreference(
                language.isEmpty() ? VoiceLanguages.systemLanguage(this) : language),
            "");
    ensureReadingVoice();
    readingPrefs
        .edit()
        .putString("readingLanguage", language)
        .putString("systemVoiceKey", systemVoiceKey)
        .apply();
    setReaderStatus(
        language.isEmpty()
            ? getString(R.string.ui_85)
            : getString(R.string.translated_selected, readingLanguageName(language)));
    if (resume) startReading();
    else warmCurrentModel();
  }

  void chooseReadingLanguage() {
    if (system != null && system.initialized) system.refreshOptions();
    if (languagePicker != null && languagePicker.isShowing()) return;
    final boolean resume = playing;
    languagePicker =
        new ReadingLanguagePicker(
            this,
            night,
            new ReadingLanguagePicker.Host() {
              public List<String> languages() {
                return VoiceLanguages.targets(system, VoicePackages.get(MainActivity.this));
              }

              public String selected() {
                return readingLanguage;
              }

              public boolean modelsReady() {
                return HunyuanModels.get(MainActivity.this).ready();
              }

              public boolean canSelect(String language) {
                return canSelectReadingLanguage(language);
              }

              public void select(String language) {
                selectReadingLanguage(language, resume);
              }

              public void help() {
                showReadingLanguageHelp();
              }
            });
    ReadingLanguagePicker opened = languagePicker;
    opened.setOnDismissListener(
        d -> {
          if (languagePicker == opened) languagePicker = null;
        });
    opened.show();
  }

  void showReadingLanguageHelp() {
    new AlertDialog.Builder(this)
        .setTitle(getString(R.string.ui_101))
        .setMessage(getString(R.string.hy_help))
        .setPositiveButton(getString(R.string.ui_11), null)
        .show();
  }

  String readingLanguageName(String language) {
    return Locale.forLanguageTag(language).getDisplayLanguage(AppLanguage.locale(this));
  }

  static String readingVoicePreference(String language) {
    return VoiceLanguages.preference(language);
  }

  boolean canSelectReadingLanguage(String language) {
    if (language.isEmpty())
      return !VoiceLanguages.available(system, VoicePackages.get(this)).isEmpty();
    if (!language.isEmpty()
        && !TranslationText.SUPPORTED.contains(VoiceLanguages.canonical(language))) {
      toast(getString(R.string.vp_original_only));
      return false;
    }
    String target = language.isEmpty() ? VoiceLanguages.systemLanguage(this) : language;
    if (!VoicePackages.get(this).list(target).isEmpty()) return true;
    if (system == null || !system.initialized) {
      toast(getString(R.string.speech_checking));
      return false;
    }
    system.refreshOptions();
    if (system.offlineVoice(target, readingPrefs.getString(readingVoicePreference(target), ""))
        == null) {
      toast(getString(R.string.voice_language_missing));
      return false;
    }
    return true;
  }

  void selectReadingLanguage(String language, boolean resume) {
    if (!canSelectReadingLanguage(language)) return;
    applyReadingLanguage(language, resume);
  }

  void installReadingVoice(String language) {
    startActivity(new Intent(this, OfflineVoicesActivity.class));
  }

  String modelNames(Set<String> models) {
    ArrayList<String> names = new ArrayList<>();
    for (String code : models)
      names.add(Locale.forLanguageTag(code).getDisplayLanguage(AppLanguage.locale(this)));
    return android.text.TextUtils.join(", ", names);
  }

  void translationFailure(Throwable error) {
    OfflineTranslation.MissingModels missing = OfflineTranslation.missing(error);
    stop(false);
    PlaybackService service = PlaybackService.active;
    if (service != null) service.parkPaused();
    if (missing != null) {
      pendingTranslationModels = new LinkedHashSet<>(missing.languages);
      setReaderStatus("HY-MT1.5 · " + getString(R.string.models_missing));
      offerTranslationModels();
      return;
    }
    stop();
    Throwable cause = error;
    while (cause.getCause() != null) cause = cause.getCause();
    String message = getString(R.string.hy_translate_error);
    setReaderStatus(getString(R.string.ui_81) + message);
    if (canDrawReader())
      new AlertDialog.Builder(this)
          .setTitle(getString(R.string.ui_97))
          .setMessage(message)
          .setPositiveButton(getString(R.string.ui_99), null)
          .show();
  }

  void offerTranslationModels() {
    if (destroyed
        || !canDrawReader()
        || pendingTranslationModels == null
        || pendingTranslationModels.isEmpty()
        || translationModelsDialog != null && translationModelsDialog.isShowing()) return;
    pendingTranslationModels = null;
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.models_title))
            .setMessage(
                getString(R.string.hy_intro)
                    + "\n\nHY-MT1.5 · "
                    + android.text.format.Formatter.formatShortFileSize(this, HunyuanModels.BYTES))
            .setNegativeButton(getString(R.string.ui_94), null)
            .setPositiveButton(
                getString(R.string.models_download),
                (d, w) -> startActivity(new Intent(this, ModelManagerActivity.class)))
            .create();
    translationModelsDialog = dialog;
    dialog.setOnDismissListener(
        d -> {
          if (translationModelsDialog == dialog) translationModelsDialog = null;
        });
    dialog.show();
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
  }

  void downloadTranslationModels(Set<String> required) {
    startActivity(new Intent(this, ModelManagerActivity.class));
  }

  void chooseSpeed() {
    ReaderAdjustment.show(this, true);
  }

  void chooseFont() {
    ReaderAdjustment.show(this, false);
  }

  String voiceName() {
    VoicePackages.Selection imported =
        VoicePackages.get(this).resolve(systemVoiceKey, voiceLanguage());
    if (imported != null) return imported.pack.name;
    SystemSpeaker.Option voice = system == null ? null : system.find(systemVoiceKey);
    return voice == null ? getString(R.string.ui_109) : voice.label;
  }

  void chooseVoice() {
    if (voicePicker != null && voicePicker.isShowing()) return;
    final boolean resume = playing;
    final boolean[] auditioned = {false};
    final String[] browsing = {voiceLanguage()};
    voicePicker =
        new VoicePicker(
            this,
            night,
            new VoicePicker.Host() {
              public List<String> languages() {
                return readingLanguage.isEmpty()
                    ? VoiceLanguages.available(system, VoicePackages.get(MainActivity.this))
                    : Collections.emptyList();
              }

              public String language() {
                return readingLanguage.isEmpty() ? browsing[0] : voiceLanguage();
              }

              public void language(String code) {
                if (!readingLanguage.isEmpty()) return;
                browsing[0] = code;
                if (!playing) {
                  stop();
                  originalVoiceLanguage = code;
                  systemVoiceKey = readingPrefs.getString(readingVoicePreference(code), "");
                  ensureReadingVoice();
                  warmCurrentModel();
                }
              }

              public List<VoicePicker.Item> items() {
                String language = language();
                ArrayList<VoicePicker.Item> list = new ArrayList<>();
                VoicePackages packages = VoicePackages.get(MainActivity.this);
                for (VoiceModel pack : packages.list(language)) {
                  String preferred = readingPrefs.getString(readingVoicePreference(language), "");
                  VoicePackages.Selection chosen =
                      packages.resolve(
                          language.equals(voiceLanguage()) ? systemVoiceKey : preferred, language);
                  int speaker =
                      chosen != null && chosen.pack.id.equals(pack.id)
                          ? chosen.speaker
                          : Math.max(
                              0,
                              Math.min(
                                  pack.speakers - 1,
                                  readingPrefs.getInt(
                                      "pack_speaker_" + pack.id + "_" + language,
                                      pack.defaultSpeaker(language))));
                  list.add(
                      new VoicePicker.Item(
                          pack.key(speaker),
                          pack.name,
                          getString(R.string.vp_source)
                              + " · "
                              + getString(R.string.vp_speaker, speaker + 1, pack.speakers),
                          "voice_avatar_system",
                          0));
                }
                if (system != null)
                  for (SystemSpeaker.Option option : system.options) {
                    if (!VoiceLanguages.matches(language, option.voice.getLocale())
                        || !SystemSpeaker.offlineUsable(option.voice)) continue;
                    list.add(
                        new VoicePicker.Item(
                            "system:" + option.key,
                            option.engineLabel + " " + option.number,
                            option
                                .voice
                                .getLocale()
                                .getDisplayName(AppLanguage.locale(MainActivity.this)),
                            "voice_avatar_system",
                            0));
                  }
                return list;
              }

              public String selectedKey() {
                String key =
                    pendingVoiceChange != null && pendingVoiceChange.language.equals(language())
                        ? pendingVoiceChange.key
                        : language().equals(voiceLanguage())
                            ? systemVoiceKey
                            : readingPrefs.getString(readingVoicePreference(language()), "");
                return VoicePackages.isKey(key) ? key : "system:" + key;
              }

              public void select(VoicePicker.Item item) {
                requestVoiceChange(item.key, language());
              }

              public void preview(VoicePicker.Item item) {
                if (item.key.equals(previewKey)) {
                  stop();
                  setReaderStatus(getString(R.string.ui_120));
                } else {
                  auditioned[0] = true;
                  previewVoice(item, language());
                }
              }
            });
    voicePicker.setOnDismissListener(
        d -> {
          voicePicker = null;
          if (destroyed) return;
          if (!playing && !previewKey.isEmpty()) stop();
          if (resume && auditioned[0] && !playing) startReading();
        });
    voicePicker.show();
  }

  void scheduleModelRelease() {
    modelHandler.removeCallbacks(modelRelease);
    if (!destroyed && !playing && previewKey.isEmpty() && offline != null)
      modelHandler.postDelayed(modelRelease, MODEL_IDLE_MS);
  }

  void releaseIdleModel() {
    if (playing || !previewKey.isEmpty()) return;
    modelHandler.removeCallbacks(modelRelease);
    if (offline != null) {
      offline.close();
      offline = null;
    }
    offlineReady = false;
  }

  private int readingThreads() {
    if (castSpeech != null) return castSpeech.modelThreads;
    return cast != null && cast.device != null && cast.video
        ? DlnaPrebuffer.synthesisThreads(Runtime.getRuntime().availableProcessors()) : 2;
  }

  void warmCurrentModel() {
    if (destroyed
        || tools.exporting()
        || !readerVisible
        || playing
        || pendingVoiceChange != null
        || !previewKey.isEmpty()) return;
    if (!ensureReadingVoice() || usesSystem()) {
      releaseIdleModel();
      return;
    }
    VoicePackages.Selection selection =
        VoicePackages.get(this).resolve(systemVoiceKey, voiceLanguage());
    if (selection == null) return;
    if (offline instanceof PackageSpeaker) {
      PackageSpeaker current = (PackageSpeaker) offline;
      if (current.key.equals(systemVoiceKey)
          && current.language.equals(voiceLanguage())
          && current.threads == readingThreads()
          && !current.closed) {
        scheduleModelRelease();
        return;
      }
    }
    releaseIdleModel();
    PackageSpeaker next = new PackageSpeaker(this, selection, voiceLanguage(), readingThreads());
    offline = next;
    offlineReady = false;
    next.init(
        error -> {
          if (destroyed || offline != next) return;
          if (error != null) {
            offlineReady = false;
            if (!playing && previewKey.isEmpty()) {
              next.close();
              offline = null;
            }
          } else offlineReady = true;
          scheduleModelRelease();
        });
    scheduleModelRelease();
  }

  void setPreviewKey(String key) {
    if (key.isEmpty() && previewGuard != null) previewGuard.close();
    previewKey = key;
    if (voicePicker != null) voicePicker.setPreviewKey(key);
    if (key.isEmpty()) scheduleModelRelease();
    else modelHandler.removeCallbacks(modelRelease);
  }

  void prepareImported(
      String key, String language, int threads, Runnable ready,
      java.util.function.Consumer<Throwable> failed) {
    final int token = generation;
    modelHandler.removeCallbacks(modelRelease);
    VoicePackages.Selection selected = VoicePackages.get(this).resolve(key, language);
    if (selected == null) {
      failed.accept(new IOException("invalid"));
      return;
    }
    PackageSpeaker next = null;
    if (offline instanceof PackageSpeaker) {
      PackageSpeaker current = (PackageSpeaker) offline;
      if (current.key.equals(key) && current.language.equals(language) && !current.closed
          && current.threads == threads)
        next = current;
    }
    if (next == null) {
      if (offline != null) offline.close();
      next = new PackageSpeaker(this, selected, language, threads);
      offline = next;
      offlineReady = false;
    }
    final PackageSpeaker requested = next;
    if (requested.ready) {
      ready.run();
      return;
    }
    requested.init(
        error -> {
          if (destroyed || generation != token || offline != requested) return;
          if (error != null) {
            requested.close();
            offline = null;
            offlineReady = false;
            failed.accept(error);
          } else {
            offlineReady = true;
            ready.run();
          }
        });
  }

  void previewVoice(VoicePicker.Item item) {
    previewVoice(item, voiceLanguage());
  }

  void previewVoice(VoicePicker.Item item, String language) {
    stop();
    if (!previewGuard.acquire()) {
      toast(getString(R.string.ui_121));
      return;
    }
    final int token = generation;
    String sample = VoiceLanguages.sample(language);
    if (VoicePackages.isKey(item.key)) {
      setPreviewKey(item.key);
      prepareImported(
          item.key,
          language,
          2,
          () -> {
            if (generation != token || !previewKey.equals(item.key)) return;
            offline.speak(
                sample,
                0,
                rate,
                new OfflineSpeaker.Listener() {
                  boolean current() {
                    return !destroyed && generation == token && previewKey.equals(item.key);
                  }

                  public void started() {
                    if (current()) setReaderStatus(getString(R.string.ui_124) + item.title);
                  }

                  public void done() {
                    if (current()) setPreviewKey("");
                  }

                  public void failed(Throwable error) {
                    if (current()) {
                      setPreviewKey("");
                      setReaderStatus(getString(R.string.vp_error_invalid));
                    }
                  }
                });
          },
          error -> {
            if (generation == token) {
              setPreviewKey("");
              setReaderStatus(getString(R.string.vp_error_invalid));
            }
          });
      return;
    }
    SystemSpeaker.Option option = system == null ? null : system.find(item.key.substring(7));
    if (option == null) {
      setPreviewKey("");
      toast(getString(R.string.ui_123));
      return;
    }
    setPreviewKey(item.key);
    system.speak(
        Collections.singletonList(sample),
        option,
        rate,
        new SystemSpeaker.Listener() {
          boolean valid() {
            return !destroyed && generation == token && item.key.equals(previewKey);
          }

          public void sentence(int i) {
            if (valid()) setReaderStatus(getString(R.string.ui_124) + item.title);
          }

          public void range(int i, int a, int b) {}

          public void done() {
            if (valid()) {
              setPreviewKey("");
              setReaderStatus(getString(R.string.ui_125));
            }
          }

          public void failed() {
            if (valid()) {
              setPreviewKey("");
              setReaderStatus(getString(R.string.ui_126));
            }
          }
        });
  }

  void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }

  boolean canDrawReader() {
    return readerVisible && !destroyed && getSystemService(PowerManager.class).isInteractive();
  }

  void setReaderStatus(String message) {
    latestStatus = message;
    if (status != null && canDrawReader()) status.setText(message);
  }

  void updateScreenAwake() {
    if (readerVisible && (readingPrefs.getBoolean("keep", false) || (playing && readingMode)))
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  void refreshInterface() {
    if (uiLocale.equals(AppLanguage.locale(MainActivity.this).toLanguageTag()) || root == null)
      return;
    if (languagePicker != null) languagePicker.dismiss();
    if (chapterPicker != null) chapterPicker.dismiss();
    if (voicePicker != null) voicePicker.dismiss();
    build();
    title.setText(book);
    showPosition(true);
    if (latestHighlightStart >= 0) highlight(latestHighlightStart, latestHighlightEnd);
    play.setText(playing ? "Ⅱ" : "▶");
    play.setContentDescription(getString(playing ? R.string.ui_69 : R.string.ui_26));
    setReaderStatus(
        playing
            ? readingStatus(getString(usesSystem() ? R.string.ui_74 : R.string.ui_79))
            : getString(R.string.ui_67));
    PlaybackService.refreshActive(true);
  }

  final BroadcastReceiver power =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent event) {
          if (Intent.ACTION_POWER_CONNECTED.equals(event.getAction())) tools.autoCache();
          else if (tools.exporting() && tools.export.automatic) {
            tools.export.cancel();
            tools.preparedChapter = -1;
          }
        }
      };

  @Override
  protected void onStart() {
    super.onStart();
    IntentFilter changes = new IntentFilter(Intent.ACTION_POWER_CONNECTED);
    changes.addAction(Intent.ACTION_POWER_DISCONNECTED);
    if (Build.VERSION.SDK_INT >= 33)
      registerReceiver(power, changes, Context.RECEIVER_NOT_EXPORTED);
    else registerReceiver(power, changes);
  }

  @Override
  protected void onStop() {
    unregisterReceiver(power);
    super.onStop();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (system != null && system.initialized) system.refreshOptions();
    refreshManagedVoice();
    if (voiceInstallRequested) {
      voiceInstallRequested = false;
      if (system != null) system.close();
      initSystemTts();
    }
    refreshInterface();
    readerVisible = true;
    tools.visibilityChanged();
    warmCurrentModel();
    tools.applyStyle();
    maybeAutoPlay();
    if (offline != null) offline.detailedUpdates = true;
    updateScreenAwake();
    if (content != null && !chapters.isEmpty()) {
      if (!readingFollowBlocked()) resetReadingFollow();
      showPosition(!readingFollowBlocked());
      if (latestHighlightStart >= 0) highlight(latestHighlightStart, latestHighlightEnd);
    }
    if (manualView && !playing) tools.restoreView();
    if (status != null && !latestStatus.isEmpty()) status.setText(latestStatus);
    offerTranslationModels();
    scheduleReadingFollow();
  }

  @Override
  protected void onPause() {
    if (seek != null) seek.cancelPreview();
    if (manualView && !playing) readingAnchor = tools.visibleOffset();
    followHandler.removeCallbacks(followResume);
    if (scroll != null) {
      scroll.touching = false;
      scroll.dragging = false;
    }
    readerVisible = false;
    tools.visibilityChanged();
    if (!playing && previewKey.isEmpty()) releaseIdleModel();
    if (offline != null) offline.detailedUpdates = false;
    updateScreenAwake();
    super.onPause();
    save(true);
  }

  @Override
  public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) releaseIdleModel();
  }

  @Override
  public void onLowMemory() {
    super.onLowMemory();
    releaseIdleModel();
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    save(true);
    super.onSaveInstanceState(state);
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration config) {
    super.onConfigurationChanged(config);
    if (seek != null) seek.cancelPreview();
    if (modeAnimator != null) {
      modeAnimator.end();
    }
    if (swipePreview != null) finishModeSwipe(false);
    refreshInterface();
    arrangeReader();
    tools.applyStyle();
    if (manualView && !playing) tools.restoreView();
  }

  @Override
  protected void onDestroy() {
    boolean detached = ServiceReader.handoff(this);
    tools.destroy();
    followHandler.removeCallbacks(followResume);
    modelHandler.removeCallbacks(modelRelease);
    destroyed = true;
    VoicePackages.get(this).remove(importedVoicesChanged);
    languageRequest++;
    if (translationModelsDialog != null) translationModelsDialog.dismiss();
    if (languageProgress != null) languageProgress.dismiss();
    if (translatedSession != null) translatedSession.cancel();
    if (translation != null) translation.close();
    if (languagePicker != null) languagePicker.dismiss();
    if (chapterPicker != null) chapterPicker.dismiss();
    if (voicePicker != null) voicePicker.dismiss();
    if (modeAnimator != null) {
      modeAnimator.removeAllListeners();
      modeAnimator.cancel();
    }
    if (swipePreview != null) finishModeSwipe(false);
    loadGeneration++;
    if (!readerClosed) stop(!detached);
    if (cast != null) cast.close();
    if (offline != null) offline.close();
    if (system != null) system.close();
    super.onDestroy();
  }
}
