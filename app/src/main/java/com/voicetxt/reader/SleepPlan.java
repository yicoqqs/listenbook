package com.voicetxt.reader;

/** elapsedRealtime deadlines include screen-off time. Chapter indexes are zero-based. */
final class SleepPlan {
  static final long COUNT_INTERVAL = 15000L;
  private static final long FADE_MS = 30000L;
  long deadline;
  int stopBefore = -1;

  static boolean validChoice(int choice) {
    return choice >= 1 && choice <= 1440
        || choice == -1 || choice == -2 || choice == -3 || choice == -5;
  }

  void minutes(long now, int minutes) {
    clear();
    if (minutes > 0) deadline = now + 60000L * minutes;
  }

  void chapters(int current, int count) {
    clear();
    if (count > 0) stopBefore = current + count;
  }

  boolean expired(long now, int current) {
    return (deadline != 0 && now >= deadline) || (stopBefore >= 0 && current >= stopBefore);
  }

  void clearElapsedDeadline(long now) {
    if (deadline > 0 && now >= deadline) clear();
  }

  float gain(long now, boolean fade) {
    return deadline > 0 && fade ? Math.max(.03f, Math.min(1f, (deadline - now) / (float) FADE_MS)) : 1f;
  }

  // Keep the visible countdown and final fade smooth. Else wake for accounting or a boundary.
  long nextCheck(long now, boolean visible, boolean fade) {
    if (deadline == 0) return stopBefore < 0 ? COUNT_INTERVAL : 3000L;
    long left = Math.max(1L, deadline - now);
    if (visible || (fade && left <= FADE_MS)) return Math.min(1000L, left);
    return Math.min(COUNT_INTERVAL, fade ? left - FADE_MS : left);
  }

  void clear() {
    deadline = 0;
    stopBefore = -1;
  }

  boolean active() {
    return deadline != 0 || stopBefore >= 0;
  }
}
