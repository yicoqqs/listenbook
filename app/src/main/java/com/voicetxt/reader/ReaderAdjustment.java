package com.voicetxt.reader;

import android.app.Dialog;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

/** Shared bottom panel for playback speed and text size. */
final class ReaderAdjustment {
  private ReaderAdjustment() {}

  static void show(MainActivity a, boolean speed) {
    int fontSize = Math.round(a.content.getTextSize() / a.getResources().getDisplayMetrics().scaledDensity);
    boolean resume = speed && a.playing;
    // The paused countdown may clear this while the speed dialog is open.
    long deadline = a.tools.timer.deadline;
    if (resume) a.stop();
    Dialog dialog = new Dialog(a);
    LinearLayout panel = new LinearLayout(a);
    panel.setOrientation(1);
    panel.setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(20));
    panel.setBackgroundColor(a.night ? 0xff24262d : android.graphics.Color.WHITE);
    int ink = a.night ? 0xffeeeeee : a.INK;
    TextView heading =
        a.label(speed ? a.getString(R.string.ui_103) : a.getString(R.string.ui_104), 21, ink);
    heading.setGravity(Gravity.CENTER);
    panel.addView(heading, new LinearLayout.LayoutParams(-1, a.dp(44)));
    TextView value = a.label("", 25, a.RED);
    value.setGravity(Gravity.CENTER);
    panel.addView(value, new LinearLayout.LayoutParams(-1, a.dp(64)));
    SeekBar slider = new SeekBar(a);
    slider.setMax(speed ? 70 : 20);
    slider.setProgress(
        speed
            ? Math.round((a.rate - .5f) * 20)
            : fontSize - 14);
    slider.setProgressTintList(android.content.res.ColorStateList.valueOf(a.RED));
    slider.setThumbTintList(android.content.res.ColorStateList.valueOf(a.RED));
    panel.addView(slider, new LinearLayout.LayoutParams(-1, a.dp(52)));
    TextView limits =
        a.label(
            speed
                ? "0.5×                         2.0×                         4.0×"
                : a.getString(R.string.ui_105),
            12,
            a.GRAY);
    limits.setGravity(Gravity.CENTER);
    limits.setMinHeight(a.dp(28));
    panel.addView(limits, new LinearLayout.LayoutParams(-1, -2));
    TextView sample =
        a.label(
            speed ? a.getString(R.string.ui_106) : a.getString(R.string.ui_107),
            speed ? 13 : fontSize,
            ink);
    sample.setGravity(Gravity.CENTER);
    sample.setPadding(0, a.dp(16), 0, a.dp(16));
    panel.addView(sample, new LinearLayout.LayoutParams(-1, -2));
    value.setText(
        speed
            ? String.format(AppLanguage.locale(a), "%.2f×", a.rate)
            : fontSize + " sp");
    slider.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar b) {}

          public void onStopTrackingTouch(SeekBar b) {}

          public void onProgressChanged(SeekBar b, int p, boolean user) {
            if (!user) return;
            if (speed) {
              a.rate = .5f + p * .05f;
              value.setText(String.format(AppLanguage.locale(a), "%.2f×", a.rate));
              a.speedButton.setText(
                  String.format(
                      AppLanguage.locale(a), a.getString(R.string.ui_108), a.rate));
              a.readingPrefs.edit().putFloat("rate", a.rate).apply();
              a.save();
            } else {
              int size = 14 + p;
              int anchor = 0;
              if (a.content.getLayout() != null) {
                int y = Math.max(0, a.scroll.getScrollY() - a.content.getTop());
                anchor =
                    a.content.getLayout().getLineStart(a.content.getLayout().getLineForVertical(y));
              }
              final int at = anchor;
              a.content.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size);
              a.content.requestLayout();
              sample.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size);
              value.setText(size + " sp");
              a.readingPrefs.edit().putInt("font", size).apply();
              a.prefs.edit().putInt("font", size).apply();
              a.content.post(
                  () -> {
                    if (a.content.getLayout() != null) {
                      int line =
                          a.content.getLayout().getLineForOffset(Math.min(at, a.content.length()));
                      a.scroll.scrollTo(0, a.content.getTop() + a.content.getLayout().getLineTop(line));
                    }
                  });
            }
          }
        });
    TextView close = a.label(a.getString(R.string.ui_11), 18, ink);
    close.setGravity(Gravity.CENTER);
    panel.addView(close, new LinearLayout.LayoutParams(-1, a.dp(52)));
    close.setOnClickListener(v -> dialog.dismiss());
    dialog.setContentView(panel);
    dialog.setOnDismissListener(
        d -> {
          if (!resume || a.destroyed || a.readerClosed || a.isFinishing()) return;
          if (deadline > 0 && SystemClock.elapsedRealtime() >= deadline) a.tools.expire();
          else a.startReading();
        });
    Window window = dialog.getWindow();
    if (window != null) {
      window.setBackgroundDrawableResource(android.R.color.transparent);
      window.setGravity(Gravity.BOTTOM);
      window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      window.setDimAmount(.35f);
    }
    dialog.show();
    if (window != null) window.setLayout(-1, -2);
  }
}
