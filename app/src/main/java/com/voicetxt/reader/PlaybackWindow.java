package com.voicetxt.reader;

import java.util.*;

/** A single bounded slice, with source offsets kept independent of replacement lengths. */
final class PlaybackWindow {
  final List<String> lines = new ArrayList<>(), roles = new ArrayList<>();
  final List<Integer> starts = new ArrayList<>(), ends = new ArrayList<>();

  static PlaybackWindow make(
      String text,
      int start,
      int end,
      boolean translated,
      boolean first,
      boolean multiple,
      SpeechRules rules) {
    PlaybackWindow window = new PlaybackWindow();
    for (int at = start; at < end; ) {
      if (Thread.currentThread().isInterrupted())
        throw new java.util.concurrent.CancellationException();
      while (at < end && Character.isWhitespace(text.charAt(at))) at++;
      if (at >= end) break;
      int next =
          translated ? TranslationText.end(text, at, end) : SpeechSegmenter.end(text, at, end);
      if (first && window.lines.isEmpty()) next = SpeechSegmenter.firstEnd(text, at, next);
      if (multiple) next = SpeechRules.boundary(text, at, next);
      if (next <= at) throw new IllegalStateException("Invalid speech boundary");
      if (rules.smart && at == start) {
        int br = text.indexOf('\n', at);
        if (br > at && br - at < 90 && br < end) {
          int second = br + 1;
          while (second < end && Character.isWhitespace(text.charAt(second))) second++;
          String heading = text.substring(at, br).trim();
          if (heading.matches("(?i)(?:第.+[章回卷节].*|chapter\\s+\\d+.*)")
              && text.startsWith(heading, second)
              && second + heading.length() < end
              && text.charAt(second + heading.length()) == '\n') {
            at = second;
            continue;
          }
        }
      }
      String spoken = rules.apply(TranslationText.speechText(text.substring(at, next)));
      if (TranslationText.speakable(spoken)) {
        window.lines.add(spoken);
        window.starts.add(at);
        window.ends.add(next);
        window.roles.add(multiple ? SpeechRules.role(text, at) : "");
      }
      at = next;
    }
    return window;
  }

  // Use the same boundaries as whole-chapter audio caching. Seeking into a
  // sentence only invalidates that sentence, not the remainder of the chapter.
  static PlaybackWindow cast(
      String text, int start, int at, int end, boolean translated, boolean multiple, SpeechRules rules) {
    PlaybackWindow plan = make(text, start, end, translated, false, multiple, rules);
    if (at <= start) return plan;
    int skip = 0;
    while (skip < plan.ends.size() && plan.ends.get(skip) <= at) skip++;
    PlaybackWindow remaining = new PlaybackWindow();
    if (skip < plan.starts.size() && at > plan.starts.get(skip)) {
      remaining = make(text, at, plan.ends.get(skip), translated, false, multiple, rules);
      skip++;
    }
    int size = plan.lines.size();
    remaining.lines.addAll(plan.lines.subList(skip, size));
    remaining.roles.addAll(plan.roles.subList(skip, size));
    remaining.starts.addAll(plan.starts.subList(skip, size));
    remaining.ends.addAll(plan.ends.subList(skip, size));
    return remaining;
  }

  int roleEnd(int from, int limit) {
    String role = roles.get(from);
    int i = from + 1;
    while (i < limit && role.equals(roles.get(i))) i++;
    return i;
  }
}
