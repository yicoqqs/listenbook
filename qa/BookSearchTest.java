package com.voicetxt.reader;

import java.util.List;

public final class BookSearchTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
    public static void main(String[] args) {
        String text = "第一章\n𠮷地。\n第二章\n𠮷又来了。";
        List<Integer> hits = BookSearch.offsets(text, "𠮷", 500);
        check(hits.equals(List.of(text.indexOf("𠮷"), text.lastIndexOf("𠮷"))), "chapter and surrogate offsets");
        check(BookSearch.offsets("aaaaa", "aa", 10).equals(List.of(0, 2)), "overlap policy");
        check(BookSearch.offsets("Book BOOK book", "book", 10).equals(List.of(10)), "case policy");
        check(BookSearch.offsets("a.b. .", ".", 10).equals(List.of(1, 3, 5)), "literal period");
        check(BookSearch.offsets(text, "", 10).isEmpty(), "empty query");
        check(BookSearch.offsets("", "字", 10).isEmpty(), "empty book");
        check(BookSearch.offsets(text, "𠮷", 0).isEmpty(), "limit zero");
        check(BookSearch.offsets("第一章".repeat(600), "第", 500).size() == 500, "limit 500");
        String end = "山".repeat(2_240_000) + "终";
        check(BookSearch.offsets(end, "终", 500).equals(List.of(2_240_000)), "last character");
        try {
            Thread.currentThread().interrupt();
            check(BookSearch.offsets(text, "第", 10).isEmpty(), "cancelled search returned matches");
        } finally {
            Thread.interrupted();
        }
        System.out.println("PASS: full-book search, case, chapter positions, Unicode, non-overlap, cap, cancellation");
    }
}
