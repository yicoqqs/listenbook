package com.voicetxt.reader;

import android.app.*;
import android.content.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

final class Ui {
  static String t(Context c, String zh, String en) {
    return "zh".equals(AppLanguage.locale(c).getLanguage()) ? zh : en;
  }

  static void menu(Activity a, String title, String[] labels, IntConsumer run) {
    if (a.isFinishing() || a.isDestroyed()) return;
    new AlertDialog.Builder(a)
        .setTitle(title)
        .setItems(labels, (d, i) -> run.accept(i))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  static void input(
      Activity a,
      String title,
      String initial,
      String hint,
      boolean multi,
      Consumer<String> action) {
    EditText edit = new EditText(a);
    edit.setSingleLine(!multi);
    edit.setMinLines(multi ? 5 : 1);
    edit.setMaxLines(multi ? 10 : 1);
    edit.setFilters(new InputFilter[] {new InputFilter.LengthFilter(multi ? 4096 : 160)});
    edit.setHint(hint);
    edit.setText(initial);
    edit.setSelection(edit.length());
    int p = Math.round(20 * a.getResources().getDisplayMetrics().density);
    FrameLayout box = new FrameLayout(a);
    box.setPadding(p, p / 2, p, 0);
    box.addView(edit);
    new AlertDialog.Builder(a)
        .setTitle(title)
        .setView(box)
        .setPositiveButton(
            android.R.string.ok, (d, i) -> action.accept(edit.getText().toString().trim()))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  static void toast(Context c, String message) {
    Toast.makeText(c, message, Toast.LENGTH_LONG).show();
  }

  static void confirm(Activity a, String title, String details, Runnable yes) {
    new AlertDialog.Builder(a)
        .setTitle(title)
        .setMessage(details)
        .setPositiveButton(android.R.string.ok, (d, i) -> yes.run())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  static String duration(long ms) {
    long sec = ms / 1000;
    return String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60);
  }
}
