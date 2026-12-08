package com.voicetxt.reader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/** A rolling HLS playlist backed by the phone's continuous MPEG-TS timeline. */
final class DlnaHlsMedia {
    private static final int TARGET_SECONDS = 5;
    private static final long RETAIN_MS = 60000;
    static final String SEGMENT_MIME = "video/mp2t";

    static final class Part {
        final int sequence;
        final long startMs, endMs;
        final byte[] bytes;
        int deliveredBytes;

        Part(int sequence, long startMs, long endMs, byte[] bytes) {
            this.sequence = sequence;
            this.startMs = startMs;
            this.endMs = endMs;
            this.bytes = bytes;
        }
    }

    private final ArrayDeque<Part> parts = new ArrayDeque<>();
    private int nextSequence, nextDelivery;
    private long durationMs, deliveredMs;
    private boolean finished;

    synchronized void append(List<DlnaTransportStream.Fragment> fragments) throws IOException {
        long batchEnd = fragments.get(fragments.size() - 1).endMs;
        int first = 0, size = 0;
        for (int i = 0; i < fragments.size(); i++) {
            DlnaTransportStream.Fragment fragment = fragments.get(i);
            size += fragment.bytes.length;
            long partMs = fragment.endMs - durationMs;
            if (i + 1 < fragments.size() && (partMs < 1800
                    || batchEnd - fragment.endMs < 1000 && batchEnd - durationMs <= 4200)) continue;
            if (partMs <= 0 || partMs > TARGET_SECONDS * 1000L) throw new IOException("Invalid HLS segment duration");
            byte[] data = new byte[size];
            int offset = 0;
            for (int j = first; j <= i; j++) {
                byte[] chunk = fragments.get(j).bytes;
                System.arraycopy(chunk, 0, data, offset, chunk.length);
                offset += chunk.length;
            }
            parts.addLast(new Part(nextSequence++, durationMs, fragment.endMs, data));
            durationMs = fragment.endMs;
            first = i + 1;
            size = 0;
        }
    }

    synchronized byte[] playlist() {
        StringBuilder text = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:")
                .append(TARGET_SECONDS).append("\n#EXT-X-MEDIA-SEQUENCE:")
                .append(parts.isEmpty() ? nextSequence : parts.getFirst().sequence).append('\n');
        if (!parts.isEmpty() && parts.getFirst().sequence == 0) {
            text.append("#EXT-X-START:TIME-OFFSET=0.0,PRECISE=YES\n");
        }
        for (Part part : parts) {
            text.append(String.format(Locale.ROOT, "#EXTINF:%.3f,\npart-%d.ts\n",
                    (part.endMs - part.startMs) / 1000.0, part.sequence));
        }
        if (finished) text.append("#EXT-X-ENDLIST\n");
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    synchronized Part part(String name) {
        if (!name.startsWith("part-") || !name.endsWith(".ts")) return null;
        try {
            int number = Integer.parseInt(name.substring(5, name.length() - 3));
            for (Part part : parts) if (part.sequence == number) return part;
        } catch (NumberFormatException ignored) {
            return null;
        }
        return null;
    }

    synchronized void delivered(Part part, int from, int to) {
        if (from <= part.deliveredBytes) part.deliveredBytes = Math.max(part.deliveredBytes, to);
        for (Part current : parts) {
            if (current.sequence < nextDelivery) continue;
            if (current.deliveredBytes < current.bytes.length) break;
            deliveredMs = current.endMs;
            nextDelivery = current.sequence + 1;
        }
    }

    synchronized void discardBefore(long playedMs) {
        while (!parts.isEmpty() && parts.getFirst().endMs <= playedMs - RETAIN_MS) parts.removeFirst();
    }

    synchronized void finish() { finished = true; }
    synchronized boolean finished() { return finished; }
    synchronized long durationMs() { return durationMs; }
    synchronized long deliveredMs() { return deliveredMs; }
}
