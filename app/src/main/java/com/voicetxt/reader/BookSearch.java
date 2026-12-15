package com.voicetxt.reader;

import java.util.*;

final class BookSearch {
  static List<Integer> offsets(String text, String word, int limit) {
    List<Integer> hits = new ArrayList<>();
    if (word.isEmpty()) return hits;
    for (int at = 0;
        hits.size() < limit && (at = text.indexOf(word, at)) >= 0;
        at += word.length()) {
      if (Thread.currentThread().isInterrupted()) return Collections.emptyList();
      hits.add(at);
    }
    return hits;
  }
}
