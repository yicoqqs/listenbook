package com.voicetxt.reader;

/** Offsets are UTF-16 positions in the original book, independent of the voice or translation. */
final class ReadingProgress {
  private ReadingProgress() {}

  static int percent(int offset, int length, boolean finished) {
    if (finished) return 100;
    if (length <= 0 || offset <= 0) return 0;
    return (int) Math.min(99L, (100L * offset + length / 2) / length);
  }
}
