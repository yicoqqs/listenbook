package com.voicetxt.reader;
import java.util.*;
import android.content.SharedPreferences;

/** An in-memory reading session. Only the fields consumed by PlaybackQueue are provided. */
final class MainActivity {
    static final class Chapter {
        final int start, end;
        Chapter(int start, int end) { this.start = start; this.end = end; }
    }
    static final class Tools { final SleepPlan timer = new SleepPlan(); }
    final Tools tools = new Tools();
    String text = "", readingLanguage = "";
    int chapter;
    boolean loopPlayback;
    final List<Chapter> chapters = new ArrayList<>();
    final Map<String,Object> preferences = new LinkedHashMap<>();
    final SharedPreferences readingPrefs = new SharedPreferences() {
        public String getString(String key, String fallback) { return (String) preferences.getOrDefault(key, fallback); }
        public boolean getBoolean(String key, boolean fallback) { return (Boolean) preferences.getOrDefault(key, fallback); }
        public Map<String,?> getAll() { return preferences; }
    };
    boolean usesSystem() { return false; }
    void chapter(String body) {
        chapters.add(new Chapter(text.length(), text.length() + body.length()));
        text += body;
    }
}
