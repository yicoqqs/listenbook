package com.voicetxt.reader;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.google.android.gms.tasks.*;
import java.util.*;

/** One multilingual model, using the same red accents and soft cards as the reader. */
public class ModelManagerActivity extends Activity {
  final int RED = 0xffdf382c, INK = 0xff292b30, GRAY = 0xff85858b;
  HunyuanModels store;
  LinearLayout root, body;
  TextView usage, count, error, primary, importButton, cancel, legacy;
  ProgressBar progress;
  Switch wifi;
  boolean home, fromMy, visible;
  AlertDialog confirmation;
  final Runnable observer =
      () -> {
        if (visible) update();
      };

  int dp(float n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  GradientDrawable shape(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  TextView text(String value, int size, int color) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setGravity(Gravity.CENTER_VERTICAL);
    return t;
  }

  LinearLayout vertical() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(1);
    return l;
  }

  LinearLayout card() {
    LinearLayout l = vertical();
    l.setPadding(dp(18), dp(16), dp(18), dp(16));
    l.setBackground(shape(Color.WHITE, 18));
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.bottomMargin = dp(14);
    body.addView(l, p);
    return l;
  }

  void title(LinearLayout parent, String value, int size) {
    TextView t = text(value, size, INK);
    t.setTypeface(null, Typeface.BOLD);
    parent.addView(t);
  }

  TextView button(LinearLayout row, String label, boolean strong) {
    TextView b = text(label, 14, strong ? Color.WHITE : RED);
    b.setGravity(Gravity.CENTER);
    b.setMinHeight(dp(48));
    b.setPadding(dp(10), dp(8), dp(10), dp(8));
    b.setBackground(shape(strong ? RED : 0xfffff1ef, 24));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
    lp.setMarginEnd(dp(8));
    row.addView(b, lp);
    return b;
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    store = HunyuanModels.get(this);
    fromMy = getIntent().getBooleanExtra("home", false);
    home = state == null ? fromMy : state.getBoolean("home");
    render();
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    state.putBoolean("home", home);
    super.onSaveInstanceState(state);
  }

  @Override
  protected void onStart() {
    super.onStart();
    visible = true;
    store.listen(observer);
    update();
  }

  @Override
  protected void onStop() {
    visible = false;
    store.unlisten(observer);
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    if (confirmation != null) confirmation.dismiss();
    super.onDestroy();
  }

  void render() {
    root = vertical();
    root.setBackgroundColor(0xfff8f8f8);
    setContentView(root);
    getWindow().setStatusBarColor(Color.WHITE);
    getWindow().setNavigationBarColor(0xfff8f8f8);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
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
    LinearLayout top = new LinearLayout(this);
    top.setGravity(Gravity.CENTER_VERTICAL);
    top.setPadding(dp(6), dp(4), dp(18), dp(4));
    top.setBackgroundColor(Color.WHITE);
    root.addView(top);
    TextView back = text("‹", 32, INK);
    back.setGravity(Gravity.CENTER);
    back.setContentDescription(getString(R.string.models_back));
    top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
    back.setOnClickListener(v -> onBackPressed());
    TextView heading = text(getString(home ? R.string.models_my : R.string.models_title), 20, INK);
    heading.setTypeface(null, Typeface.BOLD);
    top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    ScrollView scroll = new ScrollView(this);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    body = vertical();
    body.setPadding(dp(18), dp(20), dp(18), dp(24));
    scroll.addView(body);
    usage = null;
    count = null;
    error = null;
    wifi = null;
    primary = null;
    progress = null;
    legacy = null;
    if (home) {
      LinearLayout intro = card();
      LinearLayout titleRow = new LinearLayout(this);
      titleRow.setGravity(Gravity.CENTER_VERTICAL);
      intro.addView(titleRow);
      TextView appName = text(getString(R.string.app_name), 24, INK);
      appName.setTypeface(null, Typeface.BOLD);
      titleRow.addView(appName, new LinearLayout.LayoutParams(0, -2, 1));
      try {
        String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        if (version != null && !version.isEmpty()) {
          TextView label = text(getString(R.string.models_app_version, version), 13, INK);
          LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-2, -2);
          layout.setMarginStart(dp(12));
          titleRow.addView(label, layout);
        }
      } catch (PackageManager.NameNotFoundException ignored) {
        // The version is presented only when the installed package reports one.
      }
      TextView caption = text(getString(R.string.speech_home_hint), 13, GRAY);
      caption.setPadding(0, dp(10), 0, 0);
      intro.addView(caption);

      LinearLayout entry = card();
      title(entry, getString(R.string.models_title) + "  ›", 18);
      count = text("", 13, GRAY);
      count.setPadding(0, dp(8), 0, 0);
      entry.addView(count);
      entry.setMinimumHeight(dp(88));
      entry.setOnClickListener(
          v -> {
            home = false;
            render();
          });

      LinearLayout voices = card();
      title(voices, getString(R.string.speech_title) + "  ›", 18);
      TextView hint = text(getString(R.string.speech_intro), 13, GRAY);
      hint.setPadding(0, dp(8), 0, 0);
      voices.addView(hint);
      voices.setOnClickListener(v -> startActivity(new Intent(this, OfflineVoicesActivity.class)));
      AppSettings.home(this);
      update();
      return;
    }
    LinearLayout model = card();
    TextView badge = text("HY-MT1.5", 24, RED);
    badge.setTypeface(null, Typeface.BOLD);
    model.addView(badge);
    TextView variant = text("1.8B · 1.25-bit", 13, GRAY);
    variant.setPadding(0, dp(4), 0, dp(14));
    model.addView(variant);
    TextView intro = text(getString(R.string.hy_intro), 14, INK);
    intro.setLineSpacing(dp(3), 1.1f);
    model.addView(intro);
    usage = text("", 13, GRAY);
    usage.setPadding(0, dp(14), 0, dp(5));
    model.addView(usage);
    count = text("", 14, INK);
    model.addView(count);
    error = text("", 13, RED);
    error.setPadding(0, dp(8), 0, 0);
    model.addView(error);
    progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    progress.setMax(1000);
    progress.setProgressTintList(android.content.res.ColorStateList.valueOf(RED));
    progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(RED));
    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(4));
    pp.topMargin = dp(15);
    model.addView(progress, pp);
    LinearLayout actions = new LinearLayout(this);
    LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, -2);
    ap.topMargin = dp(16);
    model.addView(actions, ap);
    primary = button(actions, getString(R.string.models_download), true);
    importButton = button(actions, getString(R.string.hy_import), false);
    primary.setOnClickListener(v -> action());
    importButton.setOnClickListener(
        v -> {
          Intent pick =
              new Intent(Intent.ACTION_OPEN_DOCUMENT)
                  .setType("*/*")
                  .addCategory(Intent.CATEGORY_OPENABLE);
          startActivityForResult(pick, 91);
        });
    cancel = text(getString(R.string.ui_94), 13, RED);
    cancel.setGravity(Gravity.CENTER);
    cancel.setMinHeight(dp(44));
    model.addView(cancel);
    cancel.setOnClickListener(v -> store.cancel());
    TextView copyAddress = text(getString(R.string.hy_copy_url), 13, RED);
    copyAddress.setGravity(Gravity.CENTER);
    copyAddress.setMinHeight(dp(48));
    model.addView(copyAddress, new LinearLayout.LayoutParams(-1, -2));
    copyAddress.setOnClickListener(
        v -> {
          getSystemService(ClipboardManager.class)
              .setPrimaryClip(ClipData.newPlainText("HY-MT1.5", HunyuanModels.URLS[0]));
          if (Build.VERSION.SDK_INT < 33)
            Toast.makeText(this, R.string.hy_copied, Toast.LENGTH_SHORT).show();
        });
    LinearLayout settings = card();
    wifi = new Switch(this);
    wifi.setText(getString(R.string.models_wifi));
    wifi.setTextSize(14);
    wifi.setThumbTintList(
        new android.content.res.ColorStateList(
            new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
            new int[] {RED, 0xfff2f2f2}));
    wifi.setTrackTintList(
        new android.content.res.ColorStateList(
            new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
            new int[] {0xffffcbc5, 0xffd6d6dc}));
    wifi.setChecked(store.wifiOnly());
    settings.addView(wifi, new LinearLayout.LayoutParams(-1, dp(48)));
    wifi.setOnCheckedChangeListener((v, value) -> store.wifiOnly(value));
    List<String> displayedLanguages = new ArrayList<>(TranslationText.SUPPORTED);
    displayedLanguages.remove("zh-Hant");
    LinearLayout languages = card();
    title(languages, getString(R.string.hy_languages), 17);
    for (int i = 0; i < displayedLanguages.size(); i += 2) {
      LinearLayout row = new LinearLayout(this);
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
      rp.topMargin = dp(10);
      languages.addView(row, rp);
      for (int j = i; j < Math.min(i + 2, displayedLanguages.size()); j++) {
        TextView label =
            text(
                Locale.forLanguageTag(displayedLanguages.get(j))
                    .getDisplayName(AppLanguage.locale(this)),
                13,
                GRAY);
        label.setPadding(dp(10), dp(8), dp(10), dp(8));
        label.setMinHeight(dp(42));
        label.setBackground(shape(0xfff7f7f8, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMarginEnd(dp(7));
        row.addView(label, lp);
      }
    }
    legacy = text(getString(R.string.hy_cleanup), 13, RED);
    legacy.setMinHeight(dp(48));
    legacy.setGravity(Gravity.CENTER);
    body.addView(legacy);
    legacy.setOnClickListener(v -> cleanup());
    TextView credit = text("Tencent HY-MT", 12, GRAY);
    credit.setGravity(Gravity.CENTER);
    credit.setPadding(0, dp(10), 0, dp(8));
    body.addView(credit);
    update();
  }

  String size(long bytes) {
    return android.text.format.Formatter.formatShortFileSize(this, bytes);
  }

  void update() {
    if (count == null) return;
    boolean busy = store.busy;
    String state =
        store.phase.equals("verify")
            ? getString(R.string.hy_checking)
            : store.phase.equals("delete")
                ? getString(R.string.models_deleting)
                : busy
                    ? getString(R.string.models_downloading)
                    : getString(store.ready() ? R.string.models_ready : R.string.models_missing);
    count.setText(state);
    if (home) return;
    usage.setText(
        busy && !store.phase.equals("delete")
            ? size(store.received) + " / " + size(HunyuanModels.BYTES)
            : size(HunyuanModels.BYTES));
    int message =
        store.error.equals("cancelled")
            ? R.string.hy_cancelled
            : store.error.equals("runtime")
                ? R.string.hy_device_error
                : store.error.equals("model")
                    ? R.string.hy_invalid_model
                    : R.string.hy_network_error;
    error.setText(store.error.isEmpty() ? "" : getString(message));
    error.setVisibility(store.error.isEmpty() ? View.GONE : View.VISIBLE);
    progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    progress.setIndeterminate(store.phase.equals("verify") || store.phase.equals("delete"));
    if (!progress.isIndeterminate())
      progress.setProgress((int) (store.received * 1000 / HunyuanModels.BYTES));
    primary.setText(
        getString(
            store.ready()
                ? R.string.models_delete
                : store.error.isEmpty() ? R.string.models_download : R.string.models_retry));
    primary.setEnabled(!busy);
    primary.setAlpha(busy ? .45f : 1);
    importButton.setEnabled(!busy);
    importButton.setAlpha(busy ? .45f : 1);
    cancel.setVisibility(busy && !store.phase.equals("delete") ? View.VISIBLE : View.GONE);
    cancel.setEnabled(!store.cancelled);
  }

  void action() {
    if (store.busy) return;
    if (store.ready()) {
      confirmation =
          new AlertDialog.Builder(this)
              .setTitle(getString(R.string.models_delete_title, "HY-MT1.5"))
              .setMessage(getString(R.string.hy_delete_message))
              .setNegativeButton(getString(R.string.ui_94), null)
              .setPositiveButton(
                  getString(R.string.models_delete),
                  (d, w) -> store.delete().addOnFailureListener(this::failure))
              .create();
      confirmation.show();
      confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
    } else store.download().addOnFailureListener(this::failure);
  }

  void cleanup() {
    confirmation =
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.hy_cleanup))
            .setMessage(getString(R.string.hy_cleanup_message))
            .setNegativeButton(getString(R.string.ui_94), null)
            .setPositiveButton(
                getString(R.string.models_delete),
                (d, w) -> {
                  TranslationModels old = TranslationModels.get(this);
                  old.refresh()
                      .addOnSuccessListener(
                          codes -> {
                            ArrayList<Task<?>> tasks = new ArrayList<>();
                            for (String code : codes)
                              if (!code.equals("en")) tasks.add(old.delete(code));
                            Tasks.whenAll(tasks)
                                .addOnSuccessListener(
                                    v -> {
                                      if (legacy != null) legacy.setVisibility(View.GONE);
                                    })
                                .addOnFailureListener(this::failure);
                          })
                      .addOnFailureListener(this::failure);
                })
            .create();
    confirmation.show();
    confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if ((request == 85 || request == 86 || request == 87)
        && result == RESULT_OK
        && data != null
        && data.getData() != null) {
      LibraryFiles.transfer(this, data.getData(), request == 85, request == 87);
      return;
    }
    if (request == 91 && result == RESULT_OK && data != null && data.getData() != null)
      store.importUri(data.getData()).addOnFailureListener(this::failure);
  }

  void failure(Exception error) {
    if (!isFinishing() && !isDestroyed())
      Toast.makeText(
              this,
              error.getMessage() == null ? getString(R.string.models_error) : error.getMessage(),
              Toast.LENGTH_LONG)
          .show();
  }

  @Override
  public void onBackPressed() {
    if (fromMy && !home) {
      home = true;
      render();
    } else super.onBackPressed();
  }
}
