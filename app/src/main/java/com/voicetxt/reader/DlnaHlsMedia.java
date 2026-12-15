package com.voicetxt.reader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** A rolling HLS playlist backed by the phone's continuous MPEG-TS timeline. */
final class DlnaHlsMedia {
    private static final int TARGET_SECONDS = 5;
    private static final long RETAIN_MS = 60000;
    static final String SEGMENT_MIME = "video/mp2t";

    static final class Part {
        final int sequence;
        final long startMs, endMs;
        final byte[] bytes;
        final String playlistEntry;
        private int deliveredBytes;
        private BitSet outOfOrder;

        Part(int sequence, long startMs, long endMs, byte[] bytes) {
            this.sequence = sequence;
            this.startMs = startMs;
            this.endMs = endMs;
            this.bytes = bytes;
            playlistEntry = String.format(Locale.ROOT, "#EXTINF:%.3f,\npart-%d.ts\n",
                    (endMs - startMs) / 1000.0, sequence);
        }

        // HTTP range responses can finish in either order on the two workers.
        // Keep the contiguous prefix allocation-free for ordinary GET requests.
        private void recordRange(int from, int to) {
            if (to <= deliveredBytes) return;
            if (from > deliveredBytes) {
                if (outOfOrder == null) outOfOrder = new BitSet();
                outOfOrder.set(from, to);
                return;
            }
            deliveredBytes = outOfOrder == null ? to : outOfOrder.nextClearBit(to);
            if (outOfOrder != null && deliveredBytes >= outOfOrder.length()) outOfOrder = null;
        }
    }

    private final ArrayDeque<Part> parts = new ArrayDeque<>();
    private int nextSequence, nextDelivery;
    private long durationMs, deliveredMs;
    private boolean finished;
    private boolean encoding, waitingForUpdate;
    private final boolean limitLiveEdge;
    private int playlistsSent;
    private int heldReloads, updatedReloads, lastListedPart = -1;
    private long lastPlaylistNanos;
    private int firstPart = -1, highestPart = -1;

    DlnaHlsMedia() { this(false); }

    DlnaHlsMedia(boolean limitLiveEdge) {
        this.limitLiveEdge = limitLiveEdge;
    }

    synchronized void playlistSent() {
        playlistsSent++;
        lastPlaylistNanos = System.nanoTime();
    }
    synchronized int playlistCount() { return playlistsSent; }
    synchronized int firstPartSent() { return firstPart; }
    synchronized String deliveryStatus() {
        long ageMs = playlistsSent == 0 ? -1
                : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastPlaylistNanos);
        return "playlists=" + playlistsSent + ", nextPart=" + nextDelivery + ", highestPart=" + highestPart
                + ", lastListedPart=" + lastListedPart + ", playlistAgeMs=" + ageMs
                + ", reloadUpdates=" + updatedReloads + "/" + heldReloads + ", encoding=" + encoding;
    }

    synchronized void beginBatch() { encoding = true; }

    synchronized void append(List<DlnaTransportStream.Fragment> fragments) throws IOException {
        encoding = false;
        long batchEnd = fragments.get(fragments.size() - 1).endMs;
        int first = 0, size = 0;
        for (int i = 0; i < fragments.size(); i++) {
            DlnaTransportStream.Fragment fragment = fragments.get(i);
            size += fragment.bytes.length;
            long partMs = fragment.endMs - durationMs;
            if (i + 1 < fragments.size() && (partMs < 1800
                    || batchEnd - fragment.endMs < 1000 && batchEnd - durationMs <= 4200)) continue;
            if (partMs <= 0 || partMs > TARGET_SECONDS * 1000L) throw new IOException("Invalid HLS segment duration");
            // The muxer gives each fragment its own immutable byte array.
            byte[] data = fragment.bytes;
            if (first != i) {
                data = new byte[size];
                int offset = 0;
                for (int j = first; j <= i; j++) {
                    byte[] chunk = fragments.get(j).bytes;
                    System.arraycopy(chunk, 0, data, offset, chunk.length);
                    offset += chunk.length;
                }
            }
            parts.addLast(new Part(nextSequence++, durationMs, fragment.endMs, data));
            durationMs = fragment.endMs;
            first = i + 1;
            size = 0;
        }
        notifyAll();
    }

    // A drained M13 can back off for 15 s on an unchanged playlist. Give an
    // in-flight encode extra time, keeping the other HTTP worker available.
    synchronized void awaitUpdateIfDrained() {
        if (finished || waitingForUpdate || deliveredMs == 0 || deliveredMs != durationMs) return;
        waitingForUpdate = true;
        heldReloads++;
        long began = System.nanoTime(), previousEnd = durationMs;
        try {
            while (!finished && previousEnd == durationMs) {
                long limitMs = limitLiveEdge && encoding ? 1500 : 500;
                long remaining = TimeUnit.MILLISECONDS.toNanos(limitMs) - (System.nanoTime() - began);
                if (remaining <= 0) break;
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            if (durationMs > previousEnd) updatedReloads++;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            waitingForUpdate = false;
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
            text.append(part.playlistEntry);
            lastListedPart = part.sequence;
            // The M13 can jump to the live edge on a reload after buffering.
            // Advertise up to three unconsumed parts even when a long sentence
            // produced many at once. Keep every previous URI in the playlist.
            if (limitLiveEdge && !finished && part.sequence >= nextDelivery + 2) break;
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
        if (firstPart == -1) firstPart = part.sequence;
        highestPart = Math.max(highestPart, part.sequence);
        part.recordRange(from, to);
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

    synchronized void finish() { finished = true; encoding = false; notifyAll(); }
    synchronized boolean finished() { return finished; }
    synchronized long durationMs() { return durationMs; }
    synchronized long deliveredMs() { return deliveredMs; }
}
