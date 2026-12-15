package com.voicetxt.reader;

/** Startup reserve for HLS reading video. All times refer to the current request. */
final class DlnaPrebuffer {
  private final boolean smooth;
  private long mediaMs, cachedMs, bytes;
  private int clips;

  DlnaPrebuffer(boolean smooth) {
    this.smooth = smooth;
  }

  static int synthesisThreads(int processors) {
    return Math.min(4, Math.max(2, processors / 2));
  }

  void add(long durationMs, long pcmBytes, boolean cached) {
    mediaMs += durationMs;
    if (cached) cachedMs += durationMs;
    bytes += pcmBytes;
    clips++;
  }

  long mediaMs() { return mediaMs; }
  long cachedMs() { return cachedMs; }

  long targetMs(long elapsedMs) {
    long generatedMs = mediaMs - cachedMs;
    if (smooth) {
      // Reserve the observed shortfall over the next five minutes, within
      // a fixed time and memory budget. A fast cached prefix can mask slower TTS.
      if (clips < 2 || elapsedMs <= 0 || generatedMs == 0) return 45_000;
      long deficit = Math.max(0, elapsedMs - generatedMs);
      return Math.max(45_000, Math.min(90_000, 300_000 * deficit / elapsedMs));
    }
    if (clips == 0) return 15_000;
    // A cached 20-second first sentence says nothing about the next uncached
    // one. Look ahead into the next few clips before choosing the fast path.
    if (generatedMs == 0) return 30_000;
    if (generatedMs * 5 >= elapsedMs * 6) return 12_000;
    return generatedMs < elapsedMs ? 30_000 : 18_000;
  }

  boolean ready(long elapsedMs, boolean startNow) {
    // Do not wait for more data once the user asks to start or the budget
    // is exhausted. Never interrupt, split or discard the current sentence.
    return clips > 0 && (startNow || mediaMs >= targetMs(elapsedMs)
        || elapsedMs >= (smooth ? 120_000 : 35_000) || clips >= 96 || bytes >= 8L * 1024 * 1024);
  }
}
