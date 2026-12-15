package com.voicetxt.reader;

import java.util.Random;
import java.util.Locale;

/** JVM-only checks on production segmentation, chapter offsets and media positions. */
public final class LongBookTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void verifySlices(String input, int start, int limit) {
        int index = start;
        while (index < limit) {
            int end = TranslationText.end(input, index, limit);
            check(end > index && end <= limit, "slice outside chapter " + index + ":" + end);
            check(!Character.isHighSurrogate(input.charAt(end - 1)), "surrogate split " + end);
            int newline = input.indexOf('\n', index);
            check(newline < 0 || end <= newline + 1, "crossed paragraph " + index);
            check(TranslationText.speechText(input.substring(index, end)).length() == end - index,
                    "lost offsets " + index);
            index = end;
        }
        check(index == limit, "incomplete chapter");
    }

    private static int segmentStress(String text) {
        int slices = 0;
        for (int start = 0; start < text.length();) {
            int limit = Math.min(text.length(), start + 12_000);
            while (start < limit) {
                int end = TranslationText.end(text, start, limit);
                check(end > start && end <= limit, "non-advancing stress reader");
                start = end;
                slices++;
            }
        }
        return slices;
    }

    public static void main(String[] args) {
        String[] pieces = {"字","。","…","Hello!","Dr. Smith","  ", "العربية","👨‍👩‍👦",
                "𠮷","「こんにちは。」","👋","\n","\n\n","123.45","—","-------","ç"};
        Random random = new Random(20261214);
        for (int i = 0; i < 256; i++) {
            StringBuilder b = new StringBuilder("前一章");
            int start = b.length();
            int words = 5 + random.nextInt(250);
            for (int j = 0; j < words; j++) b.append(pieces[random.nextInt(pieces.length)]);
            int limit = b.length();
            verifySlices(b.append("下一章\n正文").toString(), start, limit);
        }
        for (int i = 0; i < 180; i++) {
            String text = "字".repeat(i) + "𠮷".repeat(120) + "\n" + "a".repeat(550) + "\n后文";
            verifySlices(text, 0, text.length());
        }
        for (int i = 0; i < 5000; i++) {
            int start = random.nextInt(30_000_000);
            int end = start + 1 + random.nextInt(12_000);
            int at = start + random.nextInt(end - start);
            float fraction = ChapterProgress.fraction(at, start, end);
            check(ChapterProgress.position(fraction, start, end) == at, "seek restore lost offset");
            ReadingMediaState media = new ReadingMediaState("书", "章", 1, fraction, 180_000,
                    true, true, true);
            check(media.positionMs() >= 0 && media.positionMs() <= media.durationMs, "media duration");
        }
        String unit = "这是一段用来检查大书分段性能的中文样例，模拟正常的段落。";
        String stress = unit.repeat(Boolean.getBoolean("qa.quick") ? 4_000 : 80_000);
        segmentStress(unit.repeat(1000));
        long start = System.nanoTime();
        int count = segmentStress(stress);
        long elapsed = System.nanoTime() - start;
        check(count > 0, "no output");
        System.out.printf(Locale.ROOT,
                "PASS: 436 chapter samples; 5000 chapter seeks; no-newline chars=%d segments=%d elapsed=%.2f ms%n",
                stress.length(), count, elapsed / 1e6);
    }
}
