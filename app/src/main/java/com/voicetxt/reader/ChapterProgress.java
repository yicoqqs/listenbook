package com.voicetxt.reader;

/** Source offsets shared by the reader slider and lock-screen chapter controls. */
final class ChapterProgress {
    static int skipOffset(String text, int from, int wanted, int start, int end, boolean forward) {
        int at = SentenceLocator.find(text, wanted, start, end).start;
        // A long sentence must not trap +15 s at its start, or rewind a large paragraph.
        if ((forward && at <= from) || Math.abs(wanted - at) > Math.abs(wanted - from))
            at = wanted;
        at = Math.max(start, Math.min(at, end - 1));
        if (at > start && Character.isLowSurrogate(text.charAt(at))) at--;
        return at;
    }
    static float fraction(int position,int start,int end){return Math.max(0,Math.min(1,(float)(position-start)/Math.max(1,end-start-1)));}
    static int position(float fraction,int start,int end){return start+Math.round(Math.max(0,Math.min(1,fraction))*Math.max(0,end-start-1));}
}
