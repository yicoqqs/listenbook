package com.voicetxt.reader;

import java.util.List;
import java.util.concurrent.CancellationException;

public final class PlaybackWindowTest {
    private static final SpeechRules plain = new SpeechRules("", "", false);

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void filteredDialogue() {
        String source = "上一章\n求推荐票！\n李明低声说：“明天去重庆。你呢？”女孩说：“我也去。”\n广告词\n故事结束。\n下一章";
        int start = source.indexOf('求'), limit = source.indexOf("下一章");
        SpeechRules custom = new SpeechRules("广告词", "重庆=chong qing", true);
        PlaybackWindow window = PlaybackWindow.make(source, start, limit, false, true, true, custom);
        List<String> expected = List.of("李明低声说：", "“明天去chong qing。", "你呢？”", "女孩说：", "“我也去。”", "故事结束。");
        check(window.lines.equals(expected), "filtered dialogue: " + window.lines);
        check(window.roles.equals(List.of("", "李明", "李明", "", "女孩", "")), "roles: " + window.roles);
        check(window.roleEnd(1, window.lines.size()) == 3 && window.roleEnd(1, 2) == 2, "role grouping");
        check(window.starts.size() == expected.size() && window.ends.size() == expected.size(), "parallel lists");
        int last = start;
        for (int i = 0; i < expected.size(); i++) {
            int a = window.starts.get(i), b = window.ends.get(i);
            check(last <= a && a < b && b <= limit, "out-of-range highlight");
            String raw = source.substring(a, b);
            check(raw.equals(expected.get(i).replace("chong qing", "重庆")), "source offset: " + raw);
            last = b;
        }
        PlaybackWindow resumed = PlaybackWindow.make(source, window.starts.get(2), limit, false, false, true, custom);
        check(resumed.roles.get(0).equals("李明"), "resume lost current role");
        PlaybackWindow filtered = PlaybackWindow.make(source, start, source.indexOf("李明"), false, true, false, custom);
        check(filtered.lines.isEmpty() && filtered.starts.isEmpty(), "filtered region has speech");
        PlaybackWindow single = PlaybackWindow.make(source, start, limit, true, false, false, custom);
        check(single.roles.stream().allMatch(String::isEmpty), "unexpected role in single voice");
        String repeated = "第12章 归来\n第12章 归来\n正文。";
        PlaybackWindow unique = PlaybackWindow.make(repeated,0,repeated.length(),false,true,false,custom);
        check(unique.lines.size()==2 && unique.starts.get(0)==repeated.lastIndexOf('第'), "duplicate chapter heading");
    }

    private static void longBook() {
        String text = "山间细雨刚停，远处云海升起。明天还会再来吗？".repeat(100_000);
        int start = 1_900_000, end = start + 12_000;
        for (boolean translated : new boolean[]{false, true}) {
            PlaybackWindow result = PlaybackWindow.make(text, start, end, translated, true, true, plain);
            int offset = start;
            for (int i = 0; i < result.lines.size(); i++) {
                int a = result.starts.get(i), b = result.ends.get(i);
                check(a >= offset && b > a && b <= end, "overlap or chapter overrun");
                check(!TranslationText.speakable(text.substring(offset, a)), "lost words in chapter");
                check(result.lines.get(i).equals(text.substring(a,b)), "position mismatch");
                offset = b;
            }
            check(!TranslationText.speakable(text.substring(offset, end)), "lost last phrase");
        }
        try {
            Thread.currentThread().interrupt();
            PlaybackWindow.make(text, start, end, false, true, false, plain);
            throw new AssertionError("interrupted worker ignored cancellation");
        } catch (CancellationException expected) {
            // A cancelled request must not return partial data to the player.
        } finally {
            Thread.interrupted();
        }
    }

    public static void main(String[] args) {
        filteredDialogue();
        longBook();
        System.out.println("PASS: filtered dialogue, length-changing replacements, roles, resumed sentence, chapter bounds, cancellation");
    }
}
