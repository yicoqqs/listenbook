package com.voicetxt.reader;

import java.util.*;
import java.util.regex.*;

/** Optional literal replacements never mutate the book or accept user regex. */
final class SpeechRules {
  static final Pattern URL =
      Pattern.compile("(?i)(?:(?:https?://|www\\.)[a-z0-9._~:/?#@!$&'()*+,;=%-]+)");
  static final Pattern JUNK =
      Pattern.compile(
          "^\\s*[（(【\\[]?\\s*(?:本章完|求(?:推荐票|月票|收藏)|请收藏本站|最新网址|感谢.{1,24}打赏)[！!。：:，,\\s）)】\\]]*$");
  static final Pattern BEFORE =
      Pattern.compile(
          "([\\p{IsHan}]{1,4}?|[A-Za-z]{2,18})(?:(?:轻声|低声|大声|小声|冷冷|笑着|连忙|缓缓|突然)?(?:说道|问道|回答道?|答道|开口|说|喊道|问|道))?\\s*[：:]\\s*$");
  static final Pattern AFTER =
      Pattern.compile(
          "^\\s*([\\p{IsHan}]{1,4}?|[A-Za-z]{2,18})\\s*(?:轻声|低声|大声|小声|冷冷|笑着|连忙|缓缓|突然)?(?:说道|问道|回答道?|答道|开口|说|喊道|问|道|said|asked)");
  final List<String> filters = new ArrayList<>();
  final Map<String, String> words = new LinkedHashMap<>();
  final boolean smart;

  SpeechRules(String filters, String dictionary, boolean smart) {
    this.smart = smart;
    for (String x : filters.split("\n")) if (!x.trim().isEmpty()) this.filters.add(x.trim());
    for (String x : dictionary.split("\n")) {
      int p = x.indexOf('=');
      if (p <= 0) continue;
      String key = x.substring(0, p).trim(), value = x.substring(p + 1).trim();
      if (!key.isEmpty() && !value.isEmpty() && value.length() <= 64) words.put(key, value);
    }
  }

  String apply(String s) {
    if (smart) {
      s = URL.matcher(s).replaceAll("");
      if (JUNK.matcher(s).matches()) return "";
    }
    for (String f : filters) s = s.replace(f, "");
    if (words.isEmpty()) return s;
    StringBuilder result = new StringBuilder();
    for (int i = 0; i < s.length(); ) {
      String longest = "";
      for (String k : words.keySet())
        if (k.length() > longest.length() && s.startsWith(k, i)) longest = k;
      if (longest.isEmpty()) result.append(s.charAt(i++));
      else {
        result.append(words.get(longest));
        i += longest.length();
      }
    }
    return result.toString();
  }

  static boolean quote(char c) {
    return "“”「」『』\"".indexOf(c) >= 0;
  }

  static int boundary(String text, int at, int end) {
    boolean quoted = quote(text.charAt(at));
    for (int i = at + (quoted ? 1 : 0); i < end; i++) {
      char c = text.charAt(i);
      if (quote(c)) return "”」』".indexOf(c) >= 0 || c == '"' && quoted ? i + 1 : i;
    }
    return end;
  }

  static String role(String text, int offset) {
    if (offset < 0 || offset >= text.length()) return "";
    int start = offset, limit = Math.max(0, offset - 512);
    while (start >= limit && !quote(text.charAt(start)) && text.charAt(start) != '\n') start--;
    if (start < limit || "“「『\"".indexOf(text.charAt(start)) < 0) return "";
    if (text.charAt(start) == '"') {
      int count = 0;
      for (int p = start - 1; p >= limit && text.charAt(p) != '\n'; p--)
        if (text.charAt(p) == '"') count++;
      if (count % 2 != 0) return "";
    }
    Matcher before = BEFORE.matcher(text.substring(Math.max(0, start - 28), start));
    if (before.find()) return before.group(1).replaceFirst("(.+?)(?:说道|问道|回答|说|道|问)$", "$1");
    for (int j = start + 1; j < Math.min(text.length(), start + 512); j++) {
      if (text.charAt(j) == '\n') break;
      if ("”」』\"".indexOf(text.charAt(j)) >= 0) {
        Matcher m = AFTER.matcher(text.substring(j + 1, Math.min(text.length(), j + 30)));
        if (m.find()) return m.group(1);
        break;
      }
    }
    return "对话";
  }
}
