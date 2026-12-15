package com.voicetxt.reader;

import java.util.ArrayList;
import java.util.List;

/** Exercise timing and text-processing before synthesis. No audio output. */
public final class ListeningTest {
    private static final List<String> failures = new ArrayList<>();
    private static int checks;

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) failures.add(message);
    }

    private static void sleep() {
        long now = 5_000_000_000L;
        SleepPlan plan = new SleepPlan();
        check(!plan.active() && !plan.expired(now, 0), "new timer active");
        check(plan.nextCheck(now, true, true) == 15_000, "idle tick should only count listening time");
        plan.minutes(now, 15);
        check(plan.nextCheck(now, true, true) == 1000, "active countdown");
        check(plan.nextCheck(now, false, true) == 15_000, "background countdown");
        check(plan.nextCheck(now+869_800, false, true) == 200, "fade boundary");
        check(plan.nextCheck(now+870_000, false, true) == 1000, "last 30 seconds");
        check(plan.nextCheck(now+899_900, false, false) == 100, "deadline without fade");
        check(plan.nextCheck(now+899_900, true, true) == 100, "deadline with fade");
        check(plan.nextCheck(now+899_900, false, true) == 100, "background deadline with fade");
        check(plan.active() && !plan.expired(now + 899_999, 5), "15m deadline early");
        check(plan.expired(now + 900_000, 5) && plan.expired(now + 998_000, 8), "deadline missed");
        plan.chapters(0, 1);
        check(!plan.expired(now + 1_000_000, 0) && plan.expired(now, 1), "current chapter or old deadline");
        plan.chapters(5, 3);
        check(!plan.expired(now, 5) && !plan.expired(now, 7), "3-chapter stop early");
        check(plan.expired(now, 8) && plan.expired(now, 12), "3-chapter stop missed");
        plan.minutes(now, 60);
        check(!plan.expired(now + 59 * 60_000L, 100), "previous chapter plan retained");
        plan.clear();
        check(!plan.active() && !plan.expired(Long.MAX_VALUE, 100), "clear did not reset");
        plan.minutes(now, 0);
        check(!plan.active(), "0 minutes should disable");
        plan.chapters(100, 0);
        check(!plan.active(), "0 chapters should disable");
    }

    private static void rules() {
        SpeechRules off = new SpeechRules("", "", false);
        SpeechRules smart = new SpeechRules("", "", true);
        String raw = "最新网址：www.example.invalid";
        check(off.apply(raw).equals(raw), "filtering should be optional");
        check(smart.apply(raw).trim().isEmpty(), "address banner read");
        check(smart.apply("（本章完）").trim().isEmpty(), "chapter banner read");
        check(smart.apply("求推荐票！").trim().isEmpty(), "ad banner read");
        check(smart.apply("请收藏本站").trim().isEmpty(), "website banner read");
        check(smart.apply("她以为本章完了，故事却刚开始。").equals("她以为本章完了，故事却刚开始。"), "ordinary sentence lost");
        check(smart.apply("正文 https://example.invalid/a?u=1 正文").trim().equals("正文  正文"), "URL in sentence");
        SpeechRules custom = new SpeechRules("广告\r\n[.*]\n", "重庆=从庆\n重庆市=重亲市\n重=虫\n错行\n=x\n", false);
        check(custom.apply("广告重庆市[.*]广告").equals("重亲市"), "longest literal or replacement cascade");
        check(custom.apply("重庆，重。").equals("从庆，虫。"), "multi-line dictionary");
        check("𠮷".equals(custom.apply("𠮷")), "supplementary character changed");
    }

    private static void dialogue(String text, String expected) {
        String actual = SpeechRules.role(text, text.indexOf('你'));
        check(expected.equals(actual), "dialogue " + text + " expected " + expected + " got " + actual);
    }

    private static void roles() {
        dialogue("叙述者看到你。", "");
        dialogue("“你好吗？”", "对话");
        dialogue("李明：“你好吗？”", "李明");
        dialogue("李明说：“你好吗？”", "李明");
        dialogue("李明轻声说：“你好吗？”", "李明");
        dialogue("女孩低声问道：「你好吗？」", "女孩");
        dialogue("“你好吗？”李明问道。", "李明");
        dialogue("“你还没睡？”女孩轻声回答。", "女孩");
        dialogue("Alice: \"你好吗?\"", "Alice");
        dialogue("“故事结束了。”你走出房间。", "");
        dialogue("\"故事结束了。\"你走出房间。", "");
        String s = "李明说：“我想你了。”两人离开。";
        int first = SpeechRules.boundary(s, 0, s.length());
        int last = SpeechRules.boundary(s, first, s.length());
        check(first == s.indexOf('“') && last == s.indexOf('”') + 1, "speech/narration boundary");
    }

    public static void main(String[] args) {
        sleep();
        rules();
        roles();
        System.out.println("Listening checks passed: " + (checks - failures.size()) + "/" + checks);
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
    }
}
