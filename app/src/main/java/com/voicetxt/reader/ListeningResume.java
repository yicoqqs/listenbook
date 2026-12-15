package com.voicetxt.reader;

import android.content.SharedPreferences;

/** A pause belongs to a single book and exact audio cue. Manual reading has its own anchor. */
final class ListeningResume {
  private static final long MIN_PAUSE = 5 * 60_000L;
  private static final long REPLAY = 5_000L;

  private ListeningResume() {}

  static void mark(SharedPreferences book, int position) {
    book.edit().putLong("pausedAt", System.currentTimeMillis())
        .putInt("pausedPosition", position).apply();
  }

  static void clear(SharedPreferences book) {
    if (book.contains("pausedAt"))
      book.edit().remove("pausedAt").remove("pausedPosition").apply();
  }

  static int consume(SharedPreferences book, SharedPreferences settings, String text,
      MainActivity.Chapter chapter, int position, float rate) {
    long when = book.getLong("pausedAt", 0);
    int saved = book.getInt("pausedPosition", -1);
    clear(book);
    if (when <= 0 || System.currentTimeMillis() - when < MIN_PAUSE
        || saved != position || !settings.getBoolean("smartResume", true)
        || position <= chapter.start || position >= chapter.end) return position;

    // Estimate from the text immediately preceding the cue, even in a bilingual chapter.
    // Bound how much work an unusually long, unpunctuated sentence can cause.
    int floor = position >= chapter.bodyStart ? chapter.bodyStart : chapter.start;
    int left = Math.max(floor, position - 512), right = position;
    while (left < right) {
      int mid = (left + right) >>> 1;
      if (ReadingMediaState.estimateDuration(text, mid, position, rate) > REPLAY) left = mid + 1;
      else right = mid;
    }
    if (left < position && Character.isLowSurrogate(text.charAt(left))) left++;
    if (left >= position) return position;
    int start = SentenceLocator.find(text, left, floor, chapter.end).start;
    if (start >= floor && start < position && position - start <= 512
        && ReadingMediaState.estimateDuration(text, start, position, rate) <= 8_000L) return start;
    // Avoid replaying a whole paragraph solely to find the previous sentence boundary.
    while (left > floor && left < position && position - left < 512
        && latin(text.charAt(left)) && latin(text.charAt(left - 1))) left--;
    return left;
  }

  private static boolean latin(char c) {
    return c < 128 && Character.isLetterOrDigit(c);
  }
}
